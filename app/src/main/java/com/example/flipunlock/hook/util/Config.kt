package com.example.flipunlock.hook.util

/**
 * Feature toggles via SystemProperties。所有开关默认 true（除显式标注 false 的）。
 *
 * 查当前值：
 *   getprop | grep persist.flipunlock
 *
 * 常用开关（2026-11-23 清理后，已删功能的开关不再列）：
 *   persist.flipunlock.enable                 # 总开关
 *   persist.flipunlock.display.immersive      # 外屏状态栏沉浸
 *   persist.flipunlock.display.aod            # 外屏 AOD（flip1）
 *   persist.flipunlock.display.cutout         # 去挖孔
 *   persist.flipunlock.display.fullscreen     # 去 size-compat letterbox
 *   persist.flipunlock.display.thirdparty_rotation # 第三方 App 外屏取景翻转 180° 补正
 *   persist.flipunlock.native.perm_declare      # 启用原生组件 P1：记录「权限声明」调用方（默认开）
 *   persist.flipunlock.native.perm_declare.bypass # 同上，改成自动放行（默认关）
 *   persist.flipunlock.rotation.fix           # 旋转解除
 *   persist.flipunlock.volume.keyremap        # 音量键跟随旋转
 *   persist.flipunlock.wallpaper.fix          # 壁纸尺寸钳制
 *   persist.flipunlock.wallpaper.lock         # 锁屏壁纸不被 ambient 隐藏
 *   persist.flipunlock.wallpaper.identity     # miwallpaper 身份还原
 *   persist.flipunlock.ui.qstilemin           # 控制中心磁贴下限
 *   persist.flipunlock.ui.qspanelwidth        # 横屏面板宽
 *   persist.flipunlock.ui.keyguardfix         # 锁屏面板兜底（flip1）
 *   persist.flipunlock.ui.flashlight          # 手电筒翻转提示直通
 *   persist.flipunlock.ime.navbar             # 输入法底部 48dp 归零（仅外屏）
 *   persist.flipunlock.camera.fix             # 相机进程属性→4
 *   persist.flipunlock.identity.tinyscreen    # getScreenType/isTinyScreen→false
 *   persist.flipunlock.settings.imebottom     # 设置「全面屏键盘优化」入口
 *   persist.flipunlock.app.intercept          # 外屏启动拦截解除（默认 false）
 *   persist.flipunlock.blur.probe / .stab     # 模糊探针 / 去重
 *   persist.flipunlock.single_outer           # 由 flip_prop 写入，单外屏模式
 *
 * 开关之间已无强耦合：display.dual / gesture.home|back 等「FOUNDATION 耦合」说明
 * 随对应功能删除一并作废（2026-11-23）。
 */
