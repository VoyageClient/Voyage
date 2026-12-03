/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.api.session.room.timeline

import org.amshove.kluent.shouldBeEqualTo
import org.junit.Test
import org.matrix.android.sdk.api.session.events.model.Event
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.room.model.EditAggregatedSummary
import org.matrix.android.sdk.api.session.room.model.EventAnnotationsSummary
import org.matrix.android.sdk.api.session.room.sender.SenderInfo

class LatestEventIdTest {

    private val newContent = mapOf("msgtype" to "m.text", "body" to "No more link")

    private val readableEdit = Event(
            type = EventType.MESSAGE,
            eventId = "\$edit2",
            roomId = "!room:example.org",
            senderId = "@alice:example.org",
            content = mapOf(
                    "msgtype" to "m.text",
                    "body" to "* No more link",
                    "m.new_content" to newContent,
                    "m.relates_to" to mapOf("rel_type" to "m.replace", "event_id" to "\$event"),
            ),
    )

    @Test
    fun `an unedited event is its own latest event`() {
        anEvent(latestEdit = null, sourceEvents = emptyList()).getLatestEventId() shouldBeEqualTo "\$event"
    }

    @Test
    fun `the latest edit wins over the order of the source events`() {
        anEvent(latestEdit = readableEdit, sourceEvents = listOf("\$edit2", "\$edit1")).getLatestEventId() shouldBeEqualTo "\$edit2"
    }

    @Test
    fun `a local echo edit is the latest event`() {
        val echo = readableEdit.copy(eventId = "\$local.1234")
        anEvent(latestEdit = echo, sourceEvents = emptyList()).getLatestEventId() shouldBeEqualTo "\$local.1234"
    }

    @Test
    fun `an edit that is not decrypted yet leaves the original displayed`() {
        val encrypted = Event(
                type = EventType.ENCRYPTED,
                eventId = "\$edit2",
                roomId = "!room:example.org",
                senderId = "@alice:example.org",
                content = mapOf("algorithm" to "m.megolm.v1.aes-sha2", "ciphertext" to "AAAA"),
        )
        anEvent(latestEdit = encrypted, sourceEvents = listOf("\$edit2")).getLatestEventId() shouldBeEqualTo "\$event"
    }

    private fun anEvent(latestEdit: Event?, sourceEvents: List<String>) = TimelineEvent(
            root = Event(
                    type = EventType.MESSAGE,
                    eventId = "\$event",
                    roomId = "!room:example.org",
                    senderId = "@alice:example.org",
                    content = mapOf("msgtype" to "m.text", "body" to "See https://example.org"),
            ),
            localId = 1L,
            eventId = "\$event",
            senderInfo = SenderInfo("@alice:example.org", "Alice", true, null),
            annotations = EventAnnotationsSummary(
                    editSummary = EditAggregatedSummary(
                            latestEdit = latestEdit,
                            sourceEvents = sourceEvents,
                            localEchos = emptyList(),
                    ),
            ),
    )
}
