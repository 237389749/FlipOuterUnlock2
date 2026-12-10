package com.example.flipunlock.hook.system_server

import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle

import com.example.flipunlock.hook.util.Config
import com.example.flipunlock.hook.util.log

/**
 * 「应用列表」权限（MIUI appop **10022**）的 system_server 侧（2026-11-29）。
 *
 * ## 为什么需要它
 * 卸载安全中心后，「读取已安装应用」这件事**没有任何 UI** 了：
 * - MIUI 的权限页（`com.miui.permcenter.permissions.AppPermissionsTabActivity`）随安全中心一起没了；
 * - AOSP「权限管理器」是按**权限组**列的，而 MIUI 的这道门是 `com.android.permission.GET_INSTALLED_APPS`
 *   （`com.lbe.security.miui` 定义、`prot=dangerous`、**ungrouped**），只有**声明**它的应用才会出现；
 * - 第三方 App 通常只声明 `android.permission.QUERY_ALL_PACKAGES`（`prot=normal`、装包自动给、任何页面都不显示）。
 *
 * 真正的门在 `com.android.server.pm.PackageManagerServiceImpl#isAllowedToGetInstalledApps`：
 * CN 版对 `appId >= 10000` 的调用者做 `noteOpNoThrow(10022, …)`，默认 `ignore` → 只回调用者自己，
 * 并打 `PKMSImpl: MIUILOG- Permission Denied getInstalledPackages`。
 *
 * ## 做法（为什么是 RPC，以及为什么回包用"再发一条 intent"）
 * 模块自己是普通 App：既**读不到**别的包的 op 模式（`AppOpsManager.getMode` 不公开），
 * 也没有 `MANAGE_APP_OPS_MODES`（signature）去 `setMode`。所以列表 / 读状态 / 改状态都在这里做，
 * 模块的 [com.example.flipunlock.AppListPermActivity] 只画 UI。通道复用
 * [PermDeclareAutoPassHook] 已有的 `startActivityAsUser` 钩子（**不新增第二个 hook 点**）：
 *
 * 1. 页面发 `ACTION_QUERY`（只带包名，不带任何 extras）；
 * 2. 本对象把这条 start **改写成**指向 [REPLY_ACTIVITY] 的 `ACTION_RESULT` intent（extras = 结果），
 *    用 `chain.proceed(改写的 args)` 放回去 —— 调用方仍是模块自己（uid 不变），所以
 *    `exported=false` 的页面照样能起；
 * 3. 页面已在栈顶 → `FLAG_ACTIVITY_SINGLE_TOP` → `onNewIntent` 拿到数据。
 *
 * ⚠️ 第一版用 `ResultReceiver` 塞在 intent extras 里回包，实测**页面收不到**（system_server 侧
 * `getParcelableExtra` 拿到的就是 null，`startActivityAsUser` 被吞、页面停在"读取中…"）。
 * 换成"改写 intent 再 proceed"后不再跨进程传 Binder 对象，只传 StringArrayList/BooleanArray。
 *
 * ## 安全边界
 * 只接受 `callingPackage == com.example.flipunlock` 且 `callingUid == 模块 uid` 的请求；
 * 包的 uid 从 `PackageManager` 现查，不做字符串解析。陌生调用方连吞都不吞（照常解析 → 起不来）。
 *
 * ## 开关
 * `persist.flipunlock.native.applist`（默认 **true**）：关掉后 RPC 直接不理（页面停在"读取中…"）。
 */
object AppListPermHook {

    private const val TAG = "AppListPerm"

    // 与 AppListPermActivity 共用的协议常量
    const val ACTION_QUERY = "com.example.flipunlock.action.APPLIST_QUERY"
    const val ACTION_SET = "com.example.flipunlock.action.APPLIST_SET"
    /** system_server 回给页面的 action（页面在 `onNewIntent` 里读它） */
    const val ACTION_RESULT = "com.example.flipunlock.action.APPLIST_RESULT"
    const val EXTRA_PKG = "com.example.flipunlock.extra.PKG"
    const val EXTRA_ALLOW = "com.example.flipunlock.extra.ALLOW"
    const val KEY_PKGS = "pkgs"
    const val KEY_LABELS = "labels"
    const val KEY_ALLOWED = "allowed"
    const val KEY_ERROR = "error"

