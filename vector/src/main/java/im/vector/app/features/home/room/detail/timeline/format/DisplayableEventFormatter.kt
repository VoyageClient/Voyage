/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.format

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.SpannedString
import android.text.style.ForegroundColorSpan
import android.text.style.URLSpan
import dagger.Lazy
import im.vector.app.R
import im.vector.app.core.extensions.getVectorLastMessageContent
import im.vector.app.core.resources.ColorProvider
import im.vector.app.core.resources.DrawableProvider
import im.vector.app.core.resources.StringProvider
import im.vector.app.features.home.room.detail.timeline.helper.ForwardedMessagePresenter
import im.vector.app.features.home.room.detail.timeline.helper.renderPerMessageProfile
import im.vector.app.features.home.room.detail.timeline.helper.withoutPerMessageProfileFallback
import im.vector.app.features.home.room.detail.timeline.render.EventTextRenderer
import im.vector.app.features.home.room.detail.timeline.render.RoomMentionSource
import im.vector.app.features.home.room.detail.timeline.render.roomMentionSource
import im.vector.app.features.home.room.detail.timeline.tools.inlineCodeBlocks
import im.vector.app.features.home.room.detail.timeline.tools.messageEmojiSpanify
import im.vector.app.features.home.room.detail.timeline.tools.prepareForDisplay
import im.vector.app.features.html.EventHtmlRenderer
import im.vector.app.features.html.PillImageSpan
import im.vector.app.features.html.PillsPostProcessor
import im.vector.app.features.html.copyEmoteImageSpans
import im.vector.app.features.html.highlight.CodeBlockHighlighter
import im.vector.app.features.html.highlight.CodePalette
import im.vector.app.features.html.reusePillsFrom
import im.vector.app.features.pgp.PgpDecryptor
import im.vector.app.features.settings.VectorPreferences
import im.vector.app.features.themes.ThemeUtils
import im.vector.lib.core.utils.text.bidiIsolate
import im.vector.lib.core.utils.text.neutralizeDirectionOverrides
import im.vector.lib.core.utils.text.withUiDirection
import im.vector.lib.strings.CommonStrings
import me.gujun.android.span.span
import org.matrix.android.sdk.api.debug.DebugLog
import org.matrix.android.sdk.api.session.events.model.Event
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.events.model.getMsgType
import org.matrix.android.sdk.api.session.events.model.toModel
import org.matrix.android.sdk.api.session.room.model.message.MessageAudioContent
import org.matrix.android.sdk.api.session.room.model.message.MessageContent
import org.matrix.android.sdk.api.session.room.model.message.MessageContentWithFormattedBody
import org.matrix.android.sdk.api.session.room.model.message.MessagePollContent
import org.matrix.android.sdk.api.session.room.model.message.MessageTextContent
import org.matrix.android.sdk.api.session.room.model.message.MessageType
import org.matrix.android.sdk.api.session.room.model.message.toMessageContentWithFallbacks
import org.matrix.android.sdk.api.session.room.model.relation.ReactionContent
import org.matrix.android.sdk.api.session.room.sender.SenderInfo
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import org.matrix.android.sdk.api.util.ContentUtils
import org.matrix.android.sdk.api.util.MatrixItem
import org.matrix.android.sdk.api.util.toMatrixItem
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

