/*
 * Copyright 2021-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.image

import im.vector.app.core.extensions.getVectorLastMessageContent
import im.vector.app.core.files.allowsLocalMediaUrl
import im.vector.app.core.files.isLocalMediaUri
import im.vector.app.features.home.room.detail.timeline.helper.timelineStableId
import im.vector.app.features.media.ImageContentRenderer
import im.vector.app.features.media.galleryPageId
import org.matrix.android.sdk.api.session.crypto.attachments.toElementToDecrypt
import org.matrix.android.sdk.api.session.room.model.message.MessageGalleryContent
import org.matrix.android.sdk.api.session.room.model.message.MessageImageInfoContent
import org.matrix.android.sdk.api.session.room.model.message.MessageVideoContent
import org.matrix.android.sdk.api.session.room.model.message.MessageWithAttachmentContent
import org.matrix.android.sdk.api.session.room.model.message.getFileName
import org.matrix.android.sdk.api.session.room.model.message.getFileUrl
import org.matrix.android.sdk.api.session.room.model.message.getThumbnailUrl
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent

/**
 * The thumbnail render data for a media event's preview (reply composer, long-press sheet, …).
 * For an MSC4274 gallery, [galleryItemIndex] targets one item; when null the first visual
 * item stands in for the whole gallery.
 */
fun TimelineEvent.buildImageContentRendererData(
        maxWidth: Int,
        maxHeight: Int,
        galleryItemIndex: Int? = null,
): ImageContentRenderer.Data? {
    // The media as it stands now: an edit may have replaced it, or given a text message media.
    val content = getVectorLastMessageContent()
    if (content is MessageGalleryContent) {
        val items = content.galleryItems()
        val index = galleryItemIndex
                ?: items.indexOfFirst { it is MessageImageInfoContent || it is MessageVideoContent }.takeIf { it >= 0 }
                ?: return null
        val stableId = galleryPageId(timelineStableId(), index)
        return when (val item = items.getOrNull(index)) {
            is MessageVideoContent -> videoThumbnailRendererData(item, stableId, maxWidth, maxHeight)
            is MessageImageInfoContent -> imageRendererData(item, stableId, maxWidth, maxHeight)
            else -> null
        }
    }
    return when (content) {
        is MessageVideoContent -> videoThumbnailRendererData(content, timelineStableId(), maxWidth, maxHeight)
        // Covers stickers too, which are image content without a msgtype.
        is MessageImageInfoContent -> imageRendererData(content, timelineStableId(), maxWidth, maxHeight)
        else -> null
    }
}

private fun <T> TimelineEvent.imageRendererData(
        content: T,
        stableId: String,
        maxWidth: Int,
        maxHeight: Int,
): ImageContentRenderer.Data where T : MessageImageInfoContent, T : MessageWithAttachmentContent {
    return ImageContentRenderer.Data(
            eventId = eventId,
            stableId = stableId,
            filename = content.getFileName(),
            mimeType = content.mimeType,
            url = content.getFileUrl(),
            elementToDecrypt = content.encryptedFileInfo?.toElementToDecrypt(),
            height = content.info?.height,
            maxHeight = maxHeight,
            width = content.info?.width,
            maxWidth = maxWidth,
            allowNonMxcUrls = root.sendState.allowsLocalMediaUrl(content.getFileUrl()),
            localPreviewFps = content.info?.localPreviewFps.takeIf { root.sendState.isSending() },
            blurHash = content.info?.blurHash,
    )
}

private fun TimelineEvent.videoThumbnailRendererData(
        content: MessageVideoContent,
        stableId: String,
        maxWidth: Int,
        maxHeight: Int,
): ImageContentRenderer.Data {
    val videoInfo = content.videoInfo
    val thumbnailUrl = videoInfo?.getThumbnailUrl()
    val allowNonMxcUrls = root.sendState.allowsLocalMediaUrl(thumbnailUrl)
    return ImageContentRenderer.Data(
            eventId = eventId,
            stableId = stableId,
            filename = content.getFileName(),
            // Until it uploads, the thumbnail is the local video itself, drawn from its first frame.
            mimeType = if (allowNonMxcUrls && thumbnailUrl.isLocalMediaUri()) content.mimeType else videoInfo?.thumbnailInfo?.mimeType,
            url = thumbnailUrl,
            elementToDecrypt = videoInfo?.thumbnailFile?.toElementToDecrypt(),
            // ThumbnailInfo's w/h default to 0 when absent, so they need the guard before
            // they can stand in for the video's own (unrotated) dimensions.
            height = videoInfo?.thumbnailInfo?.height?.takeIf { it > 0 } ?: videoInfo?.height,
            maxHeight = maxHeight,
            width = videoInfo?.thumbnailInfo?.width?.takeIf { it > 0 } ?: videoInfo?.width,
            maxWidth = maxWidth,
            allowNonMxcUrls = allowNonMxcUrls,
            blurHash = videoInfo?.blurHash,
    )
}
