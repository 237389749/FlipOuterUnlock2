package com.example.flipunlock.hook.system_server

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Process
import android.os.UserHandle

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
 * - `persist.flipunlock.native.sc_remap`（默认 **true**）：P2 —— 其它指向已卸载安全中心的
 *   startActivity（MIUI 设置的「权限管理」「隐私」「存储」等）改投：权限类 → AOSP 应用列表
 *   （→ App → 权限），其它 → 模块的「原生设置」聚合页 `NativeSettingsActivity`。
 * - `persist.flipunlock.native.applist`（默认 **true**）：P3 —— 「应用列表权限」页的 RPC 通道。
 *   模块发 `com.example.flipunlock.action.APPLIST_QUERY/_SET` 的 intent，这里转发给
 *   [AppListPermHook]（列表/读状态/改 appop 10022 在那边做完），结果用 `ResultReceiver` 回传，
 *   原始 start 吞掉。**不新增第二个 `startActivityAsUser` 钩子**——一个方法只挂一次。
 *
 * 都是纯内存态；关掉 + 重启即回原生。日志判据：
 * `PermDeclare: caller=com.miui.gallery uid=10187 target=ComponentInfo{com.miui.securitycenter/…} flags=0x10000 extras=[…]`
 */
object PermDeclareAutoPassHook {

    private const val TAG = "PermDeclare"
    private const val ACTION = "miui.intent.action.SYSTEM_PERMISSION_DECLARE"
    private const val SECURITY_CENTER = "com.miui.securitycenter"
    private const val MODULE_PKG = "com.example.flipunlock"
    private const val AUTO_ACTIVITY = "com.example.flipunlock.PermDeclareAutoActivity"
    private const val NATIVE_SETTINGS_ACTIVITY = "com.example.flipunlock.NativeSettingsActivity"
    // 权限类入口 → AOSP「权限管理器」（按权限列：电话/短信/麦克风…，可点进去改授权）。
    // 只认 alias 的隐式 action：ManagePermissionsActivity 本身 exported=false，直接指定组件会被
    // Permission Denial 拒掉（实测），而显式 action=MANAGE_PERMISSIONS 又走不到 alias。
    private val PERM_ACTIONS = setOf(
        "android.intent.action.MANAGE_PERMISSIONS",
        "android.settings.APP_PERMISSIONS_SETTINGS",
        "android.intent.action.MANAGE_PERMISSION_APPS"
    )

    /** 同一 (uid, 目标, extras 规模) 只打一条，避免把 AMS 日志刷爆。 */
    private val logged = ConcurrentHashMap<String, Boolean>()

    /** 防递归：用系统身份发起时，嵌套进来的同一个 start 直接放行不再接管。 */
    private val issuingAsSystem = ThreadLocal<Boolean>()

