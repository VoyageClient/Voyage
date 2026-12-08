/*
 * Copyright 2021-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.factory

import im.vector.app.features.home.AvatarRenderer
import im.vector.app.features.home.room.detail.timeline.TimelineEventController
import im.vector.app.features.home.room.detail.timeline.item.ReadReceiptData
import im.vector.app.features.home.room.detail.timeline.item.ReadReceiptsItem
import im.vector.app.features.home.room.detail.timeline.item.ReadReceiptsItem_
import im.vector.app.features.media.shouldHideAvatars
import im.vector.app.features.settings.VectorPreferences
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.room.members.MembershipService
import org.matrix.android.sdk.api.session.room.model.ReadReceipt
import javax.inject.Inject

class ReadReceiptsItemFactory @Inject constructor(
        private val avatarRenderer: AvatarRenderer,
        private val session: Session,
        private val vectorPreferences: VectorPreferences,
) {

    fun create(
            eventId: String,
            roomId: String,
            readReceipts: List<ReadReceipt>,
            callback: TimelineEventController.Callback?,
            isFromThreadTimeLine: Boolean,
    ): ReadReceiptsItem? {
        if (readReceipts.isEmpty()) {
            return null
        }
        val hideAvatars = shouldHideAvatars(roomId, session, vectorPreferences)
        val membershipService = membershipServiceFor(roomId)
        val readReceiptsData = readReceipts
                .map {
                    val hideAvatar = hideAvatars && it.roomMember.userId != session.myUserId
                    ReadReceiptData(
                            it.roomMember.userId,
                            it.roomMember.avatarUrl.takeUnless { hideAvatar },
                            membershipService?.disambiguateDisplayName(it.roomMember.userId, it.roomMember.displayName) ?: it.roomMember.displayName,
                            it.originServerTs,
                            colorOnLight = it.roomMember.colorPreference?.onLight,
                            colorOnDark = it.roomMember.colorPreference?.onDark,
                            avatarDecryption = it.roomMember.avatarDecryption.takeUnless { hideAvatar },
                            presentationRoomId = roomId,
                    )
                }
                .sortedByDescending { it.timestamp }
        val hideReadReceipts = isFromThreadTimeLine &&
                !session.homeServerCapabilitiesService().getHomeServerCapabilities().canUseThreadReadReceiptsAndNotifications
        return ReadReceiptsItem_()
                .id("read_receipts_$eventId")
                .eventId(eventId)
                .readReceipts(readReceiptsData)
                .avatarRenderer(avatarRenderer)
                .shouldHideReadReceipts(hideReadReceipts)
                .clickListener {
                    callback?.onReadReceiptsClicked(readReceiptsData)
                }
    }

    // getRoom() reads the room row and builds a whole Room object graph, once per receipt row otherwise.
    @Volatile private var cachedMembershipService: Pair<String, MembershipService>? = null

    private fun membershipServiceFor(roomId: String): MembershipService? {
        cachedMembershipService?.takeIf { it.first == roomId }?.let { return it.second }
        return session.roomService().getRoom(roomId)?.membershipService()
                ?.also { cachedMembershipService = roomId to it }
    }
}