object Config {
    // 只列「当前有消费者」的开关。2026-11-23 清掉了对应功能已删的死开关
    // (display.dual / app.continuity / gesture.home|back / ui.lockscreen|widget|
    //  controlcenter|recentsmenu / ime / camera / ui.launcherdensity)。
    private val keys = listOf(
        "persist.flipunlock.enable",
        "persist.flipunlock.display.aod",
        "persist.flipunlock.aod.trace",
        "persist.flipunlock.aod.brightness",
        "persist.flipunlock.aod.state",
        "persist.flipunlock.aod.prox_fix",
        "persist.flipunlock.aod.light_map",
        "persist.flipunlock.display.cutout",
        "persist.flipunlock.display.fullscreen",
        "persist.flipunlock.display.immersive",
        "persist.flipunlock.display.state",
        "persist.flipunlock.display.thirdparty_rotation",
        "persist.flipunlock.gesture.sf",
        "persist.flipunlock.rotation.fix",
        "persist.flipunlock.wallpaper.fix",
        "persist.flipunlock.single_outer",
        "persist.flipunlock.ui.qstilemin",
        "persist.flipunlock.ui.qspanelwidth",
        "persist.flipunlock.ui.classic_cc",
        "persist.flipunlock.ime.navbar",
        "persist.flipunlock.camera.fix",
        "persist.flipunlock.camera.no_mirror",
        "persist.flipunlock.camera.mirror_entry",
        "persist.flipunlock.camera.no_selfie_unfold_mirror",
        "persist.flipunlock.camera.selfie_unfold_value",
        "persist.flipunlock.camera.video_mirror_flip",
        "persist.flipunlock.camera.preview_orientation",
        "persist.flipunlock.volume.keyremap",
        "persist.flipunlock.ui.keyguardfix",
        "persist.flipunlock.ui.flashlight",
        "persist.flipunlock.identity.tinyscreen",
        "persist.flipunlock.settings.imebottom",
        "persist.flipunlock.wallpaper.lock",
        "persist.flipunlock.wallpaper.identity",
        "persist.flipunlock.app.intercept",
        "persist.flipunlock.installer.swap",
        "persist.flipunlock.blur.probe",
        "persist.flipunlock.blur.stab",
        "persist.flipunlock.wallpaper.exact",
        "persist.flipunlock.native.perm_declare",
        "persist.flipunlock.native.perm_declare.bypass",
        "persist.flipunlock.native.sc_remap",
        "persist.flipunlock.native.applist",
        "persist.flipunlock.picker.sc_tip",
        "persist.flipunlock.native.clipboard",
        "persist.flipunlock.native.cta_agree",
    )

    // Master switch
    val enabled: Boolean get() = raw("persist.flipunlock.enable", true)

    // Display
    val displayAod: Boolean get() = enabled && raw("persist.flipunlock.display.aod", true)
    // AOD 全链路探针（只打日志：doze 状态 / dream 生命周期 / 循环检测）。默认 true，纯诊断。
    val aodTrace: Boolean get() = enabled && raw("persist.flipunlock.aod.trace", true)
    // AOD 亮度下限（百分比 0..100）。0=不改（只记录）。
    //   2026-11-25：单外屏下 AOD 亮度档位恒为 i==5 → getDefaultLowBrightness()=1（≈5 nits），
    //   暗处可见、白天看不见；设 8 表示"AOD 至少 8% 亮度"。见 AodBrightnessHook / refMD §9。
    // 默认：单外屏给 10%（原生 5 nits 白天看不见）；双屏机器 0=不动
    val aodBrightnessFloor: Int get() = if (!enabled) 0 else readPropInt("persist.flipunlock.aod.brightness", if (singleOuter) 10 else 0)
    // AOD doze 状态覆盖：0=原生(4=DOZE_SUSPEND)，3=DOZE，2=ON。
    //   2026-11-25：默认 0。"看得见 AOD" 改由 flip_prop 给外屏补 layer_has_aod 标志实现（LP1 仍省电）；
    //   抬成 2 会让面板常亮（功耗高），只在排查时用。
    // 单外屏默认 2(ON)：KSU 的 layer_has_aod 补写在实机上会被驱动反复清回 0，LP1 仍黑；
    val aodDozeState: Int get() = if (!enabled) 0 else readPropInt("persist.flipunlock.aod.state", if (singleOuter) 2 else 0)
    // AOD 接近感应遮蔽：内屏拆掉后 nonui prox(33171027) 恒 NEAR → AOD 被 pause 后熄屏。默认 true。
    val aodProxFix: Boolean get() = enabled && raw("persist.flipunlock.aod.prox_fix", true)
    // AOD 环境光档位映射：`xiaomi.sensor.aod`(33171029) 报 5（明亮室内）时插件走「最低档」分支，
    //   本开关把它当 4（高亮）。详见 refMD AOD_Full_Chain §11。默认 true，仅单外屏生效。
    val aodLightMap: Boolean get() = enabled && raw("persist.flipunlock.aod.light_map", true)
    val displayCutout: Boolean get() = enabled && raw("persist.flipunlock.display.cutout", true)
    val displayFullscreen: Boolean get() = enabled && raw("persist.flipunlock.display.fullscreen", true)
    // 外屏默认沉浸（状态栏 114px 让给应用）
    //   2026-11-23 用户定案：外屏高度宝贵，状态栏默认隐藏；下拉通知栏、顶部下滑临时呼出都保留。
    //   实现走 DisplayPolicy 的 forced-hide 通道（ImmersiveStatusBar.kt），不碰 policy_control。
    val displayImmersive: Boolean get() = enabled && raw("persist.flipunlock.display.immersive", true)
    // DisplayStateHook(按 device_state 分发布局)开关
    //   2026-11-24: 幽灵屏由 flip_prop 的布局表关掉后, 本 hook 对正常路径(CLOSED)已冗余,
    //   但 state 3(OPENED) 没有它会把锁屏/桌面渲染成放大版 -> 保留。
    val displayState: Boolean get() = enabled && raw("persist.flipunlock.display.state", true)
    // 第三方 App 在外屏「上下颠倒」（相机取景差 180°）—— 2026-11-28 新增
    //   外屏面板 installOrientation=ROTATION_180，框架为让内容看着正按 rotation=180 合成，
    //   于是稳定态下 Display.getRotation() 对 App 报 2；而相机传感器方向是相对设备自然方向定义的，
    //   标准公式 (sensor - rotation) 恒差 180° → 扫码取景上下颠倒（系统相机靠 HAL 的 selfieUnfold=1 自补）。
    //   做法：system_server 显示信息出站口，对外屏 + 第三方 App 把「竖屏 180」归一化成 0；
    //   启动早期上游给的是 base 0 时不动（避免反向补 180，实测踩过）。详见 refMD Camera.md §13.12。
    //   默认 true；设 0 = 完全原生（重启生效）。
    val thirdPartyRotation: Boolean
        get() = enabled && raw("persist.flipunlock.display.thirdparty_rotation", true)

