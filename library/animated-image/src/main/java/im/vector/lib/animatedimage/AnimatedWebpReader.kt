/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.lib.animatedimage

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import com.bumptech.glide.integration.webp.WebpFrame
import com.bumptech.glide.integration.webp.WebpImage
import timber.log.Timber
import java.io.File

/**
 * Pulls the frames out of an animated WebP, using the same native libwebp decoder that renders them
 * in the timeline. Android's own decoders only ever hand back the first frame.
 *
 * A WebP frame covers a sub-rectangle of the canvas rather than the whole of it, and carries how it
 * should be combined with what is already there, so the frames are composited here — what comes back
 * is a sequence of complete pictures.
 */
object AnimatedWebpReader {

    fun readFrames(file: File): List<AnimatedFrame>? = collectFrames { visitFrames(file, null, it) }

    /** Frames blend onto the whole canvas, so the scale [onHeader] returns is never applied. */
    fun visitFrames(file: File, onHeader: FrameHeader?, onFrame: ((AnimatedFrame, Int, Int) -> Unit)?): Boolean {
        val data: ByteArray
        val image = try {
            data = file.readBytes()
            WebpImage.create(data)
        } catch (error: Throwable) {
            Timber.w(error, "WebP: cannot open source")
            return false
        }
        try {
            if (image.frameCount <= 0 || image.width <= 0 || image.height <= 0) return false
            val durations = rawDelays(data, image.frameCount) ?: return false
            onHeader?.invoke(image.width, image.height, durations, image.loopCount.toLong())
            if (onFrame == null) return true
            val bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val clear = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
            try {
                for (index in 0 until image.frameCount) {
                    val frame = image.getFrame(index) ?: return false
                    try {
                        if (!frame.isBlendWithPreviousFrame) canvas.clearRect(frame, clear)
                        frame.drawOnto(canvas)
                        onFrame(AnimatedFrame(bitmap, durations[index]), index, image.frameCount)
                        if (frame.shouldDisposeToBackgroundColor()) canvas.clearRect(frame, clear)
                    } finally {
                        frame.dispose()
                    }
                }
                return true
            } finally {
                bitmap.recycle()
            }
        } finally {
            image.dispose()
        }
    }

    // WebpImage replaces every delay below 11 ms with 100 ms when it opens the file.
    private fun rawDelays(data: ByteArray, count: Int): IntArray? {
        fun byte(i: Int) = data[i].toInt() and 255
        var pos = 12
        var frame = 0
        val durations = IntArray(count)
        while (data.size - pos >= 8 && frame < count) {
            val length = byte(pos + 4) or (byte(pos + 5) shl 8) or (byte(pos + 6) shl 16) or (byte(pos + 7) shl 24)
            val tag = String(data, pos, 4, Charsets.US_ASCII)
            pos += 8
            if (length < 0 || length > data.size - pos) return null
            if (tag == "ANMF") {
                if (length < 16) return null
                durations[frame++] = frameDelayMs(byte(pos + 12) or (byte(pos + 13) shl 8) or (byte(pos + 14) shl 16))
            }
            pos += length
            if (length and 1 != 0 && pos < data.size) pos++
        }
        return durations.takeIf { frame == count }
    }

    private fun WebpFrame.drawOnto(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val patch = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            renderFrame(width, height, patch)
            canvas.drawBitmap(patch, xOffest.toFloat(), yOffest.toFloat(), null)
        } finally {
            patch.recycle()
        }
    }

    private fun Canvas.clearRect(frame: WebpFrame, clear: Paint) {
        drawRect(
                frame.xOffest.toFloat(),
                frame.yOffest.toFloat(),
                (frame.xOffest + frame.width).toFloat(),
                (frame.yOffest + frame.height).toFloat(),
                clear
        )
    }
}
