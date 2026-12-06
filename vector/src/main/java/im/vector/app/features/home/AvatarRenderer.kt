/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.widget.ImageView
import androidx.annotation.AnyThread
import androidx.annotation.ColorInt
import androidx.annotation.DimenRes
import androidx.annotation.UiThread
import androidx.annotation.VisibleForTesting
import androidx.annotation.VisibleForTesting.Companion.PRIVATE
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.ViewCompat
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.MultiTransformation
import com.bumptech.glide.load.Transformation
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.CircleCrop
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.RequestOptions
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.request.transition.NoTransition
import com.bumptech.glide.request.transition.Transition
import com.bumptech.glide.request.transition.TransitionFactory
import com.bumptech.glide.signature.ObjectKey
import im.vector.app.R
import im.vector.app.core.contacts.MappedContact
import im.vector.app.core.di.ActiveSessionHolder
import im.vector.app.core.glide.ClippedDrawableImageViewTarget
import im.vector.app.core.glide.GlideApp
import im.vector.app.core.glide.GlideRequest
import im.vector.app.core.glide.GlideRequests
import im.vector.app.core.glide.RememberServedVariant
import im.vector.app.core.glide.RoundedCornersPercent
import im.vector.app.core.glide.ShapeClipDrawable
import im.vector.app.core.glide.ShapeMaskTransformation
import im.vector.app.core.glide.ThumbnailAttempt
import im.vector.app.core.glide.ThumbnailVariants
import im.vector.app.core.glide.chainAttempts
import im.vector.app.core.glide.thumbnailAttempts
import im.vector.app.core.resources.StringProvider
import im.vector.app.core.ui.PerformanceMode
import im.vector.app.core.utils.DimensionConverter
import im.vector.app.features.displayname.getBestName
import im.vector.app.features.home.avatar.DefaultAvatarFactory
import im.vector.app.features.home.avatar.DefaultAvatarStyle
import im.vector.app.features.home.avatar.effect.AvatarEffectDrawables
import im.vector.app.features.home.avatar.effect.AvatarEffectRenderer
import im.vector.app.features.home.room.detail.timeline.helper.MatrixItemColorProvider
import im.vector.app.features.home.room.detail.timeline.render.TimelineRenderingScope
import im.vector.app.features.home.room.detail.timeline.render.staticTimelineHost
import im.vector.app.features.media.ImageContentRenderer
import im.vector.app.features.media.shouldHideAvatars
import im.vector.app.features.media.withAvatarHiddenIn
import im.vector.app.features.settings.AvatarShape
import im.vector.app.features.settings.VectorPreferences
import im.vector.lib.strings.CommonStrings
import org.matrix.android.sdk.api.auth.login.LoginProfileInfo
import org.matrix.android.sdk.api.extensions.tryOrNull
import org.matrix.android.sdk.api.session.content.ContentUrlResolver
import org.matrix.android.sdk.api.session.crypto.attachments.ElementToDecrypt
import org.matrix.android.sdk.api.session.profile.IdentityPresentation
import org.matrix.android.sdk.api.session.profile.ProfileOverrides
import org.matrix.android.sdk.api.session.room.model.RoomSummary
import org.matrix.android.sdk.api.util.MatrixItem
import org.matrix.android.sdk.api.util.toDisplayMatrixItem
import java.util.WeakHashMap
import javax.inject.Inject

/**
 * This helper centralise ways to retrieve avatar into ImageView or even generic Target<Drawable>.
 */
