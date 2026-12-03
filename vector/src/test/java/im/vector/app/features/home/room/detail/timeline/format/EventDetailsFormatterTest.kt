/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.format

import im.vector.app.core.utils.TextUtils
import org.amshove.kluent.shouldBeEqualTo
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.android.sdk.api.session.events.model.Event
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.room.sender.SenderInfo
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class EventDetailsFormatterTest {

    private val context = RuntimeEnvironment.getApplication()
    private val formatter = EventDetailsFormatter(context)

    private fun anEvent(msgType: String, info: Map<String, Any>) = TimelineEvent(
            root = Event(
                    type = EventType.MESSAGE,
                    eventId = "\$local.echo",
                    roomId = "!room:example.org",
                    content = mapOf("msgtype" to msgType, "body" to "media", "url" to "content://example.org/media", "info" to info),
            ),
            localId = 1L,
            eventId = "\$local.echo",
            senderInfo = SenderInfo("@alice:example.org", null, true, null)
    )

    private fun size(bytes: Long) = TextUtils.formatFileSize(context, bytes)

    private val sourceVideo = mapOf<String, Any>("mimetype" to "video/mp4", "w" to 1920, "h" to 1080, "size" to 50_000_000, "duration" to 0)

    @Test
    fun `a video still to be compressed shows the estimated resolution and size`() {
        val video = anEvent("m.video", sourceVideo + mapOf(
                "im.voyage.local_estimated_size" to 9_000_000, "im.voyage.local_estimated_w" to 1280, "im.voyage.local_estimated_h" to 720,
        ))

        formatter.format(video).toString() shouldBeEqualTo "1280 x 720 - ~${size(9_000_000)}"
    }

    @Test
    fun `a video without an estimate shows its own resolution and size`() {
        formatter.format(anEvent("m.video", sourceVideo)).toString() shouldBeEqualTo "1920 x 1080 - ${size(50_000_000)}"
    }

    @Test
    fun `a photo still to be compressed shows the estimated size`() {
        val photo = anEvent("m.image", mapOf("mimetype" to "image/jpeg", "w" to 1200, "h" to 800, "size" to 4_000_000, "im.voyage.local_estimated_size" to 300_000))

        formatter.format(photo).toString() shouldBeEqualTo "1200 x 800 - ~${size(300_000)}"
    }
}
