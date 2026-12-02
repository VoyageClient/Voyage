/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.api.session.content

object VideoUploadBitrate {
    const val DEFAULT_VIDEO_BITRATE = 2_000_000

    // Some containers omit the audio bitrate.
    const val ESTIMATED_AUDIO_BITRATE = 128_000

    /** The video bitrate a transcode targets; the source's own rate is always the ceiling. */
    fun forUpload(sourceRate: Int, sourceFps: Float, target: Int?, maxFps: Int?): Int {
        if (target != null) return target.coerceIn(1, sourceRate)
        val fraction = if (maxFps != null && sourceFps > maxFps) maxFps / sourceFps else 1f
        return (minOf(sourceRate, DEFAULT_VIDEO_BITRATE) * fraction).toInt().coerceAtLeast(1)
    }

    fun estimatedBytes(videoBitrate: Int, audioBitrate: Int, durationUs: Long): Long =
            ((videoBitrate.toDouble() + audioBitrate) * durationUs / 8_000_000).toLong()
}
