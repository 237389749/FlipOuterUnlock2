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

import com.example.flipunlock.hook.system_server.AppListPermHook

/**
 * 「剪贴板权限」页（2026-12-10，启用原生组件 · P4）。
 *
 * 卸载安全中心后，MIUI 的「剪贴板权限」面板（`com.miui.permcenter.clipboard.NormalAlertActivity`）
 * 随包一起消失，设置里找不到任何入口。但底层就是 AOSP appop **READ_CLIPBOARD(29)**：
 * `cmd appops get <pkg>` 能看到 `READ_CLIPBOARD: mode=...`，MIUI 的开关改的也是它。
 *
 * 本页列非系统 App，点一下在 `allow` / `ignore` 之间切；数据/读写全部由
 * [AppListPermHook] 在 system_server 里完成（模块自己是普通 uid，没有 `MANAGE_APP_OPS_MODES`）。
 * 通道与「应用列表权限」页相同：一条自定义 action 的 startActivity，被
 * [com.example.flipunlock.hook.system_server.PermDeclareAutoPassHook] 改写成回包 intent。
 *
 * 判据：`cmd appops get <pkg> | grep READ_CLIPBOARD` 从 `ignore`/`foreground` 变 `allow`。
 */
class ClipboardPermActivity : Activity() {

    private lateinit var header: TextView
    private lateinit var list: ListView

    private val pkgs = ArrayList<String>()
    private val labels = ArrayList<String>()
    private val allowed = ArrayList<Boolean>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()

        header = TextView(this).apply {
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

        if (!show(intent)) refresh()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        show(intent)
    }

    private fun refresh() {
        header.text = getString(R.string.clip_loading)
        send(Intent(AppListPermHook.ACTION_CLIP_QUERY).setPackage(packageName))
    }

    private fun show(from: Intent): Boolean {
        if (from.action != AppListPermHook.ACTION_CLIP_RESULT) return false
        val b = from.extras
        if (b == null) {
            header.text = getString(R.string.clip_hook_off)
            return true
        }

        pkgs.clear()
        labels.clear()
        allowed.clear()
        pkgs += b.getStringArrayList(AppListPermHook.KEY_PKGS) ?: arrayListOf()
        labels += b.getStringArrayList(AppListPermHook.KEY_LABELS) ?: arrayListOf()
        b.getBooleanArray(AppListPermHook.KEY_ALLOWED)?.forEach { allowed += it }
        while (allowed.size < pkgs.size) allowed += false
        while (labels.size < pkgs.size) labels += pkgs[labels.size]

        val err = b.getString(AppListPermHook.KEY_ERROR)
        header.text = if (err.isNullOrEmpty()) {
            getString(R.string.clip_hint, allowed.count { it }, pkgs.size)
        } else {
            getString(R.string.clip_error, err)
        }
        renderList()
        return true
    }

    private fun renderList() {
        val rows = pkgs.indices.map { i ->
            (if (allowed.getOrElse(i) { false }) "✅  " else "⛔  ") +
                    labels.getOrElse(i) { pkgs[i] } + "   (" + pkgs[i] + ")"
        }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows)
        list.setOnItemClickListener { _, _, pos, _ -> toggle(pos) }
    }

    private fun toggle(pos: Int) {
        if (pos !in pkgs.indices) return
        send(
            Intent(AppListPermHook.ACTION_CLIP_SET)
                .setPackage(packageName)
                .putExtra(AppListPermHook.EXTRA_PKG, pkgs[pos])
                .putExtra(AppListPermHook.EXTRA_ALLOW, !allowed.getOrElse(pos) { false })
        )
    }

    private fun send(intent: Intent) {
        runCatching { startActivity(intent) }.onFailure {
            header.text = getString(R.string.clip_hook_off)
            toast(getString(R.string.clip_hook_off))
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