    fun hook(param: SystemServerStartingParam) {
        // 「应用列表权限」页的 RPC 也复用本钩子（不新增第二个 startActivityAsUser 钩子）
        val appList = Config.nativeAppList
        if (!Config.permDeclareLog && !Config.permDeclareBypass && !appList) {
            log("$TAG: DISABLED（perm_declare 两个开关都关，且 native.applist=0）")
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

            // 只在安全中心「没装」时才允许真放行/改投；装回来就走原生弹窗。
            val securityCenterMissing = !isInstalled(SECURITY_CENTER)
            val bypass = Config.permDeclareBypass && securityCenterMissing
            if (Config.permDeclareBypass && !securityCenterMissing) {
                log("$TAG: $SECURITY_CENTER 仍在装 → bypass 不生效，只记日志")
            }
            // P2：安全中心其它入口改投（权限/隐私/存储…），默认开
            val remap = Config.nativeScRemap && securityCenterMissing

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
                    hook(m) { chain ->
                        onStart(
                            chain.args, bypass, remap, chain.thisObject,
                            { chain.proceed() },
                            { newArgs -> chain.proceed(newArgs) }
                        )
                    }
                    n++
                    log("$TAG: ✓ hooked ${m.name}(${m.parameterTypes.joinToString { it.simpleName }})")
                }.onFailure { log("$TAG: hook ${m.name}(${m.parameterCount}) 失败: ${it.message}") }
            }
            log("$TAG: 共 $n 个 startActivityAsUser 重载；bypass=$bypass remap=$remap applist=$appList（securityCenterMissing=$securityCenterMissing）")
        }
    }

    /**
     * 命中 action 时记日志（并按需改 component）。
     * `proceed` 传进来是为了让 12/13 参两个重载共用同一段逻辑、且只调用一次 chain.proceed()。
     */
    private fun onStart(
        args: List<Any?>,
        bypass: Boolean,
        remap: Boolean,
        self: Any?,
        proceed: () -> Any?,
        proceedWith: (Array<Any?>) -> Any?
    ): Any? {
        val intent = args.firstOrNull { it is Intent } as? Intent ?: return proceed()
        val callerPkg = args.getOrNull(1) as? String
        val uid = Binder.getCallingUid()

        // 「应用列表权限」页的 RPC（AppListPermActivity → system_server）：
        // 这里把 start 改写成"回数据的 intent"（指向同一个页面、带结果 extras），再放行，
        // 页面在 onNewIntent 里收。**不新增第二个 startActivityAsUser 钩子**。
        // 必须放在下面那一行**之前**：这条 intent 的包名就是模块自己。
        if (AppListPermHook.isRpc(intent)) {
            val reply = AppListPermHook.handle(contextOf(self), intent, callerPkg, uid)
            return if (reply == null) 0 else proceedWith(replaceIntent(args, reply))
        }

        // 已经是我们的目标（12 参钩子改过，13 参是它转调的目标）→ 直接放行，别重复处理/重复打日志
        if (intent.component?.packageName == MODULE_PKG) return proceed()


        if (intent.action == ACTION) {
            val target = intent.component?.flattenToShortString() ?: intent.`package` ?: "-"
            logOnce(uid, intent, callerPkg, target)
            if (!bypass) return proceed()
            intent.component = ComponentName(MODULE_PKG, AUTO_ACTIVITY)
            log("$TAG: → 权限声明重定向到 $AUTO_ACTIVITY（caller=$callerPkg uid=$uid, 原 target=$target）")
            return proceed()
        }

        // P2：安全中心其它入口（权限管理 / 隐私 / 存储…）——包已卸载，原目标必然解析失败，
        // 改成 AOSP 页或模块的「原生设置」聚合页，至少点得开。
        if (remap) remapSecurityCenter(intent, callerPkg)

        // AOSP 权限管理器的两个入口都被**签名级权限**锁死：
        //   ManagePermissionsActivity → android.permission.GRANT_RUNTIME_PERMISSIONS
        //   ManagePermissionsActivityAlias → android.permission.LAUNCH_PERMISSION_SETTINGS
        // 普通 App 调起必被拒（只能 shell/system 进）。这里用 **system_server 自己的 Context**
        // （uid=system、pid=system_server）替调用方发起这一条 start，然后把原始请求吞掉。
        if (intent.action in PERM_ACTIONS && issuingAsSystem.get() != true) {
            if (startAsSystem(self, intent, callerPkg, uid)) return 0   // START_SUCCESS
        }
        return proceed()
    }

    /** 把 args 里的那个 Intent 换成回复 intent（其它参数原样保留 → 调用方仍是模块自己）。 */
    private fun replaceIntent(args: List<Any?>, reply: Intent): Array<Any?> {
        val out = args.toTypedArray()
        for (i in out.indices) {
            if (out[i] is Intent) {
                out[i] = reply
                break
            }
        }
        return out
    }

    /** 用系统身份发起一条 startActivity（只用于被签名权限保护的 AOSP 页面）。 */
    private fun startAsSystem(self: Any?, intent: Intent, callerPkg: String?, uid: Int): Boolean {
        val ctx = contextOf(self)
        if (ctx == null) {
            log("$TAG: !! 拿不到 system Context，无法用系统身份发起")
            return false
        }
        val token = Binder.clearCallingIdentity()
        issuingAsSystem.set(true)
        return try {
            val m = Context::class.java.getMethod(
                "startActivityAsUser", Intent::class.java, UserHandle::class.java
            )
            m.invoke(
                ctx,
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                UserHandle.getUserHandleForUid(Process.SYSTEM_UID)
            )
            log("$TAG: 以系统身份替 $callerPkg(uid=$uid) 打开权限管理器")
            true
        } catch (t: Throwable) {
            log("$TAG: 系统身份发起失败: ${t.javaClass.simpleName} ${t.message}")
            false
        } finally {
            issuingAsSystem.remove()
            Binder.restoreCallingIdentity(token)
        }
    }

    /**
     * 取 system_server 的 Context：
     * ① 优先从 AMS 实例（`chain.thisObject`）读 `mContext`（`ActivityTaskManagerService` 是 SystemService，
     *    这个字段一定存在，且就是 AMS 自己用来做权限检查的那个 context）；
     * ② 退回 `ActivityThread.getSystemContext()`。
     */
    private fun contextOf(self: Any?): Context? {
        var c: Class<*>? = self?.javaClass
        while (c != null) {
            runCatching {
                val f = c!!.getDeclaredField("mContext")
                f.isAccessible = true
                (f.get(self) as? Context)?.let { return it }
            }
            c = c.superclass
        }
        return runCatching {
            Class.forName("android.app.ActivityThread")
                .getMethod("getSystemContext").invoke(null) as? Context
        }.getOrNull()
    }

    /** 把指向已卸载安全中心的 startActivity 改投到还能用的页面。 */
    private fun remapSecurityCenter(intent: Intent, callerPkg: String?) {
        val comp = intent.component
        val pkg = comp?.packageName ?: intent.`package`
        if (pkg != SECURITY_CENTER) return
        val cls = comp?.className ?: ""
        val act = intent.action ?: ""
        val permish = cls.contains("ermission", true) || cls.contains("permcenter", true) ||
                act.contains("PERM", true)
        val before = comp?.flattenToShortString() ?: pkg
        if (permish) {
            // AOSP 权限管理器（"按权限"那一页 = 电话/短信/麦克风… 每个显示已授权数量）：
            //   action = android.intent.action.MANAGE_PERMISSIONS + 主 Activity。
            // 这一页要求签名级 GRANT_RUNTIME_PERMISSIONS，普通 App 起不来 →
            // onStart 里会用 system 身份重发（见 startAsSystem）。
            // ⚠️ 不要用 alias 的 android.settings.APP_PERMISSIONS_SETTINGS：那条是"按应用"的
            //    （页面会报 `Missing mandatory argument EXTRA_PACKAGE_NAME`，实测）。
            intent.action = "android.intent.action.MANAGE_PERMISSIONS"
            intent.component = ComponentName(
                "com.android.permissioncontroller",
                "com.android.permissioncontroller.permission.ui.ManagePermissionsActivity"
            )
            intent.`package` = null
            intent.data = null
        } else {
            intent.component = ComponentName(MODULE_PKG, NATIVE_SETTINGS_ACTIVITY)
        }
        val key = "remap|$before|${intent.component?.flattenToShortString()}"
        if (logged.putIfAbsent(key, true) == null) {
            log(
                "$TAG: 安全中心入口改投 $before → ${intent.component?.flattenToShortString()}" +
                        "（caller=$callerPkg action=$act）"
            )
        }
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
