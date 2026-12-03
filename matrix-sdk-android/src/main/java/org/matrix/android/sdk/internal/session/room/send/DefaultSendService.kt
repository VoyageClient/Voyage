/*
 * Copyright 2020 The Matrix.org Foundation C.I.C.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.matrix.android.sdk.internal.session.room.send

import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import kotlinx.coroutines.launch
import org.matrix.android.sdk.api.MatrixUrls.isMxcUrl
import org.matrix.android.sdk.api.extensions.tryOrNull
import org.matrix.android.sdk.api.session.content.ContentAttachmentData
import org.matrix.android.sdk.api.session.content.UploadCompressionMedia
import org.matrix.android.sdk.api.session.events.model.Content
import org.matrix.android.sdk.api.session.events.model.Event
import org.matrix.android.sdk.api.session.events.model.LocalEcho
import org.matrix.android.sdk.api.session.events.model.RelationType
import org.matrix.android.sdk.api.session.events.model.UnsignedData
import org.matrix.android.sdk.api.session.events.model.getMsgType
import org.matrix.android.sdk.api.session.events.model.isAttachmentMessage
import org.matrix.android.sdk.api.session.events.model.isSticker
import org.matrix.android.sdk.api.session.events.model.isTextLikeMessage
import org.matrix.android.sdk.api.session.events.model.toModel
import org.matrix.android.sdk.api.session.room.model.message.MessageAudioContent
import org.matrix.android.sdk.api.session.room.model.message.MessageContent
import org.matrix.android.sdk.api.session.room.model.message.MessageFileContent
import org.matrix.android.sdk.api.session.room.model.message.MessageGalleryContent
import org.matrix.android.sdk.api.session.room.model.message.MessageImageContent
import org.matrix.android.sdk.api.session.room.model.message.MessageType
import org.matrix.android.sdk.api.session.room.model.message.MessageVideoContent
import org.matrix.android.sdk.api.session.room.model.message.MessageWithAttachmentContent
import org.matrix.android.sdk.api.session.room.model.message.PollType
import org.matrix.android.sdk.api.session.room.model.message.getFileName
import org.matrix.android.sdk.api.session.room.model.message.getFileUrl
import org.matrix.android.sdk.api.session.room.model.relation.RelationDefaultContent
import org.matrix.android.sdk.api.session.room.model.relation.ReplyToContent
import org.matrix.android.sdk.api.session.room.send.SendService
import org.matrix.android.sdk.api.session.room.send.SendState
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import org.matrix.android.sdk.api.settings.LightweightSettingsStorage
import org.matrix.android.sdk.api.util.Cancelable
import org.matrix.android.sdk.api.util.CancelableBag
import org.matrix.android.sdk.api.util.JsonDict
import org.matrix.android.sdk.api.util.MimeTypes
import org.matrix.android.sdk.api.util.NoOpCancellable
import org.matrix.android.sdk.api.util.TextContent
import org.matrix.android.sdk.internal.crypto.store.IMXCommonCryptoStore
import org.matrix.android.sdk.internal.crypto.tasks.SendEventTask
import org.matrix.android.sdk.internal.di.SessionId
import org.matrix.android.sdk.internal.di.UserId
import org.matrix.android.sdk.internal.platform.BackgroundQueuePolicy
import org.matrix.android.sdk.internal.platform.BackgroundTaskRequest
import org.matrix.android.sdk.internal.platform.BackgroundTaskScheduler
import org.matrix.android.sdk.internal.platform.BackgroundTaskType
import org.matrix.android.sdk.internal.platform.backgroundTask
import org.matrix.android.sdk.internal.session.content.DefaultContentUploadStateTracker
import org.matrix.android.sdk.internal.session.content.FailedMediaUploadRecovery
import org.matrix.android.sdk.internal.session.content.PendingMediaUploadRegistry
import org.matrix.android.sdk.internal.session.content.UploadContentWorkerParams
import org.matrix.android.sdk.internal.session.content.forImageUploadPreview
import org.matrix.android.sdk.internal.session.media.LinkPreviewPrefetcher
import org.matrix.android.sdk.internal.session.room.send.queue.EventSenderProcessor
import org.matrix.android.sdk.internal.task.TaskExecutor

private const val UPLOAD_WORK = "UPLOAD_WORK"

// How long a bulk resend waits on one message before giving up on the rest of the batch.
private const val RESEND_OUTCOME_TIMEOUT_MS = 2 * 60 * 1000L

/**
 * Tag shared by every background task belonging to one attachment send, so cancelling the send stops
 * both the upload chain and any deferred byte upload it queued.
 */
