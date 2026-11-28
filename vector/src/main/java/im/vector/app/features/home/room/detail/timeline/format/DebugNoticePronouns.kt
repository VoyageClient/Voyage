/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.format

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

object DebugNoticePronouns {
    private val testEnabled = MutableStateFlow(false)
    val enabled = testEnabled.asStateFlow()

    fun set(on: Boolean) {
        testEnabled.value = on
    }
}
