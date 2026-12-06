/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.search

import android.os.Looper
import im.vector.app.core.epoxy.LoadingItem_
import im.vector.app.features.home.room.detail.timeline.factory.TimelineItemFactory
import im.vector.app.features.home.room.detail.timeline.helper.ReactionsSummaryFactory
import im.vector.app.features.home.room.detail.timeline.helper.StubTimelineEventCallback
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.android.sdk.api.session.events.model.Event
import org.matrix.android.sdk.api.session.search.EventAndSender
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SearchResultControllerTest {
    @Test
    fun reactionChangesRebuildTheCurrentSearchResults() {
        val roomId = "!room:example.org"
        val eventId = "\$event"
        val reactions = ReactionsSummaryFactory()
        val itemFactory = mockk<TimelineItemFactory>()
        every { itemFactory.create(any()) } answers { LoadingItem_() }
        val controller = SearchResultController(
                session = mockk(relaxed = true),
                stringProvider = mockk(),
                dateFormatter = mockk(relaxed = true),
                clock = mockk(relaxed = true),
                timelineItemFactory = itemFactory,
                timelineRetrieversFactory = mockk(relaxed = true),
                stubCallback = StubTimelineEventCallback(),
                vectorPreferences = mockk(relaxed = true),
                reactionsSummaryFactory = reactions,
        )
        val mainLooper = shadowOf(Looper.getMainLooper())
        controller.start(roomId, CoroutineScope(Dispatchers.Main))
        controller.setData(SearchViewState(
                searchResult = listOf(EventAndSender(Event(roomId = roomId, eventId = eventId, originServerTs = 0L), null)),
                roomId = roomId,
                nextBatch = "next",
                canReact = true,
        ))
        mainLooper.idle()
        verify(exactly = 1) { itemFactory.create(any()) }

        reactions.onReactionToggled(eventId, "👍", addedByMe = true)
        mainLooper.idle()
        verify(exactly = 2) { itemFactory.create(any()) }

        reactions.onShowMoreClicked(eventId)
        mainLooper.idle()
        reactions.onShowLessClicked(eventId)
        mainLooper.idle()
        verify(exactly = 4) { itemFactory.create(any()) }

        mainLooper.idleFor(Duration.ofSeconds(16))
        verify(exactly = 5) { itemFactory.create(any()) }

        controller.stop()
        reactions.onShowMoreClicked(eventId)
        mainLooper.idle()
        verify(exactly = 5) { itemFactory.create(any()) }
    }
}
