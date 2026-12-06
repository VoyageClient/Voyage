/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.item

import android.os.Parcelable
import im.vector.app.features.home.room.detail.timeline.style.TimelineMessageLayout
import kotlinx.parcelize.Parcelize
import org.matrix.android.sdk.api.session.crypto.attachments.ElementToDecrypt
import org.matrix.android.sdk.api.session.crypto.verification.VerificationState
import org.matrix.android.sdk.api.session.profile.ColorPreference
import org.matrix.android.sdk.api.session.room.send.SendState
import org.matrix.android.sdk.api.util.MatrixItem

@Parcelize
data class MessageInformationData(
        val eventId: String,
        // Survives the local-echo → remote-id swap (see timelineStableId). Key per-message async UI
        // state by this, never by eventId.
        val stableId: String = eventId,
        val senderId: String,
        val sendState: SendState,
        val time: CharSequence? = null,
        val ageLocalTS: Long?,
        val originServerTs: Long? = null,
        val avatarUrl: String?,
        val memberName: CharSequence? = null,
        val messageLayout: TimelineMessageLayout,
        val reactionsSummary: ReactionsSummaryData,
        val pollResponseAggregatedSummary: PollResponseData? = null,
        val hasBeenEdited: Boolean = false,
        val hasPendingEdits: Boolean = false,
        val referencesInfoData: ReferencesInfoData? = null,
        val sentByMe: Boolean,
        val readReceiptAnonymous: AnonymousReadReceipt = AnonymousReadReceipt.NONE,
        val isDirect: Boolean = false,
        val dmChatPartnerId: String? = null,
        // True when the room's media-preview setting hides media: custom image-emoji reactions are
        // then blocked (shown as a ❓) instead of fetched.
        val hideMediaReactions: Boolean = false,
        val isMediaSpoiler: Boolean = false,
        // True when the room hides media and the "hide avatars" toggle is on: the sender avatar is
        // forced to the default placeholder.
        val hideAvatars: Boolean = false,
        val e2eDecoration: E2EDecoration = E2EDecoration.NONE,
        // True when the (non-Matrix-encrypted) message body carries a PGP armored block. Drives
        // the lock shown in the shield slot — independent of Matrix E2EE.
        val isPgp: Boolean = false,
        val sendStateDecoration: SendStateDecoration = SendStateDecoration.NONE,
        val isFirstFromThisSender: Boolean = false,
        val isLastFromThisSender: Boolean = false,
        val messageType: String? = null,
        // Redacted message whose original content was restored; drives the "this was redacted" styling.
        val isRevealedRedaction: Boolean = false,
        // MSC4268: the user who gave us the key to this message, who is also the only one vouching for who sent it.
        val sharedByUserId: String? = null,
        // MSC4553: set when the message is a forward.
        val forwardedInfo: ForwardedInfoData? = null,
        // MSC4522 per-room profile color for the sender, split into its two theme axes so this stays Parcelable.
        val senderColorOnLight: String? = null,
        val senderColorOnDark: String? = null,
        // Travels with [avatarUrl] so a restored-from-parcel item can still decrypt an MSC4529 avatar override.
        val avatarDecryption: ElementToDecrypt? = null,
        val perMessageProfileFallback: String? = null,
        val mentionsRoom: Boolean = false,
        val presentationRoomId: String? = null,
        val isStatic: Boolean = false,
) : Parcelable {

    val matrixItem: MatrixItem
        get() = MatrixItem.UserItem(
                senderId,
                memberName?.toString(),
                avatarUrl.takeUnless { hideAvatars },
                avatarDecryption.takeUnless { hideAvatars },
                colorPreference = ColorPreference(senderColorOnLight, senderColorOnDark).takeUnless { it.isEmpty() },
                presentationRoomId = presentationRoomId,
        )
}

@Parcelize
data class ForwardedInfoData(
        val senderId: String?,
        val senderDisplayName: String?,
        /** Name of the room the original was sent in, when we know it. */
        val roomName: String?,
        val formattedDate: String?,
        /** Permalink to the message this one was forwarded from, when it identified itself. */
        val permalink: String?
) : Parcelable {
    val senderMatrixItem: MatrixItem.UserItem?
        get() = senderId?.let { MatrixItem.UserItem(it, senderDisplayName) }
}

@Parcelize
data class ReferencesInfoData(
        val verificationStatus: VerificationState
) : Parcelable

@Parcelize
data class ReactionsSummaryData(
        /*List of reactions (emoji,count,isSelected)*/
        val reactions: List<ReactionInfoData>? = null,
        val showAll: Boolean = false,
        /** False when the user cannot react (e.g. previewing without membership): hides the add button. */
        val canAddReaction: Boolean = true
) : Parcelable

data class ReactionsSummaryEvents(
        val onShowMoreClicked: () -> Unit,
        val onShowLessClicked: () -> Unit,
        val onAddMoreClicked: () -> Unit,
        val animateChanges: Boolean = false,
)

@Parcelize
data class ReactionInfoData(
        val key: String,
        val count: Int,
        val addedByMe: Boolean,
) : Parcelable

@Parcelize
data class ReadReceiptData(
        val userId: String,
        val avatarUrl: String?,
        val displayName: String?,
        val timestamp: Long,
        // MSC4522 per-room color, split into its two theme axes so this stays Parcelable.
        val colorOnLight: String? = null,
        val colorOnDark: String? = null,
        val avatarDecryption: ElementToDecrypt? = null,
        val presentationRoomId: String? = null,
) : Parcelable

@Parcelize
data class PollResponseData(
        val myVote: String?,
        val votes: Map<String, PollVoteSummaryData>?,
        val totalVotes: Int = 0,
        val winnerVoteCount: Int = 0,
        val isClosed: Boolean = false,
        val hasEncryptedRelatedEvents: Boolean = false,
) : Parcelable {

    fun getVoteSummaryOfAnOption(optionId: String) = votes?.get(optionId)
}

@Parcelize
data class PollVoteSummaryData(
        val total: Int = 0,
        val percentage: Double = 0.0
) : Parcelable

enum class E2EDecoration {
    NONE,
    WARN_IN_CLEAR,
    WARN_SENT_BY_UNVERIFIED,
    WARN_SENT_BY_UNKNOWN,
    WARN_SENT_BY_DELETED_SESSION,
    WARN_UNSAFE_KEY
}

enum class SendStateDecoration {
    NONE,
    SENDING_NON_MEDIA,
    SENDING_MEDIA,
    SENT,
    FAILED
}

enum class AnonymousReadReceipt {
    NONE,
    PROCESSING,
}

fun ReadReceiptData.toMatrixItem() = MatrixItem.UserItem(
        userId, displayName, avatarUrl, avatarDecryption,
        colorPreference = ColorPreference(colorOnLight, colorOnDark).takeUnless { it.isEmpty() },
        presentationRoomId = presentationRoomId,
)
