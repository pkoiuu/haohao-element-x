/*
 * Copyright (c) 2026 HaohaoChat.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 *
 * HaohaoChat v26.06.6: 推送优化引导页 View
 *
 * 三项优化条目（电池优化白名单 / 通知权限 / 厂商自启动权限），
 * 每项显示状态，点击整行触发对应系统设置跳转。
 */

package io.element.android.features.preferences.impl.pushoptimization

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.element.android.compound.tokens.generated.CompoundIcons
import io.element.android.features.preferences.impl.R
import io.element.android.libraries.designsystem.components.list.ListItemContent
import io.element.android.libraries.designsystem.components.preferences.PreferencePage
import io.element.android.libraries.designsystem.theme.components.HorizontalDivider
import io.element.android.libraries.designsystem.theme.components.IconSource
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.Text

@Composable
fun PushOptimizationView(
    state: PushOptimizationState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PreferencePage(
        title = stringResource(id = R.string.screen_push_optimization_title),
        onBackClick = onBack,
        modifier = modifier,
    ) {
        BatteryOptimizationItem(
            state = state,
        )
        NotificationPermissionItem(
            state = state,
        )
        AutoStartPermissionItem(
            state = state,
        )
        HorizontalDivider()
    }
}

@Composable
private fun ColumnScope.BatteryOptimizationItem(
    state: PushOptimizationState,
) {
    val status = if (state.batteryOptimizationGranted) {
        stringResource(id = R.string.screen_push_optimization_status_done)
    } else {
        stringResource(id = R.string.screen_push_optimization_status_todo)
    }
    ListItem(
        headlineContent = {
            Text(stringResource(id = R.string.screen_push_optimization_battery_title))
        },
        supportingContent = {
            Text(stringResource(id = R.string.screen_push_optimization_battery_desc))
        },
        leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Shield())),
        trailingContent = ListItemContent.Text(status),
        onClick = { state.eventSink(PushOptimizationEvents.RequestBatteryOptimization) },
    )
}

@Composable
private fun ColumnScope.NotificationPermissionItem(
    state: PushOptimizationState,
) {
    val status = if (state.notificationPermissionGranted) {
        stringResource(id = R.string.screen_push_optimization_status_done)
    } else {
        stringResource(id = R.string.screen_push_optimization_status_todo)
    }
    ListItem(
        headlineContent = {
            Text(stringResource(id = R.string.screen_push_optimization_notification_title))
        },
        supportingContent = {
            Text(stringResource(id = R.string.screen_push_optimization_notification_desc))
        },
        leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Notifications())),
        trailingContent = ListItemContent.Text(status),
        onClick = { state.eventSink(PushOptimizationEvents.RequestNotificationPermission) },
    )
}

@Composable
private fun ColumnScope.AutoStartPermissionItem(
    state: PushOptimizationState,
) {
    ListItem(
        headlineContent = {
            Text(stringResource(id = R.string.screen_push_optimization_autostart_title))
        },
        supportingContent = {
            Text(
                stringResource(
                    id = R.string.screen_push_optimization_autostart_desc,
                    state.manufacturerName,
                )
            )
        },
        leadingContent = ListItemContent.Icon(IconSource.Vector(CompoundIcons.Key())),
        trailingContent = ListItemContent.Text(
            stringResource(id = R.string.screen_push_optimization_status_manual)
        ),
        onClick = { state.eventSink(PushOptimizationEvents.RequestAutoStartPermission) },
    )
}