    // 剪贴板权限页（2026-12-10，3.62）复用同一条 RPC 通道：appop READ_CLIPBOARD
    const val ACTION_CLIP_QUERY = "com.example.flipunlock.action.CLIP_QUERY"
    const val ACTION_CLIP_SET = "com.example.flipunlock.action.CLIP_SET"
    const val ACTION_CLIP_RESULT = "com.example.flipunlock.action.CLIP_RESULT"

    private const val MODULE_PKG = "com.example.flipunlock"
    private const val REPLY_ACTIVITY = "com.example.flipunlock.AppListPermActivity"
    private const val REPLY_CLIP_ACTIVITY = "com.example.flipunlock.ClipboardPermActivity"
    /** `UserHandle.PER_USER_RANGE`：appId = uid % 100000。 */
    private const val PER_USER_RANGE = 100000
    /** MIUI 自定义 op：允许读取已安装应用列表（AOSP 无此名字，dumpsys 打印成 `MIUIOP(10022)`）。 */
    private const val OP_GET_INSTALLED_APPS = 10022
    /** AOSP `AppOpsManager.OP_READ_CLIPBOARD`（29）：MIUI「剪贴板权限」面板改的就是它。 */
    private const val OP_READ_CLIPBOARD = 29
    private const val PERM_QUERY_ALL = "android.permission.QUERY_ALL_PACKAGES"
    private const val PERM_GET_INSTALLED = "com.android.permission.GET_INSTALLED_APPS"

    /** 模块自己的 uid（第一次请求时查一次）。 */
    @Volatile
    private var moduleUid = -1

    /** 这条 intent 是不是本功能的 RPC（[PermDeclareAutoPassHook] 用它做分支）。 */
    fun isRpc(intent: Intent): Boolean =
        intent.action == ACTION_QUERY || intent.action == ACTION_SET ||
            intent.action == ACTION_CLIP_QUERY || intent.action == ACTION_CLIP_SET

    /**
     * 处理一条 RPC。
     * @return 要**替换原 intent** 的回复 intent（调用方用 `chain.proceed(newArgs)` 放行）；
     *         `null` = 已吞掉、什么都不发（拒绝 / 出异常）。
     */
    fun handle(ctx: Context?, intent: Intent, callerPkg: String?, uid: Int): Intent? {
        val clip = intent.action == ACTION_CLIP_QUERY || intent.action == ACTION_CLIP_SET
        if (clip && !Config.nativeClipboard) {
            log("$TAG: 开关 persist.flipunlock.native.clipboard=0，忽略 ${intent.action}")
            return null
        }
        if (!clip && !Config.nativeAppList) {
            log("$TAG: 开关 persist.flipunlock.native.applist=0，忽略 ${intent.action}")
            return null
        }
        if (ctx == null) {
            log("$TAG: !! 拿不到 system Context，忽略 ${intent.action}")
            return null
        }
        if (callerPkg != MODULE_PKG || uid != myUid(ctx)) {
            log("$TAG: 拒绝 ${intent.action}（caller=$callerPkg uid=$uid 不是模块自己）")
            return null
        }
        return try {
            when (intent.action) {
                ACTION_QUERY -> reply(ctx, null)
                ACTION_SET -> reply(ctx, setOne(ctx, intent))
                ACTION_CLIP_QUERY -> replyClip(ctx, null)
                ACTION_CLIP_SET -> replyClip(ctx, setClipOne(ctx, intent))
                else -> null
            }
        } catch (t: Throwable) {
            log("$TAG: 处理 ${intent.action} 失败: ${t.javaClass.simpleName} ${t.message}")
            replyIntent().putExtra(KEY_ERROR, "${t.javaClass.simpleName}: ${t.message}")
        }
    }

    /**
     * 包一层：先应用改动（如果有），再重新列一遍全量数据塞进回复 intent。
     * 每次都回全量，页面直接整页重画 —— 比"只回这一行"少一个状态不一致的分支。
     */
    private fun reply(ctx: Context, error: String?): Intent {
        val b = listCandidates(ctx)
        if (error != null) b.putString(KEY_ERROR, error)
        log("$TAG: 回包 → ${b.getStringArrayList(KEY_PKGS)?.size ?: 0} 个候选（error=$error）")
        return replyIntent().putExtras(b)
    }

    private fun replyIntent(): Intent = replyIntent(ACTION_RESULT, REPLY_ACTIVITY)

