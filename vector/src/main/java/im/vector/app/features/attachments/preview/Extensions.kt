/*
 * Copyright 2020-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.attachments.preview

import android.content.Context
import im.vector.lib.animatedimage.AnimatedImageFormat
import im.vector.lib.animatedimage.AnimatedImageReader
import im.vector.lib.mediatranscode.AudioEditExporter
import im.vector.lib.mediatranscode.VideoEditExporter
import org.matrix.android.sdk.api.session.content.ContentAttachmentData
import org.matrix.android.sdk.api.session.content.queryUriAndroid
import org.matrix.android.sdk.api.util.MimeTypes
import org.matrix.android.sdk.api.util.MimeTypes.isMimeTypeImage
import org.matrix.android.sdk.api.util.MimeTypes.isMimeTypeVideo
import java.io.File
import java.io.IOException

/** Exclude GIFs and SVGs because pixel editing would discard animation or vector data. */
fun ContentAttachmentData.isImageEditable(): Boolean {
    return type == ContentAttachmentData.Type.IMAGE &&
            getSafeMimeType()?.isMimeTypeImage() == true &&
            getSafeMimeType() != MimeTypes.Gif &&
            getSafeMimeType() != MimeTypes.Svg
}

/** Video editing needs MediaMuxer, so it is unavailable below API 18 — see [VideoEditExporter]. */
fun ContentAttachmentData.isVideoEditable(): Boolean {
    return type == ContentAttachmentData.Type.VIDEO &&
            getSafeMimeType()?.isMimeTypeVideo() == true &&
            VideoEditExporter.isSupported()
}

/** Audio editing writes an mp4 with MediaMuxer, so it is unavailable below API 18. */
fun ContentAttachmentData.isAudioEditable(): Boolean {
    return isAudioPreview() && AudioEditExporter.isSupported()
}

fun ContentAttachmentData.isAudioPreview(): Boolean =
        type == ContentAttachmentData.Type.AUDIO || type == ContentAttachmentData.Type.VOICE_MESSAGE

/**
 * Animated images go through the video editor rather than the still one, which would flatten them
 * to a single frame. Which form a `image/webp` or `image/png` really is only shows in the bytes, so
 * this reads the header rather than trusting the mime type.
 */
fun ContentAttachmentData.animatedImageFormat(context: Context): AnimatedImageFormat? {
    if (type != ContentAttachmentData.Type.IMAGE) return null
    return runCatching {
        context.contentResolver.openInputStream(queryUriAndroid)?.use { AnimatedImageFormat.detect(it) }
    }.getOrNull()
}

fun ContentAttachmentData.isEditable(animated: Boolean): Boolean =
        animated || isImageEditable() || isVideoEditable() || isAudioEditable()

/** Only offer compression for formats handled by the SDK compressors. */
fun ContentAttachmentData.isCompressible(): Boolean =
        (type == ContentAttachmentData.Type.IMAGE && getSafeMimeType() != MimeTypes.Svg) ||
                type == ContentAttachmentData.Type.VIDEO

internal fun ContentAttachmentData.animationRates(context: Context, format: AnimatedImageFormat): AnimatedImageReader.AnimationRates? {
    val uri = queryUriAndroid
    return try {
        if (uri.scheme == "file") return uri.path?.let { AnimatedImageReader.rates(File(it), format) }
        context.contentResolver.openInputStream(uri)?.use { input ->
            val file = File.createTempFile("animation-rate", null, context.cacheDir)
            try {
                file.outputStream().use { input.copyTo(it) }
                AnimatedImageReader.rates(file, format)
            } finally {
                file.delete()
            }
        }
    } catch (failure: IOException) {
        null
    } catch (failure: RuntimeException) {
        timber.log.Timber.w(failure, "Could not read animation timing")
        null
    }
}
