package com.example.flipunlock.hook.system_server

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.ResultReceiver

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
 * ## 做法（为什么是 RPC 而不是直接 hook AppOpsService）
 * 模块自己是普通 App：既**读不到**别的包的 op 模式（`AppOpsManager` 的 `getMode` 不公开），
 * 也没有 `MANAGE_APP_OPS_MODES`（signature）去 `setMode`。所以：
 * - **列表 + 读状态 + 改状态**都在 system_server 做完（这里），
 * - 模块的 [com.example.flipunlock.AppListPermActivity] 只负责画 UI，
 * - 通道复用 [PermDeclareAutoPassHook] 已有的 `startActivityAsUser` 钩子（**不新增第二个 hook 点**，
 *   遵守「一个方法一个 hook」）：模块发一条自定义 action 的 intent，本对象把结果用
 *   [ResultReceiver] 回给模块，原始 start 被吞掉（返回 `START_SUCCESS`）。
 *
 * ## 安全边界
 * 只接受 `callerPackage == com.example.flipunlock` 且 `callingUid == 模块 uid` 的请求；
 * 包的 uid 从 `PackageManager` 现查，不做字符串解析。
 *
 * ## 开关
 * `persist.flipunlock.native.applist`（默认 **true**）：关掉后 RPC 直接不理（模块页面会显示无响应）。
 */
object AppListPermHook {

    private const val TAG = "AppListPerm"

    // 与 AppListPermActivity 共用的协议常量
    const val ACTION_QUERY = "com.example.flipunlock.action.APPLIST_QUERY"
    const val ACTION_SET = "com.example.flipunlock.action.APPLIST_SET"
    const val EXTRA_RECEIVER = "com.example.flipunlock.extra.RECEIVER"
    const val EXTRA_PKG = "com.example.flipunlock.extra.PKG"
    const val EXTRA_ALLOW = "com.example.flipunlock.extra.ALLOW"
    const val KEY_PKGS = "pkgs"
    const val KEY_LABELS = "labels"
    const val KEY_ALLOWED = "allowed"
    const val KEY_OK = "ok"
    /** 查询成功 */
    const val RES_OK = 0
    /** 单包设置完成 */
    const val RES_SET = 2
    /** 开关关着 / 拿不到 Context / 处理异常：模块页面显示"hook 未生效" */
    const val RES_DISABLED = -1

    private const val MODULE_PKG = "com.example.flipunlock"
    /** `UserHandle.PER_USER_RANGE`：appId = uid % 100000。 */
    private const val PER_USER_RANGE = 100000
    /** MIUI 自定义 op：允许读取已安装应用列表（AOSP 无此名字，dumpsys 打印成 `MIUIOP(10022)`）。 */
    private const val OP_GET_INSTALLED_APPS = 10022
    private const val PERM_QUERY_ALL = "android.permission.QUERY_ALL_PACKAGES"
    private const val PERM_GET_INSTALLED = "com.android.permission.GET_INSTALLED_APPS"

    /** 模块自己的 uid（第一次请求时查一次）。 */
    @Volatile
    private var moduleUid = -1

    /** 这条 intent 是不是本功能的 RPC（[PermDeclareAutoPassHook] 用它做分支）。 */
    fun isRpc(intent: Intent): Boolean =
        intent.action == ACTION_QUERY || intent.action == ACTION_SET

