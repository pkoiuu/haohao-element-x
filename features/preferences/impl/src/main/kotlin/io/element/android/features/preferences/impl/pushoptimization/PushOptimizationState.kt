/*
 * Copyright (c) 2026 HaohaoChat.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 *
 * HaohaoChat v26.06.6: 推送优化引导页状态
 */

package io.element.android.features.preferences.impl.pushoptimization

data class PushOptimizationState(
    /** 系统电池优化白名单是否已开启 */
    val batteryOptimizationGranted: Boolean,
    /** 通知权限是否已授予（Android 13 以下恒为 true） */
    val notificationPermissionGranted: Boolean,
    /** 当前设备厂商名（用于自启动权限副标题） */
    val manufacturerName: String,
    val eventSink: (PushOptimizationEvents) -> Unit,
)
