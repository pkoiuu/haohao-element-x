/*
 * Copyright (c) 2026 HaohaoChat.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 *
 * HaohaoChat v26.06.6: 推送优化引导页状态标志
 *
 * 用 App 级 SharedPreferences 记录两个标志：
 * - push_registered: 推送是否已成功注册（由 EmbeddedNtfyDistributor.handleRegister 置位）
 * - guide_seen: 引导页是否已自动展示过（shouldAutoShowGuide 原子读-置位，天然"只弹一次"）
 *
 * 选 SharedPreferences 而非 DataStore：改动面小、跨模块按文件名直读、
 * 写入即时（无 IO 协程开销），且 unifiedpush 模块已有同模式先例。
 */

package io.element.android.libraries.pushproviders.api

import android.content.Context
import android.content.SharedPreferences

object PushOptimizationPrefs {
    private const val PREFS_NAME = "push_optimization_prefs"
    private const val KEY_REGISTERED = "push_registered"
    private const val KEY_GUIDE_SEEN = "push_optimization_guide_seen"

    private fun prefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    /** 推送注册成功后调用，标记用户已启用推送 */
    fun markPushRegistered(context: Context) {
        try {
            prefs(context).edit().putBoolean(KEY_REGISTERED, true).apply()
        } catch (_: Exception) {
        }
    }

    /**
     * 是否应自动展示一次推送优化引导页。
     * 原子读-置位：仅当"已注册推送"且"从未展示过"时返回 true 并立即置位，
     * 后续调用恒返回 false。
     */
    fun shouldAutoShowGuide(context: Context): Boolean {
        return try {
            val p = prefs(context)
            val show = p.getBoolean(KEY_REGISTERED, false) && !p.getBoolean(KEY_GUIDE_SEEN, false)
            if (show) {
                p.edit().putBoolean(KEY_GUIDE_SEEN, true).apply()
            }
            show
        } catch (_: Exception) {
            false
        }
    }
}
