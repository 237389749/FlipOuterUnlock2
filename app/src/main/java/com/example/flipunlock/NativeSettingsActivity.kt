package com.example.flipunlock

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast

/**
 * 「原生设置」聚合页（启用原生组件 · P2，2026-11-29）。
 *
 * 背景：`com.miui.securitycenter` 被卸载后，MIUI 设置里一批入口（权限管理/隐私等）一起失效；
 * 而 **AOSP 的页面基本都还在**，只是入口被 MIUI 藏起来了（`find/hyper4_native_components_audit.md`
 * 实测 22/26 个 intent 能直接打开）。这个页面把能用的 AOSP 页列成一张表，点一下就进，
 * 用 QS 磁贴（[NativeSettingsTile]）或桌面快捷方式打开。
 *
 * 每一项都用 `resolveActivity` 现场探测：✓ = 能解析，✗ = 这台机器上解析不到（点了会 toast）。
 */
class NativeSettingsActivity : Activity() {

    private data class Entry(val label: String, val action: String)

    private val entries = listOf(
        Entry("特殊应用权限（悬浮窗/无障碍/通知使用权…）", "android.settings.SPECIAL_ACCESS_SETTINGS"),
        Entry("应用列表 → 某 App → 权限（MIUI「权限管理」的替代）", "android.settings.MANAGE_APPLICATIONS_SETTINGS"),
        Entry("隐私仪表盘", "android.settings.PRIVACY_SETTINGS"),
        Entry("默认应用", "android.settings.MANAGE_DEFAULT_APPS_SETTINGS"),
        Entry("未知来源安装授权", "android.settings.MANAGE_UNKNOWN_APP_SOURCES"),
        Entry("使用情况访问", "android.settings.USAGE_ACCESS_SETTINGS"),
        Entry("通知助理", "android.settings.NOTIFICATION_ASSISTANT_SETTINGS"),
        Entry("电池优化（MIUI 已换成耗电排行）", "android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS"),
        Entry("省电模式", "android.settings.BATTERY_SAVER_SETTINGS"),
        Entry("开发者选项", "android.settings.APPLICATION_DEVELOPMENT_SETTINGS"),
        Entry("无障碍", "android.settings.ACCESSIBILITY_SETTINGS"),
        Entry("VPN", "android.settings.VPN_SETTINGS"),
        Entry("设备信息", "android.settings.DEVICE_INFO_SETTINGS"),
        Entry("存储", "android.settings.INTERNAL_STORAGE_SETTINGS"),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()

        val rows = entries.map { e ->
            val ok = runCatching {
                packageManager.resolveActivity(Intent(e.action), 0) != null
            }.getOrDefault(false)
            (if (ok) "✓  " else "✗  ") + e.label
        }

        val header = TextView(this).apply {
            text = getString(R.string.native_settings_hint)
            textSize = 13f
            setPadding(pad, pad, pad, pad)
        }

        val list = ListView(this).apply {
            adapter = ArrayAdapter(this@NativeSettingsActivity, android.R.layout.simple_list_item_1, rows)
            setOnItemClickListener { _, _, pos, _ ->
                val e = entries[pos]
                runCatching {
                    startActivity(Intent(e.action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure {
                    Toast.makeText(
                        this@NativeSettingsActivity,
                        "打不开：${e.action}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(header)
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(root)
    }
}
