/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.attachments.editor.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import im.vector.app.core.glide.MediaCache
import im.vector.app.features.attachments.editor.FrameTransform
import im.vector.app.features.attachments.editor.image.BrushStroke
import im.vector.app.features.attachments.editor.image.CensorEdit
import im.vector.app.features.attachments.editor.image.ImageAnnotationPainter
import im.vector.lib.animatedimage.AnimatedFrame
import im.vector.lib.animatedimage.AnimatedImageFormat
import im.vector.lib.animatedimage.AnimatedImageReader
import im.vector.lib.animatedimage.AnimatedWebpEncoder
import im.vector.lib.mediatranscode.MediaSourceInfo
import im.vector.lib.mediatranscode.VideoEditProgressListener
import im.vector.lib.mediatranscode.VideoFrameSampler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToLong

/**
 * Applies a [VideoEditorEdits] to an animated image, or converts a video, and writes an animated WebP.
 *
 * Always WebP, whatever went in: it is the one animated format the fork can both write and show
 * everywhere, and a GIF re-encoded as GIF would only lose colours.
 */
object AnimatedImageExporter {

    private const val FILE_PROVIDER_SUFFIX = ".multipicker.fileprovider"
    private const val OUTPUT_MIME_TYPE = "image/webp"
    private const val DEFAULT_QUALITY = 80

    suspend fun export(
            context: Context,
            source: File,
            format: AnimatedImageFormat?,
            displayName: String?,
            edits: VideoEditorEdits,
            targetSize: Pair<Int, Int>?,
            progressListener: VideoEditProgressListener?,
            censors: List<CensorEdit> = emptyList(),
            strokes: List<BrushStroke> = emptyList(),
    ): VideoEditorExporter.Result = withContext(Dispatchers.Default) {
        progressListener?.onProgress(0)
        val annotations = censors to strokes
        exportStreaming(context, source, format, displayName, edits, targetSize, progressListener, annotations)
    }

