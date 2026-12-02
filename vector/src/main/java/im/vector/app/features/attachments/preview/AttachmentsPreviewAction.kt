/*
 * Copyright 2020-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.attachments.preview

import android.net.Uri
import im.vector.app.core.platform.VectorViewModelAction
import org.matrix.android.sdk.api.session.content.ContentAttachmentData

sealed class AttachmentsPreviewAction : VectorViewModelAction {
    object RemoveCurrentAttachment : AttachmentsPreviewAction()
    object RestoreOriginalAttachment : AttachmentsPreviewAction()
    data class SetRasterize(val rasterize: Boolean) : AttachmentsPreviewAction()
    data class SetCompression(val settings: CompressionSettings) : AttachmentsPreviewAction()
    data class SetKeepOriginalSize(val keep: Boolean) : AttachmentsPreviewAction()
    data class SetKeepOriginalSizeForAll(val keep: Boolean) : AttachmentsPreviewAction()
    data class ApplyCompressionDefault(val profiles: Map<String, CompressionProfile>) : AttachmentsPreviewAction()
    data class SetSendAsSpoiler(val sendAsSpoiler: Boolean) : AttachmentsPreviewAction()
    data class SetCaption(val caption: String) : AttachmentsPreviewAction()
    data class SetSharesOneCaption(val shared: Boolean) : AttachmentsPreviewAction()
    data class MoveAttachment(val fromIndex: Int, val toIndex: Int) : AttachmentsPreviewAction()
    data class SetCurrentAttachment(val index: Int) : AttachmentsPreviewAction()
    data class UpdateCurrentAttachment(
            val newUri: Uri,
            val width: Long? = null,
            val height: Long? = null,
            val size: Long? = null,
            val mimeType: String? = null,
            val duration: Long? = null,
            val editRecord: EditRecord? = null,
            /** Set when the new content is a different kind of media altogether, not an edit of the old. */
            val replacementProfile: CompressionProfile? = null,
            val replacementType: ContentAttachmentData.Type? = null,
    ) : AttachmentsPreviewAction()
}