    // App
    // AppInterceptUnlock(外屏启动拦截解除, **OS4.0.3+ 新版本专用通道**)开关
    //   2026-11-16 新增: 4.0.3 把 InterceptActivityController 改成由 MiuiStubRegistry.loadJar
    //   从 miui-appcompat.appcontinuity.jar 动态加载(不在主 classpath) → 老的
    //   param.classLoader.loadClass 必抛 ClassNotFoundException 被吞 = 静默空转。
    //   本开关只走新版本装载路径(loadJar/collectImpl 捕获 child ClassLoader), 老版本自然退回主 loader。
    //   双守护: flip2 + single_outer
    //   ★默认 **false**（2026-11-16 用户定案）: unlock2 走身份 1 → ContinuityPolicyService.sFolded
    //     恒 false → isInterceptList() 直接返回 false → 拦截本来就不发生，这里再 hook 是无意义的。
    //     真正需要它的是 **NoProp（属性 4，合盖时 sFolded=true）**，那边是常开。
    //     留着这条通道只是为了「身份回到 4」时能一键打开。
    val appIntercept: Boolean get() = enabled && raw("persist.flipunlock.app.intercept", false)
    // PackageInstallerSwap（系统默认安装器从 MIUI 版换成 AOSP 版）开关
    //   2026-11-25 新增: MIUI 安装器 coreApp+required 双堵，pm 卸不掉也禁不掉；
    //   本 hook 复刻 CTS 分支的效果（AOSP installed=true / MIUI 摘表 / required 字段挪走）
    //   + 路由层重解析。默认 **true**；设 false = 完全原生（重启生效）。
    //   规格：find/installer_swap_spec.md
    val installerSwap: Boolean get() = enabled && raw("persist.flipunlock.installer.swap", true)
    // BlurProbe(模糊下发探针)开关 — 只统计+限流打印, 不改行为。默认 true(refMD §44.13 排查用)
    val blurProbe: Boolean get() = enabled && raw("persist.flipunlock.blur.probe", true)
    // BlurProbe 去重(stab)开关 — 同一 View 半径没变就不重复下发 setMiSelfBlur。
    //   默认 false: 先只探测; 打开后若闪烁消失, 即证明"每帧重复下发同一半径"是直接成因。
    val blurStab: Boolean get() = enabled && raw("persist.flipunlock.blur.stab", false)
    // 壁纸尺寸「精确模式」—— 让 setDimensionHints 输出真实外屏尺寸 1208×1392（1:1，不 cover 缩放），
    //   而不是方形 1392×1392。用于验证「背景模糊每帧重算差异是否源于壁纸缩放」(refMD §44.13)。
    //   默认 false（保持既有方形行为）。
    val wallpaperExact: Boolean get() = enabled && raw("persist.flipunlock.wallpaper.exact", false)

