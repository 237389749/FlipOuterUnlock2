package com.example.flipunlock.hook.systemui

import android.content.Context
import android.provider.Settings

import com.example.flipunlock.hook.BaseHook
import com.example.flipunlock.hook.util.Config
import com.example.flipunlock.hook.util.after
import com.example.flipunlock.hook.util.currentProcessName
import com.example.flipunlock.hook.util.field
import com.example.flipunlock.hook.util.getField
import com.example.flipunlock.hook.util.hook
import com.example.flipunlock.hook.util.log
import com.example.flipunlock.hook.util.method
import com.example.flipunlock.hook.util.processClassLoader
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam

/**
 * 经典二合一控制中心（2026-11-30，unlock2 默认开 / NoProp 默认关）。
 *
 * ## 为什么要这个
 * HyperOS 的控制中心样式由 SystemUI 里两个东西共同决定：
 * - 字段 `ControlCenterSettingsRepositoryImpl.forceUseControlCenter`（**启动时算好的 final**）：
 *   `!(isLite2Phone() || res.force_use_control_panel == 0 || default != 1) || IS_PAD || IS_FOLD`；
 *   bixi 上是 **true**，于是设置里的「控制中心样式」开关被隐藏；
 * - settings `use_control_panel`（1=新版控制中心 / 0=经典二合一）。
 * 最终判定：`DEBUG != -1 && (DEBUG == 1 || (!FORCE_USE_QS_PANEL && (forceUseControlCenter || use_control_panel > 0)))`。
 *
 * 所以要进经典必须**同时**做两件事（只改一样都不行）：
 * 1. 把 final 字段改成 false（否则 `|| force` 恒真，改 settings 会被吃掉）；
 * 2. 把 `use_control_panel` 压成 0（否则 `|| value > 0` 恒真；而且 StateFlow 初始值是 TRUE，
 *    不提前写会在开机第一帧先按新版建 UI 再切，下拉栏闪一下/半残）。
 *
 * ## 做法（spec 的 ①②③）
 * ① `ControlCenterSettingsRepositoryImpl.<init>` **after** → 字段 `forceUseControlCenter=false`；
 * ② 同一个 hook 里用构造器第 1 个参数（Context）写 settings：
 *    - `force_use_control_panel=0`（让设置项出现/一致）；
 *    - **仅当 `user_set_use_control_panel != 1`** 时写 `use_control_panel=0` ——
 *      用户自己在新版/经典之间选过（`user_set=1`）就尊重用户，不再压回去；
 * ③ 兜底：`ControlCenterSettingsInteractor.init()` **before** → 从 `controlCenterSettingsRepository`
 *    字段再置一次 false，保证后面两个协程读到的是 false。
 *
 * ## 开关 / 回滚
 * `persist.flipunlock.ui.classic_cc`：unlock2 默认 **true**，NoProp 默认 **false**（属性 4 原生外屏
 * COMPACT 调优更完整，想试再开）。改开关要重启 SystemUI（`kill $(pidof com.android.systemui)`）或重启手机。
 * 关掉后：字段恢复 true → `use_control_panel` 即使还是 0 也会被 `|| force` 顶成新版；
 * 想彻底回默认，把 settings 还原成 1：
 * `settings put system use_control_panel 1; settings put system force_use_control_panel 1`。
 *
 * ## 副作用（有意为之，已在 refMD 记录）
 * - 经典模式下外屏的磁贴编辑进入的是经典 customizer（`MiuiQSCustomizer`），
 *   插件那个外屏编辑页 `QSFlipQuickSettingActivity` 不再可达；
 * - 内屏（若还在）同样切经典——这是 SystemUI 进程级单例，没有按 display 的开关。
 */
object ClassicControlCenterHook : BaseHook() {

    override val targetPackages = listOf("android", "com.android.systemui")

    private const val TAG = "ClassicCC"
    private const val REPO =
        "com.miui.systemui.controlcenter.data.repository.ControlCenterSettingsRepositoryImpl"
    private const val INTERACTOR =
        "com.miui.systemui.controlcenter.domain.interactor.ControlCenterSettingsInteractor"

    /** 同一个 SystemUI 进程里 `android` 与 `com.android.systemui` 两个 onPackageReady 都会来 → 只装一次 */
    @Volatile
    private var installed = false

    private const val KEY_FORCE = "force_use_control_panel"
    private const val KEY_USE = "use_control_panel"
    private const val KEY_USER_SET = "user_set_use_control_panel"

