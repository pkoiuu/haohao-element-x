/*
 * Copyright (c) 2026 HaohaoChat.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 *
 * HaohaoChat v26.06.6: 推送优化引导页事件
 */

package io.element.android.features.preferences.impl.pushoptimization

sealed interface PushOptimizationEvents {
    data object RequestBatteryOptimization : PushOptimizationEvents
    data object RequestNotificationPermission : PushOptimizationEvents
    data object RequestAutoStartPermission : PushOptimizationEvents
    data object OnBack : PushOptimizationEvents
}