    private suspend fun exportStreaming(
            context: Context,
            source: File,
            format: AnimatedImageFormat?,
            displayName: String?,
            edits: VideoEditorEdits,
            targetSize: Pair<Int, Int>?,
            progressListener: VideoEditProgressListener?,
            annotations: Pair<List<CensorEdit>, List<BrushStroke>>,
    ): VideoEditorExporter.Result {
        val destination = createOutputFile(context, displayName)
        var writer: AnimatedWebpEncoder.StreamWriter? = null
        var geometry: Geometry? = null
        val pending = ArrayList<AnimatedFrame>(4)
        var sourcePositionUs = 0L
        var durationMs = 0L
        var lastProgress = -1
        val jobContext = coroutineContext
        fun flush() {
            jobContext.ensureActive()
            try {
                if (writer?.append(pending) != true) throw AnimatedImageException()
            } finally {
                pending.forEach { it.bitmap.recycle() }
                pending.clear()
            }
        }
        try {
            var playCount = 0
            val decoded = AnimatedImageReader.visitFrames(source, format, onHeader = { _, _, _, loops ->
                playCount = loops.coerceIn(0, 65535).toInt()
                1f
            }) { frame, index, count ->
                jobContext.ensureActive()
                val endUs = sourcePositionUs + frame.durationMs * 1000L
                val keep = edits.durationUs <= 0 || (endUs > edits.startUs && sourcePositionUs < edits.endUs)
                sourcePositionUs = endUs
                if (keep) {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.JELLY_BEAN_MR1 && frame.bitmap.hasTransparentSample()) {
                        throw TransparencyUnsupportedException()
                    }
                    val current = geometry ?: Geometry.of(frame.bitmap, edits, targetSize, annotations).also { geometry = it }
                    if (writer == null) writer = AnimatedWebpEncoder.StreamWriter(destination, current.width, current.height, DEFAULT_QUALITY, edits.reversed, playCount)
                    val delay = scaleDuration(frame.durationMs, edits)
                    pending.add(AnimatedFrame(current.apply(frame.bitmap), delay))
                    durationMs += delay
                    val bytesPerFrame = current.width.toLong() * current.height * 4
                    val batchSize = (Runtime.getRuntime().maxMemory() / 16 / bytesPerFrame.coerceAtLeast(1)).coerceIn(1, 4).toInt()
                    if (pending.size >= batchSize) flush()
                }
                val progress = (index + 1) * 99 / count.coerceAtLeast(1)
                if (progress != lastProgress) {
                    progressListener?.onProgress(progress)
                    lastProgress = progress
                }
            }
            if (!decoded || writer == null) throw AnimatedImageException()
            if (pending.isNotEmpty()) flush()
            jobContext.ensureActive()
            if (writer?.finish() != true) throw AnimatedImageException()
            val finalGeometry = geometry ?: throw AnimatedImageException()
            progressListener?.onProgress(100)
            return VideoEditorExporter.Result(
                    uri = FileProvider.getUriForFile(context, context.packageName + FILE_PROVIDER_SUFFIX, destination),
                    width = finalGeometry.width, height = finalGeometry.height, size = destination.length(),
                    mimeType = OUTPUT_MIME_TYPE, durationMs = durationMs, audioDropped = false
            )
        } catch (error: Throwable) {
            destination.parentFile?.deleteRecursively()
            throw error
        } finally {
            writer?.close()
            pending.forEach { it.bitmap.recycle() }
        }
    }

    /**
     * Turns the edited range of a video into an animated WebP, without its sound. Sampled in output
     * time, so a sped-up clip keeps its frame rate rather than skipping frames, and decoded straight to
     * the size the crop then brings down to [MAX_CONVERSION_DIMENSION].
     */
    @RequiresApi(18)
    suspend fun exportVideo(
            context: Context,
            source: Uri,
            displayName: String?,
            edits: VideoEditorEdits,
            progressListener: VideoEditProgressListener?,
    ): VideoEditorExporter.Result = withContext(Dispatchers.Default) {
        progressListener?.onProgress(0)
        val info = MediaSourceInfo.probe(context, source) ?: throw AnimatedImageException()
        val endUs = edits.endUs.takeIf { it > edits.startUs } ?: info.durationUs
        // The video's own rate as it plays at the chosen speed; past the cap, frames are dropped evenly.
        val sourceFrameRate = info.frameRate.takeIf { it > 0f } ?: MAX_CONVERSION_FRAME_RATE
        val frameRate = minOf((sourceFrameRate * edits.speed.speed).toDouble(), MAX_CONVERSION_FRAME_RATE.toDouble())
        val sourceIntervalUs = (1_000_000.0 / frameRate * edits.speed.speed).toLong().coerceAtLeast(1)
        fun elapsedMs(slots: Long): Long = (slots * 1000.0 / frameRate).roundToLong()
        val (renderWidth, renderHeight) = renderSize(info.displayWidth, info.displayHeight, edits, MAX_CONVERSION_DIMENSION)

        val destination = createOutputFile(context, displayName)
        var writer: AnimatedWebpEncoder.StreamWriter? = null
        var geometry: Geometry? = null
        val pending = ArrayList<AnimatedFrame>(MAX_BATCH)
        var slotsWritten = 0L
        var lastProgress = -1
        val jobContext = coroutineContext
        fun flush() {
            try {
                if (writer?.append(pending) != true) throw AnimatedImageException()
            } finally {
                pending.forEach { it.bitmap.recycle() }
                pending.clear()
            }
        }
        try {
            val decoded = VideoFrameSampler.sample(
                    context, source, info, edits.startUs, endUs, sourceIntervalUs, renderWidth, renderHeight
            ) { frame, samples, samplesDone, samplesTotal ->
                try {
                    jobContext.ensureActive()
                    val current = geometry ?: Geometry.of(frame, edits, null, emptyList<CensorEdit>() to emptyList(), opaque = true)
                            .also { geometry = it }
                    if (writer == null) {
                        writer = AnimatedWebpEncoder.StreamWriter(destination, current.width, current.height, DEFAULT_QUALITY, edits.reversed)
                    }
                    // From the running total, so rounding each delay to whole milliseconds never drifts.
                    val delay = (elapsedMs(slotsWritten + samples) - elapsedMs(slotsWritten)).toInt().coerceAtLeast(MIN_FRAME_DELAY_MS)
                    slotsWritten += samples
                    pending.add(AnimatedFrame(current.apply(frame), delay))
                    val bytesPerFrame = current.width.toLong() * current.height * 4
                    val batchSize = (Runtime.getRuntime().maxMemory() / 16 / bytesPerFrame.coerceAtLeast(1)).coerceIn(1, MAX_BATCH.toLong())
                    if (pending.size >= batchSize) flush()
                } finally {
                    frame.recycle()
                }
                val progress = samplesDone * 99 / samplesTotal.coerceAtLeast(1)
                if (progress != lastProgress) {
                    progressListener?.onProgress(progress)
                    lastProgress = progress
                }
            }
            if (!decoded) throw AnimatedImageException()
            if (pending.isNotEmpty()) flush()
            jobContext.ensureActive()
            if (writer?.finish() != true) throw AnimatedImageException()
            val finalGeometry = geometry ?: throw AnimatedImageException()
            progressListener?.onProgress(100)
            VideoEditorExporter.Result(
                    uri = FileProvider.getUriForFile(context, context.packageName + FILE_PROVIDER_SUFFIX, destination),
                    width = finalGeometry.width, height = finalGeometry.height, size = destination.length(),
                    mimeType = OUTPUT_MIME_TYPE, durationMs = elapsedMs(slotsWritten), audioDropped = false
            )
        } catch (error: Throwable) {
            destination.parentFile?.deleteRecursively()
            throw error
        } finally {
            writer?.close()
            pending.forEach { it.bitmap.recycle() }
        }
    }

    /** The whole frame at the scale that leaves the cropped part no longer than [maxDimension]. */
    private fun renderSize(displayWidth: Int, displayHeight: Int, edits: VideoEditorEdits, maxDimension: Int): Pair<Int, Int> {
        val swapped = (((edits.rotationDegrees % 360) + 360) % 360) % 180 == 90
        val crop = edits.crop ?: RectF(0f, 0f, 1f, 1f)
        val croppedLongest = maxOf(
                crop.width() * if (swapped) displayHeight else displayWidth,
                crop.height() * if (swapped) displayWidth else displayHeight
        )
        val scale = if (croppedLongest <= maxDimension) 1f else maxDimension / croppedLongest
        return (displayWidth * scale).toInt().coerceAtLeast(1) to (displayHeight * scale).toInt().coerceAtLeast(1)
    }

    private fun scaleDuration(durationMs: Int, edits: VideoEditorEdits): Int =
            (durationMs / edits.speed.speed).toInt().coerceAtLeast(1)

    private const val MIN_FRAME_DELAY_MS = 10
    private const val MAX_BATCH = 4
    private const val MAX_CONVERSION_FRAME_RATE = 30f

    /** Longest side of a converted video; never scaled up. Every frame is a full still, so size grows fast. */
    private const val MAX_CONVERSION_DIMENSION = 640

    private class Geometry(
            val width: Int,
            val height: Int,
            private val matrix: Matrix,
            private val censors: List<CensorEdit>,
            private val strokes: List<BrushStroke>,
            private val opaque: Boolean,
    ) {

        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

        fun apply(bitmap: Bitmap): Bitmap {
            val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            if (opaque) {
                // Black behind what a tilt swings away, so no frame needs an alpha channel.
                canvas.drawColor(Color.BLACK)
                output.setHasAlpha(false)
            }
            canvas.concat(matrix)
            canvas.drawBitmap(bitmap, 0f, 0f, paint)
            if (censors.isNotEmpty() || strokes.isNotEmpty()) {
                canvas.clipRect(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat())
                ImageAnnotationPainter.draw(canvas, bitmap.width.toFloat(), bitmap.height.toFloat(), censors, strokes)
            }
            return output
        }

        companion object {
            fun of(
                    first: Bitmap,
                    edits: VideoEditorEdits,
                    targetSize: Pair<Int, Int>?,
                    annotations: Pair<List<CensorEdit>, List<BrushStroke>>,
                    opaque: Boolean = false,
            ): Geometry {
                val rotation = ((edits.rotationDegrees % 360) + 360) % 360
                val swapped = rotation % 180 == 90
                val displayWidth = if (swapped) first.height else first.width
                val displayHeight = if (swapped) first.width else first.height
                val crop = edits.crop ?: RectF(0f, 0f, 1f, 1f)
                val croppedWidth = (crop.width() * displayWidth).toInt().coerceAtLeast(1)
                val croppedHeight = (crop.height() * displayHeight).toInt().coerceAtLeast(1)
                // No 16-pixel alignment here: nothing is being handed to a video encoder, so the
                // crop can be honoured to the pixel.
                val width = targetSize?.first ?: croppedWidth
                val height = targetSize?.second ?: croppedHeight
                val matrix = FrameTransform.sourceToFrame(first.width, first.height, rotation, edits.tiltDegrees).apply {
                    postTranslate(-crop.left * displayWidth, -crop.top * displayHeight)
                    postScale(width / (crop.width() * displayWidth), height / (crop.height() * displayHeight))
                }
                return Geometry(width, height, matrix, annotations.first, annotations.second, opaque)
            }
        }
    }

    private fun createOutputFile(context: Context, displayName: String?): File {
        val directory = File(MediaCache.editedMediaDirectory(context), UUID.randomUUID().toString()).also { it.mkdirs() }
        val baseName = displayName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "image"
        return File(directory, "$baseName.webp")
    }

    /** Sampled on a grid: an exact answer would mean reading every pixel of every frame. */
    private fun Bitmap.hasTransparentSample(): Boolean {
        if (!hasAlpha()) return false
        val stride = maxOf(1, minOf(width, height) / TRANSPARENCY_SAMPLES)
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                if (getPixel(x, y) ushr 24 != 0xFF) return true
                x += stride
            }
            y += stride
        }
        return false
    }

    private const val TRANSPARENCY_SAMPLES = 32

    class AnimatedImageException : Exception("Could not export the animated image")

    class TransparencyUnsupportedException : Exception("This device cannot write a transparent animated WebP")
}
