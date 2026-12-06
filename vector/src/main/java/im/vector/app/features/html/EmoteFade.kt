/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.html

import android.os.SystemClock
import im.vector.app.BuildConfig
import java.util.WeakHashMap

internal const val EMOTE_PLACEHOLDER = "❓"

internal class EmoteFade(private val repaint: () -> Unit) {
    private var drewPlaceholder = false
    private var startedAt: Long? = null

    fun bind() {
        if (BuildConfig.DEBUG) bound[this] = Unit
    }

    fun imageAlpha(ready: Boolean, interactive: Boolean = true): Int {
        if (!interactive) return if (ready) 255 else 0
        if (!ready || (BuildConfig.DEBUG && debugPlaceholders)) {
            drewPlaceholder = true
            startedAt = null
            return 0
        }
        val now = SystemClock.uptimeMillis()
        if (drewPlaceholder) {
            drewPlaceholder = false
            startedAt = now
        }
        val start = startedAt ?: return 255
        val elapsed = now - start
        if (elapsed >= DURATION_MS) {
            startedAt = null
            return 255
        }
        repaint()
        return (elapsed * 255 / DURATION_MS).toInt()
    }

    companion object {
        private const val DURATION_MS = 220L
        private val bound by lazy { WeakHashMap<EmoteFade, Unit>() }
        private var debugPlaceholders = false

        fun setDebugPlaceholders(enabled: Boolean) {
            if (!BuildConfig.DEBUG || debugPlaceholders == enabled) return
            debugPlaceholders = enabled
            bound.keys.toList().forEach { it.repaint() }
        }
    }
}
