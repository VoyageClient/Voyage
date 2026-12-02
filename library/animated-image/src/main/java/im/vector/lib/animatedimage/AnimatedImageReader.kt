/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.lib.animatedimage

import timber.log.Timber
import java.io.File

/** Reads any of the animated image formats into a plain sequence of complete frames. */
object AnimatedImageReader {

    /** @return null when the file is not an animation, or cannot be decoded. */
    fun readFrames(file: File, format: AnimatedImageFormat? = null): List<AnimatedFrame>? {
        return when (format ?: AnimatedImageFormat.detect(file)) {
            AnimatedImageFormat.GIF -> GifFrameReader.readFrames(file)
            AnimatedImageFormat.APNG -> ApngFrameReader.readFrames(file)
            AnimatedImageFormat.WEBP -> AnimatedWebpReader.readFrames(file)
            AnimatedImageFormat.JXL -> JxlFrameReader.readFrames(file)
            null -> null
        }
    }

    data class AnimationRates(val bitrate: Int, val fps: Float, val durationMs: Long)

    fun rates(file: File, format: AnimatedImageFormat): AnimationRates? {
        var rates: AnimationRates? = null
        visitFrames(file, format, onHeader = { _, _, durations, _ ->
            val durationMs = durations.sumOf(Int::toLong)
            if (durationMs > 0) rates = AnimationRates((file.length() * 8000.0 / durationMs).toInt(), durations.size * 1000f / durationMs, durationMs)
            1f
        }, onFrame = null)
        return rates
    }

    fun averageBitrate(bytes: Long, durations: IntArray): Int? {
        val durationMs = durations.sumOf(Int::toLong)
        return if (durationMs > 0) (bytes * 8000.0 / durationMs).toInt().takeIf { it > 0 } else null
    }

    // The bitmap belongs to the reader and is only valid during the callback.
    fun visitFrames(
            file: File,
            format: AnimatedImageFormat? = null,
            onHeader: FrameHeader? = null,
            onFrame: ((AnimatedFrame, Int, Int) -> Unit)?,
    ): Boolean =
            when (format ?: AnimatedImageFormat.detect(file)) {
                AnimatedImageFormat.GIF -> GifFrameReader.visitFrames(file, onHeader, onFrame)
                AnimatedImageFormat.APNG -> ApngFrameReader.visitFrames(file, onHeader, onFrame)
                AnimatedImageFormat.WEBP -> AnimatedWebpReader.visitFrames(file, onHeader, onFrame)
                AnimatedImageFormat.JXL -> JxlFrameReader.visitFrames(file, onHeader, onFrame)
                null -> false
            }
}

/**
 * Called once, before the first frame, with the canvas size and every frame's duration as the frames
 * will report it. The reader may then decode frames down to the returned fraction of the canvas, so
 * they need not be canvas-sized.
 */
typealias FrameHeader = (width: Int, height: Int, durationsMs: IntArray, playCount: Long) -> Float

/** The largest power of two that shrinks no further than [scale]; GIF decoders only subsample by those. */
internal fun sampleSizeFor(scale: Float): Int =
        if (scale >= 1f || scale <= 0f) 1 else Integer.highestOneBit((1f / scale).toInt()).coerceAtLeast(1)

internal fun collectFrames(read: ((AnimatedFrame, Int, Int) -> Unit) -> Boolean): List<AnimatedFrame>? {
    val frames = ArrayList<AnimatedFrame>()
    try {
        val decoded = read { frame, _, _ ->
            val bitmap = frame.bitmap.copy(frame.bitmap.config ?: android.graphics.Bitmap.Config.ARGB_8888, false)
            frames.add(AnimatedFrame(bitmap, frame.durationMs))
        }
        if (decoded && frames.isNotEmpty()) return frames
    } catch (error: Throwable) {
        Timber.w(error, "Animated: cannot collect frames")
    }
    frames.forEach { it.bitmap.recycle() }
    return null
}
