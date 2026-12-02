/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.sync

import okio.Buffer
import org.amshove.kluent.shouldBeEqualTo
import org.junit.Test
import org.matrix.android.sdk.api.session.sync.model.RoomSync
import org.matrix.android.sdk.internal.di.MoshiProvider
import org.matrix.android.sdk.internal.session.sync.parsing.LeftRoomsSyncParser

class LeftRoomsSyncParserTest {

    private val parser = LeftRoomsSyncParser(MoshiProvider.providesMoshi())

    private fun parse(json: String, keep: (String, RoomSync) -> Boolean = { _, _ -> true }) =
            parser.parse(Buffer().writeUtf8(json), keep)

    private fun leftRoom(eventId: String) = """
        {
            "timeline": {
                "events": [
                    {
                        "type": "m.room.member",
                        "state_key": "@alice:example.org",
                        "event_id": "$eventId",
                        "sender": "@bob:example.org",
                        "content": { "membership": "ban" }
                    }
                ],
                "limited": true,
                "prev_batch": "t1-2"
            }
        }
    """

    @Test
    fun `left rooms are read and everything around them is skipped`() {
        val rooms = parse(
                """
                {
                    "next_batch": "s1",
                    "account_data": { "events": [ { "type": "m.direct", "content": { "@bob:example.org": ["!dm:example.org"] } } ] },
                    "rooms": {
                        "join": { "!joined:example.org": { "ephemeral": { "events": [ { "type": "m.receipt", "content": { "a": [1, {"b": null}] } } ] } } },
                        "leave": {
                            "!first:example.org": ${leftRoom("\$one")},
                            "!second:example.org": ${leftRoom("\$two")}
                        },
                        "invite": {}
                    },
                    "to_device": { "events": [] }
                }
                """
        )

        rooms.keys.toList() shouldBeEqualTo listOf("!first:example.org", "!second:example.org")
        rooms["!second:example.org"]?.timeline?.events?.single()?.eventId shouldBeEqualTo "\$two"
        rooms["!first:example.org"]?.timeline?.prevToken shouldBeEqualTo "t1-2"
    }

    @Test
    fun `rooms the filter rejects are dropped`() {
        val rooms = parse(
                """{ "rooms": { "leave": { "!a:example.org": ${leftRoom("\$one")}, "!b:example.org": ${leftRoom("\$two")} } } }"""
        ) { roomId, _ -> roomId == "!b:example.org" }

        rooms.keys.toList() shouldBeEqualTo listOf("!b:example.org")
    }

    @Test
    fun `a response without left rooms yields nothing`() {
        parse("""{ "next_batch": "s1" }""").size shouldBeEqualTo 0
        parse("""{ "rooms": { "join": {} } }""").size shouldBeEqualTo 0
        parse("""{ "rooms": null }""").size shouldBeEqualTo 0
    }
}
