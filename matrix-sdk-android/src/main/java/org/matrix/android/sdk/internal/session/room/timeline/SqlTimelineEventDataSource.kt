/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.room.timeline

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import dagger.Lazy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext
import org.matrix.android.sdk.api.debug.DebugLog
import org.matrix.android.sdk.api.session.events.model.LocalEcho
import org.matrix.android.sdk.api.session.events.model.RelationType
import org.matrix.android.sdk.api.session.events.model.getRelationContent
import org.matrix.android.sdk.api.session.events.model.isGalleryMessage
import org.matrix.android.sdk.api.session.events.model.isImageMessage
import org.matrix.android.sdk.api.session.events.model.isSticker
import org.matrix.android.sdk.api.session.events.model.isVideoMessage
import org.matrix.android.sdk.api.session.events.model.toModel
import org.matrix.android.sdk.api.session.room.model.message.MessageContent
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import org.matrix.android.sdk.api.util.Optional
import org.matrix.android.sdk.api.util.toOptional
import org.matrix.android.sdk.internal.database.mapper.TimelineEventMapper
import org.matrix.android.sdk.internal.database.sql.SessionSqlDatabase
import org.matrix.android.sdk.internal.database.sql.store.SessionStores
import org.matrix.android.sdk.internal.di.SessionDatabase
import org.matrix.android.sdk.internal.session.room.send.LocalEchoRepository
import javax.inject.Inject

/** SQLDelight counterpart of [TimelineEventDataSource]. */
internal class SqlTimelineEventDataSource @Inject constructor(
        @SessionDatabase private val database: SessionSqlDatabase,
        @SessionDatabase private val dispatcher: CoroutineDispatcher,
        private val stores: SessionStores,
        private val timelineEventMapper: TimelineEventMapper,
        private val localEchoRepository: Lazy<LocalEchoRepository>,
        private val decryptionSignal: TimelineDecryptionSignal,
) {
    fun getTimelineEvent(roomId: String, eventId: String): TimelineEvent? =
            stores.timelineEvent.getByRoomAndEventId(roomId, eventId)?.let { timelineEventMapper.map(it) }
                    ?: resolveLocalEcho(roomId, eventId)

    // A local echo has no DB row yet right after sending (the insert is deferred), and none anymore
    // once the remote copy arrives (the row is deleted and the event lives under its server id).
    // Resolve both windows so lookups by the echo id (long-press sheet, relations) keep working.
    private fun resolveLocalEcho(roomId: String, eventId: String): TimelineEvent? {
        if (!LocalEcho.isLocalEchoId(eventId)) return null
        localEchoRepository.get().getRemoteEchoId(eventId)?.let { remoteId ->
            stores.timelineEvent.getByRoomAndEventId(roomId, remoteId)?.let { return timelineEventMapper.map(it) }
        }
        return localEchoRepository.get().getPendingEcho(eventId)
    }

    fun getTimelineEventFlow(roomId: String, eventId: String): Flow<Optional<TimelineEvent>> =
            merge(
                    database.timelineEventQueries.selectByRoomAndEventId(roomId, eventId).asFlow().map { },
                    // Decryption updates the event table without touching timeline_event.
                    decryptionSignal.rooms.filter { it == roomId }.map { },
                    // So does an upload, rewriting its local echo's content before the event is sent.
                    if (LocalEcho.isLocalEchoId(eventId)) {
                        database.eventQueries.selectEchoStateByRoomAndEventId(roomId, eventId).asFlow().mapToList(dispatcher).distinctUntilChanged().drop(1).map { }
                    } else {
                        emptyFlow()
                    },
            )
                    .conflate()
                    .map {
                        withContext(dispatcher) {
                            val event = getTimelineEvent(roomId, eventId)
                            DebugLog.i {
                                "UTDDBG stage=event-flow room=$roomId event=$eventId found=${event != null} " +
                                        "clearType=${event?.root?.getClearType()} result=${event?.root?.mxDecryptionResult != null} " +
                                        "error=${event?.root?.mCryptoError}"
                            }
                            event.toOptional()
                        }
                    }

    // SQLDelight notifies per table, so every room's writes wake this: re-read on the collector's thread,
    // not by queueing the query on the single write dispatcher.
    fun getTimelineEventsFlow(roomId: String, eventIds: List<String>): Flow<List<TimelineEvent>> =
            merge(
                    database.timelineEventQueries.selectByRoomAndEventIds(roomId, eventIds).asFlow().map { },
                    // Decryption writes the event table, which the query above doesn't watch.
                    decryptionSignal.rooms.filter { it == roomId }.map { },
            )
                    .conflate()
                    .map { stores.timelineEvent.getByRoomAndEventIds(roomId, eventIds).map { timelineEventMapper.map(it) } }
                    .distinctUntilChanged()

    fun getAttachmentMessages(roomId: String): List<TimelineEvent> =
            stores.timelineEvent.getAttachmentsByRoom(roomId)
                    .distinctBy { it.eventId }
                    .mapNotNull {
                        timelineEventMapper.map(it).takeIf { te ->
                            te.root.isImageMessage() || te.root.isVideoMessage() || te.root.isSticker() || te.root.isGalleryMessage()
                        }
                    }
                    .filterNot { isAcceptedEdition(it) }

    // An edit of a media event is itself a full media event, so it would otherwise appear as a second
    // copy of the media in the viewer. Skip replaces that were folded into their target; ones that were
    // rejected (never aggregated) fall through and remain visible as media of their own.
    private fun isAcceptedEdition(event: TimelineEvent): Boolean {
        val relation = event.root.getRelationContent()?.takeIf { it.type == RelationType.REPLACE } ?: return false
        val targetId = relation.eventId ?: return false
        val editions = stores.annotations.get(targetId)?.editSummary?.editions ?: return false
        return editions.any { it.eventId == event.eventId }
    }

    fun getTimelineEventsRelatedTo(roomId: String, eventType: String, eventId: String): List<TimelineEvent> =
            stores.timelineEvent.getByRoom(roomId)
                    .sortedBy { it.root?.originServerTs ?: 0 }
                    .distinctBy { it.eventId }
                    .mapNotNull {
                        timelineEventMapper.map(it).takeIf { te ->
                            val isEventRelatedTo = te.root.getRelationContent()?.takeIf { rc -> rc.type == eventType && rc.eventId == eventId } != null
                            val isContentRelatedTo = te.root.getClearContent()?.toModel<MessageContent>()
                                    ?.relatesTo?.takeIf { rt -> rt.type == eventType && rt.eventId == eventId } != null
                            isEventRelatedTo || isContentRelatedTo
                        }
                    }
}
