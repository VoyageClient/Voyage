/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.room.timeline

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.android.sdk.api.MatrixCoroutineDispatchers
import org.matrix.android.sdk.api.session.events.model.Event
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.room.send.SendState
import org.matrix.android.sdk.api.session.room.sender.SenderInfo
import org.matrix.android.sdk.api.session.room.timeline.Timeline
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import org.matrix.android.sdk.api.session.room.timeline.TimelineSettings
import org.matrix.android.sdk.test.fakes.FakeSessionDatabase
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
internal class SqlTimelineEchoTest {

    @Test
    fun `a refresh built before an echo cannot remove it from the timeline`() = runTest {
        val db = FakeSessionDatabase()
        val roomId = "!room:example.org"
        val chunkId = db.stores.chunk.insert(roomId, null, null, true, true, null, false)
        val main = StandardTestDispatcher(testScheduler, "main")
        val read = StandardTestDispatcher(testScheduler, "read")
        val chunkChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val previous = message(roomId, "\$previous", 1L)
        val incoming = message(roomId, "\$incoming", 2L)
        val echo = message(roomId, "\$local.echo", 3L)
        val loader = mockk<SqlChunkSnapshotLoader>()
        every { loader.chunkChangesFlow(chunkId) } returns chunkChanges
        every { loader.sendingChangesFlow(roomId) } returns emptyFlow()
        every { loader.ignoredUserIdsFlow() } returns emptyFlow()
        every { loader.annotationSummaryChangesFlow(roomId) } returns emptyFlow()
        every { loader.readReceiptChangesFlow(roomId) } returns emptyFlow()
        every { loader.sendingEvents(roomId) } returns emptyList()
        every { loader.chunkEventCount(chunkId) } returns 1L
        every { loader.chunkSnapshotNewest(chunkId, any()) } returns listOf(previous)
        every { loader.chunkSnapshotAfter(chunkId, any(), any()) } returns emptyList()
        every { loader.chunkEventCountFrom(chunkId, any(), any()) } returns 1L
        val timeline = timeline(db, roomId, loader, main, read)
        val snapshots = mutableListOf<List<String>>()
        timeline.addListener(object : Timeline.Listener {
            override fun onTimelineUpdated(snapshot: List<TimelineEvent>) {
                snapshots.add(snapshot.map { it.eventId })
            }
        })
        try {
            timeline.start(null)
            runCurrent()
            assertEquals(listOf(previous.eventId), timeline.getSnapshot().map { it.eventId })
            snapshots.clear()
            var announced = false
            every { loader.chunkEventCountFrom(chunkId, any(), any()) } returns 2L
            every { loader.chunkSnapshotAfter(chunkId, any(), any()) } answers {
                if (!announced) {
                    announced = true
                    // Queue the echo on main before this refresh publishes its older snapshot there.
                    timeline.onLocalEchoCreated(roomId, echo)
                    listOf(incoming)
                } else {
                    emptyList()
                }
            }

            chunkChanges.emit(Unit)
            runCurrent()

            assertTrue(announced)
            assertTrue(snapshots.isNotEmpty())
            snapshots.forEach { assertTrue("Echo disappeared from $it", echo.eventId in it) }
            assertEquals(listOf(echo.eventId, incoming.eventId, previous.eventId), timeline.getSnapshot().map { it.eventId })

            snapshots.clear()
            val remote = message(roomId, "\$remote", 4L)
            timeline.onLocalEchoReplaced(roomId, echo.eventId, remote.eventId)
            runCurrent()
            assertEquals(echo.eventId, timeline.getSnapshot().first().eventId)

            var delivered = false
            every { loader.chunkEventCountFrom(chunkId, any(), any()) } returns 3L
            every { loader.chunkSnapshotAfter(chunkId, any(), any()) } answers {
                if (delivered) emptyList() else listOf(remote).also { delivered = true }
            }
            chunkChanges.emit(Unit)
            runCurrent()

            snapshots.forEach { snapshot ->
                assertEquals("Echo handoff lost or duplicated the message in $snapshot", 1,
                        snapshot.count { it == echo.eventId || it == remote.eventId })
            }
            assertEquals(remote.eventId, timeline.getSnapshot().first().eventId)
            assertEquals(echo.eventId, timeline.getSnapshot().first().root.unsignedData?.transactionId)
            chunkChanges.emit(Unit)
            runCurrent()
            assertEquals(echo.eventId, timeline.getSnapshot().first().root.unsignedData?.transactionId)
        } finally {
            timeline.dispose()
            runCurrent()
            db.close()
        }
    }

