/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.content

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.matrix.android.sdk.api.session.content.ContentAttachmentData
import org.matrix.android.sdk.api.session.content.UploadCompressionMedia
import org.matrix.android.sdk.api.settings.LightweightSettingsStorage
import java.io.File

class CompressionThresholdTest {

    @get:Rule val temporaryFolder = TemporaryFolder()

    private val settings = mockk<LightweightSettingsStorage> {
        every { compressionMinimumBytes(UploadCompressionMedia.PHOTO) } returns 1_000L
        every { compressionMinimumBytes(UploadCompressionMedia.ANIMATION) } returns 100L
        every { compressionMinimumBytes(UploadCompressionMedia.VIDEO) } returns 5_000L
    }

    private fun file(head: ByteArray, size: Int) = temporaryFolder.newFile().apply { writeBytes(head + ByteArray(size - head.size)) }

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0x10, 'J'.code.toByte(), 'F'.code.toByte())
    private val gif = "GIF89a\u0001\u0000".toByteArray(Charsets.ISO_8859_1)
    private val jxl = byteArrayOf(0xFF.toByte(), 0x0A, 0, 0, 0, 0, 0, 0)

    private fun image(size: Long = 0, explicit: Boolean = false) = ContentAttachmentData(
            size = size, queryUri = "content://example.org/image", mimeType = "image/jpeg", type = ContentAttachmentData.Type.IMAGE,
            compressionExplicit = explicit,
    )

    private fun below(attachment: ContentAttachmentData, local: File? = null) = runBlocking {
        settings.isBelowCompressionThreshold(attachment, local?.let { f -> { f } })
    }

    @Test
    fun `a photo under the minimum size is sent as it is`() {
        assertTrue(below(image(), file(jpeg, 999)))
        assertFalse(below(image(), file(jpeg, 1_000)))
    }

    @Test
    fun `the declared size counts before the bytes on disk`() {
        assertFalse(below(image(size = 2_000), file(jpeg, 500)))
    }

    @Test
    fun `an animation follows the animation minimum`() {
        assertFalse(below(image(), file(gif, 500)))
        assertTrue(below(image(), file(gif, 99)))
    }

    @Test
    fun `the sender's own choice for an upload overrides the minimum`() {
        assertFalse(below(image(explicit = true), file(jpeg, 10)))
    }

    @Test
    fun `JPEG XL is always converted`() {
        assertFalse(below(image(), file(jxl, 10)))
    }

    @Test
    fun `a video goes by its declared size, and an unknown one is compressed`() {
        fun video(size: Long) = ContentAttachmentData(size = size, queryUri = "content://example.org/video", mimeType = "video/mp4", type = ContentAttachmentData.Type.VIDEO)
        assertTrue(below(video(4_999)))
        assertFalse(below(video(5_000)))
        assertFalse(below(video(0)))
    }

    @Test
    fun `a minimum of zero compresses any size`() {
        every { settings.compressionMinimumBytes(UploadCompressionMedia.PHOTO) } returns 0L
        assertFalse(below(image(), file(jpeg, 10)))
    }
}
