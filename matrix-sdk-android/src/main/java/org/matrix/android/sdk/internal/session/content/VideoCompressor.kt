/*
 * Copyright 2021 The Matrix.org Foundation C.I.C.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.matrix.android.sdk.internal.session.content

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import im.vector.lib.mediatranscode.MediaSourceInfo
import im.vector.lib.mediatranscode.VideoEditExporter
import im.vector.lib.mediatranscode.VideoEditProgressListener
import im.vector.lib.mediatranscode.VideoEditSpec
import kotlinx.coroutines.coroutineScope
import org.matrix.android.sdk.api.debug.DebugLog
import org.matrix.android.sdk.api.listeners.ProgressListener
import org.matrix.android.sdk.api.session.content.VideoUploadBitrate
import org.matrix.android.sdk.internal.util.TemporaryFileCreator
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Re-encodes a video to H.264 at a reduced bitrate, and optionally at a smaller frame, through
 * `:library:media-transcode` — the same pipeline the attachment editor exports with, so a fix to
 * one is a fix to both. MediaMuxer is API 18+, so below that the original is uploaded unchanged:
 * API 14-15 have no MediaCodec at all and a software transcode is impractically slow on that
 * hardware, so uncompressed upload is the deliberate behaviour there.
 */
@SuppressLint("NewApi")
internal class VideoCompressor @Inject constructor(
        private val context: Context,
        private val temporaryFileCreator: TemporaryFileCreator,
) {

    /**
     * @param targetWidth,targetHeight an explicit output size chosen by the sender, or null to
     * bound the shortest side at [TARGET_SHORTEST_SIDE].
     * @param targetBitrate an explicit bitrate chosen by the sender, or null for [VideoUploadBitrate.DEFAULT_VIDEO_BITRATE].
     */
    suspend fun compress(
            sourceUri: Uri,
            sourceSize: Long,
            targetWidth: Int? = null,
            targetHeight: Int? = null,
            targetBitrate: Int? = null,
            shortSide: Int? = null,
            frameRate: Int? = null,
            explicit: Boolean = false,
            progressListener: ProgressListener?,
    ): VideoCompressionResult = coroutineScope {
        if (!VideoEditExporter.isSupported()) {
            return@coroutineScope VideoCompressionResult.CompressionNotNeeded
        }
        val source = MediaSourceInfo.probe(context, sourceUri, measureVideoBitrate = true)
        val sourceRate = source?.bitrateCeiling
        if (source == null || sourceRate == null || source.durationUs <= 0) {
            Timber.w("Compressing: cannot probe $sourceUri")
            return@coroutineScope VideoCompressionResult.CompressionNotNeeded
        }
        val size = requestedSize(source, targetWidth, targetHeight) ?: boundedSize(source, shortSide ?: TARGET_SHORTEST_SIDE)
        val destinationFile = temporaryFileCreator.create()
        progressListener?.onProgress(0, 100)

        val spec = VideoEditSpec(
                sourceUri = sourceUri,
                startUs = 0,
                endUs = source.durationUs,
                crop = null,
                rotationDegrees = 0,
                muted = false,
                outputFile = destinationFile,
                targetWidth = size.first,
                targetHeight = size.second,
                maxFrameRate = frameRate,
        )
        val bitrate = VideoUploadBitrate.forUpload(sourceRate, source.frameRate, targetBitrate, frameRate)
        val output = try {
            VideoEditExporter.export(context, spec.copy(targetBitrate = bitrate),
                    VideoEditProgressListener { percent -> progressListener?.onProgress(percent, 100) })
        } catch (failure: InterruptedException) {
            deleteFile(destinationFile)
            return@coroutineScope VideoCompressionResult.CompressionCancelled
        } catch (failure: kotlinx.coroutines.CancellationException) {
            deleteFile(destinationFile)
            throw failure
        } catch (failure: Exception) {
            deleteFile(destinationFile)
            Timber.w(failure, "Compressing: transcode failed")
            return@coroutineScope VideoCompressionResult.CompressionFailed(failure)
        }
        if (output.audioDropped) {
            deleteFile(destinationFile)
            return@coroutineScope VideoCompressionResult.CompressionNotNeeded
        }
        val resultSize = destinationFile.length()
        val kept = isWorthSending(sourceSize, resultSize, explicit)
        DebugLog.i { "UPLOADDBG compress bitrate=$bitrate sourceRate=$sourceRate bytes=$resultSize source=$sourceSize explicit=$explicit kept=$kept" }
        if (!kept) {
            Timber.d("Compressing: result $resultSize is no smaller than source $sourceSize, keeping original")
            deleteFile(destinationFile)
            return@coroutineScope VideoCompressionResult.CompressionNotNeeded
        }
        VideoCompressionResult.Success(destinationFile)
    }

    /**
     * Roughly what [compress] would produce, without transcoding: the encoder holds close to its
     * target bitrate, so bitrate times duration is a fair guess. Follows the same keep rule.
     */
    fun estimateSize(
            sourceUri: Uri,
            sourceSize: Long,
            targetBitrate: Int? = null,
            frameRate: Int? = null,
            explicit: Boolean = false,
    ): Long {
        if (!VideoEditExporter.isSupported()) return sourceSize
        val source = MediaSourceInfo.probe(context, sourceUri, measureVideoBitrate = true)
        val sourceRate = source?.bitrateCeiling
        if (source == null || sourceRate == null || source.durationUs <= 0) return sourceSize
        val audioBitrate = if (source.audioMime != null) source.audioBitrate ?: VideoUploadBitrate.ESTIMATED_AUDIO_BITRATE else 0
        val estimate = VideoUploadBitrate.estimatedBytes(
                VideoUploadBitrate.forUpload(sourceRate, source.frameRate, targetBitrate, frameRate), audioBitrate, source.durationUs
        )
        return if (isWorthSending(sourceSize, estimate, explicit)) estimate else sourceSize
    }

    // The container bitrate includes audio, so it is only a looser ceiling when samples can't be measured.
    private val MediaSourceInfo.bitrateCeiling: Int?
        get() = videoBitrate ?: bitrate.takeIf { it > 0 }

    /** The size the sender asked for, with a missing axis taken from the source's shape. */
    private fun requestedSize(source: MediaSourceInfo, width: Int?, height: Int?): Pair<Int, Int>? {
        val aspect = source.displayWidth.toFloat() / source.displayHeight.coerceAtLeast(1)
        return when {
            width != null && height != null -> width to height
            width != null -> width to (width / aspect).roundToInt().coerceAtLeast(1)
            height != null -> (height * aspect).roundToInt().coerceAtLeast(1) to height
            else -> null
        }
    }

    private fun boundedSize(source: MediaSourceInfo, limit: Int): Pair<Int, Int> {
        val width = source.displayWidth
        val height = source.displayHeight
        val shortest = min(width, height)
        if (shortest <= limit) return width to height
        val scale = limit.toFloat() / shortest
        return (width * scale).roundToInt() to (height * scale).roundToInt()
    }

    private fun deleteFile(file: File) {
        runCatching { file.delete() }
    }

    companion object {
        private const val TARGET_SHORTEST_SIDE = 800

        /** What the sender chose for this upload is sent whatever it weighs; their defaults only if it shrank. */
        internal fun isWorthSending(sourceSize: Long, resultSize: Long, explicit: Boolean): Boolean =
                explicit || sourceSize <= 0 || resultSize < sourceSize
    }
}