    /**
     * 处理一条 RPC。返回 `true` = 已接管（调用方要吞掉原始 start），`false` = 不管。
     * 只在 `startActivityAsUser` 的热路径上做一次 action 字符串比较，代价可忽略。
     */
    fun handle(ctx: Context?, intent: Intent, callerPkg: String?, uid: Int): Boolean {
        val rr = intent.getParcelableExtra(EXTRA_RECEIVER, ResultReceiver::class.java)
        if (!Config.nativeAppList) {
            log("$TAG: 开关 persist.flipunlock.native.applist=0，不处理 ${intent.action}")
            rr?.send(RES_DISABLED, Bundle().apply { putBoolean(KEY_OK, false) })
            return true
        }
        if (ctx == null) {
            log("$TAG: !! 拿不到 system Context，不处理 ${intent.action}")
            rr?.send(RES_DISABLED, Bundle().apply { putBoolean(KEY_OK, false) })
            return true
        }
        if (callerPkg != MODULE_PKG || uid != myUid(ctx)) {
            // 陌生进程：吞掉但不回包（不把系统级信息递给任何非模块调用方）
            log("$TAG: 拒绝 ${intent.action}（caller=$callerPkg uid=$uid 不是模块自己）")
            return true
        }
        if (rr == null) return true
        return try {
            when (intent.action) {
                ACTION_QUERY -> query(ctx, rr)
                ACTION_SET -> set(ctx, intent, rr)
                else -> return false
            }
            true
        } catch (t: Throwable) {
            log("$TAG: 处理 ${intent.action} 失败: ${t.javaClass.simpleName} ${t.message}")
            runCatching { rr.send(RES_DISABLED, Bundle().apply { putBoolean(KEY_OK, false) }) }
            true
        }
    }

    /**
     * 列出「会读应用列表」的候选：`appId >= 10000`（系统 appId 不过那道门）
     * 且声明了 `QUERY_ALL_PACKAGES` 或 `GET_INSTALLED_APPS` 的包，附当前 10022 是否放行。
     */
    private fun query(ctx: Context, rr: ResultReceiver) {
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
                // UserHandle.getAppId() 在 SDK 37 已不在可见 API 面（编译期 Unresolved）→ 直接按 AOSP 定义算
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
        val b = Bundle().apply {
            putBoolean(KEY_OK, true)
            putStringArrayList(KEY_PKGS, ArrayList(order.map { pkgs[it] }))
            putStringArrayList(KEY_LABELS, ArrayList(order.map { labels[it] }))
            putBooleanArray(KEY_ALLOWED, BooleanArray(order.size) { allowed[order[it]] })
        }
        rr.send(RES_OK, b)
        log("$TAG: 查询 → ${pkgs.size} 个候选，未放行 ${allowed.count { !it }}")
    }

    /** 改一个包的 10022（`allow` ↔ `ignore`），等价于 `cmd appops set <pkg> 10022 allow|ignore`。 */
    private fun set(ctx: Context, intent: Intent, rr: ResultReceiver) {
        val pkg = intent.getStringExtra(EXTRA_PKG) ?: return
        val allow = intent.getBooleanExtra(EXTRA_ALLOW, true)
        val pm = ctx.packageManager
        val appOps = ctx.getSystemService(AppOpsManager::class.java)
        val uid = pm.getApplicationInfo(pkg, 0).uid
        val mode = if (allow) AppOpsManager.MODE_ALLOWED else AppOpsManager.MODE_IGNORED

        val token = Binder.clearCallingIdentity()
        try {
            val m = setModeMethod ?: error("AppOpsManager.setMode(int,int,String,int) 不存在")
            m.invoke(appOps, OP_GET_INSTALLED_APPS, uid, pkg, mode)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
        log("$TAG: $pkg(uid=$uid) 应用列表权限 → ${if (allow) "allow" else "ignore"}")
        rr.send(RES_SET, Bundle().apply {
            putBoolean(KEY_OK, true)
            putBoolean(EXTRA_ALLOW, allow)
        })
    }

    /**
     * 读当前模式。`AppOpsManager.checkOpNoThrow(int, int, String)` 不在稳定 SDK 面上
     * （`@UnsupportedAppUsage`），这里用反射；取不到就按 `MODE_DEFAULT` 处理（UI 显示"未放行"）。
     * 两个重载都试：有的版本只有带 `attributionTag` 的那个。
     */
    private fun modeOf(appOps: AppOpsManager?, uid: Int, pkg: String): Int {
        if (appOps == null) return AppOpsManager.MODE_DEFAULT
        for (m in modeMethods) {
            runCatching { m.invoke(appOps, OP_GET_INSTALLED_APPS, uid, pkg) as Int }
                .onSuccess { return it }
        }
        return AppOpsManager.MODE_DEFAULT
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
