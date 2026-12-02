/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.sync

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.matrix.android.sdk.api.MatrixCoroutineDispatchers
import org.matrix.android.sdk.api.session.events.model.Event
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.room.model.Membership
import org.matrix.android.sdk.api.session.sync.model.RoomSync
import org.matrix.android.sdk.api.session.sync.model.RoomsSyncResponse
import org.matrix.android.sdk.internal.database.mapper.asDomain
import org.matrix.android.sdk.internal.database.sql.SessionSqlDatabase
import org.matrix.android.sdk.internal.database.sql.store.SessionStores
import org.matrix.android.sdk.internal.database.sqldelight.awaitDbTransaction
import org.matrix.android.sdk.internal.di.SessionDatabase
import org.matrix.android.sdk.internal.di.UserId
import org.matrix.android.sdk.internal.network.GlobalErrorReceiver
import org.matrix.android.sdk.internal.network.executeRequest
import org.matrix.android.sdk.internal.network.toFailure
import org.matrix.android.sdk.internal.session.SessionScope
import org.matrix.android.sdk.internal.session.events.getFixedRoomMemberContent
import org.matrix.android.sdk.internal.session.sync.handler.SyncResponsePostTreatmentAggregatorHandler
import org.matrix.android.sdk.internal.session.sync.handler.room.SqlRoomSyncHandler
import org.matrix.android.sdk.internal.session.sync.parsing.LeftRoomsSyncParser
import org.matrix.android.sdk.internal.task.Task
import retrofit2.awaitResponse
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

internal interface SyncRemovedRoomsTask : Task<SyncRemovedRoomsTask.Params, Unit> {
    data class Params(
            val force: Boolean = false,
    )
}

/**
 * One-shot `include_leave` sync that recovers rooms the user was kicked or banned from on a fresh
 * login / rebuilt store, where the regular sync stream never mentions them again. Only kick/ban
 * rooms are imported (voluntary leaves stay forgotten locally); the response's `prev_batch` seeds
 * back-pagination so their history stays reachable through /messages.
 */
@SessionScope
internal class DefaultSyncRemovedRoomsTask @Inject constructor(
        private val syncAPI: SyncAPI,
        private val globalErrorReceiver: GlobalErrorReceiver,
        private val roomSyncHandler: SqlRoomSyncHandler,
        private val aggregatorHandler: SyncResponsePostTreatmentAggregatorHandler,
        @SessionDatabase private val database: SessionSqlDatabase,
        @SessionDatabase private val sessionDbDispatcher: CoroutineDispatcher,
        private val stores: SessionStores,
        @UserId private val userId: String,
        private val leftRoomsSyncParser: LeftRoomsSyncParser,
        private val coroutineDispatchers: MatrixCoroutineDispatchers,
) : SyncRemovedRoomsTask {

    private val inFlight = AtomicBoolean(false)

    override suspend fun execute(params: SyncRemovedRoomsTask.Params) {
        healRemovalsFiledAsJoined()
        // Removed rooms count as read in full, including any left unread by the sync that removed them.
        database.awaitDbTransaction(sessionDbDispatcher) { stores.roomSummary.clearUnreadForRemovedRooms() }
        // The persisted marker lives in the session store, so recovery re-runs exactly when the
        // store is rebuilt (fresh login, schema bump) — the only times its data can be missing.
        if (!params.force && stores.syncToken.isRemovedRoomsRecovered()) return
        if (!inFlight.compareAndSet(false, true)) return
        try {
            val response = executeRequest(globalErrorReceiver) {
                syncAPI.syncStream(params = mapOf("timeout" to "0", "filter" to FILTER)).awaitResponse()
            }
            if (!response.isSuccessful) throw response.toFailure(globalErrorReceiver)
            val toImport = withContext(coroutineDispatchers.io) {
                response.body()?.use { body -> leftRoomsSyncParser.parse(body.source(), ::isImportable) }.orEmpty()
            }
            Timber.i("SyncRemovedRooms: importing ${toImport.size} kicked/banned room(s)")
            val aggregator = SyncResponsePostTreatmentAggregator()
            database.awaitDbTransaction(sessionDbDispatcher) {
                if (toImport.isNotEmpty()) {
                    roomSyncHandler.handle(stores, RoomsSyncResponse(leave = toImport), isInitialSync = false, aggregator = aggregator)
                }
                stores.syncToken.markRemovedRoomsRecovered()
            }
            if (toImport.isNotEmpty()) {
                aggregatorHandler.handle(aggregator)
            }
        } finally {
            inFlight.set(false)
        }
    }

    /**
     * A kick/ban that sliding sync filed under the joined section (no own membership in required_state) was
     * stored as plain state while the room stayed JOIN, and the server never mentions the room again. Replay
     * such rooms through the left-room path, which reads the removal from the stored state.
     */
    private suspend fun healRemovalsFiledAsJoined() {
        val stale = database.awaitDbTransaction(sessionDbDispatcher) {
            stores.room.getJoinedWithPossibleRemoval(userId).filter { roomId ->
                val memberEvent = stores.currentStateEvent.getOne(roomId, EventType.STATE_ROOM_MEMBER, userId)?.root?.asDomain()
                memberEvent != null && isRemoval(memberEvent)
            }
        }
        if (stale.isEmpty()) return
        Timber.w("SyncRemovedRooms: moving ${stale.size} room(s) still marked joined after a kick/ban: $stale")
        val aggregator = SyncResponsePostTreatmentAggregator()
        database.awaitDbTransaction(sessionDbDispatcher) {
            roomSyncHandler.handle(stores, RoomsSyncResponse(leave = stale.associateWith { RoomSync() }), isInitialSync = false, aggregator = aggregator)
        }
        aggregatorHandler.handle(aggregator)
    }

    private fun isRemoval(memberEvent: Event): Boolean {
        val membership = memberEvent.getFixedRoomMemberContent()?.membership
        return membership == Membership.BAN || (membership == Membership.LEAVE && memberEvent.senderId != userId)
    }

    private fun isImportable(roomId: String, roomSync: RoomSync): Boolean {
        // Never touch a room with live local state; this task only backfills unknown removals.
        val localMembership = stores.room.get(roomId)?.membership
        if (localMembership != null && localMembership.isActive()) return false
        val memberEvent = myMemberEvent(roomSync) ?: return false
        return isRemoval(memberEvent)
    }

    private fun myMemberEvent(roomSync: RoomSync): Event? {
        return sequenceOf(
                roomSync.stateAfter?.events.orEmpty(),
                roomSync.timeline?.events.orEmpty().asReversed(),
                roomSync.state?.events.orEmpty().asReversed(),
        )
                .flatten()
                .firstOrNull { it.type == EventType.STATE_ROOM_MEMBER && it.stateKey == userId }
    }

    private companion object {
        // timeline limit 1 keeps the response small (it also re-includes every joined room);
        // opening a recovered room back-paginates from the chunk's prev_batch instead.
        private const val FILTER =
                """{"room":{"include_leave":true,"timeline":{"limit":1,"lazy_load_members":true},"state":{"lazy_load_members":true},""" +
                        """"ephemeral":{"types":[]},"account_data":{"types":[]}},"presence":{"types":[]},"account_data":{"types":[]}}"""
    }
}