    // Gesture
    // SFDeviceGestureHook(外屏上滑手势执行器)开关
    val gestureSf: Boolean get() = enabled && raw("persist.flipunlock.gesture.sf", true)
    // RotationFixHook(旋转解除)开关
    val rotationFix: Boolean get() = enabled && raw("persist.flipunlock.rotation.fix", true)
    // WallpaperFixHook(壁纸尺寸钳制, 修开机壁纸右侧黑)开关
    val wallpaperFix: Boolean get() = enabled && raw("persist.flipunlock.wallpaper.fix", true)
    // Single outer screen mode: the inner panel has been removed.
    // Tri-state:
    //   persist.flipunlock.single_outer = 1/0  -> explicit (the companion KSU module
    //                                             writes it right after boot)
    //   unset                                  -> auto-detect: the inner panel's
    //                                             synaptics touch input device is gone
    // Only this mode needs the SystemUI null-cutout defence (MIUI AOD plugin NPE),
    // and only this mode should be switched to device_state=CLOSED.
    val singleOuter: Boolean
        get() {
            if (!enabled) return false
            when (readProp("persist.flipunlock.single_outer").trim().lowercase()) {
                "1", "true" -> return true
                "0", "false" -> return false
            }
            // unreadable sysfs -> assume single outer (the crash we avoid is worse)
            return DeviceInfo.innerTouchPresent() != true
        }
    // CameraFixHook(相机进程属性→4, 修 flip 外屏相机倒置/黑边)开关
    val cameraFix: Boolean get() = enabled && raw("persist.flipunlock.camera.fix", true)
    // SelfieMirrorHook(外屏相机自拍镜像强制关闭)开关
    //   2026-11-26: 折叠下"自拍镜像"入口被 isSupportVideoFrontMirror(M3) 隐藏，用户要关掉镜像。
    //   运行时 hook data.data.v.U() → false（纯运行时，不写磁盘；等价于 pref_front_mirror_boolean_key=false）。
    //   改完需 am force-stop com.android.camera 才生效。见 refMD Camera.md §13。
    //   2026-11-26 晚更新：改为**默认关**（不再强制值），正确路线是让"自拍镜像"入口在折叠下出现，
    //   由相机自己的 pref 控制。这个强制钩子只留作应急（setprop 1 且重启相机）。
    val cameraNoMirror: Boolean get() = enabled && raw("persist.flipunlock.camera.no_mirror", false)
    // SelfieMirrorEntryHook(折叠下让相机设置里的"自拍镜像"入口出现)开关
    //   2026-11-26: 该入口被 isSupportVideoFrontMirror(M3) 挡掉；本钩只在该设置页构建期间让 M3 放行。
    //   改完需 am force-stop com.android.camera。refMD Camera.md §13。
    //   2026-11-26 用户决定：相机设置里本来就有这一项，不需要模块重复放 UI → **默认关**、注册已注释。
    val cameraMirrorEntry: Boolean get() = enabled && raw("persist.flipunlock.camera.mirror_entry", false)
    // SelfieUnfoldMirrorHook(外屏录像/预览不被 session 参数镜像)开关 —— 2026-11-27 新增
    //   单外屏 = SECOND_SCREEN_MODE ⇒ BaseModuleDevice 往 session 参数写
    //   com.xiaomi.sessionparams.selfieUnfold = 1 ⇒ HAL 把预览+录像整条 session 左右翻。
    //   照片不受影响（走 xiaomi.flip.enabled / isFrontMirror()）。
    //   本钩把该 session 参数改成 0（纯运行时）；默认 true。改完需 am force-stop com.android.camera。
    //   详见 refMD Camera.md §13.10。
    val cameraNoSelfieUnfoldMirror: Boolean
        get() = enabled && raw("persist.flipunlock.camera.no_selfie_unfold_mirror", false)
    // 强制 session 参数 selfieUnfold 的取值（0 = 掉镜像；1 = 原生）。实测：0 = 预览不镜像但**上下翻 180**；
    //   1 = 预览镜像但方向正确。用本开关 A/B 其它取值（2/3…）看能否两全。改完需 am force-stop com.android.camera。
    val selfieUnfoldValue: Int
        get() = if (!enabled) 1 else readPropInt("persist.flipunlock.camera.selfie_unfold_value", 0)
    // VideoEncoderMirrorHook(编码器左右翻 → 录像成片去镜像)开关 —— 路线 A（2026-11-27）
    //   默认 **1**（实测：原生 selfieUnfold=1 下，编码器 flip=1 让成片不再左右镜像，且上下不翻）。
    //   -1 = 关闭（不干预）；1/2/3 = QTI 编码器预处理翻转位。改完需 am force-stop com.android.camera。
    //   2026-11-28 00:02 实机验证：录像帧里卡片文字正读、方向正确；同配置照片也正常。
    val videoMirrorFlip: Int
        get() = if (!enabled) -1 else readPropInt("persist.flipunlock.camera.video_mirror_flip", 1)
    // PreviewOrientationProbe(外屏预览方向探针) —— 2026-11-27，调试用，默认 -1（不干预）
    //   把 m6.e.C(int)(= getCameraDisplayOrientation) 强制成指定角度，用于 A/B 0/90/180/270，
    //   找出与外屏 UI 对齐的值。改完需 am force-stop com.android.camera。
    val previewOrientationOverride: Int
        get() = if (!enabled) -1 else readPropInt("persist.flipunlock.camera.preview_orientation", -1)
    // VolumeKeyRemapFixHook(音量键方向跟随旋转)开关
    //   2026-11-26 用户决定：**默认关闭**。原 hook 的十层补偿（①..⑩）能让 remap 生效，
    //   但它靠事件推送同步状态，长期是"改一层怕动另一层"；上游方案（每键求值）见
    //   refMD FoldState §44.6.9，暂不实施。关闭后音量键固定物理方向（原生 属性1 行为）。
    //   要恢复：setprop persist.flipunlock.volume.keyremap 1 + 取消 Main.kt 里的注册注释。
    val volumeKeyRemap: Boolean get() = enabled && raw("persist.flipunlock.volume.keyremap", false)
    // SystemUiKeyguardFix(崩溃环兜底)开关 — 默认 true; 关闭注意 systemui 崩溃环风险
    val keyguardFix: Boolean get() = enabled && raw("persist.flipunlock.ui.keyguardfix", true)
    // FlashlightHook(外屏手电筒"翻转提示"直通: setFlipListening→直接开关 + 跳过提示弹窗)开关
    //   2026-11-23 从「观察一期」转正: 它取代了旧的 getCurrentState→6 全局 hack
    val flashlightFix: Boolean get() = enabled && raw("persist.flipunlock.ui.flashlight", true)
    // TinyScreenFixHook(属性层死角: getScreenType/isTinyScreen→false)开关
    val tinyScreenFix: Boolean get() = enabled && raw("persist.flipunlock.identity.tinyscreen", true)
    // LockWallpaperFixHook(锁屏壁纸被 ambient 隐藏 → 强制不隐藏)开关
    //   2026-09-24 新增: 修「锁屏没有壁纸 → 纯黑」(refMD §44.12)
    val lockWallpaperFix: Boolean get() = enabled && raw("persist.flipunlock.wallpaper.lock", true)
    // WallpaperIdentityFix(miwallpaper 进程内身份还原 → 修壁纸引擎崩溃环)开关
    //   2026-11-16 新增: 属性 1 + 单外屏下 MI_WALLPAPER_WHICH_ALL=3 只装载 which 1/2,
    //   而 WallpaperServiceController 仍初始化 4/8 的引擎 → t() 返回 null → NPE, 每 10s 一次。
    //   scope 必须勾选 com.miui.miwallpaper
    val wallpaperIdentity: Boolean get() = enabled && raw("persist.flipunlock.wallpaper.identity", true)
    // ImeBottomSupportHook(设置「全面屏键盘优化」入口: 国际版硬隐藏解除)开关
    //   2026-09-24 新增: ruyi_global Settings 反编译 — isMiuiImeBottomSupport() 的
    //   !IS_INTERNATIONAL_BUILD 使整块分类被 removePreference。需 scope 勾选 com.android.settings
    val settingsImeBottom: Boolean get() = enabled && raw("persist.flipunlock.settings.imebottom", true)
    // ImeNavBarFixHook(输入法底部 48dp 导航栏 ⌄/🌐 → 高度归 0)开关
    //   2026-09-25 新增: framework NavigationBarController$Impl 在 IME 窗口底部装 48dp NavigationBarFrame
    //   (dimen navigation_bar_frame_height)。需 scope 勾选输入法包(见 targetPackages)
    val imeNavBarFix: Boolean get() = enabled && raw("persist.flipunlock.ime.navbar", true)

