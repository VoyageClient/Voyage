/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.sync.parsing

import com.squareup.moshi.JsonReader
import com.squareup.moshi.Moshi
import okio.BufferedSource
import org.matrix.android.sdk.api.session.sync.model.RoomSync
import javax.inject.Inject

/**
 * Reads only `rooms.leave` out of a sync response: one without a `since` token repeats every joined
 * room, and materializing those on a large account exhausts the heap.
 */
internal class LeftRoomsSyncParser @Inject constructor(moshi: Moshi) {

    private val roomSyncAdapter = moshi.adapter(RoomSync::class.java)

    fun parse(source: BufferedSource, keep: (roomId: String, roomSync: RoomSync) -> Boolean): Map<String, RoomSync> {
        val kept = LinkedHashMap<String, RoomSync>()
        val reader = JsonReader.of(source)
        reader.forEachName { topLevel ->
            if (topLevel != "rooms") {
                reader.skipValue()
            } else {
                reader.forEachName { section ->
                    if (section != "leave") {
                        reader.skipValue()
                    } else {
                        reader.forEachName { roomId ->
                            val roomSync = roomSyncAdapter.fromJson(reader)
                            if (roomSync != null && keep(roomId, roomSync)) kept[roomId] = roomSync
                        }
                    }
                }
            }
        }
        return kept
    }

    private inline fun JsonReader.forEachName(block: (String) -> Unit) {
        if (peek() != JsonReader.Token.BEGIN_OBJECT) return skipValue()
        beginObject()
        while (hasNext()) block(nextName())
        endObject()
    }
}
