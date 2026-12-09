/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.factory

import im.vector.app.features.home.room.detail.timeline.helper.TimelineEventVisibilityHelper
import im.vector.app.features.redaction.preservation.RedactedContentRestorer
import io.mockk.every
import io.mockk.mockk
import org.amshove.kluent.shouldBeEqualTo
import org.junit.Test
import org.matrix.android.sdk.api.session.events.model.Event
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.events.model.UnsignedData
import org.matrix.android.sdk.api.session.room.sender.SenderInfo
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent

class RendersAsOwnItemTest {

    private val visibility = mockk<TimelineEventVisibilityHelper> {
        every { shouldShowEvent(any(), any(), any(), any(), any()) } returns true
        every { isHiddenEvent(any(), any(), any()) } returns false
    }
    private val restorer = mockk<RedactedContentRestorer> {
        every { isShowingRestoredContent(any()) } returns false
    }
    private val factory = MergedHeaderItemFactory(
            activeSessionHolder = mockk(relaxed = true),
            avatarRenderer = mockk(relaxed = true),
            avatarSizeProvider = mockk(relaxed = true),
            timelineEventVisibilityHelper = visibility,
            redactedContentRestorer = restorer,
    )

    private fun event(type: String, redacted: Boolean = false, stateKey: String? = null): TimelineEvent {
        val root = Event(
                type = type,
                eventId = "\$event1",
                roomId = "!room:example.org",
                senderId = "@alice:example.org",
                stateKey = stateKey,
                content = emptyMap(),
                originServerTs = 1_700_000_000_000L,
                unsignedData = if (redacted) UnsignedData(age = null, redactedBy = "\$redaction") else null,
        )
        return TimelineEvent(root = root, localId = 1L, eventId = "\$event1", senderInfo = SenderInfo("@alice:example.org", "Alice", true, null))
    }

    private fun rendersAsOwnItem(event: TimelineEvent) = factory.rendersAsOwnItem(event, isThread = false, rootThreadId = null)

    @Test
    fun `plain messages and standalone state events count`() {
        rendersAsOwnItem(event(EventType.MESSAGE)) shouldBeEqualTo true
        rendersAsOwnItem(event(EventType.STATE_ROOM_TOPIC, stateKey = "")) shouldBeEqualTo true
    }

    @Test
    fun `redacted messages fold into a summary unless their content is restored`() {
        val redacted = event(EventType.MESSAGE, redacted = true)
        rendersAsOwnItem(redacted) shouldBeEqualTo false
        every { restorer.isShowingRestoredContent(redacted) } returns true
        rendersAsOwnItem(redacted) shouldBeEqualTo true
    }

    @Test
    fun `mergeable state, hidden and filtered events do not count`() {
        rendersAsOwnItem(event(EventType.STATE_ROOM_MEMBER, stateKey = "@bob:example.org")) shouldBeEqualTo false
        rendersAsOwnItem(event(EventType.STATE_ROOM_SERVER_ACL, stateKey = "")) shouldBeEqualTo false

        every { visibility.isHiddenEvent(any(), any(), any()) } returns true
        rendersAsOwnItem(event(EventType.MESSAGE)) shouldBeEqualTo false

        every { visibility.isHiddenEvent(any(), any(), any()) } returns false
        every { visibility.shouldShowEvent(any(), any(), any(), any(), any()) } returns false
        rendersAsOwnItem(event(EventType.MESSAGE)) shouldBeEqualTo false
    }
}
