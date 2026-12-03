/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.url

import im.vector.app.features.home.room.detail.timeline.TimelineEventController
import im.vector.app.features.home.room.detail.timeline.style.TimelineMessageLayout
import im.vector.app.features.media.ImageContentRenderer
import org.matrix.android.sdk.api.debug.DebugLog

/**
 * Subscribes a timeline item's [PreviewUrlView] to the [PreviewUrlRetriever] for the bound event.
 * One instance per Epoxy model: bind from `bind`, release from `unbind`.
 */
class PreviewUrlViewUpdater : PreviewUrlRetriever.PreviewUrlRetrieverListener {
    private var previewUrlView: PreviewUrlView? = null
    private var imageContentRenderer: ImageContentRenderer? = null
    private var retriever: PreviewUrlRetriever? = null
    private var stableId: String? = null

    fun bind(
            view: PreviewUrlView,
            retriever: PreviewUrlRetriever?,
            callback: TimelineEventController.PreviewUrlCallback?,
            imageContentRenderer: ImageContentRenderer?,
            stableId: String,
            messageLayout: TimelineMessageLayout,
    ) {
        view.boundUpdater?.takeIf { it !== this }?.unbind()
        view.boundUpdater = this
        previewUrlView = view
        this.imageContentRenderer = imageContentRenderer
        this.retriever = retriever
        this.stableId = stableId
        view.delegate = callback
        view.boundStableId = stableId
        view.renderMessageLayout(messageLayout)
        DebugLog.i {
            "PREVIEWDBG bind key=$stableId updater=${System.identityHashCode(this)} view=${System.identityHashCode(view)} " +
                    "retriever=${retriever != null} renderer=${imageContentRenderer != null}"
        }
        if (retriever == null) {
            view.hide()
        } else {
            retriever.addListener(stableId, this)
        }
    }

    fun unbind() {
        stableId?.let { retriever?.removeListener(it, this) }
        previewUrlView?.takeIf { it.boundUpdater === this }?.boundUpdater = null
        previewUrlView = null
        imageContentRenderer = null
        retriever = null
        stableId = null
    }

    override fun onStateUpdated(state: PreviewUrlUiState) {
        val view = previewUrlView
        DebugLog.i {
            "PREVIEWDBG update key=$stableId updater=${System.identityHashCode(this)} view=${view?.let { System.identityHashCode(it) }} " +
                    "viewKey=${view?.boundStableId} state=${state.javaClass.simpleName}"
        }
        view ?: return
        // Never let a late preview land on a view now hosting another message.
        if (view.boundStableId != stableId) {
            unbind()
            return
        }
        val safeImageContentRenderer = imageContentRenderer
        if (safeImageContentRenderer == null) {
            view.hide()
            return
        }
        view.render(state, safeImageContentRenderer)
    }
}
