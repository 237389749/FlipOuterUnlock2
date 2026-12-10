package com.example.flipunlock.hook.milink

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.os.Handler
import android.os.Looper
import com.example.flipunlock.hook.BaseHook
import com.example.flipunlock.hook.util.Config
import com.example.flipunlock.hook.util.hook
import com.example.flipunlock.hook.util.log
import com.example.flipunlock.hook.util.processClassLoader
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 投屏隐私确认页（CtaActivity）在安全中心被卸后的代答（2026-12-10，3.63）。
 *
 * ## 背景
 * 设备互联 → 投屏：`com.milink.service/com.miui.circulate.world.CtaActivity` 负责弹隐私声明。
 * 反编译（jadx）看得很清楚：
 * ```java
 * G() → H()/I():
 *     Intent it = new Intent("miui.intent.action.PRIVACY_DECLARE" 或 "SYSTEM_PERMISSION_DECLARE_NEW");
 *     it.setPackage("com.miui.securitycenter");
 *     if (getPackageManager().queryIntentActivities(it, 0).size() > 0) startActivityForResult(it, 203/200);
 *     // 否则：什么都不做，也不 finish → 页面透明空窗，用户看到"点了没反应"
 * ```
 * 安全中心卸载后 query 恒为 0 → CTA 永远停在空窗，投屏进不去。
 *
 * ## 做法（只在 com.milink.service 进程内）
 * 1. 钩 `ApplicationPackageManager.queryIntentActivities*`：对上述两个 action（且目标是安全中心）
 *    返回一个假 `ResolveInfo`，让 MiLink 走到 `startActivityForResult`；
 * 2. 钩 `Activity.startActivityForResult` 与 `Instrumentation.execStartActivity` 兜底：
 *    命中这两个 intent 时不真的启动（安全中心没了），直接把结果 **1（同意）** 回给调用页
 *    （`CtaActivity.onActivityResult` 里 1 = 同意 → V(0)/U(1) → 继续投屏）。
 *
 * 不装安全中心、不改系统；安全中心装回来自动跳过（保持原生弹窗）。纯进程内，重启 MiLink 即恢复。
 *
 * ## 开关
 * `persist.flipunlock.native.cta_agree`（默认 **true**）
 *
 * scope 需勾 `com.milink.service`。
 */
object MiLinkCtaHook : BaseHook() {

    override val targetPackages = listOf("com.milink.service")

    private const val TAG = "MiLinkCta"
    private const val SECURITY_CENTER = "com.miui.securitycenter"

    private val CTA_ACTIONS = setOf(
        "miui.intent.action.PRIVACY_DECLARE",
        "miui.intent.action.SYSTEM_PERMISSION_DECLARE_NEW",
    )

    private val logged = AtomicBoolean(false)

    override fun setupHooks(param: PackageReadyParam) {
        if (!Config.ctaAgree) {
            log("$TAG: DISABLED by persist.flipunlock.native.cta_agree")
            return
        }
        if (isSecurityCenterInstalled()) {
            log("$TAG: $SECURITY_CENTER installed, keep native dialog (skip)")
            return
        }
        val cl = processClassLoader(param.classLoader)

        // 1) queryIntentActivities → 假 ResolveInfo
        val apm = runCatching { cl.loadClass("android.app.ApplicationPackageManager") }.getOrNull()
        apm?.declaredMethods
            ?.filter { it.name == "queryIntentActivities" || it.name == "queryIntentActivitiesAsUser" }
            ?.forEach { m ->
                runCatching {
                    m.isAccessible = true
                    hook(m) { chain ->
                        val intent = chain.args.firstOrNull { it is Intent } as? Intent
                        if (intent != null && isCtaIntent(intent)) {
                            logOnce("query ${intent.action}")
                            listOf(fakeResolve())
                        } else {
                            chain.proceed()
                        }
                    }
                }.onFailure { log("$TAG: hook ${m.name}/${m.parameterCount} 失败: ${it.message}") }
            }

        // 2) 拦截真正的启动，直接把"同意"回给 CtaActivity
        val actCls = runCatching { cl.loadClass("android.app.Activity") }.getOrNull()
        actCls?.declaredMethods
            ?.filter { it.name == "startActivityForResult" }
            ?.forEach { m ->
                runCatching {
                    m.isAccessible = true
                    hook(m) { chain ->
                        val intent = chain.args.firstOrNull { it is Intent } as? Intent
                        val code = chain.args.firstOrNull { it is Int } as? Int
                        val activity = chain.thisObject as? Activity
                        if (intent != null && code != null && activity != null && isCtaIntent(intent)) {
                            logOnce("agree ${intent.action} req=$code")
                            deliver(activity, code)
                            null
                        } else {
                            chain.proceed()
                        }
                    }
                }.onFailure { log("$TAG: hook startActivityForResult/${m.parameterCount} 失败: ${it.message}") }
            }

        // 2b) 兜底：ComponentActivity 若绕过 Activity#startActivityForResult，走 execStartActivity
        val instr = runCatching { cl.loadClass("android.app.Instrumentation") }.getOrNull()
        instr?.declaredMethods
            ?.filter { it.name == "execStartActivity" }
            ?.forEach { m ->
                runCatching {
                    m.isAccessible = true
                    hook(m) { chain ->
                        val intent = chain.args.firstOrNull { it is Intent } as? Intent
                        val target = chain.args.firstOrNull { it is Activity } as? Activity
                        val code = chain.args.firstOrNull { it is Int } as? Int
                        if (intent != null && target != null && code != null &&
                            code >= 0 && isCtaIntent(intent)
                        ) {
                            logOnce("exec ${intent.action} req=$code")
                            deliver(target, code)
                            null
                        } else {
                            chain.proceed()
                        }
                    }
                }.onFailure { log("$TAG: hook execStartActivity/${m.parameterCount} 失败: ${it.message}") }
            }

        log("$TAG: 已装载（securitycenter 未安装，CTA 自动同意）")
    }

    private fun isCtaIntent(intent: Intent): Boolean =
        intent.action in CTA_ACTIONS && intent.`package` == SECURITY_CENTER

    private fun logOnce(what: String) {
        if (logged.compareAndSet(false, true)) log("$TAG: $what → 自动同意（res=1）")
    }

    /** 构造一个假的解析结果（MiLink 只判断 size>0）。 */
    private fun fakeResolve(): ResolveInfo = ResolveInfo().apply {
        activityInfo = ActivityInfo().apply {
            packageName = SECURITY_CENTER
            name = "com.miui.permcenter.permissions.SystemAppPermissionDialogActivity"
        }
    }

    /** 把结果 1（同意）投递回调用页的 onActivityResult。 */
    private fun deliver(activity: Activity, requestCode: Int) {
        Handler(Looper.getMainLooper()).post {
            runCatching {
                val m: Method = Activity::class.java.getDeclaredMethod(
                    "onActivityResult",
                    Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Intent::class.java
                )
                m.isAccessible = true
                m.invoke(activity, requestCode, 1, null)
            }.onFailure { log("$TAG: deliver onActivityResult 失败: ${it.javaClass.simpleName} ${it.message}") }
        }
    }

    private fun isSecurityCenterInstalled(): Boolean = runCatching {
        val at = Class.forName("android.app.ActivityThread")
        val app = at.getMethod("currentApplication").invoke(null) as? android.content.Context
            ?: return false
        app.packageManager.getPackageInfo(SECURITY_CENTER, 0)
        true
    }.getOrDefault(false)
}
