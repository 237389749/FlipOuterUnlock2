package com.example.flipunlock

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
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
 * 而且没有 `MANAGE_APP_OPS_MODES`。所以列表 / 读状态 / 改状态全部通过
 * [AppListPermHook] 在 system_server 里完成，通道是**一条自定义 action 的 startActivity**
 * （被 [com.example.flipunlock.hook.system_server.PermDeclareAutoPassHook] 吞掉，不会真的起页面），
 * 结果用 [ResultReceiver] 回传。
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
        refresh()
    }

    /** 向 system_server 要一份「候选 App + 当前是否放行」。 */
    private fun refresh() {
        header.text = getString(R.string.applist_loading)
        send(
            Intent(AppListPermHook.ACTION_QUERY)
                .setPackage(packageName)
                .putExtra(
                    AppListPermHook.EXTRA_RECEIVER,
                    object : ResultReceiver(Handler(Looper.getMainLooper())) {
                        override fun onReceiveResult(code: Int, b: Bundle?) {
                            if (code == AppListPermHook.RES_DISABLED) {
                                header.text = getString(R.string.applist_hook_off)
                                return
                            }
                            if (code != AppListPermHook.RES_OK || b == null) {
                                header.text = getString(R.string.applist_no_response)
                                return
                            }
                            fill(b)
                        }
                    }
                )
        ) { header.text = getString(R.string.applist_hook_off) }
    }

    private fun fill(b: Bundle) {
        pkgs.clear()
        labels.clear()
        allowed.clear()
        pkgs += b.getStringArrayList(AppListPermHook.KEY_PKGS) ?: arrayListOf()
        labels += b.getStringArrayList(AppListPermHook.KEY_LABELS) ?: arrayListOf()
        b.getBooleanArray(AppListPermHook.KEY_ALLOWED)?.forEach { allowed += it }
        // 三个数组对齐（正常情况下 system_server 给的就是等长的；这里只是防越界）
        while (allowed.size < pkgs.size) allowed += false
        while (labels.size < pkgs.size) labels += pkgs[labels.size]

        header.text = getString(R.string.applist_hint, allowed.count { it }, pkgs.size)
        render()
    }

    private fun render() {
        val rows = pkgs.indices.map { i ->
            (if (allowed.getOrElse(i) { false }) "✅  " else "⛔  ") +
                    labels.getOrElse(i) { pkgs[i] } + "   (" + pkgs[i] + ")"
        }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows)
        list.setOnItemClickListener { _, _, pos, _ -> toggle(pos) }
    }

    /** 点一下：allow ↔ ignore。成功后就地刷新那一行（不整页重查）。 */
    private fun toggle(pos: Int) {
        if (pos !in pkgs.indices) return
        val pkg = pkgs[pos]
        val want = !allowed[pos]
        send(
            Intent(AppListPermHook.ACTION_SET)
                .setPackage(packageName)
                .putExtra(AppListPermHook.EXTRA_PKG, pkg)
                .putExtra(AppListPermHook.EXTRA_ALLOW, want)
                .putExtra(
                    AppListPermHook.EXTRA_RECEIVER,
                    object : ResultReceiver(Handler(Looper.getMainLooper())) {
                        override fun onReceiveResult(code: Int, b: Bundle?) {
                            if (code != AppListPermHook.RES_SET || b == null || !b.getBoolean(AppListPermHook.KEY_OK)) {
                                toast(getString(R.string.applist_set_failed, pkg))
                                return
                            }
                            allowed[pos] = b.getBoolean(AppListPermHook.EXTRA_ALLOW, want)
                            header.text = getString(R.string.applist_hint, allowed.count { it }, pkgs.size)
                            render()
                        }
                    }
                )
        ) { toast(getString(R.string.applist_hook_off)) }
    }

    /**
     * 发一条会被 system_server 接管并吞掉的 intent。
     * hook 没生效时这条 intent 解析不到任何 Activity（自定义 action + 只指向自己），
     * 会抛 `ActivityNotFoundException` —— 正好用来说明"页面在、后台没接管"。
     */
    private fun send(intent: Intent, onUnhandled: () -> Unit) {
        runCatching { startActivity(intent) }.onFailure { onUnhandled() }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
