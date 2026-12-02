/*
 * Copyright 2026 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.lib.animatedimage

import android.graphics.Bitmap
import com.bumptech.glide.gifdecoder.GifDecoder
import com.bumptech.glide.gifdecoder.GifHeaderParser
import com.bumptech.glide.gifdecoder.StandardGifDecoder
import timber.log.Timber
import java.io.File
import java.nio.ByteBuffer

object GifFrameReader {

    fun readFrames(file: File): List<AnimatedFrame>? = collectFrames { visitFrames(file, null, it) }

    fun visitFrames(file: File, onHeader: FrameHeader?, onFrame: ((AnimatedFrame, Int, Int) -> Unit)?): Boolean {
        val data = try {
            file.readBytes()
        } catch (error: Throwable) {
            Timber.w(error, "GIF: cannot read source")
            return false
        }
        val header = try {
            GifHeaderParser().setData(data).parseHeader()
        } catch (error: Throwable) {
            Timber.w(error, "GIF: cannot parse header")
            return false
        }
        if (header.width <= 0 || header.height <= 0) return false
        val decoder = StandardGifDecoder(SimpleBitmapProvider, header, ByteBuffer.wrap(data), 1)
        try {
            if (decoder.frameCount <= 0) return false
            val durations = rawDelays(data, decoder.frameCount) ?: return false
            val sampleSize = onHeader?.let { sampleSizeFor(it(header.width, header.height, durations, decoder.totalIterationCount.toLong())) } ?: 1
            if (onFrame == null) return true
            if (sampleSize != 1) decoder.setData(header, ByteBuffer.wrap(data), sampleSize)
            for (index in 0 until decoder.frameCount) {
                decoder.advance()
                val bitmap = decoder.nextFrame ?: return false
                try {
                    onFrame(AnimatedFrame(bitmap, durations[index]), index, decoder.frameCount)
                } finally {
                    bitmap.recycle()
                }
            }
            return true
        } finally {
            decoder.clear()
        }
    }

    // Glide normalizes a 10 ms delay to 100 ms for playback. Export needs the graphic control blocks.
    private fun rawDelays(data: ByteArray, count: Int): IntArray? {
        fun byte(i: Int) = data[i].toInt() and 255
        fun tableSize(flags: Int) = if (flags and 128 == 0) 0 else 6 shl (flags and 7)
        if (data.size < 13) return null
        var pos = 13 + tableSize(byte(10))
        var delay = 0
        var frame = 0
        val durations = IntArray(count)
        while (pos < data.size && frame < count) {
            when (byte(pos++)) {
                0x21 -> {
                    if (pos >= data.size) return null
                    val label = byte(pos++)
                    if (label == 0xf9) {
                        if (pos + 4 >= data.size || byte(pos) != 4) return null
                        delay = (byte(pos + 2) + (byte(pos + 3) shl 8)) * 10
                    }
                }
                0x2c -> {
                    if (pos + 9 >= data.size) return null
                    pos += 10 + tableSize(byte(pos + 8))
                    // Glide and browsers play a zero delay at 100 ms, so that is the speed the sender saw.
                    durations[frame++] = if (delay > 0) delay else 100
                    delay = 0
                }
                else -> return null
            }
            while (pos < data.size) {
                val size = byte(pos++)
                if (size == 0) break
                if (size > data.size - pos) return null
                pos += size
            }
        }
        return durations.takeIf { frame == count }
    }

    private object SimpleBitmapProvider : GifDecoder.BitmapProvider {
        override fun obtain(width: Int, height: Int, config: Bitmap.Config): Bitmap =
                Bitmap.createBitmap(width, height, config)

        override fun release(bitmap: Bitmap) { bitmap.recycle() }

        override fun obtainByteArray(size: Int): ByteArray = ByteArray(size)
        override fun release(bytes: ByteArray) { /* no-op */ }
        override fun obtainIntArray(size: Int): IntArray = IntArray(size)
        override fun release(array: IntArray) { /* no-op */ }
    }
}