internal fun uploadWorkTag(eventId: String): String = "upload_${eventId}"

/** Distinct per send, so one attachment's uploads never queue behind — or are cancelled with — another's. */
private fun uploadWorkName(localEchoes: List<Event>): String =
        "${UPLOAD_WORK}_${localEchoes.firstOrNull()?.eventId.orEmpty()}"

internal class DefaultSendService @AssistedInject constructor(
        @Assisted private val roomId: String,
        private val backgroundTaskScheduler: BackgroundTaskScheduler,
        @SessionId private val sessionId: String,
        @UserId private val userId: String,
        private val localEchoEventFactory: LocalEchoEventFactory,
        private val cryptoStore: IMXCommonCryptoStore,
        private val taskExecutor: TaskExecutor,
        private val localEchoRepository: LocalEchoRepository,
        private val sendOutcomeTracker: SendOutcomeTracker,
        private val eventSenderProcessor: EventSenderProcessor,
        private val cancelSendTracker: CancelSendTracker,
        private val skipCompressionTracker: SkipCompressionTracker,
        private val pendingMediaUploadRegistry: PendingMediaUploadRegistry,
        private val linkPreviewPrefetcher: LinkPreviewPrefetcher,
        private val mediaSendOrder: MediaSendOrder,
        private val sendEventTask: SendEventTask,
        private val failedMediaUploadRecovery: FailedMediaUploadRecovery,
        private val contentUploadStateTracker: DefaultContentUploadStateTracker,
        private val lightweightSettingsStorage: LightweightSettingsStorage,
) : SendService {

    // The file is not sniffed yet, so only the declared type tells an animation from a still here.
    private fun ContentAttachmentData.forUploadPreview(compressBeforeSending: Boolean): ContentAttachmentData {
        val kind = if (getSafeMimeType() == MimeTypes.Gif) UploadCompressionMedia.ANIMATION else UploadCompressionMedia.PHOTO
        return forImageUploadPreview(compressBeforeSending, lightweightSettingsStorage.compressionMinimumBytes(kind))
    }

    @AssistedFactory
    interface Factory {
        fun create(roomId: String): DefaultSendService
    }

    override fun sendEvent(eventType: String, content: JsonDict?, verbatim: Boolean): Cancelable {
        return localEchoEventFactory.createEvent(roomId, eventType, content, verbatim = verbatim)
                .also { createLocalEcho(it) }
                .let { eventSenderProcessor.postEvent(it, cryptoStore.roomWasOnceEncrypted(roomId), bundleUrlPreviews = false) }
    }

    override suspend fun sendEventNow(eventType: String, content: Content, txnId: String): String {
        val event = localEchoEventFactory.createEvent(roomId, eventType, content)
                .copy(eventId = txnId, unsignedData = UnsignedData(age = null, transactionId = txnId))
        val remoteId = sendEventTask.execute(SendEventTask.Params(event, cryptoStore.roomWasOnceEncrypted(roomId)))
        // Shown once the server has it, not when sync returns a run of these several at a time. The send task
        // has already mapped the remote id, so an echo whose remote copy has synced is skipped, not duplicated.
        localEchoRepository.createLocalEcho(event, SendState.SENT)
        return remoteId
    }

    override fun prefetchLinkPreviews(text: CharSequence) {
        taskExecutor.executorScope.launch {
            tryOrNull("Failed to prefetch the link previews of $roomId") {
                linkPreviewPrefetcher.prefetch(roomId, text, encrypt = cryptoStore.roomWasOnceEncrypted(roomId))
            }
        }
    }

    override fun sendTextMessage(text: CharSequence, msgType: String, autoMarkdown: Boolean, additionalContent: Content?): Cancelable {
        return localEchoEventFactory.createTextEvent(roomId, msgType, text, autoMarkdown, additionalContent)
                .also { createLocalEcho(it) }
                .let { sendEvent(it) }
    }

    override fun computeFormattedHtml(text: CharSequence, autoMarkdown: Boolean): String? {
        return localEchoEventFactory.computeFormattedHtml(text, autoMarkdown)
    }

    override fun sendFormattedTextMessage(text: CharSequence, formattedText: String, msgType: String, additionalContent: Content?): Cancelable {
        return localEchoEventFactory
                .createFormattedTextEvent(roomId, TextContent(text.toString(), formattedText), msgType, additionalContent, mentionSource = text)
                .also { createLocalEcho(it) }
                .let { sendEvent(it) }
    }

    override fun sendPoll(pollType: PollType, question: String, options: List<String>, additionalContent: Content?): Cancelable {
        return localEchoEventFactory.createPollEvent(roomId, pollType, question, options, additionalContent)
                .also { createLocalEcho(it) }
                .let { sendEvent(it) }
    }

    override fun voteToPoll(pollEventId: String, answerId: String, additionalContent: Content?): Cancelable {
        return localEchoEventFactory.createPollReplyEvent(roomId, pollEventId, answerId, additionalContent)
                .also { createLocalEcho(it) }
                .let { sendEvent(it) }
    }

    override fun withdrawPollVote(pollEventId: String): Cancelable {
        val cancelables = CancelableBag()
        // Redact older votes first, otherwise removing the latest vote restores an earlier choice.
        localEchoRepository.getPollVoteEvents(roomId, pollEventId, userId).forEach { vote ->
            val remoteId = vote.eventId?.let { localEchoRepository.getRemoteEchoId(it) }
            val target = if (remoteId != null) vote.copy(eventId = remoteId) else vote
            cancelables.add(redactEvent(target, reason = null))
        }
        return cancelables
    }

    override fun endPoll(pollEventId: String, additionalContent: Content?): Cancelable {
        return localEchoEventFactory.createEndPollEvent(roomId, pollEventId, additionalContent)
                .also { createLocalEcho(it) }
                .let { sendEvent(it) }
    }

    override fun redactEvent(event: Event, reason: String?, withRelTypes: List<String>?, additionalContent: Content?): Cancelable {
        val targetId = event.eventId!!
        if (LocalEcho.isLocalEchoId(targetId) && localEchoRepository.getRemoteEchoId(targetId) == null) {
            // Never dispatched: redacting it means cancelling it — kill the send/upload and drop the
            // echo now instead of leaving the redaction queued behind a possibly minutes-long upload.
            cancelSend(targetId)
            return NoOpCancellable
        }
        val localEchoId = targetId.takeIf { LocalEcho.isLocalEchoId(it) }
                ?: event.unsignedData?.transactionId?.takeIf { LocalEcho.isLocalEchoId(it) }
        if (localEchoId != null) {
            // The event itself is out, but its media may still be uploading (MSC2246) — the redaction
            // makes those bytes pointless, so tear the upload down rather than let it finish. The
            // tracker mark is what makes the workers treat the stop as a user cancel, not a system
            // stop to retry.
            cancelSendTracker.markLocalEchoForCancel(localEchoId, roomId)
            backgroundTaskScheduler.cancelAllByTag(uploadWorkTag(localEchoId))
            pendingMediaUploadRegistry.discardForEvent(localEchoId)
        }
        val redactionEcho = localEchoEventFactory.createRedactEvent(roomId, targetId, reason, withRelTypes, additionalContent)
                .also { createLocalEcho(it) }
        return eventSenderProcessor.postRedaction(redactionEcho, reason, withRelTypes)
    }

    override fun resendTextMessage(localEcho: TimelineEvent): Cancelable {
        if (localEcho.root.isTextLikeMessage() && localEcho.root.sendState.hasFailed()) {
            localEchoRepository.updateSendState(localEcho.eventId, roomId, SendState.UNSENT)
            return sendEvent(localEcho.root)
        }
        return NoOpCancellable
    }

    override fun resendMediaMessage(localEcho: TimelineEvent): Cancelable {
        if (!localEcho.root.sendState.hasFailed()) return NoOpCancellable
        // Stickers reference media that is already uploaded.
        if (localEcho.root.isSticker()) {
            localEchoRepository.updateSendState(localEcho.eventId, roomId, SendState.UNSENT)
            return sendEvent(localEcho.root)
        }
        val clearContent = localEcho.root.getClearContent()
        (clearContent?.toModel<MessageContent>() as? MessageGalleryContent)?.let { gallery ->
            return resendGallery(localEcho.root, gallery)
        }
        val messageContent = clearContent?.toModel<MessageContent>() as? MessageWithAttachmentContent ?: return NoOpCancellable

        val url = messageContent.getFileUrl() ?: return NoOpCancellable
        if (url.isMxcUrl()) {
            // We need to resend only the message as the attachment is ok
            localEchoRepository.updateSendState(localEcho.eventId, roomId, SendState.UNSENT)
            return sendEvent(localEcho.root)
        }

        // we need to resend the media
        val attachmentData = messageContent.toResendAttachment() ?: return NoOpCancellable
        localEchoRepository.updateSendState(localEcho.eventId, roomId, SendState.UNSENT)
        contentUploadStateTracker.reset(localEcho.eventId)
        return internalSendMedia(listOf(localEcho.root), attachmentData, compressBeforeSending = !failedMediaUploadRecovery.isPreserved(url))
    }

    /** Uploads again only the items that never reached the server, into the same gallery echo. */
    private fun resendGallery(echo: Event, gallery: MessageGalleryContent): Cancelable {
        val items = gallery.galleryItems()
        if (items.isEmpty()) return NoOpCancellable
        val eventId = echo.eventId ?: return NoOpCancellable
        val uploads = items.withIndex()
                .filter { it.value.getFileUrl()?.isMxcUrl() != true }
                .map { (index, item) -> index to (item.toResendAttachment() ?: return NoOpCancellable) }
        localEchoRepository.updateSendState(eventId, roomId, SendState.UNSENT)
        if (uploads.isEmpty()) return sendEvent(echo)

        val localEchoIds = listOf(LocalEchoIdentifiers(roomId, eventId))
        val isRoomEncrypted = cryptoStore.roomWasOnceEncrypted(roomId)
        val uploading = uploads.toMap()
        val itemSizes = items.indices.map { uploading[it]?.size ?: 0L }
        contentUploadStateTracker.reset(eventId)
        // The progress overlay comes down once every item has settled, and the kept ones already have.
        items.indices.filterNot { it in uploading }.forEach { contentUploadStateTracker.setGalleryItemSettled(eventId, it, itemSizes) }
        val sendAfterEventIds = mediaSendOrder.enqueue(localEchoIds)
        val tasks = uploads.map { (index, attachment) ->
            backgroundTask(
                    type = BackgroundTaskType.UPLOAD_CONTENT,
                    params = UploadContentWorkerParams(
                            sessionId = sessionId,
                            localEchoIds = localEchoIds,
                            attachment = attachment,
                            isEncrypted = isRoomEncrypted,
                            compressBeforeSending = !failedMediaUploadRecovery.isPreserved(attachment.queryUri),
                            galleryItemIndex = index,
                            galleryItemSizes = itemSizes,
                            sendAfterEventIds = sendAfterEventIds,
                    ),
                    matrixConstraints = true,
                    isolateInput = true,
                    extraTags = listOf(uploadWorkTag(eventId)),
            )
        }
        return backgroundTaskScheduler.enqueueUniqueParallelChain(
                buildWorkName(uploadWorkName(listOf(echo))),
                BackgroundQueuePolicy.APPEND_OR_REPLACE,
                tasks,
                createMultipleEventDispatcherWork(isRoomEncrypted),
        )
    }

    private fun MessageWithAttachmentContent.toResendAttachment(): ContentAttachmentData? = when (this) {
        is MessageImageContent -> {
            val info = info!!
            ContentAttachmentData(
                    size = info.size,
                    mimeType = mimeType,
                    width = info.width.toLong(),
                    height = info.height.toLong(),
                    name = body,
                    queryUri = url.orEmpty(),
                    type = ContentAttachmentData.Type.IMAGE
            )
        }
        is MessageVideoContent -> ContentAttachmentData(
                size = videoInfo?.size ?: 0L,
                mimeType = mimeType,
                width = videoInfo?.width?.toLong(),
                height = videoInfo?.height?.toLong(),
                duration = videoInfo?.duration?.toLong(),
                name = body,
                queryUri = url.orEmpty(),
                type = ContentAttachmentData.Type.VIDEO
        )
        is MessageFileContent -> ContentAttachmentData(
                size = info!!.size,
                mimeType = mimeType,
                name = getFileName(),
                queryUri = url.orEmpty(),
                type = ContentAttachmentData.Type.FILE
        )
        is MessageAudioContent -> ContentAttachmentData(
                size = audioInfo?.size ?: 0,
                duration = audioInfo?.duration?.toLong() ?: 0L,
                mimeType = mimeType,
                name = body,
                queryUri = url.orEmpty(),
                type = ContentAttachmentData.Type.AUDIO,
                waveform = audioWaveformInfo?.waveform?.filterNotNull()
        )
        else -> null
    }

    override fun deleteFailedEcho(localEcho: TimelineEvent) {
        failedMediaUploadRecovery.discardPreservedIn(localEcho.root.getClearContent())
        taskExecutor.executorScope.launch {
            localEchoRepository.deleteFailedEcho(roomId, localEcho)
        }
    }

    override fun cancelSend(eventId: String) {
        cancelSendTracker.markLocalEchoForCancel(eventId, roomId)
        // This is maybe the current task, so cancel it too
        eventSenderProcessor.cancel(eventId, roomId)
        // CancelSendTracker is in-memory only; the background upload chain is persistent, so without
        // this cancel a stuck upload would survive restarts and block every subsequent send.
        backgroundTaskScheduler.cancelAllByTag(uploadWorkTag(eventId))
        mediaSendOrder.markDispatched(listOf(eventId))
        // That tag also covers any deferred byte upload, which is torn down before it can
        // release the bytes it was holding.
        pendingMediaUploadRegistry.discardForEvent(eventId)
        taskExecutor.executorScope.launch {
            failedMediaUploadRecovery.discardPreservedIn(localEchoRepository.getUpToDateEcho(eventId)?.getClearContent())
            localEchoRepository.deleteFailedEcho(roomId, eventId)
        }
        skipCompressionTracker.clear(listOf(eventId))
    }

    override fun skipCompression(eventId: String) {
        skipCompressionTracker.request(eventId)
    }

    override fun resendAllFailedMessages() {
        if (!sendOutcomeTracker.startResendBatch(roomId)) return
        taskExecutor.executorScope.launch {
            try {
                // Posting the whole batch at once lets a later message land while an earlier one is still
                // retrying, reordering the room — so send one at a time and stop at the first failure.
                val eventsToResend = localEchoRepository.getAllFailedEventsToResend(roomId)
                        .sortedBy { it.root.originServerTs ?: 0L }
                for (event in eventsToResend) {
                    val isTextLike = event.root.isTextLikeMessage()
                    if (!isTextLike && !event.root.isAttachmentMessage() && !event.root.isSticker() &&
                            !MessageType.isGalleryMsgType(event.root.getMsgType())) continue
                    sendOutcomeTracker.track(event.eventId)
                    val posted = if (isTextLike) resendTextMessage(event) else resendMediaMessage(event)
                    if (posted === NoOpCancellable) {
                        sendOutcomeTracker.untrack(event.eventId)
                        continue
                    }
                    // Failed, cancelled or still pending: the rest stay failed for the user to retry later.
                    if (sendOutcomeTracker.await(event.eventId, RESEND_OUTCOME_TIMEOUT_MS)?.isSent() != true) break
                }
            } finally {
                sendOutcomeTracker.endResendBatch(roomId)
            }
        }
    }

    override fun cancelAllFailedMessages() {
        taskExecutor.executorScope.launch {
            // Not getAllFailedEventsToResend: that filters to resendable message echoes, which drops
            // redaction echoes and leaves them stuck UNDELIVERED (red room warning, only cleared by cache wipe).
            localEchoRepository.getAllEventsWithStates(roomId, SendState.HAS_FAILED_STATES).forEach { event ->
                cancelSend(event.eventId)
            }
        }
    }

    override fun sendMedias(
            attachments: List<ContentAttachmentData>,
            compressBeforeSending: Boolean,
            roomIds: Set<String>,
            rootThreadEventId: String?,
            additionalContent: Content?,
            replyToEvent: TimelineEvent?,
            captionText: CharSequence?,
            captionFormattedText: String?,
            autoMarkdown: Boolean,
    ): Cancelable {
        return attachments.mapIndexedTo(CancelableBag()) { index, attachment ->
            sendMedia(
                    attachment = attachment,
                    compressBeforeSending = compressBeforeSending,
                    roomIds = roomIds,
                    rootThreadEventId = rootThreadEventId,
                    // The reply target attaches to the first event, the caption to the last so it
                    // reads below the whole batch; the rest are standalone.
                    replyToEvent = if (index == 0) replyToEvent else null,
                    captionText = if (index == attachments.lastIndex) captionText else null,
                    captionFormattedText = if (index == attachments.lastIndex) captionFormattedText else null,
                    autoMarkdown = autoMarkdown,
            )
        }
    }

    override fun sendGallery(
            attachments: List<ContentAttachmentData>,
            compressBeforeSending: Boolean,
            roomIds: Set<String>,
            rootThreadEventId: String?,
            additionalContent: Content?,
            replyToEvent: TimelineEvent?,
            captionText: CharSequence?,
            captionFormattedText: String?,
            autoMarkdown: Boolean,
    ): Cancelable {
        if (attachments.isEmpty()) return NoOpCancellable
        val rootThreadId = if (roomIds.isNotEmpty()) null else rootThreadEventId
        val allRoomIds = (roomIds + roomId).toList()
        val replyToEventId = replyToEvent?.root?.eventId
        val effectiveRelatesTo = when {
            replyToEventId != null -> if (rootThreadId != null) {
                RelationDefaultContent(
                        type = RelationType.THREAD,
                        eventId = rootThreadId,
                        isFallingBack = false,
                        inReplyTo = ReplyToContent(eventId = replyToEventId),
                )
            } else {
                RelationDefaultContent(null, null, ReplyToContent(eventId = replyToEventId))
            }
            else -> null
        }
        val rootThreadForFactory = if (effectiveRelatesTo != null) null else rootThreadId
        val mentions = IntentionalMentions.build(
                body = captionText,
                literalMentions = localEchoEventFactory.literalMentions(captionText),
                formattedBody = captionFormattedText,
                extraUserIds = listOfNotNull(replyToEvent?.root?.senderId),
                selfUserId = userId,
        )
        val allLocalEchoes = allRoomIds.map {
            localEchoEventFactory.createGalleryEvent(
                    roomId = it,
                    attachments = attachments.map { attachment -> attachment.forUploadPreview(compressBeforeSending) },
                    rootThreadEventId = rootThreadForFactory,
                    relatesTo = effectiveRelatesTo,
                    additionalContent = additionalContent,
                    captionText = captionText,
                    captionFormattedText = captionFormattedText,
                    autoMarkdown = autoMarkdown,
                    mentions = mentions,
            ).also { event ->
                createLocalEcho(event)
            }
        }
        val cancelableBag = CancelableBag()
        val sendAfterEventIds = mediaSendOrder.enqueue(allLocalEchoes.map { LocalEchoIdentifiers(it.roomId!!, it.eventId!!) })
        allLocalEchoes.groupBy { cryptoStore.roomWasOnceEncrypted(it.roomId!!) }.forEach { (isRoomEncrypted, localEchoes) ->
            val localEchoIds = localEchoes.map { LocalEchoIdentifiers(it.roomId!!, it.eventId!!) }
            val itemSizes = attachments.map { it.size }
            // One upload work per item, each patching its slot of the shared echo, all in one parallel
            // stage: chaining them instead made every item wait out the previous one's compression, which
            // is the slow half of the work and needs no ordering. The dispatcher that sends the event
            // still runs only once they have all finished.
            val uploads = attachments.mapIndexed { index, attachment ->
                val params = UploadContentWorkerParams(
                        sessionId = sessionId,
                        localEchoIds = localEchoIds,
                        attachment = attachment,
                        isEncrypted = isRoomEncrypted,
                        compressBeforeSending = compressBeforeSending,
                        galleryItemIndex = index,
                        galleryItemSizes = itemSizes,
                        sendAfterEventIds = sendAfterEventIds,
                )
                backgroundTask(
                        type = BackgroundTaskType.UPLOAD_CONTENT,
                        params = params,
                        matrixConstraints = true,
                        isolateInput = true,
                        extraTags = localEchoIds.map { uploadWorkTag(it.eventId) },
                )
            }
            cancelableBag.add(
                    backgroundTaskScheduler.enqueueUniqueParallelChain(
                            buildWorkName(uploadWorkName(localEchoes)),
                            BackgroundQueuePolicy.APPEND_OR_REPLACE,
                            uploads,
                            createMultipleEventDispatcherWork(isRoomEncrypted),
                    )
            )
        }
        return cancelableBag
    }

    override fun sendMedia(
            attachment: ContentAttachmentData,
            compressBeforeSending: Boolean,
            roomIds: Set<String>,
            rootThreadEventId: String?,
            relatesTo: RelationDefaultContent?,
            additionalContent: Content?,
            replyToEvent: TimelineEvent?,
            captionText: CharSequence?,
            captionFormattedText: String?,
            autoMarkdown: Boolean,
    ): Cancelable {
        // Ensure that the event will not be send in a thread if we are a different flow.
        // Like sending files to multiple rooms
        val rootThreadId = if (roomIds.isNotEmpty()) null else rootThreadEventId

        // Create an event with the media file path
        // Ensure current roomId is included in the set
        val allRoomIds = (roomIds + roomId).toList()

        val replyToEventId = replyToEvent?.root?.eventId
        val effectiveRelatesTo = when {
            relatesTo != null -> relatesTo
            replyToEventId != null -> if (rootThreadId != null) {
                RelationDefaultContent(
                        type = RelationType.THREAD,
                        eventId = rootThreadId,
                        isFallingBack = false,
                        inReplyTo = ReplyToContent(eventId = replyToEventId),
                )
            } else {
                RelationDefaultContent(null, null, ReplyToContent(eventId = replyToEventId))
            }
            else -> null
        }
        val rootThreadForFactory = if (effectiveRelatesTo != null) null else rootThreadId
        val mentions = IntentionalMentions.build(
                body = captionText,
                literalMentions = localEchoEventFactory.literalMentions(captionText),
                formattedBody = captionFormattedText,
                extraUserIds = listOfNotNull(replyToEvent?.root?.senderId),
                selfUserId = userId,
        )

        // Create local echo for each room
        val allLocalEchoes = allRoomIds.map {
            localEchoEventFactory.createMediaEvent(
                    roomId = it,
                    attachment = attachment.forUploadPreview(compressBeforeSending),
                    rootThreadEventId = rootThreadForFactory,
                    relatesTo = effectiveRelatesTo,
                    additionalContent = additionalContent,
                    captionText = captionText,
                    captionFormattedText = captionFormattedText,
                    autoMarkdown = autoMarkdown,
                    mentions = mentions,
            ).also { event ->
                createLocalEcho(event)
            }
        }
        return internalSendMedia(allLocalEchoes, attachment, compressBeforeSending)
    }

    override fun sendMediaEdit(
            targetEvent: TimelineEvent,
            attachment: ContentAttachmentData,
            compressBeforeSending: Boolean,
            captionText: CharSequence?,
            captionFormattedText: String?,
            autoMarkdown: Boolean,
            additionalContent: Content?,
    ): Cancelable {
        val mentions = IntentionalMentions.build(
                body = captionText,
                literalMentions = localEchoEventFactory.literalMentions(captionText),
                formattedBody = captionFormattedText,
                selfUserId = userId,
        )
        val localEcho = localEchoEventFactory.createMediaReplaceEvent(
                roomId = roomId,
                targetEvent = targetEvent,
                attachment = attachment.forUploadPreview(compressBeforeSending),
                captionText = captionText,
                captionFormattedText = captionFormattedText,
                autoMarkdown = autoMarkdown,
                mentions = mentions,
                additionalContent = additionalContent,
        ).also { createLocalEcho(it) }
        return internalSendMedia(listOf(localEcho), attachment, compressBeforeSending)
    }

    /**
     * We use the roomId of the local echo event.
     */
    private fun internalSendMedia(allLocalEchoes: List<Event>, attachment: ContentAttachmentData, compressBeforeSending: Boolean): Cancelable {
        val cancelableBag = CancelableBag()
        val sendAfterEventIds = mediaSendOrder.enqueue(allLocalEchoes.map { LocalEchoIdentifiers(it.roomId!!, it.eventId!!) })

        allLocalEchoes.groupBy { cryptoStore.roomWasOnceEncrypted(it.roomId!!) }
                .apply {
                    keys.forEach { isRoomEncrypted ->
                        // Should never be empty
                        val localEchoes = get(isRoomEncrypted).orEmpty()
                        val uploadWork = createUploadMediaWork(localEchoes, attachment, isRoomEncrypted, compressBeforeSending, sendAfterEventIds)

                        val dispatcherWork = createMultipleEventDispatcherWork(isRoomEncrypted)

                        // A queue name per send, not one per room: sharing it made every attachment wait
                        // out the previous one's compression, and cancelling the one that was compressing
                        // left the rest of the chain blocked behind it with no echo ever settling.
                        val handle = backgroundTaskScheduler.enqueueUniqueChain(
                                buildWorkName(uploadWorkName(localEchoes)),
                                BackgroundQueuePolicy.APPEND_OR_REPLACE,
                                uploadWork,
                                dispatcherWork,
                        )
                        cancelableBag.add(handle)
                    }
                }

        return cancelableBag
    }

    private fun sendEvent(event: Event): Cancelable {
        return eventSenderProcessor.postEvent(event)
    }

    private fun createLocalEcho(event: Event) {
        localEchoEventFactory.createLocalEcho(event)
    }

    private fun buildWorkName(identifier: String): String {
        return "${roomId}_$identifier"
    }

    private fun createUploadMediaWork(
            allLocalEchos: List<Event>,
            attachment: ContentAttachmentData,
            isRoomEncrypted: Boolean,
            compressBeforeSending: Boolean,
            sendAfterEventIds: List<String>,
    ): BackgroundTaskRequest<UploadContentWorkerParams> {
        val localEchoIds = allLocalEchos.map {
            LocalEchoIdentifiers(it.roomId!!, it.eventId!!)
        }
        val uploadMediaWorkerParams = UploadContentWorkerParams(
                sessionId = sessionId,
                localEchoIds = localEchoIds,
                attachment = attachment,
                isEncrypted = isRoomEncrypted,
                compressBeforeSending = compressBeforeSending,
                sendAfterEventIds = sendAfterEventIds,
        )
        return backgroundTask(
                type = BackgroundTaskType.UPLOAD_CONTENT,
                params = uploadMediaWorkerParams,
                matrixConstraints = true,
                isolateInput = true,
                extraTags = localEchoIds.map { uploadWorkTag(it.eventId) },
        )
    }

    private fun createMultipleEventDispatcherWork(isRoomEncrypted: Boolean): BackgroundTaskRequest<MultipleEventSendingDispatcherWorkerParams> {
        // the list of events will be replaced by the result of the media upload work
        val params = MultipleEventSendingDispatcherWorkerParams(sessionId, emptyList(), isRoomEncrypted)
        return backgroundTask(
                type = BackgroundTaskType.MULTIPLE_EVENT_DISPATCHER,
                params = params,
        )
    }
}