class DisplayableEventFormatter @Inject constructor(
        private val stringProvider: StringProvider,
        private val colorProvider: ColorProvider,
        private val drawableProvider: DrawableProvider,
        private val noticeEventFormatter: NoticeEventFormatter,
        private val decryptionFailureFormatter: DecryptionFailureFormatter,
        private val reactionFormatter: ReactionFormatter,
        private val htmlRenderer: Lazy<EventHtmlRenderer>,
        private val pgpDecryptor: PgpDecryptor,
        private val vectorPreferences: VectorPreferences,
        private val matrixItemColorProvider: im.vector.app.features.home.room.detail.timeline.helper.MatrixItemColorProvider,
        private val messageTranslationStore: im.vector.app.features.translation.MessageTranslationStore,
        private val pillsPostProcessorFactory: PillsPostProcessor.Factory,
        private val textRendererFactory: EventTextRenderer.Factory,
        val forwardedMessages: ForwardedMessagePresenter,
        private val codeBlockHighlighter: CodeBlockHighlighter,
) {

    // Rendered previews, keyed by room + source HTML. The room list re-renders every visible summary
    // on each update, and parsing the same HTML again cost hundreds of ms on the main thread.
    // Must exceed the room count: a full list rebuild walks every room in order, so a smaller LRU evicts
    // each entry before it is reused and every rebuild misses.
    private data class PreviewKey(val roomId: String?, val source: RoomMentionSource, val body: String, val formatted: Boolean)
    private data class PreviewStyle(val themeGeneration: Int, val codePalette: CodePalette)
    private data class CachedPreview(
            val text: SpannedString,
            val hasPills: Boolean,
            val pillRevision: Long,
            val pillColorGeneration: Long,
            val style: PreviewStyle,
    )

    private val previewCache = android.util.LruCache<PreviewKey, CachedPreview>(2048)
    private val pillRevision = AtomicLong()

    // textColorLink and the code colors are stamped into the spans at render time.
    private fun currentPreviewStyle() = PreviewStyle(ThemeUtils.themeGeneration, vectorPreferences.codeBlockPalette())

    private var previewStyle = currentPreviewStyle()
    private var pillColorGeneration = matrixItemColorProvider.changes.value

    /** Rechecks source metadata on resume while retaining the live avatar for unchanged pills. */
    fun invalidatePillPreviews(): Boolean {
        val revision = pillRevision.get()
        val count = previewCache.snapshot().values.count { it.hasPills && it.pillRevision == revision }
        if (count == 0 || !pillRevision.compareAndSet(revision, revision + 1)) return false
        DebugLog.i { "ROOMPREVIEWDBG invalidate reason=resume scope=pills count=$count" }
        return true
    }

    // Per-room pill processors, cached so the room list doesn't rebuild them on every summary render.
    private val pillProcessors = java.util.concurrent.ConcurrentHashMap<String, Pair<PillsPostProcessor, EventTextRenderer>>()

    private fun pillProcessorsFor(roomId: String) = pillProcessors.getOrPut(roomId) {
        pillsPostProcessorFactory.create(roomId) to textRendererFactory.create(roomId)
    }

    private fun formatReaction(roomId: String?, key: String, reactionSenderId: String?): CharSequence =
            reactionFormatter.format(CommonStrings.sent_a_reaction, roomId, key, reactionSenderId)

    /** Who deleted the message, and why, for every surface that shows a deleted message. */
    fun formatRedacted(event: Event): String = noticeEventFormatter.formatRedactedEvent(event)

    fun formatDebugOrUnhandled(event: Event): CharSequence = noticeEventFormatter.formatDebugOrUnhandled(event)

    private fun formatUndecrypted(event: Event): CharSequence = if (event.mCryptoError == null) {
        stringProvider.getString(CommonStrings.encrypted_message_room_list_preview)
    } else {
        decryptionFailureFormatter.format(event)
    }

    fun format(timelineEvent: TimelineEvent, isDm: Boolean, appendAuthor: Boolean, unhandledFallback: Boolean = false): CharSequence {
        if (timelineEvent.root.isRedacted()) {
            return formatRedacted(timelineEvent.root)
        }

        if (timelineEvent.root.isEncrypted() &&
                timelineEvent.root.mxDecryptionResult == null) {
            return formatUndecrypted(timelineEvent.root)
        }

        val renderedProfile = timelineEvent.renderPerMessageProfile(
                timelineEvent.senderInfo.disambiguatedDisplayName,
                vectorPreferences.arePerMessageProfilesEnabled()
        )
        val senderName = renderedProfile.senderName
        val profileFallback = renderedProfile.fallbackDisplayName

        return when (timelineEvent.root.getClearType()) {
            EventType.MESSAGE -> {
                timelineEvent.getVectorLastMessageContent()?.let { messageContent ->
                    val translation = messageTranslationStore.get(timelineEvent)
                    val pgp = if (translation == null) (messageContent as? MessageTextContent)?.let { pgpDecryptor.peekDecryptedBody(it.body) } else null
                    if (pgp != null) {
                        return@let simpleFormat(senderName, pgp, appendAuthor)
                    }
                    when (messageContent.msgType) {
                        MessageType.MSGTYPE_TEXT,
                        MessageType.MSGTYPE_NOTICE -> {
                            val preview = messageContent.previewText(profileFallback, translation)
                            if (preview.formattedBody != null) {
                                // Render the formatted HTML so custom emotes and inline colours survive.
                                simpleFormat(senderName, renderFormattedPreview(timelineEvent.root.roomId, preview.formattedBody, timelineEvent.roomMentionSource()), appendAuthor)
                            } else {
                                simpleFormat(senderName, renderPlainPreview(timelineEvent.root.roomId, preview.body, timelineEvent.roomMentionSource()), appendAuthor)
                            }
                        }
                        MessageType.MSGTYPE_EMOTE -> {
                            val preview = messageContent.previewText(profileFallback, translation)
                            val rendered = if (preview.formattedBody != null) {
                                renderFormattedPreview(timelineEvent.root.roomId, preview.formattedBody, timelineEvent.roomMentionSource())
                            } else {
                                renderPlainPreview(timelineEvent.root.roomId, preview.body, timelineEvent.roomMentionSource())
                            }
                            simpleFormat(forwardedMessages.origin(timelineEvent)?.name ?: senderName, rendered, appendAuthor, isEmote = true)
                        }
                        MessageType.MSGTYPE_VERIFICATION_REQUEST -> {
                            simpleFormat(senderName, stringProvider.getString(CommonStrings.verification_request_room_list_preview), appendAuthor)
                        }
                        MessageType.MSGTYPE_IMAGE -> {
                            simpleFormat(senderName, stringProvider.getString(CommonStrings.sent_an_image), appendAuthor)
                        }
                        MessageType.MSGTYPE_AUDIO -> {
                            when {
                                (messageContent as? MessageAudioContent)?.voiceMessageIndicator == null -> {
                                    simpleFormat(senderName, stringProvider.getString(CommonStrings.sent_an_audio_file), appendAuthor)
                                }
                                else -> {
                                    simpleFormat(senderName, stringProvider.getString(CommonStrings.sent_a_voice_message), appendAuthor)
                                }
                            }
                        }
                        MessageType.MSGTYPE_VIDEO -> {
                            simpleFormat(senderName, stringProvider.getString(CommonStrings.sent_a_video), appendAuthor)
                        }
                        MessageType.MSGTYPE_FILE -> {
                            simpleFormat(senderName, stringProvider.getString(CommonStrings.sent_a_file), appendAuthor)
                        }
                        MessageType.MSGTYPE_GALLERY,
                        MessageType.MSGTYPE_GALLERY_STABLE -> {
                            simpleFormat(senderName, stringProvider.getString(CommonStrings.sent_a_gallery), appendAuthor)
                        }
                        MessageType.MSGTYPE_LOCATION -> {
                            simpleFormat(senderName, stringProvider.getString(CommonStrings.location_room_list_preview), appendAuthor)
                        }
                        else -> {
                            simpleFormat(senderName, messageContent.body.withoutPerMessageProfileFallback(profileFallback), appendAuthor)
                        }
                    }
                } ?: simpleFormat(senderName, noticeEventFormatter.formatMalformedMessage(), appendAuthor)
            }
            EventType.STICKER -> {
                simpleFormat(senderName, stringProvider.getString(CommonStrings.send_a_sticker), appendAuthor)
            }
            EventType.REACTION -> {
                timelineEvent.root.getClearContent().toModel<ReactionContent>()?.relatesTo?.let {
                    simpleFormat(senderName, formatReaction(timelineEvent.root.roomId, it.key, timelineEvent.root.senderId), appendAuthor)
                } ?: span { }
            }
            EventType.KEY_VERIFICATION_CANCEL,
            EventType.KEY_VERIFICATION_DONE -> {
                // cancel and done can appear in timeline, so should have representation
                simpleFormat(senderName, stringProvider.getString(CommonStrings.sent_verification_conclusion), appendAuthor)
            }
            EventType.KEY_VERIFICATION_START,
            EventType.KEY_VERIFICATION_ACCEPT,
            EventType.KEY_VERIFICATION_MAC,
            EventType.KEY_VERIFICATION_KEY,
            EventType.KEY_VERIFICATION_READY,
            EventType.CALL_CANDIDATES -> {
                span { }
            }
            in EventType.POLL_START.values -> {
                (timelineEvent.getVectorLastMessageContent() as? MessagePollContent)?.getBestPollCreationInfo()?.question?.getBestQuestion()
                        ?: stringProvider.getString(CommonStrings.sent_a_poll)
            }
            in EventType.POLL_RESPONSE.values -> {
                stringProvider.getString(CommonStrings.poll_response_room_list_preview)
            }
            in EventType.POLL_END.values -> {
                stringProvider.getString(CommonStrings.poll_end_room_list_preview)
            }
            in EventType.STATE_ROOM_BEACON_INFO.values -> {
                simpleFormat(senderName, stringProvider.getString(CommonStrings.live_location_room_list_preview), appendAuthor)
            }
            in EventType.ELEMENT_CALL_NOTIFY.values -> {
                simpleFormat(senderName, stringProvider.getString(CommonStrings.call_unsupported), appendAuthor)
            }
            else -> {
                val formatted = noticeEventFormatter.format(timelineEvent, isDm)
                when {
                    // Not span{} — it wouldn't preserve the emoji ReplacementSpans (names in "X joined" etc.).
                    formatted != null -> formatted.prepareForDisplay()
                    // Reply previews want unhandled/debug events to read as they do in the timeline,
                    // rather than collapsing to an empty header; other callers keep the blank fallback.
                    unhandledFallback -> noticeEventFormatter.formatDebugOrUnhandled(timelineEvent.root)
                    else -> span { }
                }
            }
        }
    }

    // Styled like the timeline's emote: italic, led by the sender's name in their color.
    private fun CharSequence.asThreadSummaryEmote(event: Event, sender: SenderInfo?): CharSequence {
        val item = sender?.toMatrixItem() ?: MatrixItem.UserItem(event.senderId.orEmpty())
        return forwardedMessages.emoteBody(event, this, sender?.disambiguatedDisplayName ?: item.id, item)
    }

    fun formatThreadSummary(
            event: Event?,
            latestEdition: String? = null,
            sender: SenderInfo? = null,
    ): CharSequence {
        event ?: return ""

        // There event have been edited
        if (latestEdition != null) {
            val rendered = renderFormattedPreview(event.roomId, latestEdition, event.roomMentionSource())
            return if (event.getMsgType() == MessageType.MSGTYPE_EMOTE) rendered.asThreadSummaryEmote(event, sender) else rendered
        }

        // The event have been redacted
        if (event.isRedacted()) {
            return formatRedacted(event)
        }

        // The event is encrypted
        if (event.isEncrypted() &&
                event.mxDecryptionResult == null) {
            return formatUndecrypted(event)
        }

        return when (event.getClearType()) {
            EventType.MESSAGE -> {
                event.getClearContent()?.toMessageContentWithFallbacks()?.let { messageContent ->
                    when (messageContent.msgType) {
                        MessageType.MSGTYPE_TEXT,
                        MessageType.MSGTYPE_NOTICE,
                        MessageType.MSGTYPE_EMOTE -> {
                            val preview = messageContent.previewText()
                            val rendered = if (preview.formattedBody != null) {
                                renderFormattedPreview(event.roomId, preview.formattedBody, event.roomMentionSource())
                            } else {
                                renderPlainPreview(event.roomId, preview.body, event.roomMentionSource())
                            }
                            if (messageContent.msgType == MessageType.MSGTYPE_EMOTE) rendered.asThreadSummaryEmote(event, sender) else rendered
                        }
                        MessageType.MSGTYPE_VERIFICATION_REQUEST -> {
                            stringProvider.getString(CommonStrings.verification_request_room_list_preview)
                        }
                        MessageType.MSGTYPE_IMAGE -> {
                            stringProvider.getString(CommonStrings.sent_an_image)
                        }
                        MessageType.MSGTYPE_AUDIO -> {
                            if ((messageContent as? MessageAudioContent)?.voiceMessageIndicator != null) {
                                stringProvider.getString(CommonStrings.sent_a_voice_message)
                            } else {
                                stringProvider.getString(CommonStrings.sent_an_audio_file)
                            }
                        }
                        MessageType.MSGTYPE_VIDEO -> {
                            stringProvider.getString(CommonStrings.sent_a_video)
                        }
                        MessageType.MSGTYPE_FILE -> {
                            stringProvider.getString(CommonStrings.sent_a_file)
                        }
                        MessageType.MSGTYPE_GALLERY,
                        MessageType.MSGTYPE_GALLERY_STABLE -> {
                            stringProvider.getString(CommonStrings.sent_a_gallery)
                        }
                        MessageType.MSGTYPE_LOCATION -> {
                            stringProvider.getString(CommonStrings.location_room_list_preview)
                        }
                        else -> {
                            messageContent.body
                        }
                    }
                } ?: noticeEventFormatter.formatMalformedMessage()
            }
            EventType.STICKER -> {
                stringProvider.getString(CommonStrings.send_a_sticker)
            }
            EventType.REACTION -> {
                event.getClearContent().toModel<ReactionContent>()?.relatesTo?.let {
                    formatReaction(event.roomId, it.key, event.senderId)
                } ?: span { }
            }
            in EventType.POLL_START.values -> {
                event.getClearContent().toModel<MessagePollContent>(catchError = true)?.getBestPollCreationInfo()?.question?.getBestQuestion()
                        ?: stringProvider.getString(CommonStrings.sent_a_poll)
            }
            in EventType.POLL_RESPONSE.values -> {
                stringProvider.getString(CommonStrings.poll_response_room_list_preview)
            }
            in EventType.POLL_END.values -> {
                stringProvider.getString(CommonStrings.poll_end_room_list_preview)
            }
            in EventType.STATE_ROOM_BEACON_INFO.values -> {
                stringProvider.getString(CommonStrings.live_location_room_list_preview)
            }
            in EventType.ELEMENT_CALL_NOTIFY.values -> {
                stringProvider.getString(CommonStrings.call_unsupported)
            }
            else -> {
                span {
                }
            }
        }
    }

    private class PreviewText(val formattedBody: String?, val body: String)

    // Strip the reply fallback so the preview shows the reply's own content, not the quoted message: the
    // <mx-reply> block from the formatted body, or the legacy "> <@user>" prefix from the plain body.
    private fun MessageContent.previewText(
            profileFallback: String? = null,
            translation: im.vector.app.features.translation.MessageTranslationStore.Translation? = null,
    ): PreviewText {
        // Translated from the reply-stripped, fallback-free body already.
        if (translation != null) return PreviewText(translation.formatted, translation.text)
        val isReply = relatesTo?.inReplyTo?.eventId != null
        val formattedBody = (this as? MessageContentWithFormattedBody)?.matrixFormattedBody?.takeIf { it.isNotBlank() }
                ?.withoutPerMessageProfileFallback(profileFallback)
                ?.let { ContentUtils.extractUsefulTextFromHtmlReply(it) }
        val rawBody = body.withoutPerMessageProfileFallback(profileFallback)
        val previewBody = if (isReply) ContentUtils.extractUsefulTextFromReply(rawBody) else rawBody
        return PreviewText(formattedBody, previewBody)
    }

    // Render a formatted preview the way the timeline does: mentions/rooms become pills (pillsPostProcessor),
    // matrix.to message links become "Message in Room" pills (EventTextRenderer), then bare links get coloured.
    private fun renderFormattedPreview(roomId: String?, formattedBody: String, source: RoomMentionSource): CharSequence =
            cachedPreview(PreviewKey(roomId, source, formattedBody, formatted = true)) {
                codeBlockHighlighter.prepareHtml(formattedBody)
                // The link colour pass needs the block code spans that sanitizing will drop.
                val rendered = if (roomId == null) {
                    htmlRenderer.get().render(formattedBody)
                } else {
                    val (pills, textRenderer) = pillProcessorsFor(roomId)
                    textRenderer.render(htmlRenderer.get().render(formattedBody, pills), source)
                }
                rendered.colorLinks().sanitizeForPreview().flattenForPreview().trimForPreview()
            }

    private inline fun cachedPreview(key: PreviewKey, render: () -> CharSequence): CharSequence {
        val style = currentPreviewStyle()
        if (style != previewStyle) {
            DebugLog.i {
                "ROOMPREVIEWDBG invalidate scope=all themeChanged=${style.themeGeneration != previewStyle.themeGeneration} " +
                        "paletteChanged=${style.codePalette != previewStyle.codePalette}"
            }
            previewStyle = style
        }
        val colorGeneration = matrixItemColorProvider.changes.value
        if (colorGeneration != pillColorGeneration) {
            pillColorGeneration = colorGeneration
            DebugLog.i { "ROOMPREVIEWDBG invalidate reason=name-colors scope=pills" }
        }
        val revision = pillRevision.get()
        val previous = previewCache.get(key)
        // EmojiCompat mutates the text, and an emote span owns a single view's image request and fade.
        if (previous != null && previous.style == style &&
                (!previous.hasPills || (previous.pillRevision == revision && previous.pillColorGeneration == colorGeneration))) {
            tracePillPreview(previous.text, "cache-hit")
            return previous.text.copyEmoteImageSpans() ?: SpannableStringBuilder(previous.text)
        }
        val fresh = render()
        val rendered = if (previous != null && fresh is Spanned) {
            val reusePlaceholders = previous.style.themeGeneration == style.themeGeneration && previous.pillColorGeneration == colorGeneration
            fresh.reusePillsFrom(reusePlaceholders, sameRanges = true) { previous.text }
        } else {
            fresh
        }
        val hasPills = rendered is Spanned && rendered.getSpans(0, rendered.length, PillImageSpan::class.java).isNotEmpty()
        // Plain previews too: each still costs a permalink scan, two linkify passes and emoji processing,
        // repeated for every row on each main-thread room-list build.
        val text = SpannedString((rendered as? Spanned)?.copyEmoteImageSpans() ?: rendered)
        previewCache.put(key, CachedPreview(text, hasPills, revision, colorGeneration, style))
        tracePillPreview(rendered, if (key.formatted) "formatted" else "plain")
        return rendered
    }

    // Block-level spans don't render in a one-line preview: a blockquote draws its stripe/indent and a
    // code block fills a full-width background bar, so drop those (keeping inline content — pills,
    // emotes, links, inline code, bold/italic) and show a code block as inline code. The spoiler span
    // is kept so it stays hidden; its blur is made to render by giving the room-list TextView a
    // software layer (see RoomSummaryItem).
    private fun CharSequence.sanitizeForPreview(): CharSequence {
        val spanned = this as? Spanned ?: return this
        val codeBlocks = spanned.getSpans(0, spanned.length, im.vector.app.features.html.HtmlCodeSpan::class.java).filter { it.isBlock }
        val blocks = spanned.getSpans(0, spanned.length, im.vector.app.features.html.QuoteMarginSpan::class.java).toList() +
                // Paragraph vertical padding renders as a blank line above/below in the one-line preview.
                spanned.getSpans(0, spanned.length, me.gujun.android.span.style.VerticalPaddingSpan::class.java).toList() +
                // A heading scales the text and reserves its own line height, growing the whole row.
                spanned.getSpans(0, spanned.length, io.noties.markwon.core.spans.HeadingSpan::class.java).toList() +
                // A formula is one atomic ReplacementSpan: an ellipsized preview too narrow to fit it
                // whole drops it and shows only "…". Without the span its LaTeX source stays as text.
                spanned.getSpans(0, spanned.length, io.noties.markwon.ext.latex.JLatexAsyncDrawableSpan::class.java).toList()
        if (blocks.isEmpty() && codeBlocks.isEmpty()) return this
        val builder = this as? SpannableStringBuilder ?: SpannableStringBuilder(this)
        blocks.forEach { builder.removeSpan(it) }
        val (multiLine, singleLine) = codeBlocks.partition { span ->
            builder.subSequence(builder.getSpanStart(span), builder.getSpanEnd(span)).trim().contains('\n')
        }
        // A multi-line block run together on one line reads as garbage, so it's named instead.
        multiLine.sortedByDescending { builder.getSpanStart(it) }.forEach { span ->
            val start = builder.getSpanStart(span)
            val end = builder.getSpanEnd(span)
            builder.removeSpan(span)
            builder.replace(start, end, " ${stringProvider.getString(CommonStrings.code_block_room_list_preview)} ")
        }
        builder.inlineCodeBlocks(singleLine)
        return builder
    }

    // Plain-text preview: still run the text renderer so a bare permalink / @room pills, then colour links.
    private fun renderPlainPreview(roomId: String?, plainBody: String, source: RoomMentionSource): CharSequence =
            cachedPreview(PreviewKey(roomId, source, plainBody, formatted = false)) {
                val resolved = if (roomId == null) plainBody else pillProcessorsFor(roomId).second.render(plainBody, source)
                resolved.colorLinks().flattenForPreview().trimForPreview()
            }

    private fun tracePillPreview(text: CharSequence, source: String) {
        if (!DebugLog.enabled || text !is Spanned) return
        val pills = text.getSpans(0, text.length, PillImageSpan::class.java)
        if (pills.isNotEmpty()) {
            DebugLog.i {
                "ROOMPREVIEWDBG render source=$source pillCount=${pills.size} firstSpan=${System.identityHashCode(pills.first())}"
            }
        }
    }

    // The room-list / thread preview is a single line, so a block element (blockquote, code, list) must
    // not break onto its own line below "Name:". Collapse any run of whitespace containing a newline to a
    // single space, dropping it entirely at the edges, while preserving emote/pill spans.
    private fun CharSequence.flattenForPreview(): CharSequence {
        if (indexOf('\n') < 0 && indexOf('\r') < 0) return this
        val builder = this as? SpannableStringBuilder ?: SpannableStringBuilder(this)
        fun Char.isFlattenable() = this == '\n' || this == '\r' || this == ' ' || this == '\t'
        var i = 0
        while (i < builder.length) {
            if (builder[i] == '\n' || builder[i] == '\r') {
                var j = i + 1
                while (j < builder.length && builder[j].isFlattenable()) j++
                val replacement = if (i == 0 || j >= builder.length) "" else " "
                builder.replace(i, j, replacement)
                i += replacement.length
            } else {
                i++
            }
        }
        return builder
    }

    // Strip outer whitespace so the preview doesn't render with leading/trailing padding — the timeline
    // trims the same way (MessageItemFactory.trimUncoveredWhitespace); flattenForPreview only drops
    // newline runs, leaving bare leading/trailing spaces/tabs (and it early-returns when there's no
    // newline at all). subSequence keeps the emote/pill spans.
    private fun CharSequence.trimForPreview(): CharSequence {
        fun Char.isTrimable() = this == '\n' || this == '\r' || this == ' ' || this == '\t'
        var start = 0
        while (start < length && this[start].isTrimable()) start++
        var end = length
        while (end > start && this[end - 1].isTrimable()) end--
        return if (start == 0 && end == length) this else subSequence(start, end)
    }

    // Colour exactly what the timeline linkifies (MatrixLinkify: user/room/event ids and permalinks;
    // VectorLinkify: web URLs, whole email addresses, geo/MSC), so the preview matches the opened
    // message. Previews aren't independently tappable, so every link — including Markwon's own <a>
    // spans — is flattened to a plain colour span.
    private fun CharSequence.colorLinks(): CharSequence {
        val builder = this as? SpannableStringBuilder ?: SpannableStringBuilder(this)
        // Matrix ids first, like the timeline: otherwise the web-URL matcher claims the id's domain half
        org.matrix.android.sdk.api.session.permalinks.MatrixLinkify.addLinks(builder, null)
        im.vector.app.core.linkify.VectorLinkify.addLinks(builder, keepExistingUrlSpan = true)
        val linkColor = colorProvider.getColorFromAttribute(android.R.attr.textColorLink)
        val codeSpans = builder.getSpans(0, builder.length, im.vector.app.features.html.HtmlCodeSpan::class.java)
        val pillSpans = builder.getSpans(0, builder.length, PillImageSpan::class.java)
        val links = builder.getSpans(0, builder.length, URLSpan::class.java).asList() +
                builder.getSpans(0, builder.length, org.matrix.android.sdk.api.session.permalinks.MatrixPermalinkSpan::class.java).asList()
        links.forEach { link ->
            val start = builder.getSpanStart(link)
            val end = builder.getSpanEnd(link)
            builder.removeSpan(link)
            // A URL inside inline code or a code block stays verbatim (as in the timeline), and a match
            // over a pill's alt text would tint the pill's label.
            val covered = codeSpans.any { start < builder.getSpanEnd(it) && builder.getSpanStart(it) < end } ||
                    pillSpans.any { start < builder.getSpanEnd(it) && builder.getSpanStart(it) < end }
            if (!covered) builder.setSpan(ForegroundColorSpan(linkColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return builder
    }

    // An emote keeps its sender prefix even where the author is otherwise omitted — its body reads as an
    // action attributed to the sender, italicized the way the timeline renders it.
    private fun simpleFormat(senderName: String, body: CharSequence, appendAuthor: Boolean, isEmote: Boolean = false): CharSequence {
        val emojiBody = body.prepareForDisplay()
        if (!appendAuthor && !isEmote) return emojiBody
        // SpannableStringBuilder (not the gujun span DSL) so [body]'s emote ReplacementSpans are preserved.
        val line = android.text.SpannableStringBuilder().apply {
            val name = senderName.neutralizeDirectionOverrides()
            append((messageEmojiSpanify?.spanify(name) ?: name).bidiIsolate())
            setSpan(
                    android.text.style.ForegroundColorSpan(colorProvider.getColorFromAttribute(im.vector.lib.ui.styles.R.attr.vctr_content_primary)),
                    0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            append(if (isEmote) " " else ": ")
            append(emojiBody.bidiIsolate())
        }.withUiDirection()
        return android.text.SpannableStringBuilder(line).apply {
            if (isEmote) {
                setSpan(
                        android.text.style.StyleSpan(android.graphics.Typeface.ITALIC),
                        0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
    }
}