    private fun replyIntent(action: String, activity: String): Intent = Intent(action)
        .setComponent(ComponentName(MODULE_PKG, activity))
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)

    /** 剪贴板页的回包（结构同 [reply]，只是目标 Activity/action 不同）。 */
    private fun replyClip(ctx: Context, error: String?): Intent {
        val b = listClipboardCandidates(ctx)
        if (error != null) b.putString(KEY_ERROR, error)
        log("$TAG: 剪贴板回包 → ${b.getStringArrayList(KEY_PKGS)?.size ?: 0} 个候选（error=$error）")
        return replyIntent(ACTION_CLIP_RESULT, REPLY_CLIP_ACTIVITY).putExtras(b)
    }

    /** 改一个包的 10022（`allow` ↔ `ignore`），等价于 `cmd appops set <pkg> 10022 allow|ignore`。 */
    private fun setOne(ctx: Context, intent: Intent): String? {
        val pkg = intent.getStringExtra(EXTRA_PKG) ?: return "缺少包名"
        val allow = intent.getBooleanExtra(EXTRA_ALLOW, true)
        val pm = ctx.packageManager
        val appOps = ctx.getSystemService(AppOpsManager::class.java)
        val mode = if (allow) AppOpsManager.MODE_ALLOWED else AppOpsManager.MODE_IGNORED

        // ⚠️ getApplicationInfo 也必须在系统身份下做：这里跑在调用方（模块自己）的 binder 线程上，
        //    不清 identity 就是"普通 App 查别人的包"，会被包可见性拦成 NameNotFoundException（实测）。
        val token = Binder.clearCallingIdentity()
        try {
            val uid = pm.getApplicationInfo(pkg, 0).uid
            val m = setModeMethod ?: return "AppOpsManager.setMode 不存在"
            m.invoke(appOps, OP_GET_INSTALLED_APPS, uid, pkg, mode)
            log("$TAG: $pkg(uid=$uid) 应用列表权限 → ${if (allow) "allow" else "ignore"}")
        } finally {
            Binder.restoreCallingIdentity(token)
        }
        return null
    }

    /**
     * 列出「会读应用列表」的候选：`appId >= 10000`（系统 appId 不过那道门）
     * 且声明了 `QUERY_ALL_PACKAGES` 或 `GET_INSTALLED_APPS` 的包，附当前 10022 是否放行。
     */
    private fun listCandidates(ctx: Context): Bundle {
        val pm = ctx.packageManager
        val appOps = ctx.getSystemService(AppOpsManager::class.java)
        val pkgs = ArrayList<String>()
        val labels = ArrayList<String>()
        val allowed = ArrayList<Boolean>()

        val token = Binder.clearCallingIdentity()
        try {
            for (pi in pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)) {
                val ai = pi.applicationInfo ?: continue
                if (!ai.enabled) continue
                // UserHandle.getAppId() 在 SDK 37 已不在可见 API 面（编译期 Unresolved）→ 按 AOSP 定义算
                if (ai.uid % PER_USER_RANGE < 10000) continue
                val perms = pi.requestedPermissions ?: continue
                if (perms.none { it == PERM_QUERY_ALL || it == PERM_GET_INSTALLED }) continue

                pkgs += pi.packageName
                labels += runCatching { pm.getApplicationLabel(ai).toString() }
                    .getOrDefault(pi.packageName)
                allowed += modeOf(appOps, ai.uid, pi.packageName) == AppOpsManager.MODE_ALLOWED
            }
        } finally {
            Binder.restoreCallingIdentity(token)
        }

        // 未放行的排前面（用户多半是来找它们的），同组按名字
        val order = pkgs.indices.sortedWith(compareBy({ allowed[it] }, { labels[it].lowercase() }))
        log("$TAG: 查询 → ${pkgs.size} 个候选，未放行 ${allowed.count { !it }}")
        return Bundle().apply {
            putStringArrayList(KEY_PKGS, ArrayList(order.map { pkgs[it] }))
            putStringArrayList(KEY_LABELS, ArrayList(order.map { labels[it] }))
            putBooleanArray(KEY_ALLOWED, BooleanArray(order.size) { allowed[order[it]] })
        }
    }

    /**
     * 读当前模式。`AppOpsManager.checkOpNoThrow(int, int, String)` 不在稳定 SDK 面上
     * （`@UnsupportedAppUsage`），这里用反射；取不到就按 `MODE_DEFAULT` 处理（UI 显示"未放行"）。
     * 两个重载都试：有的版本只有带 `attributionTag` 的那个。
     */
    private fun modeOf(appOps: AppOpsManager?, uid: Int, pkg: String, op: Int = OP_GET_INSTALLED_APPS): Int {
        if (appOps == null) return AppOpsManager.MODE_DEFAULT
        for (m in modeMethods) {
            runCatching { m.invoke(appOps, op, uid, pkg) as Int }
                .onSuccess { return it }
        }
        return AppOpsManager.MODE_DEFAULT
    }

    /**
     * 剪贴板权限：列出可授予的 App（非系统、已启用）及 READ_CLIPBOARD(29) 当前是否 allow。
     * MIUI 的「剪贴板权限」面板随安全中心一起没了，但底层就是这个 appop，改它等价于面板里点一下。
     */
    private fun listClipboardCandidates(ctx: Context): Bundle {
        val pm = ctx.packageManager
        val appOps = ctx.getSystemService(AppOpsManager::class.java)
        val pkgs = ArrayList<String>()
        val labels = ArrayList<String>()
        val allowed = ArrayList<Boolean>()

        val token = Binder.clearCallingIdentity()
        try {
            val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            for (ai in apps) {
                if (!ai.enabled) continue
                if (ai.uid % PER_USER_RANGE < 10000) continue          // 系统 appId 不走用户授权
                if (ai.packageName == MODULE_PKG) continue              // 本模块不列
                pkgs += ai.packageName
                labels += runCatching { pm.getApplicationLabel(ai).toString() }
                    .getOrDefault(ai.packageName)
                allowed += modeOf(appOps, ai.uid, ai.packageName, OP_READ_CLIPBOARD) == AppOpsManager.MODE_ALLOWED
            }
        } finally {
            Binder.restoreCallingIdentity(token)
        }

        // 未放行的排前面
        val order = pkgs.indices.sortedWith(compareBy({ allowed[it] }, { labels[it].lowercase() }))
        log("$TAG: 剪贴板查询 → ${pkgs.size} 个 App，已放行 ${allowed.count { it }}")
        return Bundle().apply {
            putStringArrayList(KEY_PKGS, ArrayList(order.map { pkgs[it] }))
            putStringArrayList(KEY_LABELS, ArrayList(order.map { labels[it] }))
            putBooleanArray(KEY_ALLOWED, BooleanArray(order.size) { allowed[order[it]] })
        }
    }

    /** 改一个包的 READ_CLIPBOARD：allow ↔ ignore（等价 `cmd appops set <pkg> READ_CLIPBOARD allow`）。 */
    private fun setClipOne(ctx: Context, intent: Intent): String? {
        val pkg = intent.getStringExtra(EXTRA_PKG) ?: return "缺少包名"
        val allow = intent.getBooleanExtra(EXTRA_ALLOW, true)
        val pm = ctx.packageManager
        val appOps = ctx.getSystemService(AppOpsManager::class.java)
        val mode = if (allow) AppOpsManager.MODE_ALLOWED else AppOpsManager.MODE_IGNORED
        if (appOps == null) return "AppOpsManager 不可用"

        val token = Binder.clearCallingIdentity()
        try {
            val uid = pm.getApplicationInfo(pkg, 0).uid
            val m = setModeMethod ?: return "AppOpsManager.setMode 不存在"
            m.invoke(appOps, OP_READ_CLIPBOARD, uid, pkg, mode)
            log("$TAG: $pkg(uid=$uid) READ_CLIPBOARD → ${if (allow) "allow" else "ignore"}")
        } finally {
            Binder.restoreCallingIdentity(token)
        }
        return null
    }

    private fun myUid(ctx: Context): Int {
        if (moduleUid < 0) {
            moduleUid = runCatching { ctx.packageManager.getApplicationInfo(MODULE_PKG, 0).uid }
                .getOrDefault(-1)
        }
        return moduleUid
    }

    private val modeMethods: List<java.lang.reflect.Method> by lazy {
        val cls = AppOpsManager::class.java
        listOfNotNull(
            runCatching {
                cls.getMethod(
                    "checkOpNoThrow",
                    Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java
                )
            }.getOrNull(),
            runCatching {
                cls.getMethod(
                    "checkOpNoThrow",
                    Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                    String::class.java, String::class.java
                )
            }.getOrNull()
        )
    }

    private val setModeMethod: java.lang.reflect.Method? by lazy {
        runCatching {
            AppOpsManager::class.java.getMethod(
                "setMode",
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                String::class.java, Int::class.javaPrimitiveType
            )
        }.getOrNull()
    }
}
