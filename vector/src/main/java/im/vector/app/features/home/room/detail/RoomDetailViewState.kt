/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail

import com.airbnb.mvrx.Async
import com.airbnb.mvrx.MavericksState
import com.airbnb.mvrx.Uninitialized
import im.vector.app.features.bulk.BulkActionProgress
import im.vector.app.features.home.room.detail.arguments.TimelineArgs
import im.vector.app.features.home.room.detail.timeline.action.ActionPermissions
import im.vector.app.features.share.SharedData
import org.matrix.android.sdk.api.extensions.orFalse
import org.matrix.android.sdk.api.session.events.model.Event
import org.matrix.android.sdk.api.session.room.members.ChangeMembershipState
import org.matrix.android.sdk.api.session.room.model.Membership
import org.matrix.android.sdk.api.session.room.model.RoomMemberSummary
import org.matrix.android.sdk.api.session.room.model.RoomSummary
import org.matrix.android.sdk.api.session.room.model.localecho.RoomLocalEcho
import org.matrix.android.sdk.api.session.room.sender.SenderInfo
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import org.matrix.android.sdk.api.session.sync.SyncRequestState
import org.matrix.android.sdk.api.session.sync.SyncState
import org.matrix.android.sdk.api.session.threads.ThreadNotificationBadgeState
import org.matrix.android.sdk.api.session.widgets.model.Widget

sealed class UnreadState {
    object Unknown : UnreadState()
    object HasNoUnread : UnreadState()
    data class ReadMarkerNotLoaded(val readMarkerId: String) : UnreadState()
    data class HasUnread(val firstUnreadEventId: String, val readMarkerId: String) : UnreadState()
}

data class UserIdentityChangePrompt(
        val userId: String,
        val displayName: String?,
        val avatarUrl: String?,
        // A previously verified user whose identity changed — more severe than a plain pin change.
        val critical: Boolean,
)

data class RoomDetailViewState(
        val isRoomPreview: Boolean = false,
        /** Display name of whoever kicked/banned us, when this room is a frozen removed room. */
        val removedFromRoomBy: String? = null,
        val removedFromRoomReason: String? = null,
        /** No longer in the room, but whether by a kick or a leave elsewhere is unknown. */
        val removalCauseUnknown: Boolean = false,
        /** True once the timeline snapshot is non-empty; gates the invite preview UI. */
        val timelineHasContent: Boolean = false,
        val roomId: String,
        val eventId: String?,
        val isInviteAlreadyAccepted: Boolean,
        val myRoomMember: Async<RoomMemberSummary> = Uninitialized,
        val asyncInviter: Async<RoomMemberSummary> = Uninitialized,
        val asyncRoomSummary: Async<RoomSummary> = Uninitialized,
        val activeRoomWidgets: Async<List<Widget>> = Uninitialized,
        val formattedTypingUsers: String? = null,
        val tombstoneEvent: Event? = null,
        val joinUpgradedRoomAsync: Async<String> = Uninitialized,
        val syncState: SyncState? = null,
        val incrementalSyncRequestState: SyncRequestState.IncrementalSyncRequestState? = null,
        val pushCounter: Int = 0,
        val highlightedEventId: String? = null,
        val highlightNonce: Long = 0,
        val unreadState: UnreadState = UnreadState.Unknown,
        val canShowJumpToReadMarker: Boolean = true,
        val changeMembershipState: ChangeMembershipState = ChangeMembershipState.Unknown,
        val canInvite: Boolean = true,
        val actionPermissions: ActionPermissions = ActionPermissions(),
        val isAllowedToManageWidgets: Boolean = false,
        val isAllowedToSetupEncryption: Boolean = true,
        val hasFailedSending: Boolean = false,
        /** Warning shown above the composer, one line per distinct failure reason. Null when no reason is known. */
        val failedSendingText: String? = null,
        /**
         * The timeline holds every unsent echo, so [failedSendingText] is current and ahead of [hasFailedSending].
         * Null until the first snapshot, so the banner waits instead of showing from [hasFailedSending] without its reason.
         */
        val failedSendingFromTimeline: Boolean? = null,
        val switchToParentSpace: Boolean = false,
        val rootThreadEventId: String? = null,
        val threadNotificationBadgeState: ThreadNotificationBadgeState = ThreadNotificationBadgeState(),
        val typingUsers: List<SenderInfo>? = null,
        val isSharingLiveLocation: Boolean = false,
        val showKeyboardWhenPresented: Boolean = false,
        val sharedData: SharedData? = null,
        val pinnedEvents: List<TimelineEvent> = emptyList(),
        // Event equality ignores the transient decryption result, so a decrypt-triggered re-emission
        // can produce an == list; bump this so Mavericks still notifies and the banner re-renders.
        val pinnedEventsTick: Int = 0,
        val bulkActionProgress: BulkActionProgress? = null,
        val userIdentityChangePrompt: UserIdentityChangePrompt? = null,
) : MavericksState {

    constructor(args: TimelineArgs) : this(
            roomId = args.roomId,
            eventId = args.eventId,
            isInviteAlreadyAccepted = args.isInviteAlreadyAccepted,
            // Also highlight the target event, if any
            highlightedEventId = args.eventId,
            switchToParentSpace = args.switchToParentSpace,
            rootThreadEventId = args.threadTimelineArgs?.rootThreadEventId,
            showKeyboardWhenPresented = args.threadTimelineArgs?.showKeyboard.orFalse(),
            sharedData = args.sharedData,
    )

    fun isSearchAvailable(searchEncryptedRoomsEnabled: Boolean = false) =
            asyncRoomSummary()?.let { !it.isEncrypted || searchEncryptedRoomsEnabled } == true

    fun isDm() = asyncRoomSummary()?.isDirect == true

    fun isThreadTimeline() = rootThreadEventId != null

    fun isLocalRoom() = RoomLocalEcho.isLocalEchoId(roomId)

    /** Same gate the composer uses: a preview, watched, invited or removed-from room can't be posted to. */
    fun isReadOnlyTimeline() = asyncRoomSummary()?.membership != Membership.JOIN
}
