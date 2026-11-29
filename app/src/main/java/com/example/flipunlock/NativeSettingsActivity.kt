package com.example.flipunlock

import android.app.Activity
import android.content.Intent
import android.net.Uri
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
 * 而 **AOSP 的页面基本都还在**，只是入口被 MIUI 藏起来了。这个页面把能用的 AOSP 页列成一张表。
 *
 * 两个实测结论决定了这里的做法：
 * 1. `android.settings.MANAGE_APPLICATIONS_SETTINGS`（MIUI 的 `ManageApplicationsActivity`）**必崩**：
 *    Settings 进程 `FATAL EXCEPTION: ApplicationsState.Loader` → `AppFilter.refreshAppEntryOnRebuild` NPE
 *    ⇒ 换成 `android.settings.APPLICATION_SETTINGS`（`Settings$ManageApplicationsActivity`，不崩）。
 * 2. AOSP 的「权限管理器」（`permissioncontroller/.permission.ui.ManagePermissionsActivity`）在本 ROM
 *    `onCreate` 就 NPE（`:165` hashCode on null）⇒ 权限只能按 App 走：
 *    **本页第一项 = 自己列应用 → 点进 `APPLICATION_DETAILS_SETTINGS`（App 信息）→ 权限**。
 *
 * 入口：QS 磁贴 [NativeSettingsTile]（解析不到时磁贴会降级直开「特殊应用权限」页）。
 */
class NativeSettingsActivity : Activity() {

    private data class Entry(val label: String, val action: String)

    private val entries = listOf(
        Entry("权限管理 · 选应用 → 权限", PICK_APP),
        Entry("特殊应用权限（悬浮窗/无障碍/通知使用权…）", "android.settings.SPECIAL_ACCESS_SETTINGS"),
        Entry("隐私仪表盘", "android.settings.PRIVACY_SETTINGS"),
        Entry("默认应用", "android.settings.MANAGE_DEFAULT_APPS_SETTINGS"),
        Entry("应用列表", "android.settings.APPLICATION_SETTINGS"),
        Entry("未知来源安装授权", "android.settings.MANAGE_UNKNOWN_APP_SOURCES"),
        Entry("使用情况访问", "android.settings.USAGE_ACCESS_SETTINGS"),
        Entry("通知助理", "android.settings.NOTIFICATION_ASSISTANT_SETTINGS"),
        Entry("电池优化（MIUI 删了白名单页，改用 cmd）", "android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS"),
        Entry("省电模式", "android.settings.BATTERY_SAVER_SETTINGS"),
        Entry("开发者选项", "android.settings.APPLICATION_DEVELOPMENT_SETTINGS"),
        Entry("无障碍", "android.settings.ACCESSIBILITY_SETTINGS"),
        Entry("VPN", "android.settings.VPN_SETTINGS"),
        Entry("设备信息", "android.settings.DEVICE_INFO_SETTINGS"),
    )

    private lateinit var list: ListView
    private var picker = false
    private var apps: List<Pair<String, String>> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()

        val header = TextView(this).apply {
            text = getString(R.string.native_settings_hint)
            textSize = 13f
            setPadding(pad, pad, pad, pad)
        }

        list = ListView(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(header)
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(root)
        showEntries()

        // 返回键：应用列表模式回到设置项列表（不用 onBackPressed —— 会触发
        // lint GestureBackNavigation 错误，且手势返回本来就不走它）。
        runCatching {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) {
                if (picker) showEntries() else finish()
            }
        }
    }

    private fun showEntries() {
        picker = false
        val rows = entries.map { (if (resolve(it.action) != null) "✓  " else "✗  ") + it.label }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows)
        list.setOnItemClickListener { _, _, pos, _ ->
            val e = entries[pos]
            if (e.action == PICK_APP) showApps() else launch(e.action)
        }
    }

    private fun showApps() {
        picker = true
        if (apps.isEmpty()) apps = loadApps()
        val rows = listOf("← 返回") + apps.map { it.second }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows)
        list.setOnItemClickListener { _, _, pos, _ ->
            if (pos == 0) {
                showEntries()
            } else {
                val pkg = apps[pos - 1].first
                runCatching {
                    startActivity(
                        Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(Uri.parse("package:$pkg"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }.onFailure { toast("打不开：$pkg") }
            }
        }
    }

    /** 已安装应用（启用中），按名称排序。 */
    private fun loadApps(): List<Pair<String, String>> {
        val pm = packageManager
        val out = ArrayList<Pair<String, String>>()
        runCatching {
            for (ai in pm.getInstalledApplications(0)) {
                if (!ai.enabled) continue
                val label = runCatching { pm.getApplicationLabel(ai).toString() }.getOrNull() ?: continue
                out += ai.packageName to label
            }
        }
        return out.sortedBy { it.second.lowercase() }
    }

    private fun launch(action: String) {
        runCatching {
            startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { toast("打不开：$action") }
    }

    private fun resolve(action: String): Any? =
        runCatching { packageManager.resolveActivity(Intent(action), 0) }.getOrNull()

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    companion object {
        private const val PICK_APP = "@pick_app"
    }
}