    // ── 启用原生组件（2026-11-29）────────────────────────────────────────────────
    // P1: `com.miui.securitycenter` 被卸载后，系统应用首次启动/大版本更新时拉的
    //   «系统应用权限声明» 弹窗（miui.intent.action.SYSTEM_PERMISSION_DECLARE）解析失败 →
    //   相册白屏、天气半死。钩 ActivityTaskManagerService#startActivityAsUser 收集调用方。
    //   第一版**只记日志**（默认），拿到真实受害者清单后再决定是否放行。
    val permDeclareLog: Boolean
        get() = enabled && raw("persist.flipunlock.native.perm_declare", true)
    // 真放行：把该 intent 重定向到模块自己的 PermDeclareAutoActivity（立即 RESULT_OK）。
    //   ⚠️ 等于**代用户同意隐私声明**，是实质性行为改变 → 默认 **false**。
    //   安全中心若装回来，本开关自动不生效（保持原生弹窗）。
    val permDeclareBypass: Boolean
        get() = enabled && raw("persist.flipunlock.native.perm_declare.bypass", false)
    // 安全中心其它入口改投（2026-11-29）：指向**已卸载** com.miui.securitycenter 的 startActivity
    //   本来必然解析失败（MIUI 设置里的「权限管理」「隐私」等入口点了没反应）。
    //   打开本开关后：权限类 → AOSP 应用列表（→ App → 权限）；其它 → 模块的「原生设置」聚合页。
    //   默认 true（这些 intent 现在 100% 失败，改投只会更好；每次改投都有日志）。
    val nativeScRemap: Boolean
        get() = enabled && raw("persist.flipunlock.native.sc_remap", true)
    // 「应用列表权限」页的 RPC（2026-11-29）：CN 版 MIUI 用 appop **10022** 决定
    //   `getInstalledPackages/getInstalledApplications` 能不能读别人的包（appId>=10000 才查，默认拒）。
    //   安全中心卸载后这个权限没有任何 UI；本开关让 AppListPermHook 在 system_server 侧
    //   提供"列候选 + 读状态 + 改 op"（模块自己没权限读/写别人的 appops）。纯运行时，默认 true。
    val nativeAppList: Boolean
        get() = enabled && raw("persist.flipunlock.native.applist", true)
    // 文件选择器兜底（2026-12-10）：`com.android.fileexplorer` 的 RecentFragment 在建界面时
    //   会 `ContentResolver.call("content://com.miui.securitycenter.provider", ...)` 取"安全提示"；
    //   安全中心卸载后抛 `Unknown authority` → 选择器进程崩 → 浏览器/App 上传点不开。
    //   开：进程内钩 `SecurityTipUtil.isShowSecurityUiTip`→false + 兜底吞掉该 authority 的 call。
    //   安全中心装回来会自动跳过（保持原生）。默认 true；scope 需含 com.android.fileexplorer。
    val filePickerScTip: Boolean
        get() = enabled && raw("persist.flipunlock.picker.sc_tip", true)
    // 「剪贴板权限」页（2026-12-10，3.62）：安全中心卸载后 MIUI 面板消失，页面改 appop READ_CLIPBOARD(29)。
    //   默认 true；关掉后 RPC 不理，页面停在"读取中"。
    val nativeClipboard: Boolean
        get() = enabled && raw("persist.flipunlock.native.clipboard", true)
    // 投屏 CTA 代答（2026-12-10，3.63）：MiLink 的 CtaActivity 先 queryIntentActivities 安全中心的两个
    //   隐私声明 action，安全中心卸载后恒为 0 → 空窗卡死。开：进程内伪造 query 结果并直接回"同意(1)"。
    //   默认 true；scope 需含 com.milink.service。
    val ctaAgree: Boolean
        get() = enabled && raw("persist.flipunlock.native.cta_agree", true)

