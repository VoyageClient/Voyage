/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail

import android.net.Uri
import im.vector.app.core.platform.VectorViewModelAction
import org.matrix.android.sdk.api.debug.DiagnosticContext
import org.matrix.android.sdk.api.session.content.ContentAttachmentData
import org.matrix.android.sdk.api.session.room.model.message.MessageWithAttachmentContent
import org.matrix.android.sdk.api.session.room.timeline.Timeline
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import org.matrix.android.sdk.api.session.widgets.model.Widget
import org.matrix.android.sdk.api.util.MatrixItem

sealed class RoomDetailAction : VectorViewModelAction {
    data class SendMedia(
            val attachments: List<ContentAttachmentData>,
            val compressBeforeSending: Boolean,
            val replyToEvent: TimelineEvent? = null,
            val captionText: CharSequence? = null,
            val captionFormattedText: String? = null,
            val autoMarkdown: Boolean = false,
            // When set, the first attachment replaces this event's media instead of being sent as its own message.
            val editedEventId: String? = null,
            // A caption per attachment, in the same order; [captionText] is the one a gallery sends.
            val captions: List<MediaCaption>? = null,
            val spoilers: List<Boolean>? = null,
    ) : RoomDetailAction()
    data class TimelineEventTurnsVisible(val event: TimelineEvent) : RoomDetailAction()
    data class TimelineEventTurnsInvisible(val event: TimelineEvent) : RoomDetailAction()
    data class LoadMoreTimelineEvents(val direction: Timeline.Direction) : RoomDetailAction()
    data class SendReaction(val targetEventId: String, val reaction: String) : RoomDetailAction()
    data class UndoReaction(val targetEventId: String, val reaction: String, val reason: String? = "") : RoomDetailAction()
    data class RedactAction(val targetEventId: String, val reason: String? = "") : RoomDetailAction()
    data class PinEvent(val eventId: String) : RoomDetailAction()
    data class UnpinEvent(val eventId: String) : RoomDetailAction()
    data class UpdateQuickReactAction(val targetEventId: String, val selectedReaction: String, val add: Boolean) : RoomDetailAction()
    data class NavigateToEvent(
            val eventId: String?,
            val highlight: Boolean,
            val isFirstUnreadEvent: Boolean = false,
            val toRoomStart: Boolean = false,
            val diagnosticOrigin: DiagnosticContext.Origin? = null
    ) : RoomDetailAction()
    object MarkAllAsRead : RoomDetailAction()
    object JumpToBottom : RoomDetailAction()
    data class DownloadOrOpen(val eventId: String, val senderId: String?, val messageFileContent: MessageWithAttachmentContent) : RoomDetailAction()
    object JoinAndOpenReplacementRoom : RoomDetailAction()
    object OnClickMisconfiguredEncryption : RoomDetailAction()
    object AcceptInvite : RoomDetailAction()
    object JoinPreviewedRoom : RoomDetailAction()
    object RejectInvite : RoomDetailAction()

    object EnterTrackingUnreadMessagesState : RoomDetailAction()
    object ExitTrackingUnreadMessagesState : RoomDetailAction()
    object PersistReadMarker : RoomDetailAction()

    data class ResendMessage(val eventId: String) : RoomDetailAction()
    data class SkipCompression(val eventId: String) : RoomDetailAction()
    data class RemoveFailedEcho(val eventId: String) : RoomDetailAction()

    data class VoteToPoll(val eventId: String, val optionKey: String) : RoomDetailAction()

    data class IgnoreUser(val userId: String?) : RoomDetailAction()

    object ResendAll : RoomDetailAction()

    data class AcceptVerificationRequest(val transactionId: String, val otherUserId: String) : RoomDetailAction()
    data class DeclineVerificationRequest(val transactionId: String, val otherUserId: String) : RoomDetailAction()
    data class RequestVerification(val userId: String) : RoomDetailAction()
    data class ResumeVerification(val transactionId: String, val otherUserId: String?) : RoomDetailAction()
    data class TapOnFailedToDecrypt(val eventId: String) : RoomDetailAction()
    data class ReRequestKeys(val eventId: String) : RoomDetailAction()

    object SelectStickerAttachment : RoomDetailAction()
    object OpenIntegrationManager : RoomDetailAction()
    object ManageIntegrations : RoomDetailAction()
    data class RemoveWidget(val widgetId: String) : RoomDetailAction()

    data class EnsureNativeWidgetAllowed(
            val widget: Widget,
            val userJustAccepted: Boolean,
            val grantedEvents: RoomDetailViewEvents
    ) : RoomDetailAction()

    data class JumpToReadReceipt(val userId: String) : RoomDetailAction()
    object QuickActionInvitePeople : RoomDetailAction()
    object QuickActionSetAvatar : RoomDetailAction()
    data class SetAvatarAction(val newAvatarUri: Uri, val newAvatarFileName: String) : RoomDetailAction()
    data class ShowRoomAvatarFullScreen(val matrixItem: MatrixItem?) : RoomDetailAction()

    // Preview URL
    data class DoNotShowPreviewUrlFor(val eventId: String, val url: String) : RoomDetailAction()

    data class ComposerFocusChange(val focused: Boolean) : RoomDetailAction()

    // Failed messages
    object RemoveAllFailedMessages : RoomDetailAction()

    data class RoomUpgradeSuccess(val replacementRoomId: String) : RoomDetailAction()

    // Poll
    data class EndPoll(val eventId: String) : RoomDetailAction()

    // Live Location
    object StopLiveLocationSharing : RoomDetailAction()

    // Mass redaction
    object MassRedactionPauseToggle : RoomDetailAction()
    object MassRedactionCancel : RoomDetailAction()

    data class DismissUserIdentityChange(val userId: String) : RoomDetailAction()
}

data class MediaCaption(
        val text: CharSequence?,
        val formatted: String? = null,
        val autoMarkdown: Boolean = false,
)