class AvatarRenderer @Inject constructor(
        private val activeSessionHolder: ActiveSessionHolder,
        private val matrixItemColorProvider: MatrixItemColorProvider,
        private val dimensionConverter: DimensionConverter,
        private val stringProvider: StringProvider,
        private val vectorPreferences: VectorPreferences,
        private val defaultAvatarFactory: DefaultAvatarFactory,
        private val thumbnailVariants: ThumbnailVariants,
) {

    private data class LetterFade(
            val entry: ViewPlaceholder,
            val drawable: Drawable,
            val animator: ValueAnimator,
    )

    private val letterFades = WeakHashMap<ImageView, LetterFade>()

    companion object {
        private const val THUMBNAIL_SIZE = 250

        // Rounded-square corner radius as a fraction of the avatar's shorter side, so the rounding
        // looks the same whether the avatar is a tiny read receipt or a large profile header.
        internal const val ROUNDED_CORNER_PERCENT = 0.20f

        private const val MAX_PRELOADED_AVATARS = 128

        internal const val FADE_MS = 220L
    }

    /**
     * Fades the letter placeholder out on top of the avatar rather than cross-fading, which would
     * draw the avatar over a still-visible letter and show it through transparent avatars.
     */
    private class FadeOutPlaceholderFactory(
            private val durationMs: Long,
            private val placeholder: Drawable?,
    ) : TransitionFactory<Drawable> {
        override fun build(dataSource: DataSource, isFirstResource: Boolean): Transition<Drawable> {
            // A memory hit resolves inside Glide's begin(), so there was no visible wait to fade out
            // of — and fading anyway stretches a one-frame letter, from a rebind that re-showed the
            // placeholder, into a fifth of a second of flicker.
            if (dataSource == DataSource.MEMORY_CACHE) return NoTransition.get()
            return FadeOutPlaceholderTransition(durationMs, placeholder)
        }
    }

    private class FadeOutPlaceholderTransition(
            private val durationMs: Long,
            private val placeholder: Drawable?,
    ) : Transition<Drawable> {
        override fun transition(current: Drawable, adapter: Transition.ViewAdapter): Boolean {
            // Nothing on the view to fade — fall back to the request's own placeholder, which is what
            // it would have been showing.
            val shown = adapter.currentDrawable
            val previous = (if (shown == null || shown === current) placeholder else shown) ?: return false
            val fading = FadingDrawable(previous, durationMs)
            val layered = LayerDrawable(arrayOf(current, fading))
            adapter.setDrawable(layered)
            // Only the end state is scheduled; the fade itself is driven from draw(), since nothing
            // repaints these views between animator frames.
            layered.scheduleSelf({ if (adapter.currentDrawable === layered) adapter.setDrawable(current) }, SystemClock.uptimeMillis() + durationMs)
            return true
        }
    }

    /**
     * Fades [inner] out over the content beneath it, re-invalidating from draw() the way
     * TransitionDrawable does. The canvas alpha layer is needed because TextDrawable ignores setAlpha.
     */
    private class FadingDrawable(private val inner: Drawable, private val durationMs: Long) : Drawable() {
        private var startUptime = 0L

        override fun onBoundsChange(bounds: Rect) {
            inner.bounds = bounds
        }

        override fun draw(canvas: Canvas) {
            val now = SystemClock.uptimeMillis()
            if (startUptime == 0L) startUptime = now
            val fraction = ((now - startUptime).toFloat() / durationMs).coerceIn(0f, 1f)
            val alpha = ((1f - fraction) * 255f).toInt()
            if (alpha <= 0) return
            val b = bounds
            @Suppress("DEPRECATION")
            val save = canvas.saveLayerAlpha(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), alpha, Canvas.ALL_SAVE_FLAG)
            inner.draw(canvas)
            canvas.restoreToCount(save)
            invalidateSelf()
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = inner.setColorFilter(colorFilter)
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        override fun getIntrinsicWidth(): Int = inner.intrinsicWidth
        override fun getIntrinsicHeight(): Int = inner.intrinsicHeight
    }

    internal class FadeOverlayDrawable(private val inner: Drawable) : Drawable() {
        var overlayAlpha = 255
            set(value) {
                field = value
                invalidateSelf()
            }

        override fun onBoundsChange(bounds: Rect) {
            inner.bounds = bounds
        }

        override fun draw(canvas: Canvas) {
            if (overlayAlpha == 0) return
            val b = bounds
            @Suppress("DEPRECATION")
            val save = canvas.saveLayerAlpha(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), overlayAlpha, Canvas.ALL_SAVE_FLAG)
            inner.draw(canvas)
            canvas.restoreToCount(save)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = inner.setColorFilter(colorFilter)
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /**
     * [crossfade] fades the letter placeholder out once the avatar lands, and only when the avatar
     * was not already in memory — a load that resolves in the same frame never showed a placeholder
     * to fade. Opt out where the letter is the point, or where the redraw per frame is not worth it.
     *
     * @param onSettled called once this render has landed, or failed — for a screen holding itself back
     * until the avatar is really there instead of revealing the letter placeholder and fading over it.
     * Fires inline when the avatar is already cached, and not at all when the request is superseded.
     * @param roomId the room a user item is shown in, so its avatar follows that room's avatar hiding.
     */
    @UiThread
    fun render(
            matrixItem: MatrixItem,
            imageView: ImageView,
            @DimenRes decodeSize: Int? = null,
            crossfade: Boolean = true,
            roomId: String? = null,
            onSettled: (() -> Unit)? = null,
    ) {
        (imageView.context.staticTimelineHost() ?: TimelineRenderingScope.current())?.let { it.renderAvatar(matrixItem, imageView); onSettled?.invoke(); return }
        renderAt(displayedItem(matrixItem, roomId), imageView, decodeSizePx(imageView, decodeSize), crossfade, onSettled)
    }

    /**
     * [matrixItem] as drawn: without its avatar where "hide avatars where media is hidden" covers it. Rooms and
     * spaces are resolved by every render here; a user item only when given the [roomId] it is shown in.
     */
    fun displayedItem(matrixItem: MatrixItem, roomId: String? = null): MatrixItem {
        val session = activeSessionHolder.getSafeActiveSession() ?: return matrixItem
        val anonymous = (matrixItem as? MatrixItem.UserItem)?.let { item ->
            IdentityPresentation.name(item.id, roomId ?: item.presentationRoomId)?.let { alias ->
                item.copy(displayName = alias, userDisplayName = if (IdentityPresentation.config().sharedAvatar) "?" else alias,
                        avatarUrl = null, avatarDecryption = null, colorPreference = null)
            }
        }
        return (anonymous ?: matrixItem).withAvatarHiddenIn(roomId, session, vectorPreferences)
    }

    /**
     * [summary]'s display item as drawn. A DM's display item is the other user's, which [displayedItem]
     * can't tie back to the room, so anything drawn from a summary goes through here.
     */
    fun displayedItem(summary: RoomSummary, matrixItem: MatrixItem = summary.toDisplayMatrixItem()): MatrixItem {
        return if (shouldHideAvatars(summary, vectorPreferences)) matrixItem.updateAvatar(null) else matrixItem
    }

    /**
     * [sizePx] spares Glide the wait for a layout pass to learn how big to decode. Without it a view
     * that has not been measured yet — a freshly bound row — cannot be served even from memory until
     * the next frame, which is what makes an avatar pop in a moment after its message.
     */
    @UiThread
    fun renderAtSize(matrixItem: MatrixItem, imageView: ImageView, sizePx: Int, crossfade: Boolean = true) {
        (imageView.context.staticTimelineHost() ?: TimelineRenderingScope.current())?.let { it.renderAvatar(matrixItem, imageView); return }
        renderAt(displayedItem(matrixItem), imageView, sizePx.takeIf { it > 0 }, crossfade, onSettled = null)
    }

    private fun renderAt(
            matrixItem: MatrixItem,
            imageView: ImageView,
            sizePx: Int?,
            crossfade: Boolean,
            onSettled: (() -> Unit)?,
    ) {
        imageView.setContentDescription(matrixItem)
        if (matrixItem.avatarUrl.isNullOrEmpty() && avatarDecryption(matrixItem) == null && shapeFor(matrixItem).effect == null) {
            val previous = imageView.getTag(R.id.avatar_renderer_placeholder) as? ViewPlaceholder
            val placeholder = placeholderFor(imageView, matrixItem)
            val entry = imageView.getTag(R.id.avatar_renderer_placeholder) as? ViewPlaceholder
            val activeFade = letterFades[imageView]
            if (activeFade != null && activeFade.entry === entry && imageView.drawable === activeFade.drawable) {
                onSettled?.invoke()
                return
            }
            activeFade?.animator?.cancel()
            val changedColor = previous != null && previous.matrixItem.id == matrixItem.id &&
                    previous.matrixItem.getBestName() == matrixItem.getBestName() && previous.shape == shapeFor(matrixItem) &&
                    previous.color != entry?.color && imageView.drawable === previous.drawable
            if (changedColor) {
                fadeLetterAvatar(imageView, requireNotNull(previous).drawable, placeholder, requireNotNull(entry))
            } else if (imageView.drawable !== placeholder) {
                GlideApp.with(imageView).clear(imageView)
                imageView.setImageDrawable(placeholder)
            }
            onSettled?.invoke()
            return
        }
        GlideApp.with(imageView)
                .loadAvatar(matrixItem, decodeSizePx = sizePx, crossfade = crossfade, reusablePlaceholder = placeholderFor(imageView, matrixItem),
                        archiveFile = im.vector.app.features.timelineexport.archiveAvatarFile(imageView.context, matrixItem.avatarUrl))
                .let { request ->
                    if (onSettled == null) request else request.addListener(SettledListener(onSettled))
                }
                .into(avatarTarget(imageView, matrixItem, sizePx))
    }

    private fun fadeLetterAvatar(imageView: ImageView, previous: Drawable, next: Drawable, entry: ViewPlaceholder) {
        val fading = FadeOverlayDrawable(previous)
        val layered = LayerDrawable(arrayOf(next, fading))
        imageView.setImageDrawable(layered)
        lateinit var animator: ValueAnimator
        animator = ValueAnimator.ofInt(255, 0).apply {
            duration = FADE_MS
            addUpdateListener {
                fading.overlayAlpha = it.animatedValue as Int
                imageView.invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (letterFades[imageView]?.animator !== animator) return
                    letterFades.remove(imageView)
                    fading.overlayAlpha = 255
                    if (imageView.getTag(R.id.avatar_renderer_placeholder) === entry && imageView.drawable === layered) {
                        imageView.setImageDrawable(next)
                    }
                }
            })
        }
        letterFades[imageView] = LetterFade(entry, layered, animator)
        animator.start()
    }

    private class SettledListener(private val onSettled: () -> Unit) : RequestListener<Drawable> {
        override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
            onSettled()
            return false
        }

        override fun onResourceReady(
                resource: Drawable,
                model: Any,
                target: Target<Drawable>?,
                dataSource: DataSource,
                isFirstResource: Boolean,
        ): Boolean {
            onSettled()
            return false
        }
    }

    // Clips avatars to the configured shape (circle / rounded square / square) for animated drawables
    // and placeholders too — a cross-version replacement for clipToOutline (API 21+). Static images are
    // already shaped by the Glide transforms below and pass through untouched.
    @VisibleForTesting(otherwise = PRIVATE)
    internal fun avatarTarget(
            imageView: ImageView,
            matrixItem: MatrixItem,
            decodeSizePx: Int? = null,
    ): ClippedDrawableImageViewTarget {
        return ClippedDrawableImageViewTarget(
                imageView, shapeFor(matrixItem), animate = vectorPreferences.autoplayAnimatedImages(), renderSizePx = decodeSizePx
        )
    }

    private fun decodeSizePx(imageView: ImageView, @DimenRes decodeSize: Int?) =
            decodeSize?.let { imageView.resources.getDimensionPixelSize(it) }

    // Spaces always render as rounded squares, regardless of the avatar-shape setting.
    internal fun shapeFor(matrixItem: MatrixItem): AvatarShape =
            if (matrixItem is MatrixItem.SpaceItem) AvatarShape.ROUNDED else userAvatarShape()

    internal fun userAvatarShape(): AvatarShape = vectorPreferences.avatarShape()

    private fun avatarTransform(matrixItem: MatrixItem): Transformation<Bitmap> = when (val shape = shapeFor(matrixItem)) {
        // Glide's own transforms for the shapes it can express, so nothing already cached under them
        // has to be redecoded.
        AvatarShape.CIRCLE -> CircleCrop()
        AvatarShape.ROUNDED -> MultiTransformation(CenterCrop(), RoundedCornersPercent(ROUNDED_CORNER_PERCENT))
        AvatarShape.SQUARE -> CenterCrop()
        // An animated shape needs an unshaped square to texture itself with.
        else -> if (shape.isAnimated) CenterCrop() else MultiTransformation(CenterCrop(), ShapeMaskTransformation(shape))
    }

