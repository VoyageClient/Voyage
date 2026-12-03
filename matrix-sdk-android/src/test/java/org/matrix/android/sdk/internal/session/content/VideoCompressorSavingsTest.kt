/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.content

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoCompressorSavingsTest {

    @Test
    fun `keeps any automatic transcode that came out smaller`() {
        assertTrue(VideoCompressor.isWorthSending(sourceSize = 1_000_000, resultSize = 999_999, explicit = false))
        assertTrue(VideoCompressor.isWorthSending(sourceSize = 10_000_000, resultSize = 360_000, explicit = false))
    }

    @Test
    fun `sends the original when an automatic transcode did not shrink it`() {
        assertFalse(VideoCompressor.isWorthSending(sourceSize = 1_000_000, resultSize = 1_000_000, explicit = false))
        assertFalse(VideoCompressor.isWorthSending(sourceSize = 1_000_000, resultSize = 1_200_000, explicit = false))
    }

    @Test
    fun `an explicit size, short side, bitrate or frame rate is sent even when it grew`() {
        assertTrue(VideoCompressor.isWorthSending(sourceSize = 1_000_000, resultSize = 1_200_000, explicit = true))
    }

    @Test
    fun `an unknown source size keeps the transcode`() {
        assertTrue(VideoCompressor.isWorthSending(sourceSize = 0, resultSize = 1_200_000, explicit = false))
    }
}
