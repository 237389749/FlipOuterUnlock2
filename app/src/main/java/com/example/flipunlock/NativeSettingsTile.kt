package com.example.flipunlock

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService

/**
 * QS 磁贴「原生设置」（启用原生组件 · P2，2026-11-29）→ 打开 [NativeSettingsActivity]。
 *
 * 用法：控制中心编辑 → 添加「原生设置」→ 点一下列出所有还能用的 AOSP 设置页。
 */
class NativeSettingsTile : TileService() {

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        // 正常路径：打开模块自己的「原生设置」聚合页。
        // 降级：万一这个 Activity 在本机没注册（实测过 HyperOS 4 的 activity 注册坑），
        // 至少打开 AOSP 的「特殊应用权限」页 —— 那是卸载安全中心后最需要的一页。
        val intent = Intent(this, NativeSettingsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val resolved = runCatching { packageManager.resolveActivity(intent, 0) != null }
            .getOrDefault(false)
        val target = if (resolved) intent else Intent("android.settings.SPECIAL_ACCESS_SETTINGS").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this, 0, target,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(target)
            }
        }
    }
}
