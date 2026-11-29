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
 * 「应用列表权限」页（2026-11-29，启用原生组件 · P3）。
 *
 * 卸载安全中心后，MIUI 的「读取已安装应用」（appop **10022**）既没有 UI，也不属于 AOSP 权限组，
 * 所以既不能从这里点，也不会出现在「权限管理器」里。本页把**会读应用列表的 App**
 * （`appId>=10000` 且声明了 `QUERY_ALL_PACKAGES` / `GET_INSTALLED_APPS`）列出来，点一下切 allow/ignore。
 *
 * 数据不在这里取：本 App 是普通 uid 10xxx，同样被 `isAllowedToGetInstalledApps` 拦，
 * 而且没有 `MANAGE_APP_OPS_MODES`。所以列表 / 读状态 / 改状态全部由 [AppListPermHook]
 * 在 system_server 里完成，通道是**一条自定义 action 的 startActivity**：
 * 那条 start 会被 [com.example.flipunlock.hook.system_server.PermDeclareAutoPassHook] 改写成
 * 指向本页的 `ACTION_RESULT` intent（数据在 extras 里），本页在 [onNewIntent] 里收。
 *
 * 判据（详见 refMD `cleaned/AppList_AppOp_10022.md`）：
 * - 改之前：`logcat -s PKMSImpl` 有 `MIUILOG- Permission Denied getInstalledPackages. pkg : <包名>`
 * - 改之后：该行消失，`cmd appops get <包名> | grep 10022` → `MIUIOP(10022): allow`
 */
class AppListPermActivity : Activity() {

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

        // 正常入口：没有数据 → 向 system_server 要；被 system_server "回包启动"时直接画
        if (!show(intent)) refresh()
    }

    /** system_server 把数据改写进 intent 后重新拉起本页（已在栈顶时走这里）。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        show(intent)
    }

    /** 向 system_server 要一份「候选 App + 当前是否放行」。 */
    private fun refresh() {
        header.text = getString(R.string.applist_loading)
        send(Intent(AppListPermHook.ACTION_QUERY).setPackage(packageName))
    }

    /** 把 system_server 回包画出来；不是回包 intent 就返回 false。 */
    private fun show(from: Intent): Boolean {
        if (from.action != AppListPermHook.ACTION_RESULT) return false
        val b = from.extras
        if (b == null) {
            header.text = getString(R.string.applist_hook_off)
            return true
        }

        pkgs.clear()
        labels.clear()
        allowed.clear()
        pkgs += b.getStringArrayList(AppListPermHook.KEY_PKGS) ?: arrayListOf()
        labels += b.getStringArrayList(AppListPermHook.KEY_LABELS) ?: arrayListOf()
        b.getBooleanArray(AppListPermHook.KEY_ALLOWED)?.forEach { allowed += it }
        // 三个数组对齐（正常情况下 system_server 给的就是等长的；这里只是防越界）
        while (allowed.size < pkgs.size) allowed += false
        while (labels.size < pkgs.size) labels += pkgs[labels.size]

        val err = b.getString(AppListPermHook.KEY_ERROR)
        header.text = if (err.isNullOrEmpty()) {
            getString(R.string.applist_hint, allowed.count { it }, pkgs.size)
        } else {
            getString(R.string.applist_error, err)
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

    /** 点一下：allow ↔ ignore。system_server 会回一整份新列表，页面直接重画。 */
    private fun toggle(pos: Int) {
        if (pos !in pkgs.indices) return
        send(
            Intent(AppListPermHook.ACTION_SET)
                .setPackage(packageName)
                .putExtra(AppListPermHook.EXTRA_PKG, pkgs[pos])
                .putExtra(AppListPermHook.EXTRA_ALLOW, !allowed.getOrElse(pos) { false })
        )
    }

    /**
     * 发一条会被 system_server 改写并回收的 intent。
     * hook 没生效时这条 intent 解析不到任何 Activity（自定义 action + 只指向自己），
     * 会抛 `ActivityNotFoundException` —— 正好用来说明"页面在、后台没接管"。
     */
    private fun send(intent: Intent) {
        runCatching { startActivity(intent) }.onFailure {
            header.text = getString(R.string.applist_hook_off)
            toast(getString(R.string.applist_hook_off))
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
