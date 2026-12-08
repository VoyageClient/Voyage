/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.database.sql.store

import org.amshove.kluent.shouldBeEqualTo
import org.amshove.kluent.shouldBeNull
import org.amshove.kluent.shouldNotBeNull
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.room.model.Membership
import org.matrix.android.sdk.api.session.room.model.RoomJoinRules
import org.matrix.android.sdk.internal.database.model.DraftEntity
import org.matrix.android.sdk.internal.database.model.EventEntity
import org.matrix.android.sdk.internal.database.model.RoomMemberSummaryEntity
import org.matrix.android.sdk.internal.database.model.RoomSummaryEntity
import org.matrix.android.sdk.internal.database.model.SpaceChildSummaryEntity
import org.matrix.android.sdk.internal.database.model.SpaceParentSummaryEntity
import org.matrix.android.sdk.internal.database.model.UserDraftsEntity
import org.matrix.android.sdk.internal.database.sql.SessionSqlDatabase
import org.matrix.android.sdk.internal.database.sqldelight.FrameworkSqliteDriver
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

private const val SPACE = "!space:example.org"
private const val ROOM = "!room:example.org"
private const val SIBLING = "!sibling:example.org"
private const val GRANDPARENT = "!outer:example.org"

@RunWith(RobolectricTestRunner::class)
class RoomSummarySyncPathTest {

    private lateinit var driver: FrameworkSqliteDriver
    private lateinit var database: SessionSqlDatabase
    private lateinit var stores: SessionStores

    @Before
    fun setUp() {
        driver = FrameworkSqliteDriver.create(RuntimeEnvironment.getApplication(), name = null, schema = SessionSqlDatabase.Schema)
        database = SessionSqlDatabase(driver)
        stores = SessionStores(database)
    }

    @After
    fun tearDown() {
        driver.close()
    }

    @Test
    fun `sync-path load keeps relation ids without loading the related summaries`() {
        seedSpaceGraph()

        val room = stores.roomSummary.get(ROOM).shouldNotBeNull()
        val parent = room.parents.single().parentSummaryEntity.shouldNotBeNull()
        parent.roomId shouldBeEqualTo SPACE
        parent.name.isNullOrEmpty() shouldBeEqualTo true
        parent.children.size shouldBeEqualTo 0

        val space = stores.roomSummary.get(SPACE).shouldNotBeNull()
        space.children.map { it.childSummaryEntity?.roomId } shouldBeEqualTo listOf(ROOM, SIBLING)
    }

    @Test
    fun `upserting a sync-path load preserves the stored relation ids`() {
        seedSpaceGraph()

        stores.roomSummary.upsert(stores.roomSummary.get(SPACE)!!)
        stores.roomSummary.upsert(stores.roomSummary.get(ROOM)!!)

        stores.space.childRows(SPACE).map { it.child_summary_room_id } shouldBeEqualTo listOf(ROOM, SIBLING)
        stores.space.parentRows(ROOM).single().parent_summary_room_id shouldBeEqualTo SPACE
    }

    @Test
    fun `display load resolves the parent chain and the fields shown for children`() {
        seedSpaceGraph()

        val room = stores.roomSummary.getForDisplay(ROOM).shouldNotBeNull()
        val parent = room.parents.single().parentSummaryEntity.shouldNotBeNull()
        parent.name shouldBeEqualTo "Space"
        parent.parents.single().parentSummaryEntity?.name shouldBeEqualTo "Outer"
        val sibling = parent.children.single { it.childRoomId == SIBLING }.childSummaryEntity.shouldNotBeNull()
        sibling.name shouldBeEqualTo "Sibling"
        sibling.topic shouldBeEqualTo "sibling topic"
        sibling.joinRules shouldBeEqualTo RoomJoinRules.PUBLIC
    }

    @Test
    fun `display load marks a child without a local summary as unknown`() {
        seedSpaceGraph()
        stores.roomSummary.delete(SIBLING)

        val space = stores.roomSummary.getForDisplay(SPACE).shouldNotBeNull()
        space.children.single { it.childRoomId == SIBLING }.childSummaryEntity.shouldBeNull()
    }

    @Test
    fun `upsert leaves unchanged drafts and space rows in place`() {
        seedSpaceGraph()
        val room = stores.roomSummary.get(ROOM)!!
        room.userDrafts = UserDraftsEntity(arrayListOf(DraftEntity(content = "draft text")))
        stores.roomSummary.upsert(room)
        val draftIds = database.draftQueries.selectByRoom(ROOM).executeAsList().map { it.id }
        val parentIds = stores.space.parentRows(ROOM).map { it.id }

        stores.roomSummary.upsert(stores.roomSummary.get(ROOM)!!)

        database.draftQueries.selectByRoom(ROOM).executeAsList().map { it.id } shouldBeEqualTo draftIds
        stores.space.parentRows(ROOM).map { it.id } shouldBeEqualTo parentIds
    }