    @Test
    fun `listeners learn events are new before the snapshot that shows them`() = runTest {
        val db = FakeSessionDatabase()
        val roomId = "!room:example.org"
        val chunkId = db.stores.chunk.insert(roomId, null, null, true, true, null, false)
        val main = StandardTestDispatcher(testScheduler, "main")
        val read = StandardTestDispatcher(testScheduler, "read")
        val previous = message(roomId, "\$previous", 1L)
        val incoming = message(roomId, "\$incoming", 2L)
        val echo = message(roomId, "\$local.echo", 3L)
        val loader = mockk<SqlChunkSnapshotLoader>()
        every { loader.chunkChangesFlow(chunkId) } returns emptyFlow()
        every { loader.sendingChangesFlow(roomId) } returns emptyFlow()
        every { loader.ignoredUserIdsFlow() } returns emptyFlow()
        every { loader.annotationSummaryChangesFlow(roomId) } returns emptyFlow()
        every { loader.readReceiptChangesFlow(roomId) } returns emptyFlow()
        every { loader.sendingEvents(roomId) } returns emptyList()
        every { loader.chunkEventCount(chunkId) } returns 1L
        every { loader.chunkSnapshotNewest(chunkId, any()) } returns listOf(previous)
        every { loader.chunkSnapshotAfter(chunkId, any(), any()) } returns emptyList()
        every { loader.chunkEventCountFrom(chunkId, any(), any()) } returns 1L
        val timeline = timeline(db, roomId, loader, main, read)
        val calls = mutableListOf<String>()
        timeline.addListener(object : Timeline.Listener {
            override fun onTimelineUpdated(snapshot: List<TimelineEvent>) {
                calls.add("shown ${snapshot.first().eventId}")
            }

            override fun onNewTimelineEvents(eventIds: List<String>) {
                calls.add("new ${eventIds.joinToString()}")
            }
        })
        try {
            timeline.start(null)
            runCurrent()
            calls.clear()

            every { loader.chunkEventCountFrom(chunkId, any(), any()) } returns 2L
            every { loader.chunkSnapshotAfter(chunkId, any(), any()) } returnsMany listOf(listOf(incoming), emptyList())
            timeline.onNewTimelineEvents(roomId, listOf(incoming.eventId))
            runCurrent()
            assertEquals("new ${incoming.eventId}", calls.firstOrNull())
            assertTrue("Synced event never shown: $calls", "shown ${incoming.eventId}" in calls)

            calls.clear()
            timeline.onLocalEchoCreated(roomId, echo)
            runCurrent()
            assertEquals(listOf("new ${echo.eventId}", "shown ${echo.eventId}"), calls)
        } finally {
            timeline.dispose()
            runCurrent()
            db.close()
        }
    }

    @Test
    fun `a paused timeline leaves echo updates to the rebuild on resume`() = runTest {
        val db = FakeSessionDatabase()
        val roomId = "!room:example.org"
        val chunkId = db.stores.chunk.insert(roomId, null, null, true, true, null, false)
        val main = StandardTestDispatcher(testScheduler, "main")
        val read = StandardTestDispatcher(testScheduler, "read")
        val previous = message(roomId, "\$previous", 1L)
        val echo = message(roomId, "\$local.echo", 2L)
        val loader = mockk<SqlChunkSnapshotLoader>()
        every { loader.chunkChangesFlow(chunkId) } returns emptyFlow()
        every { loader.sendingChangesFlow(roomId) } returns emptyFlow()
        every { loader.ignoredUserIdsFlow() } returns emptyFlow()
        every { loader.annotationSummaryChangesFlow(roomId) } returns emptyFlow()
        every { loader.readReceiptChangesFlow(roomId) } returns emptyFlow()
        every { loader.sendingEvents(roomId) } returns emptyList()
        every { loader.chunkEventCount(chunkId) } returns 1L
        every { loader.chunkSnapshotNewest(chunkId, any()) } returns listOf(previous)
        every { loader.chunkSnapshotAfter(chunkId, any(), any()) } returns emptyList()
        every { loader.chunkEventCountFrom(chunkId, any(), any()) } returns 1L
        val timeline = timeline(db, roomId, loader, main, read)
        val published = mutableListOf<List<TimelineEvent>>()
        timeline.addListener(object : Timeline.Listener {
            override fun onTimelineUpdated(snapshot: List<TimelineEvent>) {
                published.add(snapshot)
            }
        })
        try {
            timeline.start(null)
            runCurrent()
            timeline.onLocalEchoCreated(roomId, echo)
            runCurrent()
            assertEquals(echo.eventId, published.last().first().eventId)

            timeline.setPaused(true)
            published.clear()
            timeline.onLocalEchoUpdated(roomId, echo.eventId, SendState.SENT, null)
            runCurrent()
            assertTrue("Published while paused: $published", published.isEmpty())

            timeline.setPaused(false)
            runCurrent()
            assertEquals(SendState.SENT, published.last().first { it.eventId == echo.eventId }.root.sendState)
        } finally {
            timeline.dispose()
            runCurrent()
            db.close()
        }
    }

    private fun timeline(
            db: FakeSessionDatabase,
            roomId: String,
            loader: SqlChunkSnapshotLoader,
            main: CoroutineDispatcher,
            read: CoroutineDispatcher,
    ) = SqlTimeline(
            roomId = roomId,
            initialEventId = null,
            settings = TimelineSettings(initialSize = 1),
            coroutineDispatchers = MatrixCoroutineDispatchers(read, read, main, read, read),
            stores = db.stores,
            snapshotLoader = loader,
            paginationTask = mockk(relaxed = true),
            fetchThreadTimelineTask = mockk(relaxed = true),
            contextOfEventTask = mockk(relaxed = true),
            fetchEventTokenTask = mockk(relaxed = true),
            fetchRoomStartTask = mockk(relaxed = true),
            database = db.database,
            sessionDispatcher = read,
            readDispatcher = read,
            eventDecryptor = mockk(relaxed = true),
            timelineInput = TimelineInput(),
            clock = mockk(relaxed = true),
            redactionSignal = TimelineRedactionSignal(),
            decryptionSignal = TimelineDecryptionSignal(),
            loadRoomMembersTask = mockk(relaxed = true),
            slidingSyncRoomSubscriptions = mockk(relaxed = true),
    )

    private fun message(roomId: String, eventId: String, timestamp: Long) = TimelineEvent(
            root = Event(eventId = eventId, roomId = roomId, type = EventType.MESSAGE, originServerTs = timestamp),
            localId = timestamp,
            eventId = eventId,
            senderInfo = SenderInfo("@sender:example.org", null, true, null),
    )
}
