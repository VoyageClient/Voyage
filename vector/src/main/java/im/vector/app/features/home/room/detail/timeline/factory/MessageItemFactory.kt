/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.factory

import android.content.Context
import android.net.Uri
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.view.View
import android.widget.ImageView
import dagger.Lazy
import im.vector.app.R
import im.vector.app.core.epoxy.ClickListener
import im.vector.app.core.epoxy.VectorEpoxyModel
import im.vector.app.core.extensions.getVectorLastMessageContent
import im.vector.app.core.files.LocalFilesHelper
import im.vector.app.core.files.allowsLocalMediaUrl
import im.vector.app.core.files.isLocalMediaUri
import im.vector.app.core.resources.ColorProvider
import im.vector.app.core.resources.StringProvider
import im.vector.app.core.utils.DimensionConverter
import im.vector.app.core.utils.containsOnlyEmojisAndEmotes
import im.vector.app.features.attachments.preview.AudioDetails
import im.vector.app.features.audio.AudioGalleryData
import im.vector.app.features.audio.isUnuploadedAudio
import im.vector.app.features.home.room.detail.RoomDetailAction
import im.vector.app.features.home.room.detail.timeline.TimelineEventController
import im.vector.app.features.home.room.detail.timeline.helper.AudioMessagePlaybackTracker
import im.vector.app.features.home.room.detail.timeline.helper.AvatarSizeProvider
import im.vector.app.features.home.room.detail.timeline.helper.ContentDownloadStateTrackerBinder
import im.vector.app.features.home.room.detail.timeline.helper.ContentUploadStateTrackerBinder
import im.vector.app.features.home.room.detail.timeline.helper.LocationPinProvider
import im.vector.app.features.home.room.detail.timeline.helper.MessageInformationDataFactory
import im.vector.app.features.home.room.detail.timeline.helper.MessageItemAttributesFactory
import im.vector.app.features.home.room.detail.timeline.helper.MessageSuffixFormatter
import im.vector.app.features.home.room.detail.timeline.helper.TimelineMediaSizeProvider
import im.vector.app.features.home.room.detail.timeline.helper.rendersAsDebugMessage
import im.vector.app.features.home.room.detail.timeline.helper.withoutPerMessageProfileFallback
import im.vector.app.features.home.room.detail.timeline.item.AbsMessageItem
import im.vector.app.features.home.room.detail.timeline.item.BaseEventItem
import im.vector.app.features.home.room.detail.timeline.item.BindingOptions
import im.vector.app.features.home.room.detail.timeline.item.MessageAudioItem
import im.vector.app.features.home.room.detail.timeline.item.MessageAudioItem_
import im.vector.app.features.home.room.detail.timeline.item.MessageFileItem
import im.vector.app.features.home.room.detail.timeline.item.MessageFileItem_
import im.vector.app.features.home.room.detail.timeline.item.MessageGalleryItem_
import im.vector.app.features.home.room.detail.timeline.item.MessageImageVideoItem
import im.vector.app.features.home.room.detail.timeline.item.MessageImageVideoItem_
import im.vector.app.features.home.room.detail.timeline.item.MessageInformationData
import im.vector.app.features.home.room.detail.timeline.item.MessageLocationItem
import im.vector.app.features.home.room.detail.timeline.item.MessageLocationItem_
import im.vector.app.features.home.room.detail.timeline.item.MessageTextItem
import im.vector.app.features.home.room.detail.timeline.item.MessageTextItem_
import im.vector.app.features.home.room.detail.timeline.item.MessageVoiceItem
import im.vector.app.features.home.room.detail.timeline.item.MessageVoiceItem_
import im.vector.app.features.home.room.detail.timeline.item.PollItem
import im.vector.app.features.home.room.detail.timeline.item.PollItem_
import im.vector.app.features.home.room.detail.timeline.item.RedactedMessageItem
import im.vector.app.features.home.room.detail.timeline.item.RedactedMessageItem_
import im.vector.app.features.home.room.detail.timeline.item.VerificationRequestItem
import im.vector.app.features.home.room.detail.timeline.item.VerificationRequestItem_
import im.vector.app.features.home.room.detail.timeline.item.galleryTileThumbnailData
import im.vector.app.features.home.room.detail.timeline.item.toGalleryTiles
import im.vector.app.features.home.room.detail.timeline.pgp.PgpDecryptionRetriever
import im.vector.app.features.home.room.detail.timeline.render.EventTextRenderer
import im.vector.app.features.home.room.detail.timeline.render.ProcessBodyOfReplyToEventUseCase
import im.vector.app.features.home.room.detail.timeline.render.RichMessageBodyRenderer
import im.vector.app.features.home.room.detail.timeline.render.roomMentionSource
import im.vector.app.features.home.room.detail.timeline.tools.asEmoteBody
import im.vector.app.features.home.room.detail.timeline.tools.createLinkMovementMethod
import im.vector.app.features.home.room.detail.timeline.tools.linkify
import im.vector.app.features.home.room.detail.timeline.tools.prepareForDisplay
import im.vector.app.features.home.room.detail.timeline.tools.withoutTrailingLineBreak
import im.vector.app.features.html.BodySegment
import im.vector.app.features.html.EmoteImageSpan
import im.vector.app.features.html.EventHtmlRenderer
import im.vector.app.features.html.HiddenImageSpan
import im.vector.app.features.html.HtmlBodySegmenter
import im.vector.app.features.html.PillsPostProcessor
import im.vector.app.features.html.SpanUtils
import im.vector.app.features.html.VectorHtmlCompressor
import im.vector.app.features.location.INITIAL_MAP_ZOOM_IN_TIMELINE
import im.vector.app.features.location.UrlMapProvider
import im.vector.app.features.location.toLocationData
import im.vector.app.features.media.AttachmentData
import im.vector.app.features.media.ImageContentRenderer
import im.vector.app.features.media.MediaContentRevealManager
import im.vector.app.features.media.SendingMediaGate
import im.vector.app.features.media.VideoContentRenderer
import im.vector.app.features.media.hasPoster
import im.vector.app.features.media.isGalleryViewerPage
import im.vector.app.features.media.isMediaHiddenInRoom
import im.vector.app.features.pgp.PgpUtils
import im.vector.app.features.redaction.preservation.PreservedMediaStore
import im.vector.app.features.settings.VectorPreferences
import im.vector.app.features.voice.AudioWaveformView
import im.vector.lib.core.utils.epoxy.charsequence.EpoxyCharSequence
import im.vector.lib.core.utils.epoxy.charsequence.toEpoxyCharSequence
import im.vector.lib.core.utils.timer.Clock
import im.vector.lib.strings.CommonStrings
import org.matrix.android.sdk.api.MatrixUrls.isMxcUrl
import org.matrix.android.sdk.api.debug.DebugLog
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.crypto.attachments.toElementToDecrypt
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.events.model.toModel
import org.matrix.android.sdk.api.session.room.getTimelineEvent
import org.matrix.android.sdk.api.session.room.model.Membership
import org.matrix.android.sdk.api.session.room.model.message.AudioMetadata
import org.matrix.android.sdk.api.session.room.model.message.MessageAudioContent
import org.matrix.android.sdk.api.session.room.model.message.MessageBeaconInfoContent
import org.matrix.android.sdk.api.session.room.model.message.MessageContent
import org.matrix.android.sdk.api.session.room.model.message.MessageContentWithFormattedBody
import org.matrix.android.sdk.api.session.room.model.message.MessageEmoteContent
import org.matrix.android.sdk.api.session.room.model.message.MessageEndPollContent
import org.matrix.android.sdk.api.session.room.model.message.MessageFileContent
import org.matrix.android.sdk.api.session.room.model.message.MessageGalleryContent
import org.matrix.android.sdk.api.session.room.model.message.MessageImageInfoContent
import org.matrix.android.sdk.api.session.room.model.message.MessageLocationContent
import org.matrix.android.sdk.api.session.room.model.message.MessageNoticeContent
import org.matrix.android.sdk.api.session.room.model.message.MessagePollContent
import org.matrix.android.sdk.api.session.room.model.message.MessageTextContent
import org.matrix.android.sdk.api.session.room.model.message.MessageType
import org.matrix.android.sdk.api.session.room.model.message.MessageVerificationRequestContent
import org.matrix.android.sdk.api.session.room.model.message.MessageVideoContent
import org.matrix.android.sdk.api.session.room.model.message.MessageWithAttachmentContent
import org.matrix.android.sdk.api.session.room.model.message.galleryCaption
import org.matrix.android.sdk.api.session.room.model.message.getCaption
import org.matrix.android.sdk.api.session.room.model.message.getFileName
import org.matrix.android.sdk.api.session.room.model.message.getFileUrl
import org.matrix.android.sdk.api.session.room.model.message.getFormattedCaption
import org.matrix.android.sdk.api.session.room.model.message.getThumbnailUrl
import org.matrix.android.sdk.api.session.room.timeline.getRelationContent
import org.matrix.android.sdk.api.settings.LightweightSettingsStorage
import org.matrix.android.sdk.api.util.ContentUtils
import org.matrix.android.sdk.api.util.MatrixItem
import org.matrix.android.sdk.api.util.MimeTypes
import java.io.File
import javax.inject.Inject

