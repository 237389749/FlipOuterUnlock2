#!/system/bin/sh
# flip_prop / customize.sh  (install-time checks)
#
# Property 1 alone (no LSPosed module) makes SystemUI crash-loop on flip devices,
# so refuse to install without the companion APK. Same guard as before, plus a
# device check and a note when the flip2 touch-patch payload is missing.

if ! pm path com.example.flipunlock >/dev/null 2>&1; then
    ui_print ""
    ui_print "  [FlipUnlock] the LSPosed module com.example.flipunlock is NOT installed!"
    ui_print "  Installing this module alone (identity 1) makes SystemUI crash-loop."
    ui_print "  Install / enable the LSPosed module first."
    ui_print "  (force install: copy the folder into /data/adb/modules and reboot)"
    ui_print ""
    abort "Aborting: LSPosed module com.example.flipunlock not installed"
fi
ui_print "  [FlipUnlock] ok: LSPosed module present"

DEV=$(getprop ro.product.device)
ui_print "  [FlipUnlock] device = $DEV"
case "$DEV" in
    bixi)  ui_print "  [FlipUnlock] flip2: touch patch (synaptics capfold) applies" ;;
    ruyi)  ui_print "  [FlipUnlock] flip1: CWB guard applies, no touch patch needed" ;;
    *)     ui_print "  [FlipUnlock] WARNING: unknown device, continuing anyway" ;;
esac

# ── 2026-12-04: 内屏还在就拒绝安装 ───────────────────────────────────────────
# 为什么：这套模块是给「内屏已拆」的机器做的，它有三处假设只有在单外屏下才成立：
#   1) post-fs-data 会把 multi_display_type 写成 1（普通手机身份）
#      -> 内屏完好的机器上这个组合从没测过；refMD FoldState §41.3 已证明
#         「属性 1 + 两块屏」会出现开机枚举竞态（两次开机：一次天然全屏、
#         一次 letterbox）
#   2) 布局表把内屏 enabled=false（refMD FoldState §44.14 实测内屏无法点亮）
#      -> 内屏在位的用户装完开机会看到内屏是黑的，会认为模块把屏搞坏了
#   3) service.sh 用 /sys/class/input 里有没有 synaptics 判「单外屏」
#      -> 屏好、触摸 IC 坏（摔过的机器很常见）会被误判成单外屏，
#         于是好屏被强制关掉
# 判据用「内屏触摸设备在不在」而不是 DRM 连接状态：bixi 的 DT 在面板拆掉后
# 仍然报 connected（refMD Inner_Screen_Bootloop 事实 B），DRM 判不出来。
# 设计上宁可误拦（内屏真拆了但 synaptics 驱动还起来了 -> 用户显式绕过），
# 也不要误放（内屏好着却被关黑）。
INNER_TOUCH=0
for n in /sys/class/input/event*/device/name; do
    [ -f "$n" ] || continue
    if grep -qi 'synaptics' "$n" 2>/dev/null; then
        INNER_TOUCH=1
        break
    fi
done

# 显式绕过：内屏确实拆了、但驱动仍起得来（或用户就是要双屏跑这套）时设置
#   setprop persist.flipunlock.allow_inner 1
# 之后再来安装。默认未设置 = 不绕过。
ALLOW_INNER=$(getprop persist.flipunlock.allow_inner)
if [ "$INNER_TOUCH" = "1" ] && [ "$ALLOW_INNER" != "1" ]; then
    ui_print ""
    ui_print "  [FlipUnlock] 内屏触摸设备还在（/sys/class/input 里有 synaptics）"
    ui_print "  [FlipUnlock] 这个模块只适用于「内屏已拆」的机器，已中止安装。"
    ui_print ""
    ui_print "            内屏完好的机器装它会："
    ui_print "              - 把设备身份改成普通手机（这个组合没测过）"
    ui_print "              - 用布局表把内屏关掉（开机后内屏是黑的）"
    ui_print ""
    ui_print "            如果内屏确实已经拆了（排线拔了/屏体拆了），"
    ui_print "            而驱动仍然把触摸设备建了出来，先执行："
    ui_print "              setprop persist.flipunlock.allow_inner 1"
    ui_print "            再重新安装。装完如需撤销："
    ui_print "              setprop persist.flipunlock.allow_inner 0"
    ui_print ""
    abort "Aborting: the inner panel's touch device is present (not a single-outer-screen device)"
fi
if [ "$INNER_TOUCH" = "1" ]; then
    ui_print "  [FlipUnlock] WARNING: inner touch present but allow_inner=1 -> continuing"
fi

# ── 2026-11-23: 保护已有的 patched ko ────────────────────────────────────────
# CI 出的 zip 里没有 payload（.ko 是 ROM 相关产物，不进仓库），而 KernelSU 安装时
# 会用新目录替换旧模块。直接覆盖安装会把设备上那份能用的 ko 冲掉 -> 触摸补丁静默跳过
# -> 息屏 63s 硬复位复活。这里在安装阶段把旧模块里的 payload 继承过来。
OLD=/data/adb/modules/flipunlock_prop
for f in synaptics_tcm2_patched.ko; do
    if [ ! -f "$MODPATH/$f" ] && [ -f "$OLD/$f" ]; then
        cp -f "$OLD/$f" "$MODPATH/$f"
        ui_print "  [FlipUnlock] carried over existing $f from the installed module"
    fi
done

if [ "$DEV" = "bixi" ] && [ ! -f "$MODPATH/synaptics_tcm2_patched.ko" ]; then
    ui_print "  [FlipUnlock] NOTE: synaptics_tcm2_patched.ko missing (zip has no payload,"
    ui_print "            and none could be carried over)"
    ui_print "            -> inner-screen-removed hard reset is NOT fixed"
    ui_print "            -> push a patched ko into $MODPATH before rebooting"
fi

# 2026-11-23: the touch-only module (installed before LSPosed exists) may already
# own the driver swap; post-fs-data delegates in that case instead of swapping twice.
if [ -f /data/adb/modules/flip_outer_force/synaptics_tcm2_patched.ko ]; then
    ui_print "  [FlipUnlock] flip_outer_force present -> it owns the touch swap (we delegate)"
fi

ui_print "  [FlipUnlock] install ok"