    override fun setupHooks(param: PackageReadyParam) {
        if (!Config.classicControlCenter) {
            log("$TAG: DISABLED by persist.flipunlock.ui.classic_cc")
            return
        }
        // 本 ROM 上 pkg=android 与 pkg=com.android.systemui 两个回调都会来（实测），这里只认 systemui 进程
        val proc = currentProcessName()
        if (proc != "com.android.systemui") {
            log("$TAG: skip pkg=${param.packageName} process=$proc")
            return
        }
        if (installed) {
            log("$TAG: 已安装过，跳过重复回调 pkg=${param.packageName}")
            return
        }
        installed = true
        val cl = processClassLoader(param.classLoader)

        // ── ① 仓库构造器 after：字段置 false + 写 settings ──
        val repoCls = runCatching { cl.loadClass(REPO) }.getOrNull()
        if (repoCls == null) {
            log("$TAG: !! 找不到 $REPO（ROM 结构变了？）")
            return
        }
        val ctor = runCatching {
            repoCls.declaredConstructors.firstOrNull {
                it.parameterTypes.firstOrNull() == Context::class.java
            }
        }.getOrNull()
        if (ctor == null) {
            log("$TAG: !! ${repoCls.simpleName} 没找到 (Context, …) 构造器")
            return
        }
        ctor.isAccessible = true
        hook(ctor, after { chain, result ->
            forceOff(chain.thisObject, "ctor")
            runCatching { (chain.args.getOrNull(0) as? Context)?.let { writeSettings(it) } }
                .onFailure { log("$TAG: !! 写 settings 失败: ${it.javaClass.simpleName} ${it.message}") }
            result
        })
        log("$TAG: ✓ hooked ${repoCls.simpleName}.<init>")

        // ── ③ 兜底：interactor.init() before 再置一次 ──
        val itCls = runCatching { cl.loadClass(INTERACTOR) }.getOrNull()
        val initM = itCls?.let { runCatching { it.method("init") }.getOrNull() }
        if (initM != null) {
            hook(initM) { chain ->
                runCatching {
                    forceOff(chain.thisObject.getField("controlCenterSettingsRepository"), "init")
                }
                chain.proceed()
            }
            log("$TAG: ✓ hooked ${itCls.simpleName}.init()")
        } else {
            log("$TAG: ! ${INTERACTOR}.init() 没找到，只靠构造器那层")
        }
    }

    /** `forceUseControlCenter` 是 final boolean；改不动就只记日志（不抛，别影响 SystemUI 启动）。 */
    private fun forceOff(repo: Any?, where: String) {
        if (repo == null) return
        runCatching {
            val f = repo.javaClass.field("forceUseControlCenter")
            val cur = f.getBoolean(repo)
            if (!cur) {
                log("$TAG: forceUseControlCenter 已是 false ($where)")
                return
            }
            f.setBoolean(repo, false)
            log("$TAG: ✓ forceUseControlCenter true→false ($where)")
        }.onFailure {
            log("$TAG: !! 改字段失败($where): ${it.javaClass.simpleName} ${it.message}")
        }
    }

    /**
     * 写 settings（只在真的需要时写，可逆）。
     * ⚠️ 不要无条件压 `use_control_panel=0`：`user_set_use_control_panel == 1` 表示用户自己选过，
     * 再压会让"每次重启被拽回经典、切新版也留不住"。
     */
    @Suppress("DEPRECATION") // getIntForUser/putIntForUser 是 @hide；SystemUI 恒为 user 0，public 版语义等价
    private fun writeSettings(ctx: Context) {
        val cr = ctx.contentResolver
        val force = Settings.System.getInt(cr, KEY_FORCE, -1)
        if (force != 0) {
            Settings.System.putInt(cr, KEY_FORCE, 0)
            log("$TAG: settings $KEY_FORCE $force→0")
        }
        val userSet = Settings.System.getInt(cr, KEY_USER_SET, 0)
        val use = Settings.System.getInt(cr, KEY_USE, -1)
        when {
            use == 0 -> log("$TAG: settings $KEY_USE 已是 0")
            userSet == 1 -> log("$TAG: settings 保持 $KEY_USE=$use（user_set=1，用户选过就不压）")
            else -> {
                Settings.System.putInt(cr, KEY_USE, 0)
                log("$TAG: settings $KEY_USE $use→0（user_set=$userSet）")
            }
        }
    }
}
