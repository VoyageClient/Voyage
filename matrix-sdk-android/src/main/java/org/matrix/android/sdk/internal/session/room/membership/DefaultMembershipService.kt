/*
 * Copyright 2020 The Matrix.org Foundation C.I.C.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.matrix.android.sdk.internal.session.room.membership

import app.cash.sqldelight.coroutines.asFlow
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.withContext
import org.matrix.android.sdk.api.extensions.tryOrNull
import org.matrix.android.sdk.api.query.QueryStringValue
import org.matrix.android.sdk.api.session.crypto.CryptoService
import org.matrix.android.sdk.api.session.identity.ThreePid
import org.matrix.android.sdk.api.session.room.members.MembershipService
import org.matrix.android.sdk.api.session.room.members.RoomMemberQueryParams
import org.matrix.android.sdk.api.session.room.model.Membership
import org.matrix.android.sdk.api.session.room.model.RoomMemberSummary
import org.matrix.android.sdk.internal.database.mapper.asDomain
import org.matrix.android.sdk.internal.database.mapper.overriddenSenderInfo
import org.matrix.android.sdk.internal.database.model.RoomMemberSummaryEntity
import org.matrix.android.sdk.internal.database.model.RoomMembersLoadStatusType
import org.matrix.android.sdk.internal.database.sql.SessionSqlDatabase
import org.matrix.android.sdk.internal.database.sql.store.SessionStores
import org.matrix.android.sdk.internal.di.SessionDatabase
import org.matrix.android.sdk.internal.di.UserId
import org.matrix.android.sdk.internal.query.matches
import org.matrix.android.sdk.internal.session.delayedevents.DefaultDelayedEventService
import org.matrix.android.sdk.internal.session.homeserver.HomeServerCapabilitiesDataSource
import org.matrix.android.sdk.internal.session.room.RoomDataSource
import org.matrix.android.sdk.internal.session.room.membership.admin.MembershipAdminTask
import org.matrix.android.sdk.internal.session.room.membership.joining.InviteTask
import org.matrix.android.sdk.internal.session.room.membership.threepid.InviteThreePidTask
import timber.log.Timber

internal class DefaultMembershipService @AssistedInject constructor(
        @Assisted private val roomId: String,
        @SessionDatabase private val database: SessionSqlDatabase,
        @SessionDatabase private val dispatcher: CoroutineDispatcher,
        private val stores: SessionStores,
        private val loadRoomMembersTask: LoadRoomMembersTask,
        private val inviteTask: InviteTask,
        private val inviteThreePidTask: InviteThreePidTask,
        private val membershipAdminTask: MembershipAdminTask,
        private val roomDataSource: RoomDataSource,
        private val cryptoService: CryptoService,
        private val roomMemberColorCache: RoomMemberColorCache,
        private val ambiguousDisplayNameCache: AmbiguousDisplayNameCache,
        private val homeServerCapabilitiesDataSource: HomeServerCapabilitiesDataSource,
        private val delayedEventService: DefaultDelayedEventService,
        @UserId
        private val userId: String,
) : MembershipService {

    @AssistedFactory
    interface Factory {
        fun create(roomId: String): DefaultMembershipService
    }

    override suspend fun loadRoomMembersIfNeeded() {
        val params = LoadRoomMembersTask.Params(roomId, excludeMembership = Membership.LEAVE)
        loadRoomMembersTask.execute(params)
    }

    override suspend fun loadFullRoomStateIfNeeded() {
        val params = LoadRoomMembersTask.Params(roomId, excludeMembership = Membership.LEAVE, fullState = true)
        loadRoomMembersTask.execute(params)
    }

    override suspend fun areAllMembersLoaded(): Boolean {
        val status = roomDataSource.getRoomMembersLoadStatus(roomId)
        return status == RoomMembersLoadStatusType.LOADED
    }

    override fun areAllMembersLoadedFlow(): Flow<Boolean> {
        return roomDataSource.getRoomMembersLoadStatusFlow(roomId)
    }

    override fun getRoomMember(userId: String): RoomMemberSummary? {
        return SqlRoomMemberHelper(stores, roomId).getLastRoomMember(userId)?.asDomain()
    }

    override fun getRoomMemberColorPreference(userId: String) = roomMemberColorCache.get(roomId, userId)

    override fun isDisplayNameAmbiguous(displayName: String?) = ambiguousDisplayNameCache.isAmbiguous(roomId, displayName)

    override fun disambiguateDisplayName(userId: String, displayName: String?): String = overriddenSenderInfo(
            roomId = roomId,
            userId = userId,
            displayName = displayName,
            isUniqueDisplayName = ambiguousDisplayNameCache.isAmbiguous(roomId, displayName, userId) != true,
            avatarUrl = null,
    ).disambiguatedDisplayName

    override fun getRoomMembers(queryParams: RoomMemberQueryParams): List<RoomMemberSummary> {
        return roomMembersFiltered(queryParams).map { it.asDomain() }
    }

    override fun getRoomMembersFlow(queryParams: RoomMemberQueryParams): Flow<List<RoomMemberSummary>> {
        // Pace large imports without waiting for a quiet gap in membership updates.
        return database.roomMemberSummaryQueries.selectByRoom(roomId).asFlow().conflate()
                .transform {
                    emit(roomMembersFiltered(queryParams).map { entity -> entity.asDomain() })
                    delay(250)
                }
                .distinctUntilChanged()
                .flowOn(dispatcher)
    }

    private fun roomMembersFiltered(queryParams: RoomMemberQueryParams): List<RoomMemberSummaryEntity> {
        // Narrow in SQL first: a large room's full member list costs hundreds of ms, and flows re-read it on
        // every member write anywhere.
        val exactUserId = (queryParams.userId as? QueryStringValue.Equals)?.takeIf { it.case == QueryStringValue.Case.SENSITIVE }?.string
        val candidates = when {
            exactUserId != null -> listOfNotNull(stores.roomMember.getByRoomAndUser(roomId, exactUserId))
            queryParams.memberships.isNotEmpty() -> stores.roomMember.getByRoomAndMemberships(roomId, queryParams.memberships)
            else -> stores.roomMember.getByRoom(roomId)
        }
        return candidates.filter { member ->
            queryParams.userId.matches(member.userId) &&
                    (queryParams.memberships.isEmpty() || member.membership in queryParams.memberships) &&
                    queryParams.displayName.matches(member.displayName) &&
                    (!queryParams.excludeSelf || member.userId != userId) &&
                    (queryParams.displayNameOrUserId == QueryStringValue.NoCondition ||
                            queryParams.displayNameOrUserId.matches(member.userId) ||
                            queryParams.displayNameOrUserId.matches(member.displayName))
        }
    }

    override fun getNumberOfJoinedMembers(): Int {
        return SqlRoomMemberHelper(stores, roomId).getNumberOfJoinedMembers()
    }

    override suspend fun ban(userId: String, reason: String?, redactEvents: Boolean) {
        val params = MembershipAdminTask.Params(MembershipAdminTask.Type.BAN, roomId, userId, reason, redactEvents)
        membershipAdminTask.execute(params)
        dropScheduledMembershipChanges(userId)
    }

    override suspend fun unban(userId: String, reason: String?) {
        val params = MembershipAdminTask.Params(MembershipAdminTask.Type.UNBAN, roomId, userId, reason)
        membershipAdminTask.execute(params)
        dropScheduledMembershipChanges(userId)
    }

    override suspend fun kick(userId: String, reason: String?, redactEvents: Boolean) {
        val params = MembershipAdminTask.Params(MembershipAdminTask.Type.KICK, roomId, userId, reason, redactEvents)
        membershipAdminTask.execute(params)
        dropScheduledMembershipChanges(userId)
    }

    private suspend fun dropScheduledMembershipChanges(userId: String) {
        val canUseDelayedEvents = withContext(dispatcher) { homeServerCapabilitiesDataSource.getHomeServerCapabilities()?.canUseDelayedEvents == true }
        if (!canUseDelayedEvents) return
        try {
            delayedEventService.onMembershipChanged(roomId, userId)
        } catch (failure: Throwable) {
            Timber.w(failure, "Could not drop scheduled membership changes of $userId in $roomId")
        }
    }

    override suspend fun invite(userId: String, reason: String?) {
        // MSC4268: the bundle has to be uploaded and announced before the invite, so the invitee has it waiting.
        // Never let sharing history stop the invite itself from going out.
        tryOrNull("Failed to share encrypted history with $userId") {
            cryptoService.shareRoomHistoryOnInvite(roomId, userId)
        }
        val params = InviteTask.Params(roomId, userId, reason)
        inviteTask.execute(params)
        dropScheduledMembershipChanges(userId)
    }

    override suspend fun invite3pid(threePid: ThreePid) {
        val params = InviteThreePidTask.Params(roomId, threePid)
        return inviteThreePidTask.execute(params)
    }
}