    // UI
    // QSTileMinCountFixHook(控制中心编辑磁贴下限→0)开关
    val qsTileMinCount: Boolean get() = enabled && raw("persist.flipunlock.ui.qstilemin", true)
    // QSPanelWidthFixHook(横屏控制中心面板宽撑满屏幕)开关
    val qsPanelWidth: Boolean get() = enabled && raw("persist.flipunlock.ui.qspanelwidth", true)
    // ClassicControlCenterHook(经典二合一控制中心, 2026-11-30)开关 —— unlock2 默认 **true**
    //   钩 ControlCenterSettingsRepositoryImpl.<init>: forceUseControlCenter=false + 压 settings
    //   （user_set_use_control_panel=1 时不压）；NoProp 侧同名开关默认 false（属性 4 原生 COMPACT 调优更完整）。
    //   改开关要重启 SystemUI / 重启手机。详见 refMD Classic_ControlCenter.md
    val classicControlCenter: Boolean get() = enabled && raw("persist.flipunlock.ui.classic_cc", true)

    /** Print all toggle keys and values. */
    fun logConfig() {
        val sb = StringBuilder("═══ FlipOuterUnlock Config ═══\n")
        for (key in keys) {
            sb.append("  $key = ${readProp(key)}\n")
        }
        sb.append("  (getprop | grep persist.flipunlock)")
        log(sb.toString())
    }

    private fun raw(key: String, default: Boolean): Boolean {
        return try {
            Class.forName("android.os.SystemProperties")
                .getDeclaredMethod("getBoolean", String::class.java, Boolean::class.javaPrimitiveType!!)
                .invoke(null, key, default) as? Boolean ?: default
        } catch (_: Exception) {
            default
        }
    }

    private fun readProp(key: String): String {
        return try {
            Class.forName("android.os.SystemProperties")
                .getDeclaredMethod("get", String::class.java, String::class.java)
                .invoke(null, key, "") as? String ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    /** 读整数属性（读不到/格式错 → default）。 */
    private fun readPropInt(key: String, default: Int): Int {
        return try {
            Class.forName("android.os.SystemProperties")
                .getDeclaredMethod("getInt", String::class.java, Int::class.javaPrimitiveType!!)
                .invoke(null, key, default) as? Int ?: default
        } catch (_: Exception) {
            default
        }
    }
}
