/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.database.sql.store

import org.matrix.android.sdk.api.session.room.model.Membership
import org.matrix.android.sdk.internal.database.model.RoomMemberSummaryEntity
import org.matrix.android.sdk.internal.database.sql.SessionSqlDatabase
import org.matrix.android.sdk.internal.database.sql.Room_member_summary as RoomMemberSummaryRow

/** SQL access for `room_member_summary`, resolving the optional user_presence FK. */
internal class RoomMemberSqlStore(private val database: SessionSqlDatabase) {

    private val queries get() = database.roomMemberSummaryQueries
    private val presenceQueries get() = database.userPresenceQueries

    fun get(primaryKey: String): RoomMemberSummaryEntity? = queries.selectByPrimaryKey(primaryKey).executeAsOneOrNull()?.toEntity()

    fun getByRoom(roomId: String): List<RoomMemberSummaryEntity> = queries.selectByRoom(roomId).executeAsList().map { it.toEntity() }

    fun getByRoomAndMemberships(roomId: String, memberships: List<Membership>, withPresence: Boolean = true): List<RoomMemberSummaryEntity> =
            queries.selectByRoomAndMembership(roomId, memberships.map { it.name }).executeAsList().map { it.toEntity(withPresence) }

    // Ids only: a large room has tens of thousands of members, and mapping every column of each is what costs.
    fun getUserIdsByRoomAndMembership(roomId: String, membership: Membership): List<String> =
            queries.selectUserIdsByRoomAndMembership(roomId, membership.name).executeAsList()

    fun getMembershipsByRoom(roomId: String, memberships: List<Membership>): List<Pair<String, Membership>> =
            queries.selectUserIdAndMembershipByRoomAndMembership(roomId, memberships.map { it.name }) { userId, membership ->
                userId to Membership.valueOf(membership)
            }.executeAsList()

    fun getNamesakes(roomId: String, displayName: String): List<MemberName> =
            queries.selectNamesakesByRoom(roomId, displayName) { userId, name, membership ->
                MemberName(userId, name, Membership.valueOf(membership))
            }.executeAsList()

    fun hasMembers(roomId: String): Boolean = queries.hasMembersInRoom(roomId).executeAsOne()

    fun getUserIdsByRoomAndDisplayName(roomId: String, displayName: String): List<String> =
            queries.selectUserIdsByRoomAndDisplayName(roomId, displayName).executeAsList()

    fun getByRoomAndUser(roomId: String, userId: String): RoomMemberSummaryEntity? =
            queries.selectByRoomAndUser(roomId, userId).executeAsOneOrNull()?.toEntity()

    fun upsert(entity: RoomMemberSummaryEntity) = queries.upsert(
            primary_key = entity.primaryKey,
            user_id = entity.userId,
            room_id = entity.roomId,
            display_name = entity.displayName,
            avatar_url = entity.avatarUrl,
            reason = entity.reason,
            is_direct = if (entity.isDirect) 1L else 0L,
            membership_str = entity.membership.name,
            user_presence_user_id = entity.userPresenceEntity?.userId,
            color_on_light = entity.colorOnLight,
            color_on_dark = entity.colorOnDark,
    )

    // Guarded like RoomSummarySqlStore.linkDirectUserPresence: skip the (listener-notifying) UPDATE when
    // every member row already carries the presence link.
    fun linkUserPresence(userId: String) {
        if (queries.countMembersMissingPresenceLink(userId, userId).executeAsOne() == 0L) return
        queries.updateUserPresence(userId, userId)
    }

    fun deleteByRoom(roomId: String) = queries.deleteByRoom(roomId)

    data class MemberName(val userId: String, val displayName: String?, val membership: Membership)

    private fun RoomMemberSummaryRow.toEntity(withPresence: Boolean = true): RoomMemberSummaryEntity = RoomMemberSummaryEntity(
            primaryKey = primary_key,
            userId = user_id,
            roomId = room_id,
            displayName = display_name,
            avatarUrl = avatar_url,
            reason = reason,
            isDirect = is_direct != 0L,
            colorOnLight = color_on_light,
            colorOnDark = color_on_dark,
    ).also {
        it.membership = Membership.valueOf(membership_str)
        if (withPresence) it.userPresenceEntity = user_presence_user_id?.let { id -> presenceQueries.selectByUserId(id).executeAsOneOrNull()?.toEntity() }
    }
}
