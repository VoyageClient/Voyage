/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.TransitionDrawable
import android.os.Parcelable
import android.os.SystemClock
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.annotation.VisibleForTesting
import androidx.annotation.VisibleForTesting.Companion.PRIVATE
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import androidx.core.graphics.scale
import androidx.core.view.updateLayoutParams
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Transformation
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.bumptech.glide.request.ErrorRequestCoordinator
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.CustomViewTarget
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.signature.ObjectKey
import dagger.hilt.android.qualifiers.ApplicationContext
import im.vector.app.R
import im.vector.app.core.di.ActiveSessionHolder
import im.vector.app.core.files.LocalFilesHelper
import im.vector.app.core.files.isLocalMediaUri
import im.vector.app.core.glide.AnimatedContentImageViewTarget
import im.vector.app.core.glide.GlideApp
import im.vector.app.core.glide.GlideRequest
import im.vector.app.core.glide.GlideRequests
import im.vector.app.core.glide.ImageContentRendererDataLoader
import im.vector.app.core.glide.RestartAnimationListener
import im.vector.app.core.glide.ViewerDownsample
import im.vector.app.core.ui.PerformanceMode
import im.vector.app.core.ui.model.Size
import im.vector.app.core.ui.views.RoundedCornerImageView
import im.vector.app.core.utils.DimensionConverter
import im.vector.app.features.home.room.detail.timeline.render.TimelineRenderingScope
import im.vector.app.features.home.room.detail.timeline.render.staticTimelineHost
import im.vector.app.features.imagepack.EmoteFrameCache
import im.vector.app.features.settings.VectorPreferences
import im.vector.app.features.themes.ThemeUtils
import kotlinx.parcelize.Parcelize
import org.matrix.android.sdk.api.debug.DebugLog
import org.matrix.android.sdk.api.extensions.tryOrNull
import org.matrix.android.sdk.api.session.content.ContentUrlResolver
import org.matrix.android.sdk.api.session.crypto.attachments.ElementToDecrypt
import org.matrix.android.sdk.api.session.crypto.attachments.toElementToDecrypt
import org.matrix.android.sdk.api.session.crypto.model.EncryptedFileInfo
import org.matrix.android.sdk.api.session.media.PreviewUrlData
import org.matrix.android.sdk.api.util.MimeTypes
import timber.log.Timber
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlin.math.min
import kotlin.math.roundToInt

interface AttachmentData : Parcelable {
    val eventId: String
    val filename: String
    val mimeType: String?
    val url: String?
    val elementToDecrypt: ElementToDecrypt?

    // If true will load non mxc url, be careful to set it only for attachments sent by you
    val allowNonMxcUrls: Boolean

    /** Who sent it and when, for the viewers whose events are not in the local timeline. */
    val senderName: String? get() = null
    val timestampMs: Long? get() = null
}

private const val URL_PREVIEW_IMAGE_MIN_FULL_WIDTH_PX = 600
private const val URL_PREVIEW_IMAGE_MIN_FULL_HEIGHT_PX = 315

