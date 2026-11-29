package com.example.flipunlock.hook.system_server

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Binder
import com.example.flipunlock.hook.util.Config
import com.example.flipunlock.hook.util.hook
import com.example.flipunlock.hook.util.log
import com.example.flipunlock.hook.util.safeHook
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/**
 * 启用原生组件 · P1：自动放行「系统应用权限声明」（2026-11-29）。
 *
 * ## 背景
 * `com.miui.securitycenter` 被 `pm uninstall --user 0` 卸掉后，它同时带走了
 * `com.miui.permcenter.permissions.SystemAppPermissionDialogActivity`。任何系统应用首次启动 /
 * 大版本更新时都会 `startActivityForResult` 拉起
 * `miui.intent.action.SYSTEM_PERMISSION_DECLARE`（`pkg=com.miui.securitycenter`），解析失败后：
 * - 相册 `com.miui.gallery`：主 Activity 直接 finish → 白屏/退回桌面
 * - 天气 `com.miui.weather2`：Activity 活着但内容不渲染（卡在 `_sIsUserAgreeToRun=false`）
 *
 * ## 做法
 * 钩 `com.android.server.wm.ActivityTaskManagerService#startActivityAsUser` 的所有含 `Intent`
 * 参数的重载（12 参对外版 + 13 参内部版；后者是前者转调的目标，所以命中两次是正常的）：
 * 1. **第一版只记日志**（默认行为）：把 action / 调用方包名 / uid / 目标 / flags / extras 键打出来，
 *    用来收集真实受害者清单（静态 grep 不可靠 —— APK 内 `.so` 是压缩的，天气就 grep 不到）。
 * 2. 打开 `bypass` 时把 intent 的 component 换成模块自己的 [com.example.flipunlock.PermDeclareAutoActivity]
 *    （它 `setResult(RESULT_OK); finish();`），调用方拿到成功结果继续自己的流程。
 *
 * 只在 `com.miui.securitycenter` **没装**时才切 bypass；装回来时保持原生弹窗（日志会说明）。
 *
 * ## 开关
 * - `persist.flipunlock.native.perm_declare`（默认 **true**）：只记日志
 * - `persist.flipunlock.native.perm_declare.bypass`（默认 **false**）：自动放行（代用户同意）
 *
 * 两者都是纯内存态；关掉 + 重启即回原生。日志判据：
 * `PermDeclare: caller=com.miui.gallery uid=10187 target=ComponentInfo{com.miui.securitycenter/…} flags=0x10000 extras=[…]`
 */
object PermDeclareAutoPassHook {

    private const val TAG = "PermDeclare"
    private const val ACTION = "miui.intent.action.SYSTEM_PERMISSION_DECLARE"
    private const val SECURITY_CENTER = "com.miui.securitycenter"
    private const val MODULE_PKG = "com.example.flipunlock"
    private const val AUTO_ACTIVITY = "com.example.flipunlock.PermDeclareAutoActivity"

    /** 同一 (uid, 目标, extras 规模) 只打一条，避免把 AMS 日志刷爆。 */
    private val logged = ConcurrentHashMap<String, Boolean>()

    fun hook(param: SystemServerStartingParam) {
        if (!Config.permDeclareLog && !Config.permDeclareBypass) {
            log("$TAG: DISABLED（两个开关都关）")
            return
        }
        safeHook(TAG) {
            val cls = runCatching {
                param.classLoader.loadClass("com.android.server.wm.ActivityTaskManagerService")
            }.getOrNull()
            if (cls == null) {
                log("$TAG: !! 找不到 ActivityTaskManagerService")
                return@safeHook
            }

            // 只在安全中心「没装」时才允许真放行；装回来就走原生弹窗。
            val securityCenterMissing = !isInstalled(SECURITY_CENTER)
            val bypass = Config.permDeclareBypass && securityCenterMissing
            if (Config.permDeclareBypass && !securityCenterMissing) {
                log("$TAG: $SECURITY_CENTER 仍在装 → bypass 不生效，只记日志")
            }

            val methods = runCatching { cls.declaredMethods }.getOrDefault(arrayOf<Method>())
                .filter { it.name == "startActivityAsUser" && it.parameterTypes.any { p -> p == Intent::class.java } }
            if (methods.isEmpty()) {
                log("$TAG: !! startActivityAsUser(Intent) 一个都没找到")
                return@safeHook
            }

            var n = 0
            for (m in methods) {
                runCatching {
                    m.isAccessible = true
                    hook(m) { chain -> onStart(chain.args, bypass) { chain.proceed() } }
                    n++
                    log("$TAG: ✓ hooked ${m.name}(${m.parameterTypes.joinToString { it.simpleName }})")
                }.onFailure { log("$TAG: hook ${m.name}(${m.parameterCount}) 失败: ${it.message}") }
            }
            log("$TAG: 共 $n 个 startActivityAsUser 重载；bypass=$bypass（securityCenterMissing=$securityCenterMissing）")
        }
    }

    /**
     * 命中 action 时记日志（并按需改 component）。
     * `proceed` 传进来是为了让 12/13 参两个重载共用同一段逻辑、且只调用一次 chain.proceed()。
     */
    private fun onStart(args: List<Any?>, bypass: Boolean, proceed: () -> Any?): Any? {
        val intent = args.firstOrNull { it is Intent } as? Intent
        if (intent == null || intent.action != ACTION) return proceed()
        // 已经是我们的代答 Activity（12 参钩子改过，13 参是它转调的目标）→ 直接放行，别重复处理/重复打日志
        if (intent.component?.packageName == MODULE_PKG) return proceed()

        val callerPkg = args.getOrNull(1) as? String
        val uid = Binder.getCallingUid()
        val target = intent.component?.flattenToShortString() ?: intent.`package` ?: "-"
        logOnce(uid, intent, callerPkg, target)

        if (!bypass) return proceed()
        intent.component = ComponentName(MODULE_PKG, AUTO_ACTIVITY)
        log("$TAG: → 重定向到 $AUTO_ACTIVITY（caller=$callerPkg uid=$uid, 原 target=$target）")
        return proceed()
    }

    private fun logOnce(uid: Int, intent: Intent, callerPkg: String?, target: String) {
        val extras = runCatching { intent.extras?.keySet()?.joinToString(",") ?: "-" }.getOrDefault("?")
        val key = "$uid|$target|$extras"
        if (logged.putIfAbsent(key, true) != null) return
        log(
            "$TAG: caller=${callerPkg ?: "?"} uid=$uid target=$target" +
                    " flags=0x${Integer.toHexString(intent.flags)} extras=[$extras]"
        )
    }

    /** 包是否还装着（只在 hook 装载时调一次，不进热路径）。 */
    private fun isInstalled(pkg: String): Boolean = runCatching {
        val ctx = systemContext() ?: return false
        ctx.packageManager.getApplicationInfo(pkg, 0)
        true
    }.getOrDefault(false)

    /** system_server 里拿 Context（无 Application，用 getSystemContext）。 */
    private fun systemContext(): Context? = runCatching {
        val at = Class.forName("android.app.ActivityThread")
        (at.getMethod("currentApplication").invoke(null) as? Context)
            ?: (at.getMethod("getSystemContext").invoke(null) as? Context)
    }.getOrNull()
}