    @Test
    fun `upsert still replaces changed drafts`() {
        seedSpaceGraph()
        val room = stores.roomSummary.get(ROOM)!!
        room.userDrafts = UserDraftsEntity(arrayListOf(DraftEntity(content = "first")))
        stores.roomSummary.upsert(room)

        room.userDrafts = UserDraftsEntity(arrayListOf(DraftEntity(content = "second")))
        stores.roomSummary.upsert(room)

        stores.draft.getDrafts(ROOM).map { it.content } shouldBeEqualTo listOf("second")
    }

    @Test
    fun `a re-delivered event fills in a missing decryption result`() {
        val dbId = stores.event.insert(encryptedEvent(decryptionResultJson = null))

        stores.event.fillMissingDecryptionResult(dbId, encryptedEvent(decryptionResultJson = RESULT_JSON))

        stores.event.getStoredDecryptionResult(ROOM, EVENT_ID)?.payload?.get("type") shouldBeEqualTo EventType.MESSAGE
    }

    @Test
    fun `a re-delivered event never overwrites a stored decryption result`() {
        val dbId = stores.event.insert(encryptedEvent(decryptionResultJson = RESULT_JSON))

        stores.event.fillMissingDecryptionResult(dbId, encryptedEvent(decryptionResultJson = OTHER_RESULT_JSON))

        stores.event.getStoredDecryptionResult(ROOM, EVENT_ID)?.payload?.get("type") shouldBeEqualTo EventType.MESSAGE
    }

    @Test
    fun `no stored result is reported for an undecrypted event`() {
        stores.event.insert(encryptedEvent(decryptionResultJson = null))

        stores.event.getStoredDecryptionResult(ROOM, EVENT_ID).shouldBeNull()
    }

    @Test
    fun `membership listing returns only the requested memberships of the room`() {
        fun member(roomId: String, userId: String, membership: Membership) = stores.roomMember.upsert(
                RoomMemberSummaryEntity(primaryKey = "${roomId}_$userId", userId = userId, roomId = roomId).apply { this.membership = membership }
        )
        member(ROOM, "@alice:example.org", Membership.JOIN)
        member(ROOM, "@bob:example.org", Membership.INVITE)
        member(ROOM, "@carol:example.org", Membership.LEAVE)
        member(SIBLING, "@dave:example.org", Membership.JOIN)

        stores.roomMember.getMembershipsByRoom(ROOM, listOf(Membership.INVITE, Membership.JOIN)).sortedBy { it.first } shouldBeEqualTo listOf(
                "@alice:example.org" to Membership.JOIN,
                "@bob:example.org" to Membership.INVITE,
        )
    }

    private fun encryptedEvent(decryptionResultJson: String?) = EventEntity(
            eventId = EVENT_ID,
            roomId = ROOM,
            type = EventType.ENCRYPTED,
            sender = "@alice:example.org",
            originServerTs = 1L,
            decryptionResultJson = decryptionResultJson,
    )

    private fun seedSpaceGraph() {
        stores.roomSummary.upsert(RoomSummaryEntity(roomId = GRANDPARENT).apply { name = "Outer" })
        stores.roomSummary.upsert(RoomSummaryEntity(roomId = SIBLING).apply {
            name = "Sibling"
            topic = "sibling topic"
            joinRules = RoomJoinRules.PUBLIC
        })
        stores.roomSummary.upsert(RoomSummaryEntity(roomId = ROOM).apply { name = "Room" })
        val space = RoomSummaryEntity(
                roomId = SPACE,
                children = arrayListOf(
                        SpaceChildSummaryEntity(childRoomId = ROOM, childSummaryEntity = RoomSummaryEntity(roomId = ROOM)),
                        SpaceChildSummaryEntity(childRoomId = SIBLING, childSummaryEntity = RoomSummaryEntity(roomId = SIBLING)),
                ),
                parents = arrayListOf(
                        SpaceParentSummaryEntity(parentRoomId = GRANDPARENT, parentSummaryEntity = RoomSummaryEntity(roomId = GRANDPARENT)),
                ),
        ).apply { name = "Space" }
        stores.roomSummary.upsert(space)
        stores.roomSummary.upsert(RoomSummaryEntity(
                roomId = ROOM,
                parents = arrayListOf(SpaceParentSummaryEntity(parentRoomId = SPACE, parentSummaryEntity = RoomSummaryEntity(roomId = SPACE))),
        ).apply { name = "Room" })
    }

    private companion object {
        const val EVENT_ID = "\$Wq3pZ8nVtXk2LbR9cYfH4uJm6sDe0aGiQoTn1xKl7vB"
        const val RESULT_JSON = """{"payload":{"type":"m.room.message","content":{"body":"hello"}}}"""
        const val OTHER_RESULT_JSON = """{"payload":{"type":"m.sticker","content":{}}}"""
    }
}
