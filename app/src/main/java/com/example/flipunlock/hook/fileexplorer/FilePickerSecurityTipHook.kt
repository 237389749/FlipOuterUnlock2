package com.example.flipunlock.hook.fileexplorer

import android.content.Context
import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import com.example.flipunlock.hook.BaseHook
import com.example.flipunlock.hook.util.Config
import com.example.flipunlock.hook.util.hook
import com.example.flipunlock.hook.util.log
import com.example.flipunlock.hook.util.processClassLoader
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 文件选择器「安全中心 provider 缺失」兜底（2026-12-10）。
 *
 * ## 背景
 * `com.miui.securitycenter` 被 `pm uninstall --user 0` 卸掉后，`com.android.fileexplorer`
 * （MIUI 文件管理，GET_CONTENT / OPEN_DOCUMENT 的默认选择器）在
 * `RecentFragment.initUI → SecurityTipUtil.isShowSecurityUiTip` 里调用
 * `ContentResolver.call("content://com.miui.securitycenter.provider", ...)`；
 * provider 不存在 → `IllegalArgumentException: Unknown authority com.miui.securitycenter.provider`
 * → 选择器进程直接崩，浏览器 / App 的「选择文件」一点开就退回。
 *
 * ## 做法
 * 只在本进程（com.android.fileexplorer）里：
 * 1. 钩 `SecurityTipUtil.isShowSecurityUiTip` 返回 false（不显示安全中心提示）—— 直接消掉崩溃点；
 * 2. 兜底钩 `ContentResolver.call` 的两个重载：authority 命中 securitycenter.provider 时返回空
 *    Bundle，避免其它路径再抛 `Unknown authority`。
 *
 * 不改系统、不装安全中心；关掉开关或重启进程即恢复原生行为。
 * 安全中心装回来时本 hook 自动跳过（保持原生提示）。
 *
 * ## 开关
 * `persist.flipunlock.picker.sc_tip`（默认 **true**）
 *
 * scope 需勾 `com.android.fileexplorer`。
 */
object FilePickerSecurityTipHook : BaseHook() {

    override val targetPackages = listOf("com.android.fileexplorer")

    private const val TAG = "FilePickerTip"
    private const val SECURITY_CENTER = "com.miui.securitycenter"
    private const val SEC_AUTHORITY = "com.miui.securitycenter.provider"
    private const val TIP_CLASS = "com.android.fileexplorer.picker.utils.SecurityTipUtil"

    private val loggedOnce = AtomicBoolean(false)

    override fun setupHooks(param: PackageReadyParam) {
        if (!Config.filePickerScTip) {
            log("$TAG: DISABLED by persist.flipunlock.picker.sc_tip")
            return
        }
        if (isSecurityCenterInstalled()) {
            log("$TAG: $SECURITY_CENTER installed, keep native tip (skip)")
            return
        }
        val cl = processClassLoader(param.classLoader)

        val tipCls = runCatching { cl.loadClass(TIP_CLASS) }.getOrNull()
        val tip = tipCls?.declaredMethods?.firstOrNull { it.name == "isShowSecurityUiTip" }
        if (tip != null) {
            hook(tip) { _ ->
                if (loggedOnce.compareAndSet(false, true)) {
                    log("$TAG: isShowSecurityUiTip -> false ($SECURITY_CENTER 未安装)")
                }
                false
            }
        } else {
            log("$TAG: $TIP_CLASS.isShowSecurityUiTip not found, fallback to ContentResolver.call")
        }

        // 兜底：其它仍打到 securitycenter.provider 的 call 一律返回空 Bundle，不再抛 Unknown authority
        val crCls = runCatching { cl.loadClass("android.content.ContentResolver") }
            .getOrNull() ?: ContentResolver::class.java
        listOf(
            runCatching {
                crCls.getMethod(
                    "call", Uri::class.java, String::class.java,
                    String::class.java, Bundle::class.java
                )
            }.getOrNull(),
            runCatching {
                crCls.getMethod(
                    "call", Uri::class.java, String::class.java, String::class.java,
                    String::class.java, Bundle::class.java
                )
            }.getOrNull(),
        ).filterNotNull().forEach { m ->
            hook(m) { chain ->
                val uri = chain.args.getOrNull(0) as? Uri
                if (uri?.authority == SEC_AUTHORITY) {
                    log("$TAG: swallow call(${chain.args.getOrNull(1)}) on $SEC_AUTHORITY")
                    Bundle()
                } else {
                    chain.proceed()
                }
            }
        }
    }

    private fun isSecurityCenterInstalled(): Boolean {
        return runCatching {
            val at = Class.forName("android.app.ActivityThread")
            val app = at.getMethod("currentApplication").invoke(null) as? Context
                ?: return false
            app.packageManager.getPackageInfo(SECURITY_CENTER, 0)
            true
        }.getOrDefault(false)
    }
}
