/*
 * Copyright (c) 2026 HaohaoChat.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 *
 * HaohaoChat v26.06.6: 厂商自启动权限引导
 *
 * 国产 ROM（MIUI/EMUI/ColorOS/OriginOS 等）对后台应用有"自启动管理"，
 * App 无法通过代码强制开启，只能跳转对应设置页引导用户手动打开。
 * 按 Build.MANUFACTURER 分发到各厂商自启动管理页面，逐级 try-catch
 * fallback 到应用详情页。
 */

package io.element.android.libraries.androidutils.autostart

import android.content.Context
import android.content.Intent
import android.os.Build
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import io.element.android.libraries.androidutils.system.openAppSettingsPage
import io.element.android.libraries.di.annotations.ApplicationContext

interface AutoStartPermission {
    /** 当前设备的厂商名称（用于 UI 副标题，如 "小米"/"华为"/"其他"） */
    fun manufacturerName(): String

    /**
     * 跳转厂商自启动管理页面。
     * @return true 表示成功打开了某个页面（含 fallback 应用详情页），false 表示全部失败
     */
    fun requestAutoStartPermission(): Boolean
}

@ContributesBinding(AppScope::class)
class AndroidAutoStartPermission(
    @ApplicationContext private val context: Context,
) : AutoStartPermission {

    override fun manufacturerName(): String {
        val m = Build.MANUFACTURER.lowercase()
        return when {
            "xiaomi" in m || "redmi" in m -> "小米"
            "huawei" in m -> "华为"
            "honor" in m -> "荣耀"
            "oppo" in m || "realme" in m || "oneplus" in m -> "OPPO/一加"
            "vivo" in m || "iqoo" in m -> "vivo"
            else -> "其他"
        }
    }

    override fun requestAutoStartPermission(): Boolean {
        val m = Build.MANUFACTURER.lowercase()
        val candidates: List<Pair<String, String>> = when {
            "xiaomi" in m || "redmi" in m -> listOf(
                "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
                "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivityV2",
                "com.miui.securitycenter" to "com.miui.permcenter.startup.StartupAppListActivity",
            )
            "huawei" in m -> listOf(
                "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                "com.huawei.systemmanager" to "com.huawei.systemmanager.optimize.process.ProtectActivity",
                "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupAppListActivity",
            )
            "honor" in m -> listOf(
                "com.hihonor.systemmanager" to "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                "com.hihonor.systemmanager" to "com.hihonor.systemmanager.optimize.process.ProtectActivity",
            )
            "oppo" in m || "realme" in m || "oneplus" in m -> listOf(
                "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
                "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity",
                "com.oplus.safecenter" to "com.oplus.safecenter.permission.startup.StartupAppListActivity",
                "com.coloros.oppoguardelf" to "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity",
            )
            "vivo" in m || "iqoo" in m -> listOf(
                "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
                "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.VivoBgStartUpManagerActivity",
                "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager",
            )
            else -> emptyList()
        }

        // 依次尝试各厂商 Activity，全部失败则 fallback 到应用详情页
        for ((pkg, activity) in candidates) {
            if (launch(pkg, activity)) {
                return true
            }
        }

        return try {
            context.openAppSettingsPage()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun launch(packageName: String, activityName: String): Boolean {
        return try {
            val intent = Intent().apply {
                setClassName(packageName, activityName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
