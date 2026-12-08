/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.room.membership

import io.mockk.every
import io.mockk.mockk
import org.amshove.kluent.shouldBe
import org.amshove.kluent.shouldBeEqualTo
import org.junit.Test
import org.matrix.android.sdk.api.session.room.model.Membership
import org.matrix.android.sdk.internal.database.sql.store.RoomMemberSqlStore
import org.matrix.android.sdk.internal.database.sql.store.SessionStores

private const val A_ROOM = "!room:example.org"

class AmbiguousDisplayNameCacheTest {

    private var members = emptyList<RoomMemberSqlStore.MemberName>()
    private var memberQueries = 0
    private val namesakeQueries = HashMap<String, Int>()

    private val stores: SessionStores = mockk(relaxed = true) {
        every { roomMember.hasMembers(A_ROOM) } answers { memberQueries++; members.isNotEmpty() }
        every { roomMember.getNamesakes(A_ROOM, any()) } answers {
            val name = secondArg<String>()
            namesakeQueries[name] = (namesakeQueries[name] ?: 0) + 1
            members.filter { it.displayName == name }
        }
    }

    private val cache = AmbiguousDisplayNameCache(stores)

    private fun member(userId: String, displayName: String?, membership: Membership = Membership.JOIN) =
            RoomMemberSqlStore.MemberName(userId, displayName, membership)

    @Test
    fun `a name only one member wears is not ambiguous`() {
        members = listOf(member("@alice:example.org", "Alice"), member("@bob:example.org", "Bob"))

        cache.isAmbiguous(A_ROOM, "Alice") shouldBe false
    }

    @Test
    fun `a name two members share is ambiguous`() {
        members = listOf(member("@alice:example.org", "Alice"), member("@alice:other.org", "Alice"))

        cache.isAmbiguous(A_ROOM, "Alice") shouldBe true
    }

    @Test
    fun `departed banned and knocking namesakes do not disambiguate an active member`() {
        members = listOf(
                member("@alice:example.org", "Alice"),
                member("@former:example.org", "Alice", Membership.LEAVE),
                member("@blocked:example.org", "Alice", Membership.BAN),
                member("@waiting:example.org", "Alice", Membership.KNOCK),
        )

        cache.isAmbiguous(A_ROOM, "Alice", "@alice:example.org") shouldBe false
    }

    @Test
    fun `invited namesakes count as active`() {
        members = listOf(member("@alice:example.org", "Alice"), member("@guest:example.org", "Alice", Membership.INVITE))

        cache.isAmbiguous(A_ROOM, "Alice", "@alice:example.org") shouldBe true
    }

    @Test
    fun `a sender not in the active table is distinguished from an active namesake`() {
        members = listOf(member("@alice:example.org", "Alice"))

        cache.isAmbiguous(A_ROOM, "Alice", "@uncached:example.org") shouldBe true
        cache.isAmbiguous(A_ROOM, "Alice", "@alice:example.org") shouldBe false
    }

    @Test
    fun `known departed members do not make the room unknown`() {
        members = listOf(member("@former:example.org", "Alice", Membership.LEAVE))

        cache.isAmbiguous(A_ROOM, "Alice") shouldBe false
    }

    @Test
    fun `an unloaded room answers unknown`() {
        members = emptyList()

        cache.isAmbiguous(A_ROOM, "Alice") shouldBe null
    }

    @Test
    fun `no name is never ambiguous`() {
        members = listOf(member("@alice:example.org", null))

        cache.isAmbiguous(A_ROOM, null) shouldBe false
        cache.isAmbiguous(A_ROOM, "") shouldBe false
    }

    @Test
    fun `a namesake joining makes the name ambiguous`() {
        members = listOf(member("@alice:example.org", "Alice"))
        cache.isAmbiguous(A_ROOM, "Alice") shouldBe false

        members = members + member("@alice:other.org", "Alice")
        cache.invalidate(A_ROOM)

        cache.isAmbiguous(A_ROOM, "Alice") shouldBe true
    }

    @Test
    fun `invalidating a loaded room moves the generation`() {
        members = listOf(member("@alice:example.org", "Alice"))
        cache.isAmbiguous(A_ROOM, "Alice")
        val before = cache.generation(A_ROOM)

        cache.invalidate(A_ROOM)

        (cache.generation(A_ROOM) > before) shouldBeEqualTo true
    }

    @Test
    fun `invalidating one room leaves another room's generation alone`() {
        members = listOf(member("@alice:example.org", "Alice"))
        cache.isAmbiguous(A_ROOM, "Alice")
        cache.isAmbiguous("!other:example.org", "Alice")
        val before = cache.generation(A_ROOM)

        cache.invalidate("!other:example.org")

        cache.generation(A_ROOM) shouldBeEqualTo before
    }

    @Test
    fun `invalidating a room that was never loaded changes nothing`() {
        val before = cache.generation(A_ROOM)

        cache.invalidate(A_ROOM)

        cache.generation(A_ROOM) shouldBeEqualTo before
    }

    @Test
    fun `each name is looked up once until the room changes`() {
        members = listOf(member("@alice:example.org", "Alice"), member("@bob:example.org", "Bob"))

        repeat(5) {
            cache.isAmbiguous(A_ROOM, "Alice")
            cache.isAmbiguous(A_ROOM, "Bob")
        }
        namesakeQueries["Alice"] shouldBeEqualTo 1

        cache.invalidate(A_ROOM)
        cache.isAmbiguous(A_ROOM, "Alice")
        namesakeQueries["Alice"] shouldBeEqualTo 2
    }

    @Test
    fun `an unloaded room is queried once, not once per ask`() {
        members = emptyList()

        repeat(50) { cache.isAmbiguous(A_ROOM, "Alice") shouldBe null }

        memberQueries shouldBeEqualTo 1
    }

    @Test
    fun `members arriving after an unloaded read are picked up`() {
        members = emptyList()
        cache.isAmbiguous(A_ROOM, "Alice") shouldBe null
        val before = cache.generation(A_ROOM)

        members = listOf(member("@alice:example.org", "Alice"), member("@alice:other.org", "Alice"))
        cache.invalidate(A_ROOM)

        cache.isAmbiguous(A_ROOM, "Alice") shouldBe true
        (cache.generation(A_ROOM) > before) shouldBeEqualTo true
    }
}
