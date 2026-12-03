/*
 * Copyright 2020-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.media

import im.vector.app.core.date.VectorDateFormatter
import im.vector.app.core.resources.StringProvider
import im.vector.lib.attachmentviewer.AttachmentInfo
import kotlinx.coroutines.CoroutineScope
import org.matrix.android.sdk.api.extensions.tryOrNull
import org.matrix.android.sdk.api.session.file.FileService
import org.matrix.android.sdk.api.session.room.Room
import org.matrix.android.sdk.api.session.room.getTimelineEvent
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import org.matrix.android.sdk.api.util.MimeTypes
import java.io.File

class DataAttachmentRoomProvider(
        attachments: List<AttachmentData>,
        private val room: Room?,
        imageContentRenderer: ImageContentRenderer,
        dateFormatter: VectorDateFormatter,
        fileService: FileService,
        coroutineScope: CoroutineScope,
        stringProvider: StringProvider
) : BaseAttachmentProvider<AttachmentData>(
        attachments = attachments,
        imageContentRenderer = imageContentRenderer,
        fileService = fileService,
        coroutineScope = coroutineScope,
        dateFormatter = dateFormatter,
        stringProvider = stringProvider
) {

    // On the stable id, as RoomEventsAttachmentProvider keys its pages: a provider swap must not re-create an own message's page.
    override fun getAttachmentIdAt(position: Int): String = when (val item = getItem(position)) {
        is ImageContentRenderer.Data -> stablePageId(item.stableId, item.galleryIndex)
        is VideoContentRenderer.Data -> stablePageId(item.thumbnailMediaData.stableId, item.galleryIndex)
        else -> item.eventId
    }

    // A gallery tile's stable id already carries its page suffix; anything else is the event's.
    private fun stablePageId(stableId: String, galleryIndex: Int?): String =
            galleryPageId(galleryIndex?.let { stableId.removeSuffix("#$it") } ?: stableId, galleryIndex)

    override fun getAttachmentInfoAt(position: Int): AttachmentInfo {
        return getItem(position).let {
            // Same ids as RoomEventsAttachmentProvider: a provider swap keeps in-flight loads
            // routable to the page they were started for.
            when (it) {
                is ImageContentRenderer.Data -> {
                    val uid = galleryPageId(it.eventId, it.galleryIndex)
                    if (it.mimeType == MimeTypes.Gif || it.mimeType == MimeTypes.Webp || it.mimeType == MimeTypes.Jxl) {
                        AttachmentInfo.AnimatedImage(
                                uid = uid,
                                url = it.url ?: "",
                                data = it
                        )
                    } else {
                        AttachmentInfo.Image(
                                uid = uid,
                                url = it.url ?: "",
                                data = it
                        )
                    }
                }
                is VideoContentRenderer.Data -> {
                    val uid = galleryPageId(it.eventId, it.galleryIndex)
                    AttachmentInfo.Video(
                            uid = uid,
                            url = it.url ?: "",
                            data = it,
                            resourceKey = it.viewerResourceKey(),
                            thumbnail = AttachmentInfo.Image(
                                    uid = uid,
                                    url = it.thumbnailMediaData.url ?: "",
                                    data = it.thumbnailMediaData
                            )
                    )
                }
                else -> throw IllegalArgumentException()
            }
        }
    }

    override fun getTimelineEventAtPosition(position: Int): TimelineEvent? {
        val item = getItem(position)
        return room?.getTimelineEvent(item.eventId)
    }

    /** An uploads listing comes from /messages, so its events are usually not in the local store. */
    override fun senderInfoAt(position: Int): String {
        return super.senderInfoAt(position).ifEmpty {
            val item = getItem(position)
            item.senderName?.let { senderInfo(it, item.timestampMs) } ?: ""
        }
    }

    override suspend fun getFileForSharing(position: Int): File? {
        val item = getItem(position)
        (item as? ImageContentRenderer.Data)?.preservedFile?.let { return it }
        return tryOrNull {
            fileService.downloadFile(
                    fileName = item.filename,
                    mimeType = item.mimeType,
                    url = item.url,
                    elementToDecrypt = item.elementToDecrypt
            )
        }
    }
}
