/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.share

import com.airbnb.mvrx.test.MavericksTestRule
import im.vector.app.features.attachments.SendMediaMaterializer
import im.vector.app.features.attachments.UploadPrivacyPolicy
import im.vector.app.features.settings.PrivacyMode
import im.vector.app.features.settings.VectorPreferences
import im.vector.app.test.testCoroutineDispatchers
import im.vector.app.test.testDispatcher
import io.mockk.CapturingSlot
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.flow.emptyFlow
import org.amshove.kluent.shouldBeEqualTo
import org.amshove.kluent.shouldNotBeEqualTo
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.content.ContentAttachmentData
import org.matrix.android.sdk.api.session.room.Room
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class IncomingShareUploadPrivacyTest {
    @get:Rule
    val mavericksTestRule = MavericksTestRule(testDispatcher = testDispatcher)

    @Test
    fun `sharing to several rooms applies each room's filename rule`() {
        val sent = CountDownLatch(2)
        fun roomCapturing(roomId: String, captured: CapturingSlot<List<ContentAttachmentData>>) =
                mockk<Room>(relaxed = true) {
                    every { this@mockk.roomId } returns roomId
                    every { sendService().sendMedias(capture(captured), any(), any()) } answers {
                        sent.countDown()
                        mockk(relaxed = true)
                    }
                }
        val randomizedSlot = slot<List<ContentAttachmentData>>()
        val keptSlot = slot<List<ContentAttachmentData>>()
        val randomizedRoom = roomCapturing("!randomized:example.org", randomizedSlot)
        val keptRoom = roomCapturing("!kept:example.org", keptSlot)
        val session = mockk<Session>(relaxed = true) {
            every { coroutineDispatchers } returns testCoroutineDispatchers
            every { roomService().getRoomSummariesFlow(any(), any()) } returns emptyFlow()
            every { roomService().getRoomSummaries(any(), any()) } returns emptyList()
            every { roomService().getRoom("!randomized:example.org") } returns randomizedRoom
            every { roomService().getRoom("!kept:example.org") } returns keptRoom
        }
        val preferences = mockk<VectorPreferences>(relaxed = true) {
            every { uploadFilenameMode() } returns PrivacyMode.ALWAYS
            every { getRoomRandomizeFilenamesOverride("!randomized:example.org") } returns null
            every { getRoomRandomizeFilenamesOverride("!kept:example.org") } returns false
            every { stripMediaMetadataMode() } returns PrivacyMode.NEVER
            every { getRoomStripMetadataOverride(any()) } returns null
        }
        val materializer = mockk<SendMediaMaterializer> {
            coEvery { materialize(any()) } answers { firstArg() }
        }
        val file = ContentAttachmentData(
                type = ContentAttachmentData.Type.FILE,
                name = "holiday-report.pdf",
                mimeType = "application/pdf",
                queryUri = "content://example.org/holiday-report.pdf",
        )
        val viewModel = IncomingShareViewModel(
                IncomingShareViewState(
                        sharedData = SharedData.Attachments(listOf(file)),
                        selectedRoomIds = setOf("!randomized:example.org", "!kept:example.org"),
                ),
                session, mockk(relaxed = true), materializer, UploadPrivacyPolicy(preferences), mockk(relaxed = true),
        )

        viewModel.handle(IncomingShareAction.ShareMedia(keepOriginalSize = false))

        assertTrue(sent.await(5, TimeUnit.SECONDS))
        keptSlot.captured.single().name shouldBeEqualTo "holiday-report.pdf"
        val randomizedName = randomizedSlot.captured.single().name!!
        randomizedName shouldNotBeEqualTo "holiday-report.pdf"
        assertTrue(randomizedName.endsWith(".pdf"))
    }
}
