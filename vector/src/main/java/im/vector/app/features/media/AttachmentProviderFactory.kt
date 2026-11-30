/*
 * Copyright 2020-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.media

import im.vector.app.core.date.VectorDateFormatter
import im.vector.app.core.resources.StringProvider
import im.vector.app.features.redaction.preservation.PreservedAttachmentResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.room.Room
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import javax.inject.Inject

class AttachmentProviderFactory @Inject constructor(
        private val imageContentRenderer: ImageContentRenderer,
        private val vectorDateFormatter: VectorDateFormatter,
        private val stringProvider: StringProvider,
        private val session: Session,
        private val preservedAttachmentResolver: PreservedAttachmentResolver,
) {

    suspend fun loadRoomAttachmentEvents(room: Room?, roomId: String? = room?.roomId): List<TimelineEvent> = withContext(Dispatchers.IO) {
        val live = room?.timelineService()?.getAttachmentMessages().orEmpty()
        val preserved = roomId?.let { preservedAttachmentResolver.attachments(it) }.orEmpty()
        if (preserved.isEmpty()) live else (live + preserved).sortedBy { it.root.originServerTs ?: 0L }
    }

    fun createProvider(
            attachments: List<TimelineEvent>,
            coroutineScope: CoroutineScope
    ): RoomEventsAttachmentProvider {
        return RoomEventsAttachmentProvider(
                attachments = attachments.filter(preservedAttachmentResolver::isVisibleInViewer),
                imageContentRenderer = imageContentRenderer,
                dateFormatter = vectorDateFormatter,
                fileService = session.fileService(),
                coroutineScope = coroutineScope,
                stringProvider = stringProvider,
                preservedFileResolver = preservedAttachmentResolver::fileFor,
        )
    }

    fun createProvider(
            attachments: List<AttachmentData>,
            room: Room?,
            coroutineScope: CoroutineScope
    ): DataAttachmentRoomProvider {
        return DataAttachmentRoomProvider(
                attachments = attachments,
                room = room,
                imageContentRenderer = imageContentRenderer,
                dateFormatter = vectorDateFormatter,
                fileService = session.fileService(),
                coroutineScope = coroutineScope,
                stringProvider = stringProvider
        )
    }
}
