package com.example.flipunlock

import android.app.Activity
import android.os.Bundle

/**
 * 「系统应用权限声明」代答 Activity（2026-11-29，启用原生组件 / P1）。
 *
 * 只做一件事：立刻 `setResult(RESULT_OK)` 然后 `finish()`，不显示任何 UI。
 * 由 `hook/system_server/PermDeclareAutoPassHook.kt` 在 system_server 侧把
 * `miui.intent.action.SYSTEM_PERMISSION_DECLARE` 重定向到这里 —— 用来顶替
 * `com.miui.securitycenter/com.miui.permcenter.permissions.SystemAppPermissionDialogActivity`
 * （该包被用户卸载后，这个弹窗拉不起来，调用方就白屏/静默退出）。
 *
 * 必须 `exported=true`：它是被**别的应用**的 startActivityForResult 拉起的，
 * 系统按调用方 uid 做校验。
 */
class PermDeclareAutoActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_OK)
        finish()
    }
}
