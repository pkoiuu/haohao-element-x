/*
 * Copyright (c) 2026 HaohaoChat.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 *
 * HaohaoChat v26.06.6: 推送优化引导页 Presenter
 *
 * 三项优化：
 * 1. 电池优化白名单（复用 push.impl 的 BatteryOptimization）
 * 2. 通知权限（复用 permissions.api 的 PermissionsPresenter，Android 13+ 才请求）
 * 3. 厂商自启动权限（androidutils 的 AutoStartPermission，跳转系统设置）
 */

package io.element.android.features.preferences.impl.pushoptimization

import android.Manifest
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import io.element.android.libraries.architecture.Presenter
import io.element.android.libraries.androidutils.autostart.AutoStartPermission
import io.element.android.libraries.permissions.api.PermissionsEvent
import io.element.android.libraries.permissions.api.PermissionsPresenter
import io.element.android.libraries.permissions.noop.NoopPermissionsPresenter
import io.element.android.libraries.push.impl.battery.BatteryOptimization
import io.element.android.services.toolbox.api.sdk.BuildVersionSdkIntProvider

@AssistedInject
class PushOptimizationPresenter(
    private val batteryOptimization: BatteryOptimization,
    permissionsPresenterFactory: PermissionsPresenter.Factory,
    private val autoStartPermission: AutoStartPermission,
    private val buildVersionSdkIntProvider: BuildVersionSdkIntProvider,
    @Assisted private val callback: PushOptimizationNode.Callback,
) : Presenter<PushOptimizationState> {
    @AssistedFactory
    interface Factory {
        fun create(callback: PushOptimizationNode.Callback): PushOptimizationPresenter
    }

    private val postNotificationPermissionsPresenter: PermissionsPresenter =
        if (buildVersionSdkIntProvider.isAtLeast(Build.VERSION_CODES.TIRAMISU)) {
            permissionsPresenterFactory.create(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            NoopPermissionsPresenter()
        }

    @Composable
    override fun present(): PushOptimizationState {
        val notificationsPermissionsState = postNotificationPermissionsPresenter.present()

        // 电池优化状态每次回到前台时刷新（用户可能去系统设置里改过）
        val lifecycleOwner = LocalLifecycleOwner.current
        var batteryOptimizationGranted by remember {
            mutableStateOf(batteryOptimization.isIgnoringBatteryOptimizations())
        }
        LaunchedEffect(lifecycleOwner) {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                batteryOptimizationGranted = batteryOptimization.isIgnoringBatteryOptimizations()
            }
        }

        fun handleEvent(event: PushOptimizationEvents) {
            when (event) {
                PushOptimizationEvents.RequestBatteryOptimization -> {
                    batteryOptimization.requestDisablingBatteryOptimization()
                }
                PushOptimizationEvents.RequestNotificationPermission -> {
                    notificationsPermissionsState.eventSink(PermissionsEvent.RequestPermissions)
                }
                PushOptimizationEvents.RequestAutoStartPermission -> {
                    autoStartPermission.requestAutoStartPermission()
                }
                PushOptimizationEvents.OnBack -> callback.onBack()
            }
        }

        return PushOptimizationState(
            batteryOptimizationGranted = batteryOptimizationGranted,
            notificationPermissionGranted = notificationsPermissionsState.permissionGranted,
            manufacturerName = autoStartPermission.manufacturerName(),
            eventSink = ::handleEvent,
        )
    }
}
