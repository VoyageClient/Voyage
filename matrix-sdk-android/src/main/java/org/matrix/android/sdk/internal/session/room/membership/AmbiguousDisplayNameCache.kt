/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.room.membership

import org.matrix.android.sdk.api.debug.DebugLog
import org.matrix.android.sdk.api.debug.OperationDiagnostics
import org.matrix.android.sdk.internal.database.sql.store.SessionStores
import org.matrix.android.sdk.internal.session.SessionScope
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

// Resolved per name, not per room: indexing a room of tens of thousands of members costs hundreds of ms,
// and large rooms change membership (invalidating it) on most syncs.
@SessionScope
internal class AmbiguousDisplayNameCache @Inject constructor(
        private val stores: SessionStores,
) {
    // Per room: display name -> its single active owner, or one of the markers below.
    private val owners = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()

    // Cache missing member state too; ConcurrentHashMap.newKeySet() requires API 24.
    private val membersUnknown = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    // Per room, so a member change in one room doesn't miss the mapping memo of every other room's events.
    private val generations = ConcurrentHashMap<String, AtomicLong>()

    fun generation(roomId: String): Long = generations[roomId]?.get() ?: 0L

    /** Null means member state is unavailable; retain the stored uniqueness flag. */
    fun isAmbiguous(roomId: String, displayName: String?, userId: String? = null): Boolean? {
        if (displayName.isNullOrEmpty()) return false
        val names = owners[roomId] ?: load(roomId) ?: return null
        val owner = names[displayName] ?: ownerOf(roomId, displayName).also { names[displayName] = it }
        return when (owner) {
            NO_OWNER -> false
            SHARED -> true
            else -> userId != null && owner != userId
        }
    }

    private fun load(roomId: String): ConcurrentHashMap<String, String>? {
        if (roomId in membersUnknown) return null
        if (!stores.roomMember.hasMembers(roomId)) {
            membersUnknown.add(roomId)
            return null
        }
        val names = ConcurrentHashMap<String, String>()
        return owners.putIfAbsent(roomId, names) ?: names.also {
            DebugLog.i { "MEMBERDBG stage=name-index-loaded room=${OperationDiagnostics.id(roomId)}" }
        }
    }

    private fun ownerOf(roomId: String, displayName: String): String {
        val active = stores.roomMember.getNamesakes(roomId, displayName)
                .filter { it.membership.isActive() }
                .mapTo(HashSet()) { it.userId }
        return when (active.size) {
            0 -> NO_OWNER
            1 -> active.first()
            else -> SHARED
        }
    }

    fun invalidate(roomId: String) {
        val hadUnknown = membersUnknown.remove(roomId)
        if (owners.remove(roomId) != null || hadUnknown) {
            val generation = generations.getOrPut(roomId) { AtomicLong() }.incrementAndGet()
            DebugLog.i { "MEMBERDBG stage=name-index-invalidated room=${OperationDiagnostics.id(roomId)} generation=$generation" }
        }
    }

    private companion object {
        // Not valid Matrix user ids (no leading '@'), so they can't collide with a real owner.
        const val NO_OWNER = ""
        const val SHARED = "#shared"
    }
}
