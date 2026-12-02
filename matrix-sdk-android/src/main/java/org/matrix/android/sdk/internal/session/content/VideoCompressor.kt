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
import android.media.MediaMetadataRetriever
import android.net.Uri
import im.vector.lib.mediatranscode.MediaSourceInfo
import im.vector.lib.mediatranscode.VideoEditExporter
import im.vector.lib.mediatranscode.VideoEditProgressListener
import im.vector.lib.mediatranscode.VideoEditSpec
import kotlinx.coroutines.coroutineScope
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
     * @param targetBitrate an explicit bitrate chosen by the sender, or null for [TARGET_BITRATE].
     */
    suspend fun compress(
            sourceUri: Uri,
            sourceSize: Long,
            targetWidth: Int? = null,
            targetHeight: Int? = null,
            targetBitrate: Int? = null,
            shortSide: Int? = null,
            frameRate: Int? = null,
            progressListener: ProgressListener?,
    ): VideoCompressionResult = coroutineScope {
        if (!VideoEditExporter.isSupported()) {
            return@coroutineScope VideoCompressionResult.CompressionNotNeeded
        }
        // An explicit request is always honoured; only the automatic pass may decide to skip.
        val chosenBySender = targetWidth != null || targetHeight != null || targetBitrate != null || shortSide != null || frameRate != null
        if (!chosenBySender && skipsTranscode(sourceUri, sourceSize)) {
            Timber.d("Compressing: source already within targets, skipping transcode")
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
        var bitrate = VideoUploadBitrate.forUpload(sourceRate, source.frameRate, targetBitrate, frameRate)
        for (attempt in 1..2) {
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
            val encodedRate = MediaSourceInfo.probe(context, Uri.fromFile(destinationFile), measureVideoBitrate = true)?.videoBitrate
            if (!output.audioDropped && encodedRate != null && encodedRate <= sourceRate) break
            deleteFile(destinationFile)
            if (output.audioDropped || encodedRate == null || attempt == 2) {
                return@coroutineScope VideoCompressionResult.CompressionNotNeeded
            }
            // Hardware rate control can overshoot, particularly on short clips.
            bitrate = (bitrate * (sourceRate.toDouble() / encodedRate) * 0.9).toInt().coerceAtLeast(1)
        }

        val exactSize = targetWidth != null || targetHeight != null
        if (!isWorthSending(sourceSize, destinationFile.length(), exactSize, chosenBySender)) {
            Timber.d("Compressing: result ${destinationFile.length()} vs source $sourceSize saves too little, keeping original")
            deleteFile(destinationFile)
            return@coroutineScope VideoCompressionResult.CompressionNotNeeded
        }
        VideoCompressionResult.Success(destinationFile)
    }

    /**
     * Roughly what [compress] would produce, without transcoding: the encoder holds close to its
     * target bitrate, so bitrate times duration is a fair guess. Follows the same skip rules.
     */
    fun estimateSize(
            sourceUri: Uri,
            sourceSize: Long,
            targetWidth: Int? = null,
            targetHeight: Int? = null,
            targetBitrate: Int? = null,
            shortSide: Int? = null,
            frameRate: Int? = null,
    ): Long {
        if (!VideoEditExporter.isSupported()) return sourceSize
        val chosenBySender = targetWidth != null || targetHeight != null || targetBitrate != null || shortSide != null || frameRate != null
        if (!chosenBySender && skipsTranscode(sourceUri, sourceSize)) return sourceSize
        val source = MediaSourceInfo.probe(context, sourceUri, measureVideoBitrate = true)
        val sourceRate = source?.bitrateCeiling
        if (source == null || sourceRate == null || source.durationUs <= 0) return sourceSize
        val audioBitrate = if (source.audioMime != null) source.audioBitrate ?: VideoUploadBitrate.ESTIMATED_AUDIO_BITRATE else 0
        val estimate = VideoUploadBitrate.estimatedBytes(
                VideoUploadBitrate.forUpload(sourceRate, source.frameRate, targetBitrate, frameRate), audioBitrate, source.durationUs
        )
        val exactSize = targetWidth != null || targetHeight != null
        return if (isWorthSending(sourceSize, estimate, exactSize, chosenBySender)) estimate else sourceSize
    }

    // The container bitrate includes audio, so it is only a looser ceiling when samples can't be measured.
    private val MediaSourceInfo.bitrateCeiling: Int?
        get() = videoBitrate ?: bitrate.takeIf { it > 0 }

    // Encoders undershoot their bitrate on simple content, which metadata can't predict; small
    // files are cheap enough to transcode and judge by the actual result.
    private fun skipsTranscode(sourceUri: Uri, sourceSize: Long): Boolean =
            sourceSize !in 1..TRIAL_TRANSCODE_BYTES && isAlreadyWithinTargets(sourceUri)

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

    private fun isAlreadyWithinTargets(sourceUri: Uri): Boolean {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, sourceUri)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return false
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return false
            val shortestSide = minOf(width, height)
            val bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: return false
            shortestSide <= TARGET_SHORTEST_SIDE && bitrate <= TARGET_BITRATE
        } catch (t: Throwable) {
            false
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun deleteFile(file: File) {
        runCatching { file.delete() }
    }

    companion object {
        private const val TARGET_SHORTEST_SIDE = 720
        private const val TARGET_BITRATE = VideoUploadBitrate.DEFAULT_VIDEO_BITRATE
        private const val TRIAL_TRANSCODE_BYTES = 8L * 1024 * 1024
        private const val MIN_SAVINGS_PERCENT = 20

        // An exact size is sent whatever it weighs. Limits from a compression profile apply to every
        // video, so they must at least shrink it; the automatic pass must shrink it by enough.
        internal fun isWorthSending(sourceSize: Long, resultSize: Long, exactSize: Boolean, chosenBySender: Boolean): Boolean = when {
            exactSize || sourceSize <= 0 -> true
            chosenBySender -> resultSize < sourceSize
            else -> savesEnough(sourceSize, resultSize)
        }

        // Small files are transcoded unconditionally, so they must earn the quality loss.
        internal fun savesEnough(sourceSize: Long, resultSize: Long): Boolean =
                if (sourceSize <= TRIAL_TRANSCODE_BYTES) {
                    resultSize * 100 <= sourceSize * (100 - MIN_SAVINGS_PERCENT)
                } else {
                    resultSize < sourceSize
                }
    }
}
