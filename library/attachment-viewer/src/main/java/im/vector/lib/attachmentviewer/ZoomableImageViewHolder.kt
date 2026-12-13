/*
 * Copyright 2020-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.lib.attachmentviewer

import android.view.View
import im.vector.lib.attachmentviewer.databinding.ItemImageAttachmentBinding

class ZoomableImageViewHolder constructor(itemView: View) :
        BaseViewHolder(itemView) {

    val views = ItemImageAttachmentBinding.bind(itemView)

    init {
        views.touchImageView.setMaximumScale(6f)
    }

    internal val target = DefaultImageLoaderTarget.ZoomableImageTarget(this, views.touchImageView)

    override fun bind(attachmentInfo: AttachmentInfo) {
        super.bind(attachmentInfo)
        // Drop any prior pinch zoom so re-entering this page lands at 1x like the user expects.
        views.touchImageView.setScale(1f, false)
    }

    override fun onRecycled() {
        super.onRecycled()
        views.touchImageView.setImageDrawable(null)
        views.touchImageView.setScale(1f, false)
    }
}