class MessageItemFactory @Inject constructor(
        private val localFilesHelper: LocalFilesHelper,
        private val colorProvider: ColorProvider,
        private val dimensionConverter: DimensionConverter,
        private val timelineMediaSizeProvider: TimelineMediaSizeProvider,
        private val htmlRenderer: Lazy<EventHtmlRenderer>,
        private val htmlCompressor: VectorHtmlCompressor,
        private val textRendererFactory: EventTextRenderer.Factory,
        private val stringProvider: StringProvider,
        private val imageContentRenderer: ImageContentRenderer,
        private val messageInformationDataFactory: MessageInformationDataFactory,
        private val messageItemAttributesFactory: MessageItemAttributesFactory,
        private val contentUploadStateTrackerBinder: ContentUploadStateTrackerBinder,
        private val contentDownloadStateTrackerBinder: ContentDownloadStateTrackerBinder,
        private val defaultItemFactory: DefaultItemFactory,
        private val noticeItemFactory: NoticeItemFactory,
        private val avatarSizeProvider: AvatarSizeProvider,
        private val pillsPostProcessorFactory: PillsPostProcessor.Factory,
        private val lightweightSettingsStorage: LightweightSettingsStorage,
        private val spanUtils: SpanUtils,
        private val session: Session,
        private val clock: Clock,
        private val audioMessagePlaybackTracker: AudioMessagePlaybackTracker,
        private val locationPinProvider: Lazy<LocationPinProvider>,
        private val vectorPreferences: VectorPreferences,
        private val preservedMediaStore: PreservedMediaStore,
        private val urlMapProvider: Lazy<UrlMapProvider>,
        private val liveLocationShareMessageItemFactory: Lazy<LiveLocationShareMessageItemFactory>,
        private val pollItemViewStateFactory: PollItemViewStateFactory,
        private val processBodyOfReplyToEventUseCase: ProcessBodyOfReplyToEventUseCase,
        private val richMessageBodyRenderer: RichMessageBodyRenderer,
        private val mediaContentRevealManager: MediaContentRevealManager,
        private val sendingMediaGate: SendingMediaGate,
        private val pgpDecryptor: im.vector.app.features.pgp.PgpDecryptor,
        private val messageTranslationStore: im.vector.app.features.translation.MessageTranslationStore,
        private val displayableEventFormatter: im.vector.app.features.home.room.detail.timeline.format.DisplayableEventFormatter,
        private val messageSuffixFormatter: MessageSuffixFormatter,
        private val codeBlockHighlighter: im.vector.app.features.html.highlight.CodeBlockHighlighter,
) {

    // MapLibre (and the whole location UI) is unavailable pre-Lollipop; never touch the location
    // builders there so their classes — and MapLibre's — are never loaded (they'd waste the tight
    // Dalvik LinearAlloc budget that already crashes room-open on ICS).
    private val locationSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP

    // TODO inject this properly?
    private var roomId: String = ""

    private val pillsPostProcessor by lazy {
        pillsPostProcessorFactory.create(roomId)
    }

    private val textRenderer by lazy {
        textRendererFactory.create(roomId)
    }

    fun create(params: TimelineItemFactoryParams): VectorEpoxyModel<*>? {
        val event = params.event
        val highlight = params.isHighlighted
        val callback = params.callback
        event.root.eventId ?: return null
        roomId = event.roomId
        pillsPostProcessor.rememberSenders(
                listOfNotNull(event.senderInfo, params.prevEvent?.senderInfo, params.nextEvent?.senderInfo,
                        params.prevDisplayableEvent?.senderInfo, params.nextDisplayableEvent?.senderInfo)
        )
        val informationData = im.vector.app.core.utils.PerfTrace.time("create.infoData") { messageInformationDataFactory.create(params) }
        val threadDetails = if (params.isFromThreadTimeline()) null else event.root.threadDetails

        if (event.root.isRedacted()) {
            // message is redacted
            val attributes = messageItemAttributesFactory.create(null, informationData, callback, params.reactionsSummaryEvents, threadDetails)
            val redactedText = if (event.root.getClearType() == EventType.REACTION) {
                stringProvider.getString(CommonStrings.reaction_redacted)
            } else {
                displayableEventFormatter.formatRedacted(event.root)
            }
            return buildRedactedItem(attributes, highlight, redactedText)
        }

        val messageContent = event.getVectorLastMessageContent()
        if (messageContent == null) {
            val malformedText = stringProvider.getString(CommonStrings.malformed_message)
            return defaultItemFactory.create(malformedText, informationData, highlight, callback, params.reactionsSummaryEvents)
        }
        // Drops a translation the message has since been edited out of; the builders below look it up by id.
        messageTranslationStore.get(event)
        if (event.rendersAsDebugMessage(lightweightSettingsStorage.areThreadMessagesEnabled(), params.isFromThreadTimeline())) {
            return noticeItemFactory.create(params)
        }

        val previewUrlState = callback?.getPreviewUrlRetriever()
                ?.takeIf { vectorPreferences.showUrlPreviews() }
                ?.getPreviewUrl(event)

        // always hide summary when we are on thread timeline
        val attributes = im.vector.app.core.utils.PerfTrace.time("create.attributes") {
            messageItemAttributesFactory.create(messageContent, informationData, callback, params.reactionsSummaryEvents, threadDetails)
                    .copy(previewUrlState = previewUrlState)
        }

        //        val all = event.root.toContent()
        //        val ev = all.toModel<Event>()
        val messageItem = im.vector.app.core.utils.PerfTrace.time("create.build.${messageContent.msgType}") { when (messageContent) {
            is MessageEmoteContent -> buildEmoteMessageItem(messageContent, informationData, highlight, callback, attributes)
            is MessageTextContent -> buildItemForTextContent(messageContent, informationData, highlight, callback, attributes)
            is MessageGalleryContent -> buildGalleryMessageItem(params.event.roomId, messageContent, informationData, highlight, callback, attributes)
            is MessageImageInfoContent -> buildImageMessageItem(messageContent, informationData, highlight, callback, attributes)
            is MessageNoticeContent -> buildNoticeMessageItem(messageContent, informationData, highlight, callback, attributes)
            is MessageVideoContent -> buildVideoMessageItem(messageContent, informationData, highlight, callback, attributes)
            is MessageFileContent -> buildFileMessageItem(messageContent, informationData, callback, highlight, attributes)
            is MessageAudioContent -> buildAudioContent(params, messageContent, informationData, highlight, attributes)
            is MessageVerificationRequestContent -> buildVerificationRequestMessageItem(messageContent, informationData, highlight, callback, attributes)
            is MessagePollContent -> buildPollItem(
                    messageContent, informationData, highlight, callback, attributes,
                    isEnded = false,
                    canInteract = params.partialState.roomSummary?.membership == Membership.JOIN,
            )
            is MessageEndPollContent -> buildEndedPollItem(event.getRelationContent()?.eventId, informationData, highlight, callback, attributes)
            is MessageLocationContent -> if (locationSupported) {
                buildLocationItem(messageContent, informationData, highlight, attributes)
            } else {
                buildNotHandledMessageItem(messageContent, informationData, highlight, callback, attributes)
            }
            is MessageBeaconInfoContent -> if (locationSupported) {
                liveLocationShareMessageItemFactory.get().create(event, highlight, attributes)
            } else {
                buildNotHandledMessageItem(messageContent, informationData, highlight, callback, attributes)
            }
            else -> buildNotHandledMessageItem(messageContent, informationData, highlight, callback, attributes)
        } }
        return messageItem?.apply {
            layout(informationData.messageLayout.layoutRes)
            (this as? AbsMessageItem<*>)?.let { item ->
                item.replyPreviewRetriever = callback?.getReplyPreviewRetriever()
                item.inReplyToClickCallback = callback
                if (item.movementMethod == null) {
                    item.movementMethod = createLinkMovementMethod(callback)
                }
            }
        }
    }

    private fun buildLocationItem(
            locationContent: MessageLocationContent,
            informationData: MessageInformationData,
            highlight: Boolean,
            attributes: AbsMessageItem.Attributes,
    ): MessageLocationItem? {
        val width = timelineMediaSizeProvider.getLocationMapSize()
        val height = width

        val locationUrl = locationContent.toLocationData()?.let {
            urlMapProvider.get().buildStaticMapUrl(it, INITIAL_MAP_ZOOM_IN_TIMELINE, width, height, timelineMediaSizeProvider.getLocationPinTipOffset())
        }

        val pinMatrixItem = if (locationContent.isSelfLocation()) informationData.matrixItem else null

        return MessageLocationItem_()
                .attributes(attributes)
                .locationUrl(locationUrl)
                .mapWidth(width)
                .mapHeight(height)
                .pinMatrixItem(pinMatrixItem)
                .locationPinProvider(locationPinProvider.get())
                .highlighted(highlight)
                .leftGuideline(avatarSizeProvider.leftGuideline)
    }

    private fun buildPollItem(
            pollContent: MessagePollContent,
            informationData: MessageInformationData,
            highlight: Boolean,
            callback: TimelineEventController.Callback?,
            attributes: AbsMessageItem.Attributes,
            isEnded: Boolean,
            canInteract: Boolean = true,
            pollStartEventId: String? = informationData.eventId,
    ): PollItem {
        val pollViewState = pollItemViewStateFactory.create(
                pollContent = pollContent,
                pollResponseData = informationData.pollResponseAggregatedSummary,
                isSent = informationData.sendState.isSent(),
        ).let { if (canInteract) it else it.copy(canVote = false) }

        return PollItem_()
                .attributes(attributes)
                .eventId(informationData.eventId)
                .pollStartEventId(pollStartEventId)
                .pollTitle(createPollQuestion(informationData, pollViewState.question, callback))
                .canVote(pollViewState.canVote)
                .votesStatus(pollViewState.votesStatus)
                .optionViewStates(pollViewState.optionViewStates.orEmpty())
                .edited(informationData.hasBeenEdited)
                .ended(isEnded)
                .highlighted(highlight)
                .leftGuideline(avatarSizeProvider.leftGuideline)
                .callback(callback)
    }

    private fun buildEndedPollItem(
            pollStartEventId: String?,
            informationData: MessageInformationData,
            highlight: Boolean,
            callback: TimelineEventController.Callback?,
            attributes: AbsMessageItem.Attributes,
    ): PollItem {
        val pollStartEvent = if (pollStartEventId?.isNotEmpty() == true) {
            session.roomService().getRoom(roomId)?.getTimelineEvent(pollStartEventId)
        } else {
            null
        }

        val editedContent = pollStartEvent?.annotations?.editSummary?.latestEdit?.getClearContent()?.toModel<MessagePollContent>()?.newContent
        val latestContent = editedContent ?: pollStartEvent?.root?.getClearContent()
        val pollContent = latestContent?.toModel<MessagePollContent>()

        return if (pollContent == null) {
            val title = stringProvider.getString(CommonStrings.message_reply_to_ended_poll_preview).toEpoxyCharSequence()
            PollItem_()
                    .attributes(attributes)
                    .eventId(informationData.eventId)
                    .pollTitle(title)
                    .optionViewStates(emptyList())
                    .edited(informationData.hasBeenEdited)
                    .ended(true)
                    .hasContent(false)
                    .highlighted(highlight)
                    .leftGuideline(avatarSizeProvider.leftGuideline)
                    .callback(callback)
        } else {
            buildPollItem(
                    pollContent,
                    informationData,
                    highlight,
                    callback,
                    attributes,
                    isEnded = true,
                    pollStartEventId = pollStartEventId,
            )
        }
    }

    private fun createPollQuestion(
            informationData: MessageInformationData,
            question: String,
            callback: TimelineEventController.Callback?,
    ) = if (informationData.hasBeenEdited) {
        annotateWithEdited(question, callback, informationData)
    } else {
        question
    }.toEpoxyCharSequence()

    private fun buildAudioMessageItem(
            params: TimelineItemFactoryParams,
            messageContent: MessageAudioContent,
            informationData: MessageInformationData,
            highlight: Boolean,
            attributes: AbsMessageItem.Attributes
    ): MessageAudioItem {
        val fileUrl = getAudioFileUrl(messageContent, informationData)
        val playbackControlButtonClickListener = createOnPlaybackButtonClickListener(messageContent, informationData, params)
        val duration = messageContent.audioInfo?.duration ?: 0
        val isReply = messageContent.relatesTo?.inReplyTo?.eventId != null
        val renderedCaption = renderCaption(
                body = messageContent.getCaption(isReply).orEmpty(),
                formattedBody = messageContent.getFormattedCaption(isReply),
                informationData = informationData,
                callback = params.callback,
        )

        return MessageAudioItem_()
                .attributes(attributes)
                .filename(messageContent.getFileName())
                .duration(messageContent.audioInfo?.duration ?: 0)
                .playbackControlButtonClickListener(playbackControlButtonClickListener)
                .audioMessagePlaybackTracker(audioMessagePlaybackTracker)
                .izLocalFile(localFilesHelper.isLocalFile(fileUrl))
                .playable(!messageContent.isUnuploadedAudio())
                .audioMetadata(messageContent.audioInfo?.metadata)
                .coverArtHashLoader(coverArtHashLoader(messageContent.audioInfo?.metadata, informationData))
                .localSource(localAudioSource(messageContent, fileUrl))
                .localSourceProvider { localAudioSource(messageContent, fileUrl) }
                .fileSize(messageContent.audioInfo?.size ?: 0L)
                .onSeek { params.callback?.onAudioSeekBarMovedTo(informationData.stableId, duration, it) }
                .mxcUrl(fileUrl)
                .contentUploadStateTrackerBinder(contentUploadStateTrackerBinder)
                .contentDownloadStateTrackerBinder(contentDownloadStateTrackerBinder)
                .highlighted(highlight)
                .leftGuideline(avatarSizeProvider.leftGuideline)
                .caption(renderedCaption?.epoxy)
                .captionUseBigFont(renderedCaption?.useBigFont == true)
                .captionMarkwonPlugins(htmlRenderer.get().plugins)
                .captionMovementMethod(createLinkMovementMethod(params.callback))
                .previewUrlRetriever(params.callback?.getPreviewUrlRetriever())
                .previewUrlCallback(params.callback)
                .previewUrlImageContentRenderer(imageContentRenderer)
    }

    /**
     * Where the bytes are on this device: the picked file while the send is still going out —
     * which is a content uri as often as a path — or a downloaded copy once there is one.
     */
    private fun localAudioSource(messageContent: MessageAudioContent, fileUrl: String): Uri? {
        if (localFilesHelper.isLocalFile(fileUrl)) {
            return fileUrl.takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }
        }
        return session.fileService().getLocalFileFor(
                mxcUrl = messageContent.getFileUrl(),
                fileName = messageContent.getFileName(),
                mimeType = messageContent.mimeType,
                isEncrypted = messageContent.encryptedFileInfo != null
        )?.let { Uri.fromFile(it) }
    }

    private fun coverArtHashLoader(metadata: AudioMetadata?, informationData: MessageInformationData): ((Context) -> AudioDetails.CoverArtHash?)? {
        val url = metadata?.coverArtUrl ?: return null
        if (AudioDetails.isCoverArtHashKnown(url) || shouldHideMedia(informationData)) return null
        return { context -> AudioDetails.fetchCoverArtHash(context, session, metadata) }
    }

    private fun getAudioFileUrl(
            messageContent: MessageAudioContent,
            informationData: MessageInformationData,
    ) = messageContent.getFileUrl()?.let {
        if (informationData.sentByMe && !informationData.sendState.isSent()) {
            it
        } else {
            it.takeIf { it.isMxcUrl() }
        }
    } ?: ""

    private fun createOnPlaybackButtonClickListener(
            messageContent: MessageAudioContent,
            informationData: MessageInformationData,
            params: TimelineItemFactoryParams,
    ) = object : ClickListener {
        override fun invoke(view: View) {
            params.callback?.onVoiceControlButtonClicked(informationData.stableId, informationData.eventId, messageContent)
        }
    }

    private fun buildVoiceMessageItem(
            params: TimelineItemFactoryParams,
            messageContent: MessageAudioContent,
            informationData: MessageInformationData,
            highlight: Boolean,
            attributes: AbsMessageItem.Attributes
    ): BaseEventItem<*>? {
        val fileUrl = getAudioFileUrl(messageContent, informationData)
        val playbackControlButtonClickListener = createOnPlaybackButtonClickListener(messageContent, informationData, params)
        val isReply = messageContent.relatesTo?.inReplyTo?.eventId != null
        val renderedCaption = renderCaption(
                body = messageContent.getCaption(isReply).orEmpty(),
                formattedBody = messageContent.getFormattedCaption(isReply),
                informationData = informationData,
                callback = params.callback,
        )

        val waveformTouchListener: MessageVoiceItem.WaveformTouchListener = object : MessageVoiceItem.WaveformTouchListener {
            override fun onWaveformTouchedUp(percentage: Float) {
                val duration = messageContent.audioInfo?.duration ?: 0
                params.callback?.onVoiceWaveformTouchedUp(informationData.stableId, duration, percentage)
            }

            override fun onWaveformMovedTo(percentage: Float) {
                val duration = messageContent.audioInfo?.duration ?: 0
                params.callback?.onVoiceWaveformMovedTo(informationData.stableId, duration, percentage)
            }
        }

        return MessageVoiceItem_()
                .attributes(attributes)
                .duration(messageContent.audioWaveformInfo?.duration ?: 0)
                .waveform(messageContent.audioWaveformInfo?.waveform?.toFft().orEmpty())
                .playbackControlButtonClickListener(playbackControlButtonClickListener)
                .waveformTouchListener(waveformTouchListener)
                .audioMessagePlaybackTracker(audioMessagePlaybackTracker)
                .izLocalFile(localFilesHelper.isLocalFile(fileUrl))
                .playable(!messageContent.isUnuploadedAudio())
                .mxcUrl(fileUrl)
                .contentUploadStateTrackerBinder(contentUploadStateTrackerBinder)
                .contentDownloadStateTrackerBinder(contentDownloadStateTrackerBinder)
                .highlighted(highlight)
                .leftGuideline(avatarSizeProvider.leftGuideline)
                .caption(renderedCaption?.epoxy)
                .captionUseBigFont(renderedCaption?.useBigFont == true)
                .captionMarkwonPlugins(htmlRenderer.get().plugins)
                .captionMovementMethod(createLinkMovementMethod(params.callback))
                .previewUrlRetriever(params.callback?.getPreviewUrlRetriever())
                .previewUrlCallback(params.callback)
                .previewUrlImageContentRenderer(imageContentRenderer)
    }

    private fun buildVerificationRequestMessageItem(
            messageContent: MessageVerificationRequestContent,
            @Suppress("UNUSED_PARAMETER")
            informationData: MessageInformationData,
            highlight: Boolean,
            callback: TimelineEventController.Callback?,
            attributes: AbsMessageItem.Attributes,
    ): VerificationRequestItem? {
        // If this request is not sent by me or sent to me, we should ignore it in timeline
        val myUserId = session.myUserId
        if (informationData.senderId != myUserId && messageContent.toUserId != myUserId) {
            return null
        }

        val otherUserId = if (informationData.sentByMe) messageContent.toUserId else informationData.senderId
        val otherUserName = if (informationData.sentByMe) {
            session.roomService().getRoomMember(messageContent.toUserId, roomId)?.displayName
        } else {
            informationData.memberName
        }
        return VerificationRequestItem_()
                .attributes(
                        VerificationRequestItem.Attributes(
                                otherUserId = otherUserId,
                                otherUserName = otherUserName.toString(),
                                referenceId = informationData.eventId,
                                informationData = informationData,
                                avatarRenderer = attributes.avatarRenderer,
                                messageColorProvider = attributes.messageColorProvider,
                                itemLongClickListener = attributes.itemLongClickListener,
                                itemClickListener = attributes.itemClickListener,
                                reactionPillCallback = attributes.reactionPillCallback,
                                readReceiptsCallback = attributes.readReceiptsCallback,
                                emojiTypeFace = attributes.emojiTypeFace,
                                reactionsSummaryEvents = attributes.reactionsSummaryEvents,
                        )
                )
                .clock(clock)
                .callback(callback)
                .highlighted(highlight)
                .leftGuideline(avatarSizeProvider.nonMessageGuideline(informationData))
    }

    private fun buildFileMessageItem(
            messageContent: MessageFileContent,
            informationData: MessageInformationData,
            callback: TimelineEventController.Callback?,
            highlight: Boolean,
            attributes: AbsMessageItem.Attributes,
    ): MessageFileItem {
        val mxcUrl = messageContent.getFileUrl() ?: ""
        val isReply = messageContent.relatesTo?.inReplyTo?.eventId != null
        val renderedCaption = renderCaption(
                body = messageContent.getCaption(isReply).orEmpty(),
                formattedBody = messageContent.getFormattedCaption(isReply),
                informationData = informationData,
                callback = callback,
        )
        return MessageFileItem_()
                .attributes(attributes)
                .leftGuideline(avatarSizeProvider.leftGuideline)
                .izLocalFile(localFilesHelper.isLocalFile(messageContent.getFileUrl()))
                .izDownloaded(session.fileService().isFileInCache(messageContent))
                .mxcUrl(mxcUrl)
                .contentUploadStateTrackerBinder(contentUploadStateTrackerBinder)
                .contentDownloadStateTrackerBinder(contentDownloadStateTrackerBinder)
                .highlighted(highlight)
                .filename(messageContent.getFileName())
                .iconRes(R.drawable.ic_paperclip)
                .caption(renderedCaption?.epoxy)
                .captionUseBigFont(renderedCaption?.useBigFont == true)
                .captionMarkwonPlugins(htmlRenderer.get().plugins)
                .captionMovementMethod(createLinkMovementMethod(callback))
                .previewUrlRetriever(callback?.getPreviewUrlRetriever())
                .previewUrlCallback(callback)
                .previewUrlImageContentRenderer(imageContentRenderer)
    }

    private fun buildAudioContent(
            params: TimelineItemFactoryParams,
            messageContent: MessageAudioContent,
            informationData: MessageInformationData,
            highlight: Boolean,
            attributes: AbsMessageItem.Attributes,
            // Voice messages (waveform UI) are KitKat+; below that, render as a plain audio file so the
            // MessageVoiceItem/waveform classes are never loaded (Dalvik LinearAlloc budget on ICS).
    ) = if (messageContent.voiceMessageIndicator != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
        buildVoiceMessageItem(params, messageContent, informationData, highlight, attributes)
    } else {
        buildAudioMessageItem(params, messageContent, informationData, highlight, attributes)
    }

    private fun buildNotHandledMessageItem(
            messageContent: MessageContent,
            informationData: MessageInformationData,
            highlight: Boolean,
            callback: TimelineEventController.Callback?,
            attributes: AbsMessageItem.Attributes
    ): MessageTextItem? {
        messageTranslationStore.get(informationData.eventId)?.let { translation ->
            return buildTranslatedItem(translation, informationData, highlight, callback, attributes)
        }
        // For compatibility reason we should display the body
        val body = messageContent.body.withoutPerMessageProfileFallback(informationData)
        return buildMessageTextItem(
                if (messageContent.relatesTo?.inReplyTo?.eventId != null) ContentUtils.extractUsefulTextFromReply(body) else body,
                false,
                informationData,
                highlight,
                callback,
                attributes,
        )
    }

    private fun shouldHideMedia(informationData: MessageInformationData): Boolean {
        if (informationData.isStatic) return informationData.isMediaSpoiler
        if (informationData.isMediaSpoiler) return true
        if (informationData.sentByMe) return false
        return isMediaHiddenInRoom(session.roomService().getRoomSummary(roomId), vectorPreferences)
    }

    /**
     * An attachment of ours is on screen the moment it is sent, but its thumbnail is not decoded yet
     * — so the row would appear empty and fill in a few frames later. Keep it out of the timeline
     * until there is something to draw in it.
     */
    private fun readyToShowMedia(
            data: ImageContentRenderer.Data,
            mode: ImageContentRenderer.Mode,
            informationData: MessageInformationData,
    ): Boolean {
        // A spoiler's placeholder does not need a thumbnail, but waiting for its decode keeps a
        // mixed send batch in the selected order instead of letting hidden items leapfrog it.
        if (data.preservedFile != null || data.preservedVideo != null) return true
        if (!informationData.sendState.isSending() || !data.url.isLocalMediaUri()) return true
        return sendingMediaGate.canShow(data, mode, informationData.messageLayout)
    }

    /** The local copy kept for a revealed redaction, if the media was preserved. */
    private fun preservedMediaFor(informationData: MessageInformationData): java.io.File? {
        if (!informationData.isRevealedRedaction) return null
        return preservedMediaStore.fileFor(roomId, informationData.eventId).takeIf { it.isFile }
    }

    private fun buildImageMessageItem(
            messageContent: MessageImageInfoContent,
            informationData: MessageInformationData,
            highlight: Boolean,
            callback: TimelineEventController.Callback?,
            attributes: AbsMessageItem.Attributes,
    ): MessageImageVideoItem? {
        val (maxWidth, maxHeight) = timelineMediaSizeProvider.getMaxSize()
        // MSC2530: `filename` is the real on-disk name; `body` becomes the user-typed caption.
        // Use it for download/save filename and render `body` (+ `formatted_body`) as a caption
        // below the image. Use it for the renderer cache key too so identical avatars share.
        val mediaFilename = (messageContent as? MessageWithAttachmentContent)?.getFileName() ?: messageContent.body
        val preservedMedia = preservedMediaFor(informationData)
        val data = ImageContentRenderer.Data(
                eventId = informationData.eventId,
                stableId = informationData.stableId,
                filename = mediaFilename,
                mimeType = messageContent.mimeType,
                url = messageContent.getFileUrl(),
                elementToDecrypt = messageContent.encryptedFileInfo?.toElementToDecrypt(),
                height = messageContent.info?.height,
                maxHeight = maxHeight,
                width = messageContent.info?.width,
                maxWidth = maxWidth,
                allowNonMxcUrls = informationData.sendState.allowsLocalMediaUrl(messageContent.getFileUrl()),
                blurHash = messageContent.info?.blurHash,
                preservedFile = preservedMedia,
                localPreviewFps = messageContent.info?.localPreviewFps.takeIf { informationData.sendState.isSending() },
        )

        // MSC4230 settles it outright; otherwise only a GIF mimetype is a firm enough signal, while
        // webp/apng/png/jxl merely might be animated.
        val isAnimated = messageContent.info?.isAnimated
        val certainlyAnimated = isAnimated ?: (messageContent.mimeType == MimeTypes.Gif)
        val maybeAnimated = certainlyAnimated || (isAnimated == null && (
                messageContent.mimeType == MimeTypes.Webp ||
                        messageContent.mimeType == MimeTypes.Apng ||
                        messageContent.mimeType == MimeTypes.Png ||
                        messageContent.mimeType == MimeTypes.Jxl
                ))
        val autoplay = vectorPreferences.autoplayAnimatedImages()
        // Whether the badge actually shows is the item's call: it hides it while autoplay is on, since
        // the image is already moving, and shows it otherwise so a still animation reads as playable.
        val playable = certainlyAnimated

        val attachmentContent = messageContent as? MessageWithAttachmentContent
        val isReply = attachmentContent?.relatesTo?.inReplyTo?.eventId != null
        val renderedCaption = attachmentContent?.let { mc ->
            renderCaption(
                    body = mc.getCaption(isReply).orEmpty(),
                    formattedBody = mc.getFormattedCaption(isReply),
                    informationData = informationData,
                    callback = callback,
            )
        }

        val hideMedia = shouldHideMedia(informationData)
        val itemMode = when {
            messageContent.msgType == MessageType.MSGTYPE_STICKER_LOCAL -> ImageContentRenderer.Mode.STICKER
            maybeAnimated && autoplay -> ImageContentRenderer.Mode.ANIMATED_THUMBNAIL
            // Fetch originals for formats unsupported by server thumbnailing.
            data.mimeType in ImageContentRenderer.ORIGINAL_ONLY_MIME_TYPES -> ImageContentRenderer.Mode.STICKER
            else -> ImageContentRenderer.Mode.THUMBNAIL
        }
        if (!readyToShowMedia(data, itemMode, informationData)) return null

        return MessageImageVideoItem_()
                .attributes(attributes)
                .leftGuideline(avatarSizeProvider.leftGuideline)
                .imageContentRenderer(imageContentRenderer)
                .contentUploadStateTrackerBinder(contentUploadStateTrackerBinder)
                .hideMedia(hideMedia)
                .hiddenMediaSolidColor(vectorPreferences.useSolidColorForHiddenMedia())
                .mediaRevealManager(mediaContentRevealManager)
                .playable(playable)
                .highlighted(highlight)
                .mediaData(data)
                .caption(renderedCaption?.epoxy)
                .captionUseBigFont(renderedCaption?.useBigFont == true)
                .captionMarkwonPlugins(htmlRenderer.get().plugins)
                .captionMovementMethod(createLinkMovementMethod(callback))
                .previewUrlRetriever(callback?.getPreviewUrlRetriever())
                .previewUrlCallback(callback)
                .apply {
                    // A still-sending event may have no entry in the media viewer's list yet,
                    // which would open the viewer on the wrong item; keep it untappable until sent.
                    // Media that will never load has nothing for the viewer to show either.
                    if (!informationData.sendState.isSending()) {
                        clickListener { view ->
                            // Checked at tap time, not bind time: the load is still in flight when
                            // this item binds, and a later bind may well succeed.
                            val imageView = view as? ImageView
                            when {
                                imageView != null && imageContentRenderer.isRetrying(imageView) -> Unit
                                imageView != null && imageContentRenderer.isFailed(imageView, data) -> imageContentRenderer.retry(imageView)
                                else -> callback?.onImageMessageClicked(messageContent, data, view, emptyList())
                            }
                        }
                    }
                    mode(itemMode)
                }
    }

    private fun buildVideoMessageItem(
            messageContent: MessageVideoContent,
            informationData: MessageInformationData,
            highlight: Boolean,
            callback: TimelineEventController.Callback?,
            attributes: AbsMessageItem.Attributes,
    ): MessageImageVideoItem? {
        val (maxWidth, maxHeight) = timelineMediaSizeProvider.getMaxSize()
        val mediaFilename = messageContent.getFileName()
        // Size the box to the thumbnail, not the video: a mismatched one would be letterboxed.
        val thumbnailInfo = messageContent.videoInfo?.thumbnailInfo?.takeIf { it.width > 0 && it.height > 0 }
        val thumbnailData = ImageContentRenderer.Data(
                eventId = informationData.eventId,
                stableId = informationData.stableId,
                filename = mediaFilename,
                mimeType = messageContent.mimeType,
                url = messageContent.videoInfo?.getThumbnailUrl(),
                elementToDecrypt = messageContent.videoInfo?.thumbnailFile?.toElementToDecrypt(),
                height = thumbnailInfo?.height ?: messageContent.videoInfo?.height,
                maxHeight = maxHeight,
                width = thumbnailInfo?.width ?: messageContent.videoInfo?.width,
                maxWidth = maxWidth,
                allowNonMxcUrls = informationData.sendState.allowsLocalMediaUrl(messageContent.videoInfo?.getThumbnailUrl()),
                blurHash = messageContent.videoInfo?.blurHash,
                preservedVideo = preservedMediaFor(informationData),
        )
        DebugLog.i {
            "UPLOADPREVIEW timeline video event=${informationData.eventId} state=${informationData.sendState} " +
                    "video=${messageContent.videoInfo?.width}x${messageContent.videoInfo?.height} " +
                    "thumbnail=${thumbnailData.width}x${thumbnailData.height} url=${thumbnailData.url} local=${thumbnailData.allowNonMxcUrls}"
        }

        val videoData = VideoContentRenderer.Data(
                eventId = informationData.eventId,
                filename = mediaFilename,
                mimeType = messageContent.mimeType,
                url = messageContent.getFileUrl(),
                elementToDecrypt = messageContent.encryptedFileInfo?.toElementToDecrypt(),
                thumbnailMediaData = thumbnailData,
                durationMs = messageContent.videoInfo?.duration?.toLong()
        )

        val isReply = messageContent.relatesTo?.inReplyTo?.eventId != null
        val renderedCaption = renderCaption(
                body = messageContent.getCaption(isReply).orEmpty(),
                formattedBody = messageContent.getFormattedCaption(isReply),
                informationData = informationData,
                callback = callback,
        )

        val hideMedia = shouldHideMedia(informationData)
        if (!readyToShowMedia(thumbnailData, ImageContentRenderer.Mode.THUMBNAIL, informationData)) return null

        return MessageImageVideoItem_()
                .leftGuideline(avatarSizeProvider.leftGuideline)
                .attributes(attributes)
                .imageContentRenderer(imageContentRenderer)
                .contentUploadStateTrackerBinder(contentUploadStateTrackerBinder)
                .hideMedia(hideMedia)
                .hiddenMediaSolidColor(vectorPreferences.useSolidColorForHiddenMedia())
                .mediaRevealManager(mediaContentRevealManager)
                .playable(true)
                .handsOverToViewer(videoData.hasPoster)
                .mediaDurationMs(messageContent.videoInfo?.duration ?: 0)
                .highlighted(highlight)
                .mediaData(thumbnailData)
                .caption(renderedCaption?.epoxy)
                .captionUseBigFont(renderedCaption?.useBigFont == true)
                .captionMarkwonPlugins(htmlRenderer.get().plugins)
                .captionMovementMethod(createLinkMovementMethod(callback))
                .previewUrlRetriever(callback?.getPreviewUrlRetriever())
                .previewUrlCallback(callback)
                .apply {
                    if (!informationData.sendState.isSending()) {
                        clickListener { view ->
                            callback?.onVideoMessageClicked(messageContent, videoData, view.findViewById(R.id.messageThumbnailView), emptyList())
                        }
                    }
                }
    }

    private fun buildGalleryMessageItem(
            roomId: String,
            messageContent: MessageGalleryContent,
            informationData: MessageInformationData,
            highlight: Boolean,
            callback: TimelineEventController.Callback?,
            attributes: AbsMessageItem.Attributes,
    ): VectorEpoxyModel<*>? {
        val items = messageContent.galleryItems()
        if (items.isEmpty()) {
            return buildNotHandledMessageItem(messageContent, informationData, highlight, callback, attributes)
        }
        val (maxWidth, maxHeight) = timelineMediaSizeProvider.getMaxSize()
        val allowNonMxcUrls = informationData.sendState.allowsLocalMediaUrl(
                *items.flatMap { listOf(it.getFileUrl(), (it as? MessageVideoContent)?.videoInfo?.getThumbnailUrl()) }.toTypedArray()
        )

        fun thumbnailDataFor(item: MessageWithAttachmentContent, index: Int): ImageContentRenderer.Data {
            return galleryTileThumbnailData(
                    item = item,
                    index = index,
                    eventId = informationData.eventId,
                    stableId = informationData.stableId,
                    maxWidth = maxWidth,
                    maxHeight = maxHeight,
                    allowNonMxcUrls = allowNonMxcUrls,
            )
        }

        fun videoDataFor(item: MessageVideoContent, index: Int): VideoContentRenderer.Data {
            return VideoContentRenderer.Data(
                    eventId = informationData.eventId,
                    galleryIndex = index,
                    filename = item.getFileName(),
                    mimeType = item.mimeType,
                    url = item.getFileUrl(),
                    elementToDecrypt = item.encryptedFileInfo?.toElementToDecrypt(),
                    thumbnailMediaData = thumbnailDataFor(item, index),
                    durationMs = item.videoInfo?.duration?.toLong(),
            )
        }

        val tiles = messageContent.toGalleryTiles(
                eventId = informationData.eventId,
                stableId = informationData.stableId,
                maxWidth = maxWidth,
                maxHeight = maxHeight,
                allowNonMxcUrls = allowNonMxcUrls,
                items = items,
        )
        val hideMedia = shouldHideMedia(informationData)
        // Same gate as a single image: a local echo waits until there is a thumbnail to draw.
        if (tiles.any { tile ->
                    tile.mediaData?.let {
                        // The mode a tile is actually rendered in, or the gate warms a cache entry
                        // the bind never asks for and holds the row back for nothing.
                        !readyToShowMedia(it, ImageContentRenderer.previewMode(isSticker = false, mimeType = it.mimeType), informationData)
                    } == true
                }) {
            return null
        }

        val caption = messageContent.galleryCaption(items)
        val renderedCaption = caption?.let {
            renderCaption(
                    body = it,
                    formattedBody = messageContent.matrixFormattedBody,
                    informationData = informationData,
                    callback = callback,
            )
        }

        // The same predicate the media viewer's own fan-out uses, so page indexes line up.
        val inMemory: List<AttachmentData> = items.mapIndexedNotNull { index, item ->
            if (!isGalleryViewerPage(item)) return@mapIndexedNotNull null
            when (item) {
                is MessageVideoContent -> videoDataFor(item, index)
                else -> thumbnailDataFor(item, index)
            }
        }

        return MessageGalleryItem_()
                .attributes(attributes)
                .leftGuideline(avatarSizeProvider.leftGuideline)
                .imageContentRenderer(imageContentRenderer)
                .contentUploadStateTrackerBinder(contentUploadStateTrackerBinder)
                .highlighted(highlight)
                .tiles(tiles)
                .maxWidth(maxWidth)
                .hideMedia(hideMedia)
                .hideMediaSolidColor(vectorPreferences.useSolidColorForHiddenMedia())
                .caption(renderedCaption?.epoxy)
                .captionUseBigFont(renderedCaption?.useBigFont == true)
                .captionMarkwonPlugins(htmlRenderer.get().plugins)
                .captionMovementMethod(createLinkMovementMethod(callback))
                .previewUrlRetriever(callback?.getPreviewUrlRetriever())
                .previewUrlCallback(callback)
                .apply {
                    if (!informationData.sendState.isSending()) {
                        tileClickListener { index, view ->
                            val imageView = view as? ImageView
                            when (val item = items.getOrNull(index)) {
                                is MessageVideoContent -> {
                                    val thumb = tiles.getOrNull(index)?.mediaData ?: thumbnailDataFor(item, index)
                                    when {
                                        imageView != null && imageContentRenderer.isRetrying(imageView) -> Unit
                                        imageView != null && imageContentRenderer.isFailed(imageView, thumb) -> imageContentRenderer.retry(imageView)
                                        else -> callback?.onVideoMessageClicked(item, videoDataFor(item, index), view, inMemory)
                                    }
                                }
                                is MessageImageInfoContent -> {
                                    val data = tiles.getOrNull(index)?.mediaData ?: thumbnailDataFor(item, index)
                                    when {
                                        imageView != null && imageContentRenderer.isRetrying(imageView) -> Unit
                                        imageView != null && imageContentRenderer.isFailed(imageView, data) -> imageContentRenderer.retry(imageView)
                                        else -> callback?.onImageMessageClicked(item, data, view, inMemory)
                                    }
                                }
                                is MessageAudioContent -> callback?.onAudioMessageClicked(
                                        AudioGalleryData(roomId, informationData.eventId,
                                                item, informationData.stableId, index))
                                is MessageWithAttachmentContent ->
                                    callback?.onTimelineItemAction(RoomDetailAction.DownloadOrOpen(informationData.eventId, informationData.senderId, item))
                                else -> Unit
                            }
                        }
                    }
                    tileLongClickListener { index ->
                        callback?.onGalleryItemLongClicked(informationData, index) ?: false
                    }
                }
    }

    private fun buildItemForTextContent(
            messageContent: MessageTextContent,
            informationData: MessageInformationData,
            highlight: Boolean,
            callback: TimelineEventController.Callback?,
            attributes: AbsMessageItem.Attributes,
    ): VectorEpoxyModel<*>? {
        messageTranslationStore.get(informationData.eventId)?.let { translation ->
            return buildTranslatedItem(translation, informationData, highlight, callback, attributes)
        }
        // PGP-over-plaintext: replace the armored body with the decrypted plaintext (or a
        // placeholder while OpenKeychain works / on failure). The lock badge is rendered
        // separately in the shield slot — this only touches the bubble text.
        if (informationData.isPgp) {
            // Prefer the encrypted formatted_body: once decrypted it's the rendered HTML the sender
            // intended (the body only carries the markdown source). Goes through the retriever under a
            // distinct cache key so it doesn't collide with the body and invalidation stays targeted to
            // this event. Only a clean armored block qualifies — QuickMedia's formatted_body is the
            // body's ciphertext re-encoded with <br>/<mx-reply>, which can't decrypt; fall back to body.
            val formattedArmored = messageContent.matrixFormattedBody
                    ?.takeIf { PgpUtils.bodyContainsPgp(it) && !it.contains("<br") && !it.contains("<mx-reply") }
            val retriever = callback?.getPgpDecryptionRetriever()
            if (formattedArmored != null && retriever != null) {
                val armored = PgpUtils.extractArmoredBlock(formattedArmored) ?: formattedArmored
                val state = retriever.getOrRequest(informationData.eventId, armored, cacheKey = informationData.stableId + PGP_FORMATTED_CACHE_SUFFIX)
                if (state is PgpDecryptionRetriever.State.Decrypted) {
                    return buildFormattedTextItem(state.text, informationData, highlight, callback, attributes)
                }
            }
            buildPgpBody(messageContent.body.withoutPerMessageProfileFallback(informationData), informationData, callback)?.let { pgpBody ->
                return buildMessageTextItem(pgpBody, false, informationData, highlight, callback, attributes)
            }
        }
        val matrixFormattedBody = messageContent.matrixFormattedBody?.withoutPerMessageProfileFallback(informationData)
        val replyToContent = messageContent.relatesTo?.inReplyTo
        return if (matrixFormattedBody != null) {
            buildFormattedTextItem(matrixFormattedBody, informationData, highlight, callback, attributes)
        } else {
            // Strip any legacy "> <@user:server> …" reply fallback prefix from the plain body; the
            // replied-to preview is rendered separately by InReplyToView.
            val rawBody = messageContent.body.withoutPerMessageProfileFallback(informationData)
            val body = if (replyToContent?.eventId != null) ContentUtils.extractUsefulTextFromReply(rawBody) else rawBody
            buildMessageTextItem(body, false, informationData, highlight, callback, attributes)
        }
    }

    // Returns the text to show for a PGP message, or null to fall through to normal rendering
    // (auto-decrypt disabled -> show the raw armored body as-is).
    private fun buildPgpBody(
            body: String,
            informationData: MessageInformationData,
            callback: TimelineEventController.Callback?,
    ): CharSequence? {
        val retriever = callback?.getPgpDecryptionRetriever() ?: return null
        val armored = PgpUtils.extractArmoredBlock(body) ?: body
        return when (val state = retriever.getOrRequest(informationData.eventId, armored, cacheKey = informationData.stableId)) {
            null -> null
            is PgpDecryptionRetriever.State.Decrypted -> state.text
            is PgpDecryptionRetriever.State.Pending -> stringProvider.getString(CommonStrings.pgp_decrypting)
            is PgpDecryptionRetriever.State.NeedsInteraction -> stringProvider.getString(CommonStrings.encrypted_message)
            is PgpDecryptionRetriever.State.Failed -> stringProvider.getString(CommonStrings.pgp_decryption_failed)
        }
    }

    private fun buildFormattedTextItem(
            matrixFormattedBody: String,
            informationData: MessageInformationData,
            highlight: Boolean,
            callback: TimelineEventController.Callback?,
            attributes: AbsMessageItem.Attributes,
            noticeStyle: Boolean = false,
            translation: im.vector.app.features.translation.MessageTranslationStore.Translation? = null,
    ): MessageTextItem? {
        // Strip any embedded legacy `<mx-reply>`; the replied-to preview is rendered separately by InReplyToView.
        val bareBody = processBodyOfReplyToEventUseCase.stripExistingMxReply(matrixFormattedBody)
        val compressed = htmlCompressor.compress(bareBody)
        val containsTable = compressed.contains("<table", ignoreCase = true)
        val containsCodeBlock = compressed.contains("<pre", ignoreCase = true)
        val pills = pillsPostProcessor.forEvent(informationData.originServerTs)
        val renderedBody = (htmlRenderer.get().render(compressed, pills) as Spanned).trimUncoveredWhitespace()

        val segments = if (containsTable || containsCodeBlock) {
            // Only take the rich path when a top-level table/code block was actually extracted; a nested
            // one stays inline (single Html segment) and keeps the normal footered text rendering.
            HtmlBodySegmenter.segment(compressed).takeIf { segs -> segs.any { it !is BodySegment.Html } }
        } else {
            null
        }
        segments?.let { codeBlockHighlighter.prepare(it) }
        // When the room hides media, inline <img>/emoticons are blocked behind grey placeholders
        // until the message is tapped to reveal (handled in MessageTextItem via mediaRevealManager).
        val blockedBody = if (segments == null && shouldHideMedia(informationData) && compressed.contains("<img", ignoreCase = true)) {
            buildBlockedInlineImagesBody(compressed, pills)
        } else {
            null
        }
        return buildMessageTextItem(
                renderedBody,
                true,
                informationData,
                highlight,
                callback,
                attributes,
                bodySegments = segments,
                noticeStyle = noticeStyle,
                richReplyHeader = null,
                blockedBody = blockedBody,
                translation = translation,
        )
    }

    private fun buildBlockedInlineImagesBody(compressedHtml: String, pills: EventHtmlRenderer.PostProcessor): CharSequence {
        val blockedHtml = compressedHtml.replace(IMG_TAG_REGEX, OBJECT_REPLACEMENT_STRING)
        val rendered = (htmlRenderer.get().render(blockedHtml, pills) as? Spanned) ?: return ""
        val ssb = SpannableStringBuilder(rendered)
        val gray = colorProvider.getColorFromAttribute(im.vector.lib.ui.styles.R.attr.vctr_content_quaternary)
        var idx = ssb.indexOf(OBJECT_REPLACEMENT_CHAR)
        while (idx >= 0) {
            ssb.setSpan(HiddenImageSpan(gray), idx, idx + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            idx = ssb.indexOf(OBJECT_REPLACEMENT_CHAR, idx + 1)
        }
        return ssb.trimUncoveredWhitespace()
    }

    // Trim outer whitespace, but not whitespace covered by a block span — those spans rely
    // on it for line-height / leading-margin math.
    private fun Spanned.trimUncoveredWhitespace(): CharSequence {
        fun Char.isTrimable() = this == '\n' || this == ' ' || this == '\t'
        val coveredRanges =
                getSpans(0, length, LeadingMarginSpan::class.java).map { getSpanStart(it) to getSpanEnd(it) } +
                        getSpans(0, length, LineHeightSpan::class.java).map { getSpanStart(it) to getSpanEnd(it) }
        fun covered(at: Int) = coveredRanges.any { (s, e) -> at in s until e }
        var start = 0
        while (start < length && this[start].isTrimable() && !covered(start)) start++
        var end = length
        while (end > start && this[end - 1].isTrimable() && !covered(end - 1)) end--
        return if (start == 0 && end == length) this else subSequence(start, end)
    }

    private data class RenderedCaption(
            val epoxy: EpoxyCharSequence,
            val bindingOptions: BindingOptions,
            val useBigFont: Boolean,
    )

    /**
     * Renders an optional user-typed caption attached to a media event (MSC2530) into the values
     * for the media Epoxy item's caption attributes — or `null` when there's no caption to render.
     *
     * Uses the same Markwon HTML / textRenderer / linkify / annotateWithEdited pipeline as
     * regular text messages so pills, links, edits, emoji and the big emoji-only rendering all
     * work identically.
     */
    private fun renderCaption(
            body: String,
            formattedBody: String?,
            informationData: MessageInformationData,
            callback: TimelineEventController.Callback?,
    ): RenderedCaption? {
        val fallbackFreeBody = body.withoutPerMessageProfileFallback(informationData)
        if (fallbackFreeBody.isEmpty()) return null
        val translation = messageTranslationStore.get(informationData.eventId)
        // PGP: a captioned media's caption may be an armored block — show the decrypted plaintext
        // (and ignore the armored formatted_body).
        val pgpCaption = if (translation == null) pgpDecryptor.peekDecryptedBody(fallbackFreeBody) else null
        val effectiveBody = translation?.text ?: pgpCaption ?: fallbackFreeBody
        val effectiveFormatted = when {
            translation != null -> translation.formatted
            pgpCaption != null -> null
            else -> formattedBody?.withoutPerMessageProfileFallback(informationData)
        }
        val initialBody: CharSequence = if (effectiveFormatted != null) {
            val compressed = htmlCompressor.compress(effectiveFormatted)
            val raw = htmlRenderer.get().render(compressed, pillsPostProcessor.forEvent(informationData.originServerTs)) as? Spanned
            raw?.trimUncoveredWhitespace() ?: effectiveBody
        } else {
            effectiveBody.withoutTrailingLineBreak()
        }
        val rendered = textRenderer.render(initialBody, informationData.roomMentionSource())
        val bindingOptions = spanUtils.getBindingOptions(rendered)
        val linkified = rendered.linkify(callback)
        val emoteRanges = linkified.emoteRanges()
        val final = annotateWithSuffixes(linkified, callback, informationData, translation)
        return RenderedCaption(
                epoxy = final.prepareForDisplay().toEpoxyCharSequence(),
                bindingOptions = bindingOptions,
                useBigFont = containsOnlyEmojisAndEmotes(linkified, emoteRanges, MAX_NUMBER_OF_EMOJI_FOR_BIG_FONT),
        )
    }

    private fun buildMessageTextItem(
            body: CharSequence,
            isFormatted: Boolean,
            informationData: MessageInformationData,
            highlight: Boolean,
            callback: TimelineEventController.Callback?,
            attributes: AbsMessageItem.Attributes,
            bodySegments: List<BodySegment>? = null,
            noticeStyle: Boolean = false,
            richReplyHeader: CharSequence? = null,
            blockedBody: CharSequence? = null,
            translation: im.vector.app.features.translation.MessageTranslationStore.Translation? = null,
    ): MessageTextItem? {
        val renderedBody = textRenderer.render(if (isFormatted) body else body.withoutTrailingLineBreak(), informationData.roomMentionSource())
        val bindingOptions = im.vector.app.core.utils.PerfTrace.time("build.text.bindingOptions") { spanUtils.getBindingOptions(renderedBody) }
        val linkifiedBody = im.vector.app.core.utils.PerfTrace.time("build.text.linkify") { renderedBody.linkify(callback) }

        val blockedRendered = blockedBody?.let { textRenderer.render(it, informationData.roomMentionSource()) }
        val blockedLinkified = blockedRendered?.linkify(callback)

        // A message of only emoji and/or custom emotes (+ spaces) renders large, like the emoji-only rule.
        val emoteRanges = linkifiedBody.emoteRanges()

        val annotatedBody = annotateWithSuffixes(linkifiedBody, callback, informationData, translation)

        return MessageTextItem_()
                .message(annotatedBody.prepareForDisplay().toEpoxyCharSequence())
                .useBigFont(containsOnlyEmojisAndEmotes(linkifiedBody, emoteRanges, MAX_NUMBER_OF_EMOJI_FOR_BIG_FONT))
                .bindingOptions(bindingOptions)
                .markwonPlugins(htmlRenderer.get().plugins)
                .searchForPills(isFormatted)
                .previewUrlRetriever(callback?.getPreviewUrlRetriever())
                .imageContentRenderer(imageContentRenderer)
                .previewUrlCallback(callback)
                .noticeStyle(noticeStyle)
                .leftGuideline(avatarSizeProvider.leftGuideline)
                .attributes(attributes)
                .highlighted(highlight)
                .movementMethod(createLinkMovementMethod(callback))
                .apply {
                    if (blockedLinkified != null) {
                        blockedMessage(blockedLinkified.toEpoxyCharSequence())
                        blockedBindingOptions(spanUtils.getBindingOptions(blockedLinkified))
                        mediaRevealManager(mediaContentRevealManager)
                    }
                    if (bodySegments != null) {
                        bodySegments(bodySegments)
                        richBodyRenderer(richMessageBodyRenderer)
                        htmlPostProcessors(arrayOf(pillsPostProcessor.forEvent(informationData.originServerTs)))
                        richReplyHeader(richReplyHeader)
                        messageSuffixFormatter.footer(informationData.hasBeenEdited, translation, roomId) {
                            callback?.onEditedDecorationClicked(informationData)
                        }?.let { richFooter(it) }
                        urlClickCallback(callback)
                    }
                }
    }

    // Renders the stored translation instead of the real body.
    private fun buildTranslatedItem(
            translation: im.vector.app.features.translation.MessageTranslationStore.Translation,
            informationData: MessageInformationData,
            highlight: Boolean,
            callback: TimelineEventController.Callback?,
            attributes: AbsMessageItem.Attributes,
            noticeStyle: Boolean = false,
            emoteSender: CharSequence? = null,
            emoteSenderItem: MatrixItem? = informationData.matrixItem,
            emoteSenderBold: Boolean = false,
    ): MessageTextItem? {
        val formatted = translation.formatted
        if (formatted != null && emoteSender == null) {
            return buildFormattedTextItem(formatted, informationData, highlight, callback, attributes, noticeStyle = noticeStyle, translation = translation)
        }
        val body: CharSequence = formatted
                ?.let { htmlRenderer.get().render(htmlCompressor.compress(it), pillsPostProcessor.forEvent(informationData.originServerTs)) }
                ?: translation.text
        return buildMessageTextItem(
                if (emoteSender != null) {
                    body.asEmoteBody(emoteSender, emoteSenderItem?.let { attributes.messageColorProvider.senderNameSpan(it) }, emoteSenderBold)
                } else {
                    body
                },
                formatted != null,
                informationData,
                highlight,
                callback,
                attributes,
                noticeStyle = noticeStyle,
                translation = translation,
        )
    }

    private fun annotateWithSuffixes(
            body: CharSequence,
            callback: TimelineEventController.Callback?,
            informationData: MessageInformationData,
            translation: im.vector.app.features.translation.MessageTranslationStore.Translation?,
    ): CharSequence = messageSuffixFormatter.annotate(body, informationData.hasBeenEdited, translation, roomId) {
        callback?.onEditedDecorationClicked(informationData)
    }

    private fun annotateWithEdited(
            linkifiedBody: CharSequence,
            callback: TimelineEventController.Callback?,
            informationData: MessageInformationData,
    ): CharSequence = messageSuffixFormatter.annotate(linkifiedBody, edited = true, translation = null, roomId = roomId) {
        callback?.onEditedDecorationClicked(informationData)
    }

    private fun buildNoticeMessageItem(
            messageContent: MessageNoticeContent,
            informationData: MessageInformationData,
            highlight: Boolean,
            callback: TimelineEventController.Callback?,
            attributes: AbsMessageItem.Attributes,
    ): MessageTextItem? {
        messageTranslationStore.get(informationData.eventId)?.let { translation ->
            return buildTranslatedItem(translation, informationData, highlight, callback, attributes, noticeStyle = true)
        }
        val matrixFormattedBody = messageContent.matrixFormattedBody?.withoutPerMessageProfileFallback(informationData)
        val replyToContent = messageContent.relatesTo?.inReplyTo
        return if (matrixFormattedBody != null) {
            buildFormattedTextItem(matrixFormattedBody, informationData, highlight, callback, attributes, noticeStyle = true)
        } else {
            val rawBody = messageContent.body.withoutPerMessageProfileFallback(informationData)
            val body = if (replyToContent?.eventId != null) ContentUtils.extractUsefulTextFromReply(rawBody) else rawBody
            buildMessageTextItem(body, false, informationData, highlight, callback, attributes, noticeStyle = true)
        }
    }

    private fun buildEmoteMessageItem(
            messageContent: MessageEmoteContent,
            informationData: MessageInformationData,
            highlight: Boolean,
            callback: TimelineEventController.Callback?,
            attributes: AbsMessageItem.Attributes,
    ): MessageTextItem? {
        // A forwarded emote is the original sender's action, never the forwarder's.
        val forwarded = informationData.forwardedInfo
        val actor = if (forwarded != null) forwarded.senderMatrixItem else informationData.matrixItem
        val senderName = when {
            forwarded == null -> informationData.memberName ?: ""
            actor != null -> actor.displayName ?: actor.id
            else -> stringProvider.getString(CommonStrings.forwarded_emote_generic_sender)
        }
        messageTranslationStore.get(informationData.eventId)?.let { translation ->
            return buildTranslatedItem(
                    translation, informationData, highlight, callback, attributes,
                    emoteSender = senderName, emoteSenderItem = actor, emoteSenderBold = forwarded != null,
            )
        }
        val formattedBody = SpannableStringBuilder(
                messageContent.getHtmlBody(informationData).asEmoteBody(
                        senderName,
                        actor?.let { attributes.messageColorProvider.senderNameSpan(it) },
                        boldSender = forwarded != null,
                )
        )
        val bindingOptions = spanUtils.getBindingOptions(formattedBody)
        val message = formattedBody.linkify(callback)

        return MessageTextItem_()
                .message(
                        (if (informationData.hasBeenEdited) {
                            annotateWithEdited(message, callback, informationData)
                        } else {
                            message
                        }).prepareForDisplay().toEpoxyCharSequence()
                )
                .bindingOptions(bindingOptions)
                .markwonPlugins(htmlRenderer.get().plugins)
                .leftGuideline(avatarSizeProvider.leftGuideline)
                .previewUrlRetriever(callback?.getPreviewUrlRetriever())
                .imageContentRenderer(imageContentRenderer)
                .previewUrlCallback(callback)
                .attributes(attributes)
                .highlighted(highlight)
                .movementMethod(createLinkMovementMethod(callback))
    }

    private fun MessageContentWithFormattedBody.getHtmlBody(informationData: MessageInformationData): CharSequence {
        // Strip the reply fallback (embedded <mx-reply>, or the legacy "> <@user:server> …" body prefix);
        // the replied-to preview is rendered separately by InReplyToView.
        return matrixFormattedBody
                ?.withoutPerMessageProfileFallback(informationData)
                ?.let { processBodyOfReplyToEventUseCase.stripExistingMxReply(it) }
                ?.let { htmlCompressor.compress(it) }
                ?.let { htmlRenderer.get().render(it, pillsPostProcessor.forEvent(informationData.originServerTs)) }
                ?: body.withoutPerMessageProfileFallback(informationData)
                        .let { if (relatesTo?.inReplyTo?.eventId != null) ContentUtils.extractUsefulTextFromReply(it) else it }
                        .withoutTrailingLineBreak()
    }

    private fun buildRedactedItem(
            attributes: AbsMessageItem.Attributes,
            highlight: Boolean,
            redactedText: CharSequence,
    ): RedactedMessageItem? {
        return RedactedMessageItem_()
                .layout(attributes.informationData.messageLayout.layoutRes)
                .leftGuideline(avatarSizeProvider.leftGuideline)
                .attributes(attributes)
                .redactedText(redactedText)
                .highlighted(highlight)
    }

    private fun List<Int?>?.toFft(): List<Int>? {
        return this
                ?.filterNotNull()
                ?.map {
                    // Value comes from AudioWaveformView.MAX_FFT, and 1024 is the max value in the Matrix spec
                    it * AudioWaveformView.MAX_FFT / 1024
                }
    }

    private fun String.withoutPerMessageProfileFallback(informationData: MessageInformationData): String {
        return withoutPerMessageProfileFallback(informationData.perMessageProfileFallback)
    }

    private fun CharSequence.emoteRanges(): List<IntRange> {
        val spanned = this as? Spanned ?: return emptyList()
        return spanned.getSpans(0, spanned.length, EmoteImageSpan::class.java).map { spanned.getSpanStart(it) until spanned.getSpanEnd(it) }
    }

    companion object {
        private const val MAX_NUMBER_OF_EMOJI_FOR_BIG_FONT = 5
        private val IMG_TAG_REGEX = Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE)
        private const val OBJECT_REPLACEMENT_CHAR = '￼'
        private const val OBJECT_REPLACEMENT_STRING = "￼"
        private const val PGP_FORMATTED_CACHE_SUFFIX = "\u0000fmt"
    }
}
