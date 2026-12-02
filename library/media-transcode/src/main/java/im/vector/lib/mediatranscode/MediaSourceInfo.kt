/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.lib.mediatranscode

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import androidx.annotation.RequiresApi
import timber.log.Timber
import java.io.File
import java.nio.ByteBuffer

data class MediaSourceInfo(
        val videoMime: String,
        val width: Int,
        val height: Int,
        val rotationDegrees: Int,
        val durationUs: Long,
        val audioMime: String?,
        val bitrate: Int,
        val frameRate: Float,
        val audioBitrate: Int? = null,
        val videoBitrate: Int? = null,
) {
    /** Dimensions as displayed, i.e. with the orientation hint applied. */
    val displayWidth: Int get() = if (rotationDegrees % 180 == 90) height else width
    val displayHeight: Int get() = if (rotationDegrees % 180 == 90) width else height

    companion object {

        @RequiresApi(16)
        fun probe(context: Context, uri: Uri, measureVideoBitrate: Boolean = false): MediaSourceInfo? {
            // Measuring walks the samples, and the same file is asked about several times over.
            val key = if (measureVideoBitrate) cacheKey(context, uri) else null
            key?.let(measured::get)?.let { return it }
            return probeUncached(context, uri, measureVideoBitrate)?.also { if (key != null) measured.put(key, it) }
        }

        private val measured = LruCache<String, MediaSourceInfo>(8)

        private fun cacheKey(context: Context, uri: Uri): String? {
            val version = try {
                if (uri.scheme == "file") {
                    uri.path?.let(::File)?.takeIf { it.length() > 0 }?.let { "${it.length()}:${it.lastModified()}" }
                } else {
                    context.contentResolver.openAssetFileDescriptor(uri, "r")?.let { descriptor ->
                        try {
                            descriptor.length.takeIf { it > 0 }?.toString()
                        } finally {
                            descriptor.close()
                        }
                    }
                }
            } catch (e: Exception) {
                null
            } ?: return null
            return "$uri|$version"
        }

        @RequiresApi(16)
        private fun probeUncached(context: Context, uri: Uri, measureVideoBitrate: Boolean): MediaSourceInfo? {
            val extractor = MediaExtractor()
            return try {
                extractor.setDataSource(context, uri, null)
                val videoTrack = extractor.firstTrackOf("video/") ?: return null
                val videoFormat = extractor.getTrackFormat(videoTrack)
                val audioFormat = extractor.firstTrackOf("audio/")?.let(extractor::getTrackFormat)
                val metadata = readMetadata(context, uri)
                val durationUs = videoFormat.getLongOrNull(MediaFormat.KEY_DURATION)?.takeIf { it > 0 } ?: metadata.durationUs
                val rates = if (measureVideoBitrate) measureRates(extractor, videoTrack, videoFormat, durationUs) else null
                MediaSourceInfo(
                        videoMime = videoFormat.getString(MediaFormat.KEY_MIME) ?: return null,
                        width = videoFormat.getIntOrNull(MediaFormat.KEY_WIDTH) ?: return null,
                        height = videoFormat.getIntOrNull(MediaFormat.KEY_HEIGHT) ?: return null,
                        rotationDegrees = metadata.rotationDegrees,
                        durationUs = durationUs,
                        videoBitrate = rates?.bitrate,
                        audioMime = audioFormat?.getString(MediaFormat.KEY_MIME),
                        audioBitrate = audioFormat?.getIntOrNull(MediaFormat.KEY_BIT_RATE)?.takeIf { it > 0 },
                        bitrate = metadata.bitrate,
                        frameRate = rates?.fps ?: videoFormat.getIntOrNull(MediaFormat.KEY_FRAME_RATE)?.takeIf { it > 0 }?.toFloat()
                                ?: runCatching { videoFormat.getFloat(MediaFormat.KEY_FRAME_RATE) }.getOrNull()?.takeIf { it > 0 }
                                ?: DEFAULT_FRAME_RATE,
                )
            } catch (e: Exception) {
                Timber.w(e, "VideoEdit: failed to probe $uri")
                null
            } finally {
                runCatching { extractor.release() }
            }
        }

        private data class TrackRates(val bitrate: Int, val fps: Float)

        @RequiresApi(16)
        private fun measureRates(extractor: MediaExtractor, track: Int, format: MediaFormat, durationUs: Long): TrackRates? {
            if (durationUs <= 0) return null
            // A sample larger than the buffer throws; that must not lose the rest of the probe.
            return try {
                extractor.selectTrack(track)
                val buffer = if (Build.VERSION.SDK_INT < 28) {
                    val capacity = format.getIntOrNull(MediaFormat.KEY_MAX_INPUT_SIZE)?.takeIf { it > 0 } ?: 2 * 1024 * 1024
                    if (capacity > 32 * 1024 * 1024) return null
                    ByteBuffer.allocateDirect(capacity)
                } else null
                var samples = 0L
                var bytes = 0L
                var firstUs = Long.MAX_VALUE
                var lastUs = Long.MIN_VALUE
                var windowed = false
                while (extractor.sampleTrackIndex == track) {
                    // Before API 28 a sample's size is only known by reading it, so a long video is
                    // judged by its opening stretch rather than read from end to end.
                    if (buffer != null && bytes >= MAX_MEASURED_BYTES) {
                        windowed = true
                        break
                    }
                    val size = if (Build.VERSION.SDK_INT >= 28) extractor.sampleSize else extractor.readSampleData(buffer!!, 0).toLong()
                    if (size < 0) return null
                    val timeUs = extractor.sampleTime
                    firstUs = minOf(firstUs, timeUs)
                    lastUs = maxOf(lastUs, timeUs)
                    samples++
                    bytes += size
                    if (!extractor.advance()) break
                }
                when {
                    bytes <= 0 -> null
                    !windowed -> TrackRates((bytes * 8_000_000.0 / durationUs).toInt().coerceAtLeast(1), samples * 1_000_000f / durationUs)
                    samples < 2 || lastUs <= firstUs -> null
                    // The last sample's own duration is unknown, so the span covers one sample fewer.
                    else -> {
                        val spanUs = (lastUs - firstUs).toDouble()
                        TrackRates((bytes * (samples - 1.0) / samples * 8_000_000 / spanUs).toInt().coerceAtLeast(1), ((samples - 1) * 1_000_000 / spanUs).toFloat())
                    }
                }
            } catch (e: RuntimeException) {
                Timber.w(e, "VideoEdit: could not measure the video bitrate")
                null
            }
        }

        private data class Metadata(val rotationDegrees: Int, val bitrate: Int, val durationUs: Long)

        /** Rotation and bitrate are not exposed by MediaExtractor, and KEY_DURATION can be absent. */
        private fun readMetadata(context: Context, uri: Uri): Metadata {
            val retriever = MediaMetadataRetriever()
            return try {
                retriever.setDataSource(context, uri)
                Metadata(
                        rotationDegrees = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0,
                        bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0,
                        durationUs = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000,
                )
            } catch (e: Exception) {
                Metadata(0, 0, 0)
            } finally {
                runCatching { retriever.release() }
            }
        }

        private const val DEFAULT_FRAME_RATE = 30f
        private const val MAX_MEASURED_BYTES = 24L * 1024 * 1024
    }
}
