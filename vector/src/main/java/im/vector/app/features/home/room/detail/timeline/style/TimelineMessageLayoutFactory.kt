/*
 * Copyright 2022-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.style

import im.vector.app.core.extensions.getVectorLastMessageContent
import im.vector.app.core.extensions.localDateTime
import im.vector.app.core.resources.DateProvider
import im.vector.app.features.home.room.detail.timeline.factory.TimelineItemFactoryParams
import im.vector.app.features.home.room.detail.timeline.helper.perMessageSenderIdentity
import im.vector.app.features.settings.VectorPreferences
import im.vector.app.features.themes.BubbleThemeUtils
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.events.model.RelationType
import org.matrix.android.sdk.api.session.events.model.isThread
import org.matrix.android.sdk.api.session.room.model.message.MessageContent
import org.matrix.android.sdk.api.session.room.model.message.MessageNoticeContent
import org.matrix.android.sdk.api.session.room.model.message.MessageType
import org.matrix.android.sdk.api.session.room.model.message.MessageVerificationRequestContent
import org.matrix.android.sdk.api.session.room.model.message.MessageWithAttachmentContent
import org.matrix.android.sdk.api.session.room.model.message.getCaption
import org.matrix.android.sdk.api.session.room.model.message.getForwardedInfo
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import org.matrix.android.sdk.api.session.room.timeline.getLastMessageContent
import org.matrix.android.sdk.api.session.room.timeline.isEdition
import org.matrix.android.sdk.api.session.room.timeline.isReply
import org.matrix.android.sdk.api.session.room.timeline.isRootThread
import org.matrix.android.sdk.api.settings.LightweightSettingsStorage
import javax.inject.Inject

class TimelineMessageLayoutFactory @Inject constructor(
        private val session: Session,
        private val layoutSettingsProvider: TimelineLayoutSettingsProvider,
        private val bubbleThemeUtils: BubbleThemeUtils,
        private val vectorPreferences: VectorPreferences,
        private val lightweightSettingsStorage: LightweightSettingsStorage,
) {

    companion object {
        // Can be rendered in bubbles, other types will fallback to default
        private val EVENT_TYPES_WITH_BUBBLE_LAYOUT = setOf(
                EventType.MESSAGE,
                EventType.ENCRYPTED,
                EventType.STICKER,
        ) +
                EventType.POLL_START.values +
                EventType.POLL_END.values +
                EventType.STATE_ROOM_BEACON_INFO.values

        // Can't be rendered in bubbles, so get back to default layout
        private val MSG_TYPES_WITHOUT_BUBBLE_LAYOUT = setOf(
                MessageType.MSGTYPE_VERIFICATION_REQUEST
        )

        // Use the bubble layout but without borders. Photos, videos and galleries are deliberately not
        // here: they get a real bubble like text, so their timestamp sits in the bubble footer rather
        // than overlaid on the media.
        private val MSG_TYPES_WITH_PSEUDO_BUBBLE_LAYOUT = setOf(
                MessageType.MSGTYPE_STICKER_LOCAL,
                MessageType.MSGTYPE_BEACON_INFO,
                MessageType.MSGTYPE_LOCATION,
                MessageType.MSGTYPE_BEACON_LOCATION_DATA,
        )
        private val MSG_TYPES_WITH_TIMESTAMP_INSIDE_MESSAGE = setOf(
                MessageType.MSGTYPE_STICKER_LOCAL,
                MessageType.MSGTYPE_BEACON_INFO,
                MessageType.MSGTYPE_LOCATION,
                MessageType.MSGTYPE_BEACON_LOCATION_DATA,
        )
    }

    data class Presentation(
            val layout: TimelineLayoutSettings,
            val timestamps: Boolean,
            val bubbles: BubbleThemeUtils,
            val sentByMe: Boolean,
            val avatars: Boolean,
            val forceRealBubble: Boolean,
            val timeZone: java.util.TimeZone? = null,
            val timestampOnEveryMessage: Boolean = false,
    )

    fun create(params: TimelineItemFactoryParams, presentation: Presentation? = null): TimelineMessageLayout {
        val event = params.event
        val nextDisplayableEvent = params.nextDisplayableEvent
        val isSentByMe = presentation?.sentByMe ?: (event.root.senderId == session.myUserId)
        val timestamps = presentation?.timestamps ?: vectorPreferences.showMessageTimestamps()
        val everyMessage = timestamps && (presentation?.timestampOnEveryMessage ?: vectorPreferences.showTimestampOnEveryMessage())
        val bubbles = presentation?.bubbles ?: bubbleThemeUtils

        val date = presentation?.timeZone?.let { DateProvider.toLocalDateTime(event.root.originServerTs, it) }
                ?: event.root.localDateTime()
        val nextDate = nextDisplayableEvent?.root?.let { root ->
            presentation?.timeZone?.let { DateProvider.toLocalDateTime(root.originServerTs, it) } ?: root.localDateTime()
        }
        val addDaySeparator = date.toLocalDate() != nextDate?.toLocalDate()

        val isNextMessageReceivedMoreThanOneHourAgo = nextDate?.isBefore(date.minusMinutes(60))
                ?: false

        val showInformation = addDaySeparator ||
                event.senderIdentity() != nextDisplayableEvent.senderIdentity() ||
                nextDisplayableEvent?.root?.getClearType() !in listOf(EventType.MESSAGE, EventType.STICKER, EventType.ENCRYPTED) ||
                isNextMessageReceivedMoreThanOneHourAgo ||
                isTileTypeMessage(nextDisplayableEvent) ||
                nextDisplayableEvent.rendersAsNotice(params) ||
                (nextDisplayableEvent?.isRootThread() ?: false) ||
                event.isRootThread() ||
                (nextDisplayableEvent?.isEdition() ?: false)

        val messageLayout = when (presentation?.layout ?: layoutSettingsProvider.getLayoutSettings()) {
            TimelineLayoutSettings.SC_BUBBLE -> {
                if (event.shouldNeverUseScLayout()) {
                    buildModernLayout(showInformation, timestamps, everyMessage)
                } else {
                    val messageContent = event.getLastMessageContent()
                    val isBubble = event.shouldBuildScBubbleLayout()
                    val singleSidedLayout = bubbles.getBubbleStyle() == BubbleThemeUtils.BUBBLE_STYLE_START
                    val pseudoBubble = presentation?.forceRealBubble != true && messageContent.isScPseudoBubble(event)
                    // Two-sided bubbles already carry a time in every bubble's footer, and a group's first
                    // message keeps it in the sender row.
                    val timeBeside = everyMessage && singleSidedLayout && !showInformation
                    TimelineMessageLayout.ScBubble(
                            showAvatar = showInformation && presentation?.avatars != false,
                            showDisplayName = showInformation && (singleSidedLayout || !messageContent.redundantDisplayName()),
                            showTimestamp = timestamps && (showInformation || !singleSidedLayout || timeBeside),
                            bubbleAppearance = bubbles.getBubbleAppearance(),
                            isIncoming = !isSentByMe,
                            isNotice = messageContent is MessageNoticeContent,
                            reverseBubble = isSentByMe && !singleSidedLayout,
                            singleSidedLayout = singleSidedLayout,
                            isRealBubble = isBubble && !pseudoBubble,
                            isPseudoBubble = pseudoBubble,
                            timestampAsOverlay = messageContent.timestampInsideMessage(),
                            tintOutgoing = bubbles.isOutgoingTintEnabled(),
                            timestampBesideContent = timeBeside,
                    )
                }
            }
            TimelineLayoutSettings.MODERN -> {
                buildModernLayout(showInformation, timestamps, everyMessage)
            }
        }
        return if (messageLayout is TimelineMessageLayout.Default && presentation?.avatars == false) messageLayout.copy(showAvatar = false) else messageLayout
    }

    private fun TimelineEvent?.senderIdentity(): List<Any?>? =
            perMessageSenderIdentity(vectorPreferences.arePerMessageProfilesEnabled())

    // Mirrors MessageItemFactory's fallbacks to a notice/default tile for m.room.message events,
    // which carry no avatar or name and so must not continue a sender's group.
    private fun TimelineEvent?.rendersAsNotice(params: TimelineItemFactoryParams): Boolean {
        if (this == null || root.isRedacted()) return false
        if (root.getClearType() != EventType.MESSAGE) return false
        val content = getVectorLastMessageContent() ?: return true
        if (content.relatesTo?.type == RelationType.REPLACE) return true
        return lightweightSettingsStorage.areThreadMessagesEnabled() && !params.isFromThreadTimeline() && root.isThread()
    }

    /**
     * Dumb layout setting, so non-bubble classes (read receipts, merged headers) can still get basic ScBubble alignment.
     */
    fun createDummy(): TimelineMessageLayout {
        return when (layoutSettingsProvider.getLayoutSettings()) {
            TimelineLayoutSettings.SC_BUBBLE -> {
                val singleSidedLayout = bubbleThemeUtils.getBubbleStyle() == BubbleThemeUtils.BUBBLE_STYLE_START
                TimelineMessageLayout.ScBubble(
                        showAvatar = false,
                        showDisplayName = false,
                        showTimestamp = vectorPreferences.showMessageTimestamps(),
                        bubbleAppearance = bubbleThemeUtils.getBubbleAppearance(),
                        isIncoming = false,
                        isNotice = false,
                        reverseBubble = false,
                        singleSidedLayout = singleSidedLayout,
                        isRealBubble = false,
                        isPseudoBubble = false,
                        timestampAsOverlay = false,
                        tintOutgoing = bubbleThemeUtils.isOutgoingTintEnabled()
                )
            }
            else -> TimelineMessageLayout.Default(
                    showAvatar = false,
                    showDisplayName = false,
                    showTimestamp = false
            )
        }
    }

    private fun MessageContent?.isScPseudoBubble(event: TimelineEvent, ignoreReply: Boolean = false): Boolean {
        if (this == null) return false
        if (event.root.isRedacted()) return false
        val isReply = event.isReply()
        if (!ignoreReply && isReply) return false
        if (this is MessageWithAttachmentContent && !getCaption().isNullOrBlank()) return false
        // The forwarded-from line needs a bubble behind it, like a caption does.
        if (event.root.getClearContent().getForwardedInfo() != null) return false
        return this.msgType in MSG_TYPES_WITH_PSEUDO_BUBBLE_LAYOUT
    }

    private fun MessageContent?.redundantDisplayName(): Boolean {
        if (this == null) return false
        return msgType == MessageType.MSGTYPE_EMOTE
    }

    private fun TimelineEvent.shouldBuildScBubbleLayout(): Boolean {
        if (root.isRedacted()) {
            // Redacted messages always go into bubbles
            return true
        }
        val type = root.getClearType()
        if (type in EVENT_TYPES_WITH_BUBBLE_LAYOUT) {
            val messageContent = getVectorLastMessageContent()
            if (messageContent.isScPseudoBubble(this, true)) return true
            return messageContent?.msgType !in MSG_TYPES_WITHOUT_BUBBLE_LAYOUT
        }
        return false
    }

    private fun TimelineEvent.shouldNeverUseScLayout(): Boolean {
        val messageContent = getLastMessageContent()
        return messageContent?.msgType in MSG_TYPES_WITHOUT_BUBBLE_LAYOUT
    }

    private fun MessageContent?.timestampInsideMessage(): Boolean {
        return when {
            this == null -> false
            else -> msgType in MSG_TYPES_WITH_TIMESTAMP_INSIDE_MESSAGE
        }
    }

    private fun buildModernLayout(showInformation: Boolean, timestamps: Boolean, everyMessage: Boolean): TimelineMessageLayout.Default {
        return TimelineMessageLayout.Default(
                showAvatar = showInformation,
                showDisplayName = showInformation,
                showTimestamp = (showInformation && timestamps) || everyMessage,
                timestampBesideContent = everyMessage && !showInformation,
        )
    }

    /**
     * Tiles type message never show the sender information (like verification request), so we should repeat it for next message
     * even if same sender.
     */
    private fun isTileTypeMessage(event: TimelineEvent?): Boolean {
        return when (event?.root?.getClearType()) {
            EventType.KEY_VERIFICATION_DONE,
            EventType.KEY_VERIFICATION_CANCEL -> true
            EventType.MESSAGE -> {
                event.getVectorLastMessageContent() is MessageVerificationRequestContent
            }
            else -> false
        }
    }
}