class ImageContentRenderer @Inject constructor(
        @ApplicationContext private val context: Context,
        private val localFilesHelper: LocalFilesHelper,
        private val activeSessionHolder: ActiveSessionHolder,
        private val dimensionConverter: DimensionConverter,
        private val vectorPreferences: VectorPreferences,
        private val failedMediaTracker: FailedMediaTracker,
) {

    @Parcelize
    data class Data(
            override val eventId: String,
            override val filename: String,
            override val mimeType: String?,
            override val url: String?,
            override val elementToDecrypt: ElementToDecrypt?,
            val height: Int?,
            val maxHeight: Int,
            val width: Int?,
            val maxWidth: Int,
            // If true will load non mxc url, be careful to set it only for images sent by you
            override val allowNonMxcUrls: Boolean = false,
            // A copy kept locally because the message was redacted. Loaded directly: the mxc url it
            // came from is usually purged server-side by the time this renders, and Glide's url/uri
            // resolution only accepts mxc or content:// anyway.
            val preservedFile: File? = null,
            val blurHash: String? = null,
            // Survives the local-echo → remote-id swap (see MessageInformationData.stableId).
            val stableId: String = eventId,
            /** Which item of an MSC4274 gallery event this is, when it is one. */
            val galleryIndex: Int? = null,
            override val senderName: String? = null,
            override val timestampMs: Long? = null,
            val preservedVideo: File? = null,
            val localPreviewFps: Int? = null,
    ) : AttachmentData

    enum class Mode {
        FULL_SIZE,
        ANIMATED_THUMBNAIL,
        THUMBNAIL,
        STICKER
    }

    /**
     * For url preview.
     */
    fun render(previewUrlData: PreviewUrlData, imageView: ImageView, retainedThumbnail: Drawable? = null): Boolean {
        val host = imageView.timelineHost()
        val encryptedImage = previewUrlData.encryptedImage
        val imageUrl = if (host != null) previewUrlData.mxcUrl
                else activeSessionHolder.getActiveSession().contentUrlResolver().resolveFullSize(previewUrlData.mxcUrl)
        if (imageUrl == null && encryptedImage == null) return false
        val maxHeight = dimensionConverter.resources.getDimensionPixelSize(im.vector.lib.ui.styles.R.dimen.preview_url_view_image_max_height)
        val height = previewUrlData.imageHeight ?: URL_PREVIEW_IMAGE_MIN_FULL_HEIGHT_PX
        val width = previewUrlData.imageWidth ?: URL_PREVIEW_IMAGE_MIN_FULL_WIDTH_PX
        if (height < URL_PREVIEW_IMAGE_MIN_FULL_HEIGHT_PX || width < URL_PREVIEW_IMAGE_MIN_FULL_WIDTH_PX) {
            imageView.scaleType = ImageView.ScaleType.CENTER_INSIDE
        } else {
            imageView.scaleType = ImageView.ScaleType.CENTER_CROP
        }
        // The placeholder has no intrinsic size, so a wrapping view would measure to nothing and show
        // none of it. The declared box is what the picture ends up in anyway, override() decoding to it.
        val displayHeight = height.coerceAtMost(maxHeight)
        imageView.updateLayoutParams { this.height = displayHeight }
        val original = previewUrlData.toImageData(encryptedImage)
        val data = host?.resolveMedia(original, imageView) ?: original
        val pending = if (host != null) PendingRenders.startOn(imageView, data, Mode.FULL_SIZE) else null
        // Square: the card clips the image to its own top corners.
        val placeholder = placeholderFor(imageView, data, showGlyph = false, square = true)
        val request = if (host != null) {
            createGlideRequest(data, Mode.FULL_SIZE, imageView, Size(width, height), placeholder)
        } else if (encryptedImage == null) {
            GlideApp.with(imageView).load(imageUrl)
        } else {
            // MSC4095 preview thumbnails of an encrypted room are attachments of their own, so they go
            // through the decrypting loader rather than a plain url.
            createGlideRequest(data, Mode.FULL_SIZE, GlideApp.with(imageView), Size(width, height), placeholder)
        }
        request.override(width, displayHeight)
                .withWaitingState(retainedThumbnail ?: placeholder)
                .let { if (host != null || retainedThumbnail != null) it.transition(DrawableTransitionOptions().dontTransition()) else it }
                // The box is reserved before there is a picture for it; a preview whose image never
                // arrives must give it back rather than leave an empty fill in the card.
                .addListener(object : RequestListener<Drawable> {
                    override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                        imageView.visibility = View.GONE
                        pending?.let { PendingRenders.finish(it, "preview failed") }
                        return false
                    }

                    override fun onResourceReady(
                            resource: Drawable,
                            model: Any,
                            target: Target<Drawable>?,
                            dataSource: DataSource,
                            isFirstResource: Boolean,
                    ): Boolean {
                        pending?.let { PendingRenders.finish(it, "preview ready") }
                        return false
                    }
                })
                .into(imageView)
        return true
    }

    private fun PreviewUrlData.toImageData(encryptedImage: EncryptedFileInfo?) = Data(
            eventId = encryptedImage?.url ?: mxcUrl.orEmpty(),
            filename = title ?: url,
            mimeType = imageMimeType,
            url = encryptedImage?.url ?: mxcUrl,
            elementToDecrypt = encryptedImage?.toElementToDecrypt(),
            height = imageHeight,
            maxHeight = imageHeight ?: URL_PREVIEW_IMAGE_MIN_FULL_HEIGHT_PX,
            width = imageWidth,
            maxWidth = imageWidth ?: URL_PREVIEW_IMAGE_MIN_FULL_WIDTH_PX,
    )

    /**
     * For gallery.
     */
    fun render(data: Data, imageView: ImageView, size: Int, fromRetryTap: Boolean = false, animate: Boolean = true) {
        render(data, imageView, size, size, fromRetryTap, mode = gridMode(data.mimeType), animate = animate)
    }

    /**
     * Fixed-box variant for grid tiles (uploads grid, MSC4274 gallery tiles). Placeholders are drawn
     * square: a tile is flush with its neighbours, and the grid rounds the outer edge itself.
     */
    fun render(
            data: Data,
            imageView: ImageView,
            width: Int,
            height: Int,
            fromRetryTap: Boolean = false,
            // Not a plain THUMBNAIL: the homeserver can't scale formats it has no decoder for, such as JPEG XL.
            mode: Mode = previewMode(isSticker = false, mimeType = data.mimeType),
            animate: Boolean = true,
    ) {
        imageView.timelineHost()?.let { host ->
            val offline = host.resolveMedia(data, imageView)
            if (offline != data) {
                render(offline, imageView, width, height, fromRetryTap, mode, animate)
                return
            }
        }
        applyUploadPreview(data, imageView)
        // renderFailed leaves FIT_XY behind, which would stretch the picture a later load draws here.
        imageView.scaleType = ImageView.ScaleType.CENTER_CROP
        // Same keep-the-drawn-picture rule as render(data, mode, …).
        val last = imageView.lastRender()
        DebugLog.i { "MEDIADBG grid render decide event=${data.eventId} view=${viewId(imageView)} mode=$mode retryTap=$fromRetryTap " +
                        "caller=${MediaDebug.callers(3)} last=${last?.let { "(event=${it.data.eventId} completed=${it.completed} " +
                                "stale=${it.isStale} sameData=${it.data.rendersSameAs(data)})" }} " +
                        "drawable=${MediaDebug.drawable(imageView.drawable)} request=${MediaDebug.request(imageView)} " +
                        "trackerFailed=${failedMediaTracker.isFailed(data.url)} url=${data.url} dims=${data.width}x${data.height} " +
                        "previous=${last?.data?.width}x${last?.data?.height}" }
        val keepsRender = last != null && last.completed && !fromRetryTap && last.stableId == data.stableId && last.mode == mode &&
                last.data.rendersSameAs(data)
        if (keepsRender) {
            DebugLog.i { "MEDIADBG grid render kept: event=${data.eventId} view=${viewId(imageView)} url=${data.url}" }
            return
        }
        if (keepsPendingRender(last, data, mode, fromRetryTap)) {
            DebugLog.i { "MEDIADBG render already in flight, left alone: event=${data.eventId} view=${viewId(imageView)} url=${data.url}" }
            return
        }
        val uploadFrame = uploadFrame(imageView, last, data, mode, Size(width, height), fromRetryTap)

        // a11y
        imageView.contentDescription = data.filename

        val thisRender = last?.takeIf { !fromRetryTap && !it.failed && it.matches(data, mode) }
                ?: LastRender(data.stableId, data, mode, completed = false)
        thisRender.uploadFrame = uploadFrame
        val restartsWedgedRender = restartsWedgedRender(last, data, mode)
        imageView.setTag(R.id.image_renderer_last_render, thisRender)
        imageView.startRender()
        val retryingFailed = !fromRetryTap && failedMediaTracker.isFailed(data.url)
        imageView.setTag(R.id.image_renderer_retry) { render(data, imageView, width, height, fromRetryTap = true, mode = mode, animate = animate) }
        // Stamped like the main render, so a tap while a retry is in flight is swallowed rather
        // than opening the viewer on media that is not there yet.
        imageView.setTag(R.id.image_renderer_retrying, if (fromRetryTap) SystemClock.uptimeMillis() else null)
        if (fromRetryTap) showLoadingNow(imageView, data, showGlyph = true, square = true)
        val pending = PendingRenders.startOn(imageView, data, mode)
        val placeholder = uploadFrame ?: placeholderFor(imageView, data, showGlyph = true, square = true).also { it.setFailed(retryingFailed) }
        fun listener(isFallback: Boolean) = RenderListener(
                imageView, data, mode, pending, isFallback,
                showGlyph = true, square = true, pinSize = null, sizesToPicture = false,
        )
        createGlideRequest(
                data, mode, imageView, Size(width, height), placeholder,
                fallbackListener = listener(isFallback = true), placeholderIsPicture = uploadFrame != null,
        )
                .addListener(listener(isFallback = false))
                .placeholder(placeholder)
                .intoView(imageView, animate = animate && !imageView.freezesAnimation(), freshKey = freshKeyIf(restartsWedgedRender))
    }

    /**
     * Glide folds a request equivalent to the one already on the view into that one, keeping its
     * listener and dropping the new one — so a result is wanted whenever the view still shows the
     * same picture, whichever render() call started the load.
     */
    private inner class RenderListener(
            private val imageView: ImageView,
            private val data: Data,
            private val mode: Mode,
            private val pending: PendingRenders.Token,
            private val isFallback: Boolean,
            private val showGlyph: Boolean,
            private val square: Boolean,
            private val pinSize: Size?,
            private val sizesToPicture: Boolean,
    ) : RequestListener<Drawable> {

        override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
            val wanted = imageView.lastRender()?.matches(data, mode) == true
            // The top-level message is usually just "Failed to load resource"; the root causes
            // name the actual HTTP status or decoder that refused it.
            DebugLog.w { "MEDIADBG load failed event=${data.eventId} view=${viewId(imageView)} mode=$mode mime=${data.mimeType} " +
                            "fallback=$isFallback wanted=$wanted url=${data.url} model=${MediaDebug.model(model)} first=$isFirstResource " +
                            "target=${MediaDebug.target(target)} request=${MediaDebug.request(imageView)} " +
                            "uploading=${data.isUploading()} causes=${MediaDebug.failure(e)}" }
            if (!wanted) {
                PendingRenders.finish(pending, "superseded, failure ignored: ${e?.message}")
                return true
            }
            // A thumbnail the server could not make is not the end: the original is fetched next, and
            // its own listener has the final word.
            if (!isFallback && target.request is ErrorRequestCoordinator) {
                DebugLog.i { "MEDIADBG thumbnail failed, waiting on the full-size fallback event=${data.eventId} view=${viewId(imageView)}" }
                return true
            }
            imageView.lastRender()?.let {
                it.failed = true
                it.completed = false
            }
            e?.let { DebugLog.w(it) { "MEDIADBG load failure tree event=${data.eventId}" } }
            settle("failed: ${e?.message}")
            if (data.isUploading()) {
                renderStillUploading(imageView, data, e, showGlyph, square)
                return true
            }
            failedMediaTracker.onLoadFailed(data.url)
            imageView.lastRender()?.uploadFrame = null
            renderFailed(imageView, data, pinSize, showGlyph, square)
            return true
        }

        override fun onResourceReady(
                resource: Drawable,
                model: Any,
                target: Target<Drawable>?,
                dataSource: DataSource,
                isFirstResource: Boolean
        ): Boolean {
            val current = imageView.lastRender()?.takeIf { it.matches(data, mode) }
            DebugLog.i { "MEDIADBG load ready event=${data.eventId} view=${viewId(imageView)} mode=$mode fallback=$isFallback " +
                            "model=${MediaDebug.model(model)} source=$dataSource first=$isFirstResource " +
                            "wanted=${current != null} resource=${MediaDebug.drawable(resource)} " +
                            "target=${MediaDebug.target(target)} request=${MediaDebug.request(imageView)}" }
            if (current == null) {
                PendingRenders.finish(pending, "superseded, ready from $dataSource")
                return true
            }
            settle("ready from $dataSource")
            imageView.setTag(R.id.image_renderer_retrying, null)
            failedMediaTracker.onLoadSucceeded(data.url)
            current.completed = true
            current.failed = false
            current.uploadFrame = null
            // Real bounds at last — drop the holding square for the picture's own shape.
            if (sizesToPicture && !data.hasKnownDimensions()) {
                imageView.sizeToPicture(data, mode, resource)
            }
            return false
        }

        // The render that is waiting may be a later one than the render that started this load.
        private fun settle(outcome: String) {
            if (!pending.done) PendingRenders.finish(pending, outcome)
            PendingRenders.finishOn(imageView, outcome)
        }
    }

    // Tagged on the view so a rebind can tell "same message, new event id" (the local-echo → remote
    // swap) apart from a recycle onto a different message.
    /**
     * Whether a rebind should leave the request already in flight alone. Starting another would only
     * have Glide fold it back into the one it is already serving. A render old enough to be wedged is
     * restarted instead (see [LastRender.isStale]).
     */
    @VisibleForTesting(otherwise = PRIVATE)
    internal fun keepsPendingRender(last: LastRender?, data: Data, mode: Mode, fromRetryTap: Boolean): Boolean =
            last != null && !last.completed && !last.failed && !fromRetryTap && !last.isStale && last.matches(data, mode)

    // A fresh key prevents Glide from reusing a failed or stalled request.
    private fun restartsWedgedRender(last: LastRender?, data: Data, mode: Mode): Boolean =
            last != null && !last.completed && (last.failed || last.isStale) && last.matches(data, mode)

    private fun freshKeyIf(needed: Boolean): String? = if (needed) "retry-${SystemClock.uptimeMillis()}" else null

    internal data class LastRender(
            val stableId: String,
            val data: Data,
            val mode: Mode,
            var completed: Boolean,
            val startedAt: Long = SystemClock.uptimeMillis(),
            var failed: Boolean = false,
            var uploadFrame: Drawable? = null,
    ) {

        val isStale: Boolean get() = SystemClock.uptimeMillis() - startedAt > PENDING_RENDER_STALE_MS
    }

    private fun LastRender.matches(data: Data, mode: Mode): Boolean =
            stableId == data.stableId && this.mode == mode && this.data.rendersSameAs(data)

    private fun ImageView.lastRender() = getTag(R.id.image_renderer_last_render) as? LastRender

    @VisibleForTesting(otherwise = PRIVATE)
    internal fun uploadFrame(imageView: ImageView, last: LastRender?, data: Data, mode: Mode, size: Size, fromRetryTap: Boolean): Drawable? {
        if (fromRetryTap || last == null || last.stableId != data.stableId) return null
        // Kept through a failed load while uploading: the echo's local file may already be gone.
        last.uploadFrame?.let { return it }
        if (last.failed || !last.completed || !last.data.allowNonMxcUrls) return null
        var drawable = imageView.drawable ?: return null
        while (drawable is TransitionDrawable) drawable = drawable.getDrawable(drawable.numberOfLayers - 1)
        if (drawable is MediaPlaceholderDrawable) return null

        // Glide may recycle the old request's bitmap as soon as the replacement starts.
        val frame = runCatching {
            val stretched = imageView.scaleType == ImageView.ScaleType.FIT_XY
            val intrinsicWidth = (if (stretched) imageView.width else drawable.intrinsicWidth).takeIf { it > 0 } ?: size.width.coerceAtLeast(1)
            val intrinsicHeight = (if (stretched) imageView.height else drawable.intrinsicHeight).takeIf { it > 0 } ?: size.height.coerceAtLeast(1)
            val maxSide = maxOf(imageView.width, imageView.height, size.width, size.height).coerceAtLeast(1)
            val scale = min(1f, maxSide.toFloat() / maxOf(intrinsicWidth, intrinsicHeight))
            val width = (intrinsicWidth * scale).roundToInt().coerceAtLeast(1)
            val height = (intrinsicHeight * scale).roundToInt().coerceAtLeast(1)
            val source = (drawable as? BitmapDrawable)?.bitmap
            val bitmap = if (source != null) {
                // A hardware bitmap also needs a software copy before it can be drawn on a Canvas.
                val copy = checkNotNull(source.copy(Bitmap.Config.ARGB_8888, false))
                copy.scale(width, height).also { if (it !== copy) copy.recycle() }
            } else {
                val copy = createBitmap(width, height)
                val bounds = drawable.copyBounds()
                try {
                    drawable.setBounds(0, 0, width, height)
                    drawable.draw(Canvas(copy))
                } finally {
                    drawable.bounds = bounds
                }
                copy
            }
            bitmap.toDrawable(imageView.resources)
        }.onFailure { DebugLog.w(it) { "MEDIADBG upload handoff snapshot failed view=${viewId(imageView)}" } }.getOrNull()
        DebugLog.i { "MEDIADBG upload handoff view=${viewId(imageView)} mode=$mode frame=${MediaDebug.drawable(frame)} " +
                        "previous=${MediaDebug.drawable(imageView.drawable)} local=${last.data.isLocalContent}->${data.isLocalContent}" }
        return frame
    }

    private fun ImageView.startRender() {
        (getTag(R.id.image_renderer_failure_apply) as? Runnable)?.let {
            DebugLog.i { "MEDIADBG startRender cancels a pending failure verdict view=${viewId(this)} caller=${MediaDebug.callers(3)}" }
            removeCallbacks(it)
        }
        setTag(R.id.image_renderer_failure_apply, null)
        setTag(R.id.image_renderer_failed_data, null)
        setTag(R.id.image_renderer_render_token, Any())
    }

    private fun ImageView.isCurrentRender(token: Any?): Boolean = getTag(R.id.image_renderer_render_token) === token

    private fun viewId(imageView: ImageView) = Integer.toHexString(System.identityHashCode(imageView))

    /** Release the holding square an unknown-dimension load was pinned to, so the view takes the picture's shape. */
    private fun ImageView.sizeToPicture(data: Data, mode: Mode, resource: Drawable?) {
        val intrinsic = resource?.let { Size(it.intrinsicWidth, it.intrinsicHeight) }
                ?.takeIf { it.width > 0 && it.height > 0 }
        if (intrinsic == null) {
            // Nothing to measure from — leave it wrapping and let the view take whatever it can.
            updateLayoutParams {
                width = ViewGroup.LayoutParams.WRAP_CONTENT
                height = ViewGroup.LayoutParams.WRAP_CONTENT
            }
            return
        }
        data.sizeMemoKey()?.let { measuredMediaSizes.put(it, intrinsic) }
        // Box the measured aspect ratio exactly as a declared one, or an event carrying no w/h is
        // drawn at its pixel size inside a far larger box. Measured pixels are not the dp a sticker declares.
        val sized = boxedSize(intrinsic.width, intrinsic.height, sizingMode(data, mode), data.maxWidth, data.maxHeight, declaredInDp = false)
                ?: return
        adjustViewBounds = false
        updateLayoutParams {
            width = sized.width
            height = sized.height
        }
        DebugLog.i { "MEDIADBG sized event=${data.eventId} intrinsic=${intrinsic.width}x${intrinsic.height} " +
                        "-> ${sized.width}x${sized.height} max=${data.maxWidth}x${data.maxHeight} " +
                        "resource=${resource.javaClass.simpleName}@${System.identityHashCode(resource)} " +
                        "bounds=${resource.bounds} callback=${resource.callback?.javaClass?.simpleName} view=${System.identityHashCode(this)}" }
    }

    private fun applyUploadPreview(data: Data, imageView: ImageView) {
        if (imageView !is RoundedCornerImageView) return
        val local = data.isLocalContent
        val size = if (local && data.width != null && data.width > 0 && data.height != null && data.height > 0) Size(data.width, data.height) else null
        imageView.setUploadPreview(data.localPreviewFps.takeIf { local }, size)
    }

    private val Data.isLocalContent get() = allowNonMxcUrls && url.isLocalMediaUri()

    /**
     * Whether a reload would draw the very same pixels. A sending sticker is rebound with a different
     * [Data.eventId] and a flipped [Data.allowNonMxcUrls] while its url stays mxc throughout, and full
     * equality treated that as new content — reloading flashed the placeholder mid-send.
     */
    @VisibleForTesting(otherwise = PRIVATE)
    fun Data.rendersSameAs(other: Data): Boolean {
        return url == other.url &&
                elementToDecrypt == other.elementToDecrypt &&
                preservedFile == other.preservedFile &&
                preservedVideo == other.preservedVideo &&
                mimeType == other.mimeType &&
                filename == other.filename &&
                width == other.width &&
                height == other.height &&
                maxWidth == other.maxWidth &&
                maxHeight == other.maxHeight &&
                blurHash == other.blurHash &&
                galleryIndex == other.galleryIndex &&
                // Drives the scale type and the Glide override, so it has to match for a local url.
                (allowNonMxcUrls == other.allowNonMxcUrls || !url.isLocalMediaUri())
    }

    fun render(
            data: Data,
            mode: Mode,
            imageView: ImageView,
            // null leaves the bitmap square, for callers that shape the view instead — which also rounds
            // the placeholder and animated content, neither of which a Bitmap transform can touch.
            cornerTransformation: Transformation<Bitmap>? = CappedRoundedCorners(dimensionConverter.dpToPx(8)),
            crossFade: Boolean = false,
            // A tap asking for another go needs to look like something happened, so it drops back to
            // the loading state; a plain rebind keeps the glyph rather than flickering through it.
            fromRetryTap: Boolean = false,
            // Anything drawing a play badge over the thumbnail has no room for a second symbol.
            showFailureGlyph: Boolean = true,
    ) {
        applyUploadPreview(data, imageView)
        val size = processSize(data, mode)
        imageView.timelineHost()?.let { host ->
            val offline = host.resolveMedia(data, imageView)
            if (offline != data) { render(offline, mode, imageView, cornerTransformation, crossFade, fromRetryTap, showFailureGlyph); return }
        }
        val last = imageView.lastRender()
        DebugLog.i { "MEDIADBG render decide event=${data.eventId} view=${viewId(imageView)} mode=$mode retryTap=$fromRetryTap " +
                        "caller=${MediaDebug.callers(3)} last=${last?.let { "(event=${it.data.eventId} stable=${it.stableId} mode=${it.mode} " +
                                "completed=${it.completed} stale=${it.isStale} sameData=${it.data.rendersSameAs(data)})" }} " +
                        "drawable=${MediaDebug.drawable(imageView.drawable)} request=${MediaDebug.request(imageView)} " +
                        "trackerFailed=${failedMediaTracker.isFailed(data.url)} url=${data.url} dims=${data.width}x${data.height} " +
                        "previous=${last?.data?.width}x${last?.data?.height}" }
        // A rebind that asks for exactly what is already drawn starts a fresh Glide request all the
        // same, and its placeholder step wipes the finished image for the frames that takes.
        val keepsRender = last != null && last.completed && !fromRetryTap && last.stableId == data.stableId && last.mode == mode &&
                last.data.rendersSameAs(data)
        if (keepsRender) {
            DebugLog.i { "MEDIADBG render kept: event=${data.eventId} view=${viewId(imageView)} url=${data.url}" }
            return
        }
        if (keepsPendingRender(last, data, mode, fromRetryTap)) {
            DebugLog.i { "MEDIADBG render already in flight, left alone: event=${data.eventId} view=${viewId(imageView)} url=${data.url}" }
            return
        }
        val uploadFrame = uploadFrame(imageView, last, data, mode, size, fromRetryTap)
        val pickerFrame = pickerFrame(data, mode)
        if (data.hasKnownDimensions()) {
            imageView.adjustViewBounds = false
            // A local echo renders the untouched source file inside a box sized from the event's
            // declared dimensions. When the sender resized the media those two disagree until the
            // upload lands, and fitting inside the box shows the old shape letterboxed within the
            // new one. Filling it instead is what the recipient will see.
            imageView.scaleType = if (data.isLocalContent) ImageView.ScaleType.FIT_XY else ImageView.ScaleType.FIT_CENTER
            imageView.updateLayoutParams {
                width = size.width
                height = size.height
            }
        } else {
            // Unknown dimensions (e.g. a sticker whose info has no w/h): the picture's own aspect
            // ratio is only known once it is decoded, so the view is sized in onResourceReady.
            // Reset explicitly: a recycled view may carry FIT_XY over from a local echo.
            imageView.scaleType = ImageView.ScaleType.FIT_CENTER
            imageView.maxWidth = data.maxWidth
            imageView.maxHeight = data.maxHeight
            // Hold a square until the real bounds are known — unless this picture has decoded before,
            // in which case hold the shape it is going to take. Placeholders have no intrinsic size, so
            // wrapping to one measures to nothing and the row collapses to zero height — which is
            // where it stays if the load then fails.
            val reserved = rememberedBox(data, mode)
            imageView.adjustViewBounds = reserved == null
            val holding = reserved ?: data.loadingSquare()
            imageView.updateLayoutParams {
                width = holding.width
                height = holding.height
            }
        }
        // a11y
        imageView.contentDescription = data.filename

        // An identical rebind may reuse the still-current Glide request (no new onResourceReady),
        // so keep the existing record and its completed flag.
        val thisRender = last?.takeIf { !it.failed && it.matches(data, mode) }
                ?: LastRender(data.stableId, data, mode, completed = false)
        thisRender.uploadFrame = uploadFrame
        val restartsWedgedRender = restartsWedgedRender(last, data, mode)
        imageView.setTag(R.id.image_renderer_last_render, thisRender)
        imageView.startRender()
        val animate = animates(mode) && !imageView.freezesAnimation()
        // Retrying: keep the glyph up for the duration rather than dropping to the blank loading
        // fill, which reads as the failure state vanishing every time the row rebinds.
        val retryingFailed = !fromRetryTap && failedMediaTracker.isFailed(data.url)
        imageView.setTag(R.id.image_renderer_retry) {
            render(data, mode, imageView, cornerTransformation, crossFade, fromRetryTap = true, showFailureGlyph = showFailureGlyph)
        }
        // Stamped rather than flagged: renderFailed holds the loading state visible for a moment from
        // this instant. Assigned unconditionally so a request whose callbacks never fire cannot leave
        // the view stuck looking like a retry is in flight, which made every later tap a no-op.
        imageView.setTag(R.id.image_renderer_retrying, if (fromRetryTap) SystemClock.uptimeMillis() else null)
        if (fromRetryTap) showLoadingNow(imageView, data, showFailureGlyph)
        DebugLog.i { "MEDIADBG render start event=${data.eventId} view=${viewId(imageView)} stable=${data.stableId} mode=$mode " +
                        "mime=${data.mimeType} dims=${data.width}x${data.height} known=${data.hasKnownDimensions()} " +
                        "blurhash=${data.blurHash != null} animate=${animates(mode)} " +
                        "retryTap=$fromRetryTap restartsWedged=$restartsWedgedRender " +
                        "knownFailed=$retryingFailed drawable=${imageView.drawable?.javaClass?.simpleName} url=${data.url}" }
        val pending = PendingRenders.startOn(imageView, data, mode)
        val placeholder = uploadFrame ?: pickerFrame ?: placeholderFor(imageView, data, showFailureGlyph).also { it.setFailed(retryingFailed) }
        fun listener(isFallback: Boolean) = RenderListener(
                imageView, data, mode, pending, isFallback,
                showGlyph = showFailureGlyph, square = false, pinSize = failedPinSize(data, size), sizesToPicture = true,
        )
        createGlideRequest(
                data, mode, imageView, size, placeholder,
                fallbackListener = listener(isFallback = true), placeholderIsPicture = uploadFrame != null || pickerFrame != null,
        )
                .addListener(listener(isFallback = false))
                .placeholder(placeholder)
                .let { if (crossFade && imageView.timelineHost() == null && uploadFrame == null && pickerFrame == null) it.transition(fade(placeholder)) else it }
                .withDisplayOptions(data, mode, animate, cornerTransformation, size)
                .intoView(imageView, animate, freshKey = freshKeyIf(restartsWedgedRender))
    }

    /**
     * Decode a local echo's thumbnail ahead of the timeline showing it, so the row does not appear
     * before there is a picture to put in it. Everything that Glide keys its cache on has to match
     * what [render] will ask for, or the bind decodes from scratch anyway.
     */
    fun preloadLocalEcho(data: Data, mode: Mode, cornerTransformation: Transformation<Bitmap>, onSettled: () -> Unit) {
        val size = processSize(data, mode)
        createGlideRequest(data, mode, GlideApp.with(context), size)
                .addListener(object : RequestListener<Drawable> {
                    override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                        Timber.w(e, "Failed to decode a local echo's thumbnail: ${data.url}")
                        onSettled()
                        return false
                    }

                    override fun onResourceReady(
                            resource: Drawable,
                            model: Any,
                            target: Target<Drawable>?,
                            dataSource: DataSource,
                            isFirstResource: Boolean
                    ): Boolean {
                        onSettled()
                        return false
                    }
                })
                .withDisplayOptions(data, mode, animates(mode), cornerTransformation, size)
                .preload(size.width, size.height)
    }

    /**
     * The options that decide what Glide decodes, shared so a preload and the bind that follows it
     * land on the same cache entry. A local echo pins the decode to the box the row was laid out to
     * rather than to the view's measured size, which is not known until it has been through a layout.
     */
    private fun GlideRequest<Drawable>.withDisplayOptions(
            data: Data,
            mode: Mode,
            animate: Boolean,
            cornerTransformation: Transformation<Bitmap>?,
            size: Size,
    ): GlideRequest<Drawable> {
        return this
                .let { if (animate) it else it.dontAnimate().signature(ObjectKey(STILL_FRAME_SIGNATURE)) }
                // Animated media is clipped at the view to avoid magnifying corners baked into small frames.
                .let {
                    when {
                        // Disable implicit scale-type transforms too: SVGs should retain their recorded vector drawing.
                        data.mimeType in ORIGINAL_ONLY_MIME_TYPES -> it.dontTransform()
                        // A sticker is decoded small and drawn bigger, so a baked corner is stretched
                        // and feathered on the way up; the view's clip cuts the same radius sharply.
                        mode == Mode.STICKER -> it.dontTransform()
                        mode == Mode.ANIMATED_THUMBNAIL || cornerTransformation == null -> it
                        else -> it.optionalTransform(cornerTransformation)
                    }
                }
                .let {
                    when {
                        data.isLocalContent -> it.override(size.width, size.height)
                        // Decoding against the loading square bakes corners that magnify once sizeToPicture
                        // grows the view. Stickers are sized from their decoded pixels, so left as is.
                        !data.hasKnownDimensions() && mode != Mode.STICKER ->
                            (rememberedBox(data, mode) ?: Size(data.maxWidth, data.maxHeight)).let { box -> it.override(box.width, box.height) }
                        else -> it
                    }
                }
    }

    // processSize falls back to the max box when dimensions are missing, which for a failure would
    // leave a tall empty rectangle; the holding square the load already used is the honest shape.
    private fun failedPinSize(data: Data, size: Size): Size =
            if (data.hasKnownDimensions()) size else data.loadingSquare()

    /**
     * @param pinSize the box to force onto the view, for callers whose layout would otherwise
     * collapse: the placeholder has no intrinsic size, and an unknown-dimension image leaves the
     * view on WRAP_CONTENT. Null where the parent already sizes the view, as in the uploads grid.
     */
    private fun renderFailed(imageView: ImageView, data: Data, pinSize: Size?, showGlyph: Boolean, square: Boolean) {
        // Left on the view rather than cleared: Glide refuses a clear from inside the listener this runs
        // in, and a retry that is equivalent to it restarts this very request.
        val renderToken = imageView.getTag(R.id.image_renderer_render_token)
        DebugLog.w { "MEDIADBG renderFailed event=${data.eventId} view=${viewId(imageView)} pin=$pinSize " +
                        "drawable=${MediaDebug.drawable(imageView.drawable)} request=${MediaDebug.request(imageView)}" }
        PendingRenders.cancelOn(imageView)
        imageView.setTag(R.id.image_renderer_last_render, null)
        imageView.scaleType = ImageView.ScaleType.FIT_XY
        if (pinSize != null) {
            imageView.adjustViewBounds = false
            imageView.updateLayoutParams {
                width = pinSize.width
                height = pinSize.height
            }
        }

        // The same object the wait was drawn with, so the failure is a change of its parameters
        // rather than a new drawable: nothing to cross-dissolve, and the fill carries on from
        // exactly the value it was at.
        val placeholder = placeholderFor(imageView, data, showGlyph, square)
        // A retry can fail in the same frame it started — a cached error, an unresolvable url — which
        // would take the waiting state off screen before it was ever drawn, so the tap looks ignored.
        val sinceTap = (imageView.getTag(R.id.image_renderer_retrying) as? Long)
                ?.let { SystemClock.uptimeMillis() - it }
        val hold = sinceTap?.let { MIN_RETRY_FEEDBACK_MS - it }?.takeIf { it > 0 }
        val apply = Runnable {
            if (!imageView.isCurrentRender(renderToken)) {
                DebugLog.i { "MEDIADBG failure verdict superseded before it was drawn: event=${data.eventId} url=${data.url}" }
                return@Runnable
            }
            val shown = imageView.drawable
            DebugLog.w { "MEDIADBG failure verdict applied event=${data.eventId} view=${viewId(imageView)} heldMs=$hold " +
                            "replaces=${MediaDebug.drawable(shown)}" +
                            (if (shown != null && shown !is MediaPlaceholderDrawable) " — OVERWRITES A DRAWN PICTURE" else "") +
                            " request=${MediaDebug.request(imageView)} url=${data.url}" }
            if (imageView.drawable !== placeholder) imageView.setImageDrawable(placeholder)
            placeholder.setFailed(true)
            imageView.setTag(R.id.image_renderer_failed_data, data)
            // Cleared only once the verdict is on screen: until then a tap would be answered by a
            // retry that is already running, and leaving it set makes every later tap a no-op.
            imageView.setTag(R.id.image_renderer_retrying, null)
        }
        imageView.setTag(R.id.image_renderer_failure_apply, apply)
        DebugLog.i { "MEDIADBG failure verdict ${if (hold != null) "held ${hold}ms" else "immediate"} sinceTap=$sinceTap event=${data.eventId} view=${viewId(imageView)}" }
        if (hold != null) imageView.postDelayed(apply, hold) else apply.run()
    }

    /**
     * Bytes of our own that have not landed on the homeserver yet: the local echo's source file, or a
     * URI reserved through MSC2246 whose upload is still running.
     */
    private fun Data.isUploading(): Boolean {
        if (allowNonMxcUrls) return true
        return isUploadPending()
    }

    private fun Data.isUploadPending(): Boolean {
        val session = activeSessionHolder.getSafeActiveSession() ?: return false
        return session.fileService().isUploadPending(url)
    }

    /**
     * A load that fails on media still being uploaded is not a broken download — the bytes simply are
     * not anywhere we can read them yet. Stay on the waiting state, and leave no failure recorded: the
     * tracker would put the glyph up on the next bind before the fresh load had a chance to succeed.
     * A picture already standing in for this upload stays up instead.
     */
    private fun renderStillUploading(imageView: ImageView, data: Data, e: GlideException?, showGlyph: Boolean, square: Boolean = false) {
        Timber.w(e, "Thumbnail load failed while still uploading: ${data.url}")
        imageView.setTag(R.id.image_renderer_retrying, null)
        val frame = imageView.lastRender()?.uploadFrame
        if (frame == null) {
            showLoadingNow(imageView, data, showGlyph, square)
            return
        }
        DebugLog.i { "MEDIADBG upload frame kept after failed load event=${data.eventId} view=${viewId(imageView)} frame=${MediaDebug.drawable(frame)}" }
        if (imageView.drawable !== frame) imageView.setImageDrawable(frame)
    }

    fun isFailed(data: Data): Boolean = failedMediaTracker.isFailed(data.url)

    /** A view keeps its own verdict: another thumbnail may succeed without repainting this one. */
    fun isFailed(imageView: ImageView, data: Data): Boolean {
        // A successful render in this view overrides failures recorded for the URL by other views.
        imageView.lastRender()?.takeIf { it.completed && it.data.url == data.url }?.let {
            DebugLog.i { "MEDIADBG tap isFailed=false (completed render in view) event=${data.eventId} view=${viewId(imageView)}" }
            return false
        }
        val taggedFailed = imageView.getTag(R.id.image_renderer_failed_data) == data
        val placeholderFailed = (imageView.getTag(R.id.image_renderer_placeholder) as? ViewPlaceholder)
                ?.takeIf { it.data == data }
                ?.drawable
                ?.isFailed() == true
        val trackerFailed = isFailed(data)
        DebugLog.i { "MEDIADBG tap isFailed=${taggedFailed || placeholderFailed || trackerFailed} event=${data.eventId} " +
                        "view=${viewId(imageView)} tagged=$taggedFailed placeholder=$placeholderFailed tracker=$trackerFailed " +
                        "last=${imageView.lastRender()?.let { "(completed=${it.completed} sameUrl=${it.data.url == data.url})" }} " +
                        "drawable=${MediaDebug.drawable(imageView.drawable)} request=${MediaDebug.request(imageView)} url=${data.url}" }
        return taggedFailed || placeholderFailed || trackerFailed
    }

    /** Expire stale retry flags so a lost callback cannot permanently block opening the image. */
    fun isRetrying(imageView: ImageView): Boolean {
        val startedAt = imageView.getTag(R.id.image_renderer_retrying) as? Long
        DebugLog.i { "MEDIADBG tap on media view=${viewId(imageView)} retryStartedAgo=${startedAt?.let { SystemClock.uptimeMillis() - it }}" }
        startedAt ?: return false
        if (SystemClock.uptimeMillis() - startedAt < RETRY_IN_FLIGHT_MAX_MS) {
            DebugLog.i { "MEDIADBG tap swallowed, retry already in flight view=${viewId(imageView)}" }
            return true
        }
        imageView.setTag(R.id.image_renderer_retrying, null)
        return false
    }

    /**
     * Put the waiting state up before the request runs: a retry that fails synchronously — a cached
     * error, an unresolvable url — starts and finishes in one frame, so Glide's placeholder is never
     * drawn. Uses whatever a first load shows, so a retry looks like the same kind of waiting.
     */
    private fun showLoadingNow(imageView: ImageView, data: Data, showGlyph: Boolean, square: Boolean = false): Drawable {
        val placeholder = placeholderFor(imageView, data, showGlyph, square)
        DebugLog.i { "MEDIADBG showLoadingNow event=${data.eventId} view=${viewId(imageView)} " +
                        "replaces=${MediaDebug.drawable(imageView.drawable)} with=${MediaDebug.drawable(placeholder)}" }
        placeholder.setFailed(false)
        if (imageView.drawable !== placeholder) imageView.setImageDrawable(placeholder)
        return placeholder
    }

    /**
     * Re-run whichever render last drew this view. Tapping dead media is otherwise a dead end, and a
     * failure here is often just the server having a bad minute.
     */
    fun retry(imageView: ImageView) {
        @Suppress("UNCHECKED_CAST")
        val rerender = imageView.getTag(R.id.image_renderer_retry) as? (() -> Unit)
        DebugLog.i { "MEDIADBG retry tapped view=${viewId(imageView)} hasRerender=${rerender != null} " +
                        "drawable=${MediaDebug.drawable(imageView.drawable)} request=${MediaDebug.request(imageView)}" }
        rerender ?: return
        rerender()
    }

    @VisibleForTesting(otherwise = PRIVATE)
    internal fun animates(mode: Mode) = when (mode) {
        // The timeline asks for these only when autoplay is on, and the viewer is opened deliberately.
        Mode.ANIMATED_THUMBNAIL,
        Mode.FULL_SIZE -> true
        // Stickers have no still variant to fall back on, so autoplay is all there is to go on.
        Mode.STICKER -> vectorPreferences.autoplayAnimatedImages()
        // An encrypted room has no server-rendered still, so this decodes the whole animated file.
        Mode.THUMBNAIL -> false
    }

    @VisibleForTesting(otherwise = PRIVATE)
    internal fun GlideRequest<Drawable>.intoView(imageView: ImageView, animate: Boolean, freshKey: String? = null) {
        val previous = imageView.getTag(com.bumptech.glide.R.id.glide_custom_view_target_tag)
        // A still use stops the drawable it is handed, and Glide's memory cache hands every view the
        // same instance — so without a key of its own, opening the uploads grid or binding a reply
        // preview freezes the very drawable the timeline is animating, until some later rebind happens
        // to restart it. Both keys go into one signature: a second signature() call replaces the first.
        val signature = listOfNotNull(STILL_FRAME_SIGNATURE.takeIf { !animate }, freshKey).joinToString("|")
        val keyed = if (signature.isEmpty()) this else signature(ObjectKey(signature))
        if (animate) {
            // A bare ImageView target is the only one Glide derives a scale-type transformation for,
            // so the rewind rides along as a listener rather than as a target of our own.
            keyed.addListener(RestartAnimationListener).into(imageView)
        } else {
            keyed.into(AnimatedContentImageViewTarget(imageView, animate = false))
        }
        DebugLog.i {
            val now = imageView.getTag(com.bumptech.glide.R.id.glide_custom_view_target_tag)
            val verdict = if (previous != null && now === previous) "KEPT PREVIOUS REQUEST (Glide folded the new one into it)" else "new request"
            "MEDIADBG into view=${viewId(imageView)} animate=$animate signature=${keyed.signature} " +
                    "previous=${MediaDebug.id(previous)} now=${MediaDebug.request(imageView)} -> $verdict"
        }
    }

    /**
     * Sizes the view and shows only the static blurhash (or a neutral placeholder) without
     * triggering any network/thumbnail download. Used while media is hidden behind a tap-to-reveal
     * placeholder, so nothing is fetched until the user reveals it.
     */
    fun renderHidden(data: Data, mode: Mode, imageView: ImageView, forceSolidColor: Boolean) {
        (imageView as? RoundedCornerImageView)?.setUploadPreview(null, null)
        DebugLog.i { "MEDIADBG renderHidden event=${data.eventId} view=${viewId(imageView)} url=${data.url}" }
        imageView.startRender()
        val size = processSize(data, mode)
        imageView.updateLayoutParams {
            width = size.width
            height = size.height
        }
        imageView.contentDescription = data.filename
        PendingRenders.cancelOn(imageView)
        imageView.setTag(R.id.image_renderer_last_render, null)
        tryOrNull { GlideApp.with(imageView).clear(imageView) }
        val placeholder = if (forceSolidColor) null else data.blurHash?.let { BlurHashDrawable.from(it, data.width, data.height, pulse = false) }
        if (placeholder != null) {
            imageView.setImageDrawable(placeholder)
        } else {
            // No blurhash to preview: fall back to a flat neutral fill, like Element Web.
            imageView.setImageDrawable(ColorDrawable(ThemeUtils.getColor(imageView.context, im.vector.lib.ui.styles.R.attr.vctr_content_quaternary)))
        }
    }

    companion object {
        fun decodeExportBitmap(context: Context, file: java.io.File, maxDimension: Int): Bitmap? {
            val request = GlideApp.with(context.applicationContext).asBitmap().load(file).override(maxDimension, maxDimension).fitCenter().submit()
            return try { request.get(30, TimeUnit.SECONDS).copy(Bitmap.Config.ARGB_8888, false) } finally { GlideApp.with(context.applicationContext).clear(request) }
        }

        // Intrinsic pixel size of media whose event carried no dimensions, learned when it first
        // decoded, so a later render reserves its shape instead of growing out of a holding square.
        private val measuredMediaSizes = LruCache<String, Size>(256)

        // Glide's withCrossFade() leaves the placeholder as an opaque layer under the image for good,
        // which a transparent picture then shows the waiting fill through. Fading it out instead.
        const val CROSSFADE_MS = 220
        private const val MIN_RETRY_FEEDBACK_MS = 550L

        // How long a render may go unanswered before a rebind treats it as wedged. A full-size picture
        // from a homeserver that first has to fetch it over federation routinely takes several seconds.
        private const val PENDING_RENDER_STALE_MS = 15_000L

        // How long a tap-triggered retry is treated as in flight. Past this the flag is stale, and a
        // stale flag must not keep a visible picture untappable.
        private const val RETRY_IN_FLIGHT_MAX_MS = 15_000L
        private const val STILL_FRAME_SIGNATURE = "still-frame"

        /** Fetch these formats whole because server thumbnailing may reject them. */
        val ORIGINAL_ONLY_MIME_TYPES = setOf(MimeTypes.Svg)

        private val ALPHA_CAPABLE_MIME_TYPES = setOf(
                MimeTypes.Png,
                MimeTypes.Webp,
                MimeTypes.Gif,
                MimeTypes.Apng,
                MimeTypes.Jxl,
        ) + ORIGINAL_ONLY_MIME_TYPES

        /**
         * Mode to use for a small *preview* (reply header, message-actions sheet, composer reply). Server
         * thumbnails can bake transparency onto an opaque background, so for stickers / transparent-capable
         * images we render the full original (STICKER mode) — a preview is a single image, so this is cheap.
         */
        fun previewMode(isSticker: Boolean, mimeType: String?): Mode =
                if (isSticker || mimeType in ALPHA_CAPABLE_MIME_TYPES) Mode.STICKER else Mode.THUMBNAIL

        // Unlike previewMode, a crop can lose transparency, and a screen of whole PNG originals is too slow to scroll.
        fun gridMode(mimeType: String?): Mode =
                if (mimeType in ORIGINAL_ONLY_MIME_TYPES || mimeType == MimeTypes.Jxl) Mode.STICKER else Mode.THUMBNAIL
    }

    fun clear(imageView: ImageView) {
        (imageView as? RoundedCornerImageView)?.setUploadPreview(null, null)
        DebugLog.i { "MEDIADBG clear view=${viewId(imageView)} caller=${MediaDebug.callers(2)} " +
                        "last=${imageView.lastRender()?.let { "(event=${it.data.eventId} completed=${it.completed})" }} " +
                        "drawable=${MediaDebug.drawable(imageView.drawable)} request=${MediaDebug.request(imageView)}" }
        PendingRenders.cancelOn(imageView)
        imageView.setTag(R.id.image_renderer_last_render, null)
        // It can be called after recycler view is destroyed, just silently catch
        // We'd better keep ref to requestManager, but we don't have it
        tryOrNull {
            GlideApp
                    .with(imageView).clear(imageView)
        }
    }

    /**
     * Used by Attachment Viewer. Decodes at the source's native resolution (up to [ViewerDownsample]'s
     * cap) rather than the target view's bounds — the viewer supports pinch-to-zoom, so a screen-sized
     * bitmap gets visibly blurry once magnified.
     */
    fun render(data: Data, contextView: View, target: CustomViewTarget<*, Drawable>) {
        // Glide reuses equivalent requests with their original target and potentially stale page uid.
        GlideApp.with(contextView).clear(target)
        if (data.preservedVideo != null && data.preservedFile == null) {
            createGlideRequest(data, Mode.FULL_SIZE, GlideApp.with(contextView)).into(target)
            return
        }
        data.preservedFile?.let { file ->
            GlideApp.with(contextView)
                    .load(file)
                    .diskCacheStrategy(DiskCacheStrategy.NONE)
                    .into(target)
            return
        }
        val isLocalUri = data.allowNonMxcUrls && data.url.isLocalMediaUri()
        val req = if (data.elementToDecrypt != null || data.isUploadPending()) {
            GlideApp
                    .with(contextView)
                    .load(ImageContentRendererDataLoader.Model(data))
                    .diskCacheStrategy(DiskCacheStrategy.NONE)
        } else if (isLocalUri) {
            // Local-echo uri — load as Uri so Glide can use a ParcelFileDescriptor and
            // run VideoBitmapDecoder for video frame thumbnails, instead of the InputStream
            // path which only decodes still images.
            GlideApp
                    .with(contextView)
                    .load(android.net.Uri.parse(data.url))
                    .diskCacheStrategy(DiskCacheStrategy.NONE)
        } else {
            // Clear image. The local fallback matches createGlideRequest: a tap can hand over a local
            // echo's data after it stopped counting as sending, while its url is still the local file.
            val resolvedUrl = resolveUrl(data) ?: data.url.takeIf { it.isLocalMediaUri() }
            GlideApp
                    .with(contextView)
                    .load(resolvedUrl)
        }

        req
                .override(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL)
                .optionalFitCenter()
                // After optionalFitCenter(), which sets its own downsample strategy.
                .downsample(ViewerDownsample)
                // Whatever the mime type claimed: the still-image target would never start it otherwise.
                .addListener(RestartAnimationListener)
                .into(target)
    }

    fun renderForSharedElementTransition(data: Data, imageView: ImageView, callback: ((Boolean) -> Unit)? = null) {
        // a11y
        imageView.contentDescription = data.filename

        val req = if (data.elementToDecrypt != null || data.isUploadPending()) {
            GlideApp
                    .with(imageView)
                    .load(ImageContentRendererDataLoader.Model(data))
                    .diskCacheStrategy(DiskCacheStrategy.NONE)
        } else {
            // Clear image, with the same local fallback as the pager's load
            val resolvedUrl = resolveUrl(data) ?: data.url.takeIf { it.isLocalMediaUri() }
            GlideApp
                    .with(imageView)
                    .load(resolvedUrl)
        }
                // Without a size this resolves to the view's, which is a different cache key from the
                // pager's SIZE_ORIGINAL request that follows — decoding the same bytes twice. For an
                // image no larger than the screen both decodes produce the same bitmap anyway, so ask
                // for the same one and let the second load hit the memory cache. Bigger images keep
                // the view-sized decode so the transition isn't held up by a full-resolution one.
                .let { if (data.fitsOnScreen(imageView)) it.override(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL) else it }

        req.listener(object : RequestListener<Drawable> {
            override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<Drawable>,
                    isFirstResource: Boolean
            ): Boolean {
                callback?.invoke(false)
                return false
            }

            override fun onResourceReady(
                    resource: Drawable,
                    model: Any,
                    target: Target<Drawable>?,
                    dataSource: DataSource,
                    isFirstResource: Boolean
            ): Boolean {
                callback?.invoke(true)
                return false
            }
        })
                // Appended, not listener(): that one drops whatever was registered before it.
                .addListener(RestartAnimationListener)
                .optionalFitCenter()
                // Same strategy as the pager's request, or the two never share a cache key.
                .downsample(ViewerDownsample)
                .into(imageView)
    }

    private fun createGlideRequest(
            data: Data,
            mode: Mode,
            imageView: ImageView,
            size: Size,
            placeholder: Drawable? = null,
            fallbackListener: RequestListener<Drawable>? = null,
            placeholderIsPicture: Boolean = false,
    ): GlideRequest<Drawable> {
        return createGlideRequest(data, mode, GlideApp.with(imageView), size, placeholder, fallbackListener, placeholderIsPicture)
                .let { if (imageView.timelineHost() != null) it.disallowHardwareConfig().transition(DrawableTransitionOptions().dontTransition()) else it }
    }

    /** @param fallbackListener told the outcome of the full-size load a failed THUMBNAIL falls back to. */
    fun createGlideRequest(
            data: Data,
            mode: Mode,
            glideRequests: GlideRequests,
            size: Size = processSize(data, mode),
            placeholder: Drawable? = null,
            fallbackListener: RequestListener<Drawable>? = null,
            placeholderIsPicture: Boolean = false,
    ): GlideRequest<Drawable> {
        data.preservedFile?.let { file ->
            DebugLog.i { "MEDIADBG request built event=${data.eventId} mode=$mode preservedFile=${MediaDebug.model(file)}" }
            return glideRequests.load(file).let { if (data.mimeType?.startsWith("video/") == true) it.frame(0) else it }
                    .diskCacheStrategy(DiskCacheStrategy.NONE).withWaitingState(placeholder, placeholderIsPicture)
        }
        val videoFrame = data.preservedVideo?.let { file ->
            glideRequests.load(file).frame(0).diskCacheStrategy(DiskCacheStrategy.NONE).withWaitingState(placeholder, placeholderIsPicture)
        }
        if (videoFrame != null && data.url.isNullOrBlank()) return videoFrame
        // An assigned poster is already an image. Fetch it directly before falling back to a video frame.
        val requestMode = if (videoFrame != null) Mode.FULL_SIZE else mode
        val localCopy = lazy { localCopyOf(data) }
        val isLocalUri = data.allowNonMxcUrls && data.url.isLocalMediaUri()
        val isLocalVideoUri = isLocalUri && data.mimeType?.startsWith("video/") == true
        val uploadPending = data.isUploadPending()
        // Keep uploaded files on the same model after completion; switching to File would discard
        // the decoded upload thumbnail's cache entry on the first bind after scrolling away.
        val usesDataLoader = data.elementToDecrypt != null || isLocalUri || uploadPending || localCopy.value != null
        if (isLocalVideoUri || usesDataLoader) {
            DebugLog.i {
                val source = when {
                    isLocalVideoUri -> "localVideoUri"
                    isLocalUri -> "localUri"
                    uploadPending -> "pendingUpload"
                    data.elementToDecrypt != null -> "encryptedDataLoader"
                    else -> "localCache"
                }
                "MEDIADBG request built event=${data.eventId} mode=$mode size=${size.width}x${size.height} " +
                        "via=$source sourceKey=${ImageContentRendererDataLoader.Model(data).hashCode()} url=${data.url}"
            }
        }
        val request = if (isLocalVideoUri) {
            // Local-echo video — load the uri directly so Glide can use a
            // ParcelFileDescriptor and run VideoBitmapDecoder to extract a frame as the thumbnail.
            // The InputStream-based path used below only decodes still images.
            // frame(0): pin to t=0 (OPTION_CLOSEST_SYNC) to match the upload worker's thumbnail
            // (ThumbnailExtractor uses getFrameAtTime(0, …)); Glide's default representative frame
            // otherwise differs, so the poster visibly jumps when the server thumbnail swaps in.
            glideRequests
                    .load(android.net.Uri.parse(data.url))
                    .disallowHardwareConfig()
                    .frame(0)
                    .diskCacheStrategy(DiskCacheStrategy.NONE)
        } else if (usesDataLoader) {
            // ByteBuffer decoding preserves animation; the SDK also gives pending uploads stable cache files.
            glideRequests
                    .load(ImageContentRendererDataLoader.Model(data))
                    .let { if (isLocalUri) it.disallowHardwareConfig() else it }
                    .diskCacheStrategy(DiskCacheStrategy.NONE)
        } else {
            // Clear image
            val contentUrlResolver = activeSessionHolder.getActiveSession().contentUrlResolver()
            val resolvedUrl = when (requestMode) {
                Mode.FULL_SIZE,
                Mode.ANIMATED_THUMBNAIL,
                Mode.STICKER -> resolveUrl(data, localCopy)
                // The server can't thumbnail bytes it doesn't have yet, and shouldn't be asked to
                // re-serve what we already hold.
                Mode.THUMBNAIL -> localCopy.value
                        ?: contentUrlResolver.resolveThumbnail(data.url, size.width, size.height, ContentUrlResolver.ThumbnailMethod.SCALE)
            }
            // Fallback to base url
                    ?: data.url.takeIf { it.isLocalMediaUri() }

            DebugLog.i { "MEDIADBG request built event=${data.eventId} mode=$mode size=${size.width}x${size.height} " +
                            "model=${MediaDebug.model(resolvedUrl)} localCopy=${localCopy.value?.let(MediaDebug::model)} " +
                            "fallback=${if (mode == Mode.THUMBNAIL) MediaDebug.model(resolveUrl(data, localCopy)) else "none"} url=${data.url}" }
            glideRequests
                    .load(resolvedUrl)
                    .apply {
                        if (requestMode == Mode.THUMBNAIL) {
                            val fallbackModel = resolveUrl(data, localCopy)
                            error(
                                    glideRequests.load(fallbackModel).withWaitingState(placeholder, placeholderIsPicture)
                                            .let { if (fallbackListener != null) it.addListener(fallbackListener) else it }
                                            .let { if (DebugLog.enabled) it.addListener(fallbackLogger(data, fallbackModel)) else it }
                            )
                        }
                    }
        }
        if (videoFrame != null) {
            request.error(if (fallbackListener != null) videoFrame.addListener(fallbackListener) else videoFrame)
        }
        return request.withWaitingState(placeholder, placeholderIsPicture)
    }

    private fun fallbackLogger(data: Data, fallbackModel: Any?) = object : RequestListener<Drawable> {
        override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
            DebugLog.w { "MEDIADBG thumbnail fallback FAILED event=${data.eventId} model=${MediaDebug.model(fallbackModel)} " +
                            "target=${MediaDebug.target(target)} causes=${MediaDebug.failure(e)}" }
            return false
        }

        override fun onResourceReady(
                resource: Drawable,
                model: Any,
                target: Target<Drawable>?,
                dataSource: DataSource,
                isFirstResource: Boolean
        ): Boolean {
            DebugLog.w { "MEDIADBG thumbnail fallback READY event=${data.eventId} model=${MediaDebug.model(fallbackModel)} " +
                            "source=$dataSource resource=${MediaDebug.drawable(resource)} target=${MediaDebug.target(target)}" }
            return false
        }
    }

    private data class ViewPlaceholder(
            val data: Data,
            val showGlyph: Boolean,
            val square: Boolean,
            val drawable: MediaPlaceholderDrawable,
    )

    /**
     * The small picture a sticker picker cell drew, if it drew one. Sending a sticker loads it again
     * under a different Glide key, so without this the message shows the loading fill for a picture
     * the user was just looking at.
     */
    private fun pickerFrame(data: Data, mode: Mode): Drawable? {
        if (mode != Mode.STICKER) return null
        return EmoteFrameCache.get(data.url)?.let { it.toDrawable(context.resources) }
    }

    private fun placeholderFor(imageView: ImageView, data: Data, showGlyph: Boolean, square: Boolean = false): MediaPlaceholderDrawable {
        val placeholder = (imageView.getTag(R.id.image_renderer_placeholder) as? ViewPlaceholder)
                ?.takeIf { it.data.rendersSameAs(data) && it.showGlyph == showGlyph && it.square == square }
                ?: ViewPlaceholder(
                        data = data,
                        showGlyph = showGlyph,
                        square = square,
                        drawable = MediaPlaceholderDrawable(
                                context = imageView.context,
                                blurHash = data.blurHash?.let { BlurHashDrawable.from(it, data.width, data.height, pulse = false) },
                                showGlyph = showGlyph && (data.url != null || data.preservedFile != null || data.preservedVideo != null),
                                hasNoSource = data.url == null && data.preservedFile == null && data.preservedVideo == null,
                        ),
                ).also { imageView.setTag(R.id.image_renderer_placeholder, it) }
        return placeholder.drawable.also {
            it.boundedWait = !data.isUploading()
            it.setSquareCorners(square)
        }
    }

    /**
     * The waiting state a load is drawn over until it lands, and the fade that reveals it. Preloads
     * pass none: there is no view to hold one, only the decode to warm. A picture used as the
     * placeholder replaces the loading fill; crossfading it would briefly reveal the backdrop.
     */
    private fun GlideRequest<Drawable>.withWaitingState(waiting: Drawable?, placeholderIsPicture: Boolean = false): GlideRequest<Drawable> =
            (if (waiting == null) this else placeholder(waiting))
                    .transition(if (placeholderIsPicture) DrawableTransitionOptions().dontTransition() else fade(waiting))

    // Performance mode buys frames by dropping decoration; a fade costs a redraw per frame per view.
    private fun fade(placeholder: Drawable?): DrawableTransitionOptions =
            if (PerformanceMode.enabled) DrawableTransitionOptions().dontTransition()
            else DrawableTransitionOptions.with(BlurFadeOutTransitionFactory(CROSSFADE_MS, placeholder))

    private fun resolveUrl(data: Data, localCopy: Lazy<File?> = lazy { localCopyOf(data) }): Any? {
        localCopy.value?.let { return it }
        val session = activeSessionHolder.getActiveSession()
        return session.contentUrlResolver().resolveFullSize(data.url)
                ?: data.url?.takeIf { localFilesHelper.isLocalFile(data.url) && data.allowNonMxcUrls }
    }

    /**
     * Bytes we already hold for this content: still uploading (MSC2246), or downloaded earlier. Serving
     * these keeps us from re-fetching our own just-sent media, and from asking the homeserver for a URI
     * whose bytes have not landed yet.
     */
    private fun localCopyOf(data: Data): File? {
        return activeSessionHolder.getActiveSession().fileService()
                .getLocalFileFor(data.url, data.filename, data.mimeType, data.elementToDecrypt != null)
    }

    private fun Data.hasKnownDimensions(): Boolean = (width ?: 0) > 0 && (height ?: 0) > 0

    /** Use a small square until dimensions arrive to limit layout movement. */
    private fun Data.loadingSquare(): Size = min(dimensionConverter.dpToPx(MIN_MEDIA_SIDE_DP), min(maxWidth, maxHeight))
            .let { Size(it, it) }

    private fun Data.fitsOnScreen(imageView: ImageView): Boolean {
        val metrics = imageView.resources.displayMetrics
        val w = width ?: return false
        val h = height ?: return false
        return w in 1..metrics.widthPixels && h in 1..metrics.heightPixels
    }

    /** Grow tiny media without exceeding the caller's bounds or changing its aspect ratio. */
    private fun Size.atLeastMinimum(maxWidth: Int, maxHeight: Int): Size =
            atLeastMinimumMediaSize(dimensionConverter.dpToPx(MIN_MEDIA_SIDE_DP), maxWidth, maxHeight)

    /**
     * Fit a picture's aspect ratio to the caller's box, per mode. A sticker's declared dimensions are
     * read as dp; measured pixels ([declaredInDp] false) are not.
     */
    @VisibleForTesting(otherwise = PRIVATE)
    fun boxedSize(width: Int, height: Int, requestedMode: Mode, maxWidth: Int, maxHeight: Int, declaredInDp: Boolean): Size? {
        if (width <= 0 || height <= 0) return null
        var finalWidth: Int
        var finalHeight: Int
        when (requestedMode) {
            Mode.FULL_SIZE -> {
                finalHeight = height
                finalWidth = width
            }
            Mode.ANIMATED_THUMBNAIL,
            Mode.THUMBNAIL -> {
                finalHeight = min(maxWidth * height / width, maxHeight)
                finalWidth = finalHeight * width / height
            }
            Mode.STICKER -> {
                // limit on width
                finalWidth = min(if (declaredInDp) dimensionConverter.dpToPx(width) else width, maxWidth * 3 / 4)
                finalHeight = finalWidth * height / width
                // Also cap the height: a tall alpha-capable image (routed here by previewMode) would
                // otherwise render at full height in the reply header / composer / long-press previews.
                if (finalHeight > maxHeight) {
                    finalHeight = maxHeight
                    finalWidth = finalHeight * width / height
                }
            }
        }
        return Size(finalWidth, finalHeight).atLeastMinimum(maxWidth, maxHeight)
    }

    /** SVGs use sticker fetching for original bytes, but retain normal image sizing. */
    private fun sizingMode(data: Data, requestedMode: Mode): Mode =
            if (requestedMode == Mode.STICKER && data.mimeType in ORIGINAL_ONLY_MIME_TYPES) Mode.THUMBNAIL else requestedMode

    /**
     * The box a picture ended up in last time it decoded, for media whose event declares no dimensions.
     * Computed exactly as [sizeToPicture] computes it, so reserving it up front and sizing to the
     * decoded picture agree and nothing moves when the load lands.
     */
    private fun rememberedBox(data: Data, requestedMode: Mode): Size? {
        if (data.hasKnownDimensions()) return null
        val intrinsic = data.sizeMemoKey()?.let { measuredMediaSizes.get(it) } ?: return null
        return boxedSize(
                intrinsic.width, intrinsic.height, sizingMode(data, requestedMode),
                data.maxWidth, data.maxHeight, declaredInDp = false
        )
    }

    private fun Data.sizeMemoKey(): String? = url ?: preservedFile?.path ?: preservedVideo?.path

    private fun processSize(data: Data, requestedMode: Mode): Size {
        rememberedBox(data, requestedMode)?.let { return it }
        val boxed = boxedSize(
                width = data.width ?: data.maxWidth,
                height = data.height ?: data.maxHeight,
                requestedMode = sizingMode(data, requestedMode),
                maxWidth = data.maxWidth,
                maxHeight = data.maxHeight,
                declaredInDp = true,
        )
        // Use the same unknown-size square for loading and revealed media.
        return boxed ?: data.loadingSquare().atLeastMinimum(data.maxWidth, data.maxHeight)
    }
}

private fun ImageView.timelineHost() = context.staticTimelineHost() ?: TimelineRenderingScope.current()
private fun ImageView.freezesAnimation() = timelineHost()?.livePlayback == false