//    fun renderSpace(matrixItem: MatrixItem, imageView: ImageView) {
//        renderSpace(
//                matrixItem,
//                imageView,
//                GlideApp.with(imageView)
//        )
//    }
//
//    @UiThread
//    private fun renderSpace(matrixItem: MatrixItem, imageView: ImageView, glideRequests: GlideRequests) {
//        val placeholder = getSpacePlaceholderDrawable(matrixItem)
//        val resolvedUrl = resolvedUrl(matrixItem.avatarUrl)
//        glideRequests
//                .load(resolvedUrl)
//                .transform(MultiTransformation(CenterCrop(), RoundedCorners(dimensionConverter.dpToPx(8))))
//                .placeholder(placeholder)
//                .into(DrawableImageViewTarget(imageView))
//    }

    fun clear(imageView: ImageView) {
        // It can be called after recycler view is destroyed, just silently catch
        tryOrNull { GlideApp.with(imageView).clear(imageView) }
    }

    @UiThread
    fun render(matrixItem: MatrixItem, imageView: ImageView, glideRequests: GlideRequests) {
        imageView.setContentDescription(matrixItem)
        render(
                glideRequests,
                matrixItem,
                avatarTarget(imageView, matrixItem),
        )
    }

    @UiThread
    fun render(matrixItem: MatrixItem, localUri: Uri?, imageView: ImageView, target: Target<Drawable>? = null) {
        imageView.setContentDescription(matrixItem)
        val placeholder = placeholderFor(imageView, matrixItem)
        GlideApp.with(imageView)
                .load(localUri)
                .optionalTransform(avatarTransform(matrixItem))
                .placeholder(placeholder)
                .into(target ?: avatarTarget(imageView, matrixItem))
    }

    @UiThread
    fun render(mappedContact: MappedContact, imageView: ImageView) {
        // Create a Fake MatrixItem, for the placeholder
        val matrixItem = MatrixItem.UserItem(
                // Need an id starting with @
                id = "@${mappedContact.displayName}",
                displayName = mappedContact.displayName,
        )

        val placeholder = getPlaceholderDrawable(matrixItem)
        GlideApp.with(imageView)
                .load(mappedContact.photoURI)
                .optionalTransform(avatarTransform(matrixItem))
                .placeholder(placeholder)
                .into(avatarTarget(imageView, matrixItem))
    }

    @UiThread
    fun render(profileInfo: LoginProfileInfo, imageView: ImageView) {
        // Create a Fake MatrixItem, for the placeholder
        val matrixItem = MatrixItem.UserItem(
                // Need an id starting with @
                id = profileInfo.matrixId,
                displayName = profileInfo.displayName,
        )

        val placeholder = getPlaceholderDrawable(matrixItem)
        GlideApp.with(imageView)
                .load(profileInfo.fullAvatarUrl)
                .optionalTransform(avatarTransform(matrixItem))
                .placeholder(placeholder)
                .into(avatarTarget(imageView, matrixItem))
    }

    @UiThread
    fun render(
            glideRequests: GlideRequests,
            matrixItem: MatrixItem,
            target: Target<Drawable>,
            forceCircle: Boolean = false,
            roomId: String? = null,
    ) {
        glideRequests.loadAvatar(displayedItem(matrixItem, roomId), forceCircle = forceCircle).into(target)
    }

    @AnyThread
    @Throws
    fun shortcutDrawable(glideRequests: GlideRequests, matrixItem: MatrixItem, iconSize: Int): Bitmap {
        return glideRequests
                .asBitmap()
                .avatarOrText(displayedItem(matrixItem), iconSize)
                .apply(RequestOptions.centerCropTransform())
                .submit(iconSize, iconSize)
                .get()
                .withShapeEffect(matrixItem, iconSize)
    }

    // A launcher icon can't animate, so an animated shape contributes its still frame.
    private fun Bitmap.withShapeEffect(matrixItem: MatrixItem, sizePx: Int): Bitmap {
        val effect = shapeFor(matrixItem).effect ?: return this
        return AvatarEffectDrawables.still(this, effect, sizePx)
    }

    @AnyThread
    @Throws
    fun adaptiveShortcutDrawable(
            glideRequests: GlideRequests,
            matrixItem: MatrixItem, iconSize: Int,
            adaptiveIconSize: Int,
            adaptiveIconOuterSides: Float
    ): Bitmap {
        return glideRequests
                .asBitmap()
                .avatarOrText(displayedItem(matrixItem), iconSize)
                .transform(CenterCrop(), AdaptiveIconTransformation(adaptiveIconSize, adaptiveIconOuterSides))
                .signature(ObjectKey("adaptive-icon-${defaultAvatarFactory.styleFor(matrixItem).name}"))
                .diskCacheStrategy(DiskCacheStrategy.RESOURCE)
                .submit(iconSize, iconSize)
                .get()
    }

    private fun GlideRequest<Bitmap>.avatarOrText(matrixItem: MatrixItem, iconSize: Int): GlideRequest<Bitmap> {
        return this.let {
            avatarDecryption(matrixItem)?.let { decrypt ->
                return it.load(encryptedAvatarData(matrixItem, decrypt, iconSize))
            }
            // A shortcut icon is a Bitmap, and an animated thumbnail has no bitmap decoder to fall to.
            val resolvedUrl = thumbnailUrl(matrixItem.avatarUrl, animated = false)
            if (resolvedUrl != null) {
                it.load(resolvedUrl)
            } else {
                val avatarColor = matrixItemColorProvider.getColor(matrixItem)
                val placeholder = defaultAvatarFactory.create(matrixItem, avatarColor, AvatarShape.SQUARE)
                it.load(placeholder.toBitmap(width = iconSize, height = iconSize))
            }
        }
    }

    private val preloadedAvatars = object : LinkedHashMap<String, Unit>(0, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Unit>) = size > MAX_PRELOADED_AVATARS
    }

    // Warms the request [getCachedDrawable] reads back. Glide's memory-cache key includes the
    // requested size, so an ImageView render (cached under the view's measured size) is not a hit
    // for the pill's unsized one; this fetches so picking a mention draws the avatar right away.
    // Callers sit on rebind paths and building the request is not free, hence the dedupe; if the entry
    // is evicted later the pill just loads asynchronously, as it did before.
    @UiThread
    fun preloadAvatar(glideRequests: GlideRequests, matrixItem: MatrixItem) {
        if (preloadedAvatars.put("${matrixItem.id}|${matrixItem.avatarUrl}", Unit) != null) return
        glideRequests.loadAvatar(displayedItem(matrixItem), forceCircle = true).preload()
    }

    @UiThread
    fun preloadAvatar(matrixItem: MatrixItem, view: View) {
        if (view.context.staticTimelineHost() != null || TimelineRenderingScope.current() != null) return
        preloadAvatar(GlideApp.with(view), matrixItem)
    }

    /**
     * Warms the entry a [renderAtSize] of this size will look for. Cached per requested size, so a warm
     * for one size is not a hit for another — which is why an avatar already on screen elsewhere can
     * still arrive a frame late in a timeline row.
     */
    @UiThread
    fun preloadAvatarAtSize(matrixItem: MatrixItem, view: View, sizePx: Int) {
        if (sizePx <= 0) return
        if (preloadedAvatars.put("${matrixItem.id}|${matrixItem.avatarUrl}|$sizePx", Unit) != null) return
        GlideApp.with(view).loadAvatar(displayedItem(matrixItem), decodeSizePx = sizePx).preload(sizePx, sizePx)
    }

    /** Whether animated avatars should play, for callers that drive an animation themselves. */
    fun animatesAvatars(): Boolean = vectorPreferences.autoplayAnimatedImages()

    @AnyThread
    fun getCachedDrawable(glideRequests: GlideRequests, matrixItem: MatrixItem, forceCircle: Boolean = false, roomId: String? = null): Drawable {
        return glideRequests.loadAvatar(displayedItem(matrixItem, roomId), cacheOnly = true, forceCircle = forceCircle)
                .submit()
                .get()
    }

    private data class ViewPlaceholder(val matrixItem: MatrixItem, val shape: AvatarShape, @ColorInt val color: Int, val drawable: Drawable)

    /**
     * Glide decides whether a rebind is the request it is already serving by comparing placeholders
     * by reference. A fresh letter drawable per bind makes every one of them a new request, so the
     * view is cleared back to the letter and the avatar reloaded — which is the flicker seen when a
     * room list row or a timeline sender rebinds. Memoised per view, keyed by what it draws.
     */
    private fun placeholderFor(imageView: ImageView, matrixItem: MatrixItem): Drawable {
        val shape = shapeFor(matrixItem)
        // The color is part of the key: a sender's chosen color can resolve after an unchanged item first bound.
        val color = matrixItemColorProvider.getColor(matrixItem)
        val previous = imageView.getTag(R.id.avatar_renderer_placeholder) as? ViewPlaceholder
        previous
                ?.takeIf { it.matrixItem == matrixItem && it.shape == shape && it.color == color }
                ?.let { return it.drawable }
        val next = defaultAvatarFactory.create(matrixItem, color, shape)
        imageView.setTag(R.id.avatar_renderer_placeholder, ViewPlaceholder(matrixItem, shape, color, next))
        return next
    }

    @UiThread
    fun renderStatic(matrixItem: MatrixItem, color: Int, bitmap: Bitmap?, imageView: ImageView, style: DefaultAvatarStyle? = null, shapeOverride: AvatarShape? = null, frame: Int? = null) {
        val shape = shapeOverride ?: shapeFor(matrixItem)
        imageView.scaleType = ImageView.ScaleType.FIT_XY
        val drawable = staticDrawable(matrixItem, color, bitmap, style, shape)
        val effect = shape.effect
        if (effect == null) imageView.setImageDrawable(drawable) else {
            val size = (imageView.layoutParams?.width?.takeIf { it > 0 } ?: dimensionConverter.dpToPx(30)).coerceIn(24, 200)
            val texture = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(Canvas(texture))
            val result = AvatarEffectRenderer.renderStill(effect, texture, size, frame ?: effect.heroFrame)
            texture.recycle()
            imageView.setImageDrawable(BitmapDrawable(imageView.resources, result))
        }
    }

    fun staticDrawable(matrixItem: MatrixItem, color: Int, bitmap: Bitmap?, style: DefaultAvatarStyle?, shape: AvatarShape): Drawable {
        return if (bitmap == null) defaultAvatarFactory.create(style ?: defaultAvatarFactory.styleFor(matrixItem), matrixItem.firstLetterOfDisplayName(), color, shape) else {
            val size = minOf(bitmap.width, bitmap.height)
            val square = Bitmap.createBitmap(bitmap, (bitmap.width - size) / 2, (bitmap.height - size) / 2, size, size)
            ShapeClipDrawable(BitmapDrawable(dimensionConverter.resources, square), shape)
        }
    }

    @AnyThread
    fun getPlaceholderDrawable(matrixItem: MatrixItem, forceCircle: Boolean = false): Drawable {
        val avatarColor = matrixItemColorProvider.getColor(matrixItem)
        val shape = if (forceCircle) AvatarShape.CIRCLE else shapeFor(matrixItem)
        return defaultAvatarFactory.create(matrixItem, avatarColor, shape)
    }

    // PRIVATE API *********************************************************************************

    private fun GlideRequests.loadAvatar(
            matrixItem: MatrixItem,
            cacheOnly: Boolean = false,
            decodeSizePx: Int? = null,
            forceCircle: Boolean = false,
            crossfade: Boolean = false,
            reusablePlaceholder: Drawable? = null,
            archiveFile: java.io.File? = null,
    ): GlideRequest<Drawable> {
        val placeholder = reusablePlaceholder ?: getPlaceholderDrawable(matrixItem, forceCircle)
        val transformation = if (forceCircle) CircleCrop() else avatarTransform(matrixItem)
        val autoplay = vectorPreferences.autoplayAnimatedImages()

        // A required Bitmap transform fails animated (WebP / APNG) loads outright; the target shapes those instead.
        // dontAnimate asks the decoders that can for a still bitmap, which the shape can be baked into.
        // The target drops the crossfade for drawables needing its runtime clipping (animated ones):
        // the transition path bypasses setResource, where that clip is applied.
        fun requestFor(model: Any?, retrieveFromCacheOnly: Boolean) = load(model)
                .optionalTransform(transformation)
                .placeholder(placeholder)
                .onlyRetrieveFromCache(retrieveFromCacheOnly)
                .let { if (decodeSizePx != null) it.override(decodeSizePx) else it }
                .let { if (autoplay) it else it.dontAnimate() }
                .let {
                    if (crossfade && !PerformanceMode.enabled) {
                        it.transition(DrawableTransitionOptions.with(FadeOutPlaceholderFactory(FADE_MS, placeholder)))
                    } else {
                        it
                    }
                }

        if (archiveFile != null) return requestFor(archiveFile, false)
        avatarDecryption(matrixItem)?.let { decrypt ->
            return requestFor(encryptedAvatarData(matrixItem, decrypt, THUMBNAIL_SIZE), cacheOnly)
        }

        // Once every attempt is cache-only the two still ones are the same request.
        val attempts = avatarAttempts(matrixItem.avatarUrl, autoplay)
                ?.let { if (cacheOnly) it.distinctBy(ThumbnailAttempt::url) else it }
                ?: return requestFor(null, cacheOnly)
        val remember = RememberServedVariant(thumbnailVariants, matrixItem.avatarUrl.orEmpty())
        val remote = chainAttempts(
                attempts,
                load = { requestFor(it.url, cacheOnly || it.cacheOnly).addListener(remember) },
                fallingBackTo = { request, fallback -> request.error(fallback) },
        )
        val local = activeSessionHolder.getSafeActiveSession()?.fileService()
                ?.getLocalFileFor(matrixItem.avatarUrl, null, null)
        return if (local != null) requestFor(local, cacheOnly).error(remote) else remote
    }

    @VisibleForTesting(otherwise = PRIVATE)
    internal fun avatarAttempts(
            avatarUrl: String?,
            autoplay: Boolean = vectorPreferences.autoplayAnimatedImages(),
    ): List<ThumbnailAttempt>? {
        val attempts = thumbnailAttempts(autoplay) { animated -> thumbnailUrl(avatarUrl, animated) } ?: return null
        // Only a request Glide can answer from memory resolves without putting the placeholder up first.
        val served = avatarUrl?.let(thumbnailVariants::servedBy) ?: return attempts
        return attempts.sortedByDescending { it.url == served }
    }

    private fun thumbnailUrl(avatarUrl: String?, animated: Boolean): String? {
        return activeSessionHolder.getSafeActiveSession()?.contentUrlResolver()
                ?.resolveThumbnail(avatarUrl, THUMBNAIL_SIZE, THUMBNAIL_SIZE, ContentUrlResolver.ThumbnailMethod.SCALE, animated)
    }

    /**
     * How to decrypt this item's avatar: what it carries, or — for an item built from a bare url, like a
     * room summary's avatar column — whichever override that url belongs to.
     */
    private fun avatarDecryption(matrixItem: MatrixItem): ElementToDecrypt? =
            matrixItem.avatarDecryption ?: ProfileOverrides.avatarDecryptionForUrl(matrixItem.avatarUrl)

    private fun encryptedAvatarData(matrixItem: MatrixItem, decrypt: ElementToDecrypt, sizePx: Int) =
            ImageContentRenderer.Data(
                    eventId = "profile-override-${matrixItem.id}",
                    filename = "avatar",
                    mimeType = null,
                    url = matrixItem.avatarUrl,
                    elementToDecrypt = decrypt,
                    height = null,
                    maxHeight = sizePx,
                    width = null,
                    maxWidth = sizePx,
            )

    /**
     * Accessibility management.
     */
    private fun ImageView.setContentDescription(matrixItem: MatrixItem) {
        // Do not set contentDescription if the ImageView should be ignored regarding accessibility.
        if (ViewCompat.isImportantForAccessibility(this).not()) return
        when (matrixItem) {
            is MatrixItem.SpaceItem -> {
                contentDescription = stringProvider.getString(CommonStrings.avatar_of_space, matrixItem.getBestName())
            }
            is MatrixItem.RoomAliasItem,
            is MatrixItem.RoomItem -> {
                contentDescription = stringProvider.getString(CommonStrings.avatar_of_room, matrixItem.getBestName())
            }
            is MatrixItem.UserItem -> {
                contentDescription = stringProvider.getString(CommonStrings.avatar_of_user, matrixItem.getBestName())
            }
            is MatrixItem.EveryoneInRoomItem,
            is MatrixItem.EventItem -> {
                // NA
            }
        }
    }
}
