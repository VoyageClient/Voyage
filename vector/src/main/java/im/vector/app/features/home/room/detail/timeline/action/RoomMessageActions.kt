/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.action

import android.net.Uri
import androidx.core.net.toUri
import im.vector.app.features.home.room.detail.location.RedactLiveLocationShareEventUseCase
import im.vector.app.features.reactions.data.RecentEmojiDataSource
import im.vector.app.features.redaction.preservation.RedactedContentRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.matrix.android.sdk.api.MatrixUrls.isMxcUrl
import org.matrix.android.sdk.api.extensions.tryOrNull
import org.matrix.android.sdk.api.query.QueryStringValue
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.events.model.Event
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.events.model.isAttachmentMessage
import org.matrix.android.sdk.api.session.events.model.isGalleryMessage
import org.matrix.android.sdk.api.session.events.model.isLiveLocation
import org.matrix.android.sdk.api.session.events.model.isSticker
import org.matrix.android.sdk.api.session.events.model.isTextLikeMessage
import org.matrix.android.sdk.api.session.events.model.toContent
import org.matrix.android.sdk.api.session.events.model.toModel
import org.matrix.android.sdk.api.session.room.Room
import org.matrix.android.sdk.api.session.room.getTimelineEvent
import org.matrix.android.sdk.api.session.room.model.EventAnnotationsSummary
import org.matrix.android.sdk.api.session.room.model.Membership
import org.matrix.android.sdk.api.session.room.model.RoomPinnedEventsContent
import org.matrix.android.sdk.api.session.room.model.message.MessageContent
import org.matrix.android.sdk.api.session.room.model.message.MessageWithAttachmentContent
import org.matrix.android.sdk.api.session.room.model.message.getFileUrl
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import javax.inject.Inject

class RoomMessageActions @Inject constructor(
        private val session: Session,
        private val recentEmojiDataSource: RecentEmojiDataSource,
        private val redactLiveLocationShareEventUseCase: RedactLiveLocationShareEventUseCase,
        private val redactedContentRepository: RedactedContentRepository,
) {
    fun canReact(room: Room): Boolean =
            room.roomSummary()?.membership == Membership.JOIN &&
                    room.stateService().getRoomPowerLevels().isUserAllowedToSend(session.myUserId, false, EventType.REACTION)

    fun addReaction(room: Room, eventId: String, reaction: String) {
        if (!canReact(room)) return
        room.relationService().sendReaction(eventId, reaction)
        recentEmojiDataSource.recordEmojiUse(listOf(reaction))
    }

    fun redact(
            room: Room,
            event: Event,
            annotations: EventAnnotationsSummary?,
            reason: String?,
            scope: CoroutineScope,
            revokePermission: (Uri) -> Unit,
    ) {
        val eventId = event.eventId ?: return
        if (event.isLiveLocation()) {
            scope.launch { redactLiveLocationShareEventUseCase.execute(event, room, reason) }
            return
        }
        if (event.sendState.isSending()) unsentAttachmentUri(event)?.let(revokePermission)
        discardPreservedContentIfNeverUploaded(room, event, eventId)
        room.sendService().redactEvent(event, reason)
        redactAssociatedEdits(room, eventId, annotations, reason, scope)
        redactAssociatedReactions(room, eventId, annotations, reason, scope)
    }

    fun removeFailedEcho(room: Room, event: TimelineEvent, revokePermission: (Uri) -> Unit) {
        if (!event.root.sendState.hasFailed()) return
        room.sendService().cancelSend(event.eventId)
        unsentAttachmentUri(event.root)?.let(revokePermission)
    }

    fun resend(room: Room, event: TimelineEvent) {
        if (!event.root.sendState.hasFailed()) return
        when {
            event.root.isTextLikeMessage() -> room.sendService().resendTextMessage(event)
            event.root.isAttachmentMessage() || event.root.isGalleryMessage() || event.root.isSticker() ->
                room.sendService().resendMediaMessage(event)
        }
    }

    suspend fun pin(room: Room, eventId: String, pin: Boolean) {
        val current = room.stateService()
                .getStateEvent(EventType.STATE_ROOM_PINNED_EVENT, QueryStringValue.IsEmpty)
                ?.content
                .toModel<RoomPinnedEventsContent>()
                ?.pinned
                .orEmpty()
        val updated = when {
            !pin -> current - eventId
            eventId in current -> current
            else -> current + eventId
        }
        if (updated != current) {
            room.stateService().sendStateEvent(
                    eventType = EventType.STATE_ROOM_PINNED_EVENT,
                    stateKey = "",
                    body = RoomPinnedEventsContent(pinned = updated).toContent(),
            )
        }
    }

    private fun unsentAttachmentUri(event: Event): Uri? {
        val content = event.getClearContent()?.toModel<MessageContent>() as? MessageWithAttachmentContent
        return content?.getFileUrl()?.takeUnless { it.isMxcUrl() }?.toUri()
    }

    // A preserved copy of an unfinished upload would reveal an attachment the server never received.
    private fun discardPreservedContentIfNeverUploaded(room: Room, event: Event, eventId: String) {
        val messageContent = event.getClearContent()?.toModel<MessageContent>() as? MessageWithAttachmentContent ?: return
        val url = messageContent.getFileUrl() ?: return
        val neverUploaded = !url.isMxcUrl() || session.fileService().isUploadPending(url)
        if (neverUploaded) {
            redactedContentRepository.markNeverUploaded(
                    roomId = room.roomId,
                    eventId = eventId,
                    clearType = event.getClearType(),
                    senderId = event.senderId,
                    originServerTs = event.originServerTs,
            )
        }
    }

    // Edits can resurface on re-aggregation if the original is the only event redacted.
    private fun redactAssociatedEdits(
            room: Room,
            eventId: String,
            annotations: EventAnnotationsSummary?,
            reason: String?,
            scope: CoroutineScope,
    ) {
        val redacted = HashSet<String>()
        annotations?.editSummary?.sourceEvents?.forEach { editEventId ->
            room.getTimelineEvent(editEventId)?.let {
                room.sendService().redactEvent(it.root, reason)
                redacted.add(editEventId)
            }
        }
        scope.launch {
            val history = tryOrNull { room.relationService().fetchEditHistory(eventId) }.orEmpty()
            history.forEach { editEvent ->
                val editEventId = editEvent.eventId ?: return@forEach
                if (editEventId != eventId && redacted.add(editEventId)) {
                    room.sendService().redactEvent(editEvent, reason)
                }
            }
        }
    }

    // The server can have reactions that this device never synced.
    private fun redactAssociatedReactions(
            room: Room,
            eventId: String,
            annotations: EventAnnotationsSummary?,
            reason: String?,
            scope: CoroutineScope,
    ) {
        scope.launch {
            val myUserId = session.myUserId
            val canRedactOthers = tryOrNull { room.stateService().getRoomPowerLevels().isUserAbleToRedact(myUserId) } ?: false
            val redacted = HashSet<String>()
            fun redactReaction(reactionEvent: Event) {
                val reactionEventId = reactionEvent.eventId ?: return
                if (reactionEvent.senderId != myUserId && !canRedactOthers) return
                if (redacted.add(reactionEventId)) room.sendService().redactEvent(reactionEvent, reason)
            }
            annotations?.reactionsSummary?.flatMap { it.sourceEvents }?.forEach { reactionEventId ->
                room.getTimelineEvent(reactionEventId)?.let { redactReaction(it.root) }
            }
            tryOrNull { room.relationService().fetchReactions(eventId) }.orEmpty().forEach { redactReaction(it) }
        }
    }
}
