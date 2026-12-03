/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.room.send

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import org.matrix.android.sdk.internal.session.SessionScope
import javax.inject.Inject

/** Local echoes whose sender asked, mid-send, for the original file instead of a compressed one. In memory only. */
@SessionScope
internal class SkipCompressionTracker @Inject constructor() {

    private val requested = MutableStateFlow(emptySet<String>())

    fun request(eventId: String) {
        requested.update { it + eventId }
    }

    fun isRequested(eventIds: Collection<String>): Boolean = requested.value.any { it in eventIds }

    suspend fun awaitRequest(eventIds: Collection<String>) {
        requested.first { ids -> ids.any { it in eventIds } }
    }

    fun clear(eventIds: Collection<String>) {
        requested.update { it - eventIds.toSet() }
    }
}
