/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.content

import org.matrix.android.sdk.api.session.content.ContentAttachmentData
import org.matrix.android.sdk.api.session.content.UploadCompressionMedia
import org.matrix.android.sdk.api.settings.LightweightSettingsStorage
import java.io.File

/**
 * The sender's minimum size to compress, which their own choices for this upload override.
 * [imageFile] is an image's bytes: its format decides which setting applies. Videos go by their declared size.
 */
internal suspend fun LightweightSettingsStorage.isBelowCompressionThreshold(
        attachment: ContentAttachmentData,
        imageFile: (suspend () -> File)? = null,
): Boolean {
    if (attachment.compressionExplicit) return false
    val declaredSize = attachment.size.takeIf { it > 0 }
    val (kind, size) = when (attachment.type) {
        ContentAttachmentData.Type.VIDEO -> UploadCompressionMedia.VIDEO to (declaredSize ?: return false)
        ContentAttachmentData.Type.IMAGE -> {
            val file = imageFile?.invoke() ?: return false
            val format = sniffImageFormat(file)
            // Converted whatever its size: too few clients can show it.
            if (format == ImageSourceFormat.JXL) return false
            val kind = if (format.isAnimated() == true) UploadCompressionMedia.ANIMATION else UploadCompressionMedia.PHOTO
            kind to (declaredSize ?: file.length())
        }
        else -> return false
    }
    return size < compressionMinimumBytes(kind)
}
