/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

@file:Suppress("DEPRECATION")

package im.vector.app.features.html

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.widget.ImageView
import androidx.core.graphics.drawable.toDrawable
import com.bumptech.glide.request.target.BitmapImageViewTarget
import im.vector.app.core.glide.AnimatedContentImageViewTarget
import im.vector.app.core.glide.GlideRequest
import im.vector.app.core.glide.SourceApngDrawable
import im.vector.app.features.home.room.detail.timeline.render.TimelineRenderingScope
import im.vector.app.features.home.room.detail.timeline.tools.prepareForDisplay
import im.vector.app.features.imagepack.EmoteFrameCache
import kotlin.math.ceil
import kotlin.math.roundToInt

internal class EmoteImageDrawable(
        private val size: Int,
        private val cachedFrame: Drawable? = null,
) : Drawable(), Drawable.Callback {
    private var resource: Drawable? = null
    val image: Drawable?
        get() = resource?.takeUnless { it is SourceApngDrawable && !it.hasFrame } ?: cachedFrame

    private val redraw = Runnable { invalidateSelf() }
    private val fade = EmoteFade {
        unscheduleSelf(redraw)
        scheduleSelf(redraw, SystemClock.uptimeMillis() + 16)
    }
    private val questionMark by lazy {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size * 0.7f }
        val text = EMOTE_PLACEHOLDER.prepareForDisplay()
        val width = ceil(Layout.getDesiredWidth(text, paint)).toInt().coerceAtLeast(1)
        StaticLayout(text, paint, width, Layout.Alignment.ALIGN_CENTER, 1f, 0f, false)
    }
    private var opacity = 255
    private var filter: ColorFilter? = null

    init {
        fade.bind()
    }

    fun setImage(drawable: Drawable?) {
        if (resource === drawable) return
        resource?.callback = null
        resource = drawable
        drawable?.callback = this
        drawable?.colorFilter = filter
        onBoundsChange(bounds)
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        resource?.let { fitImage(it, bounds) }
        cachedFrame?.let { fitImage(it, bounds) }
    }

    private fun fitImage(drawable: Drawable, bounds: Rect) {
        val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: bounds.width()
        val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: bounds.height()
        if (bounds.isEmpty || width <= 0 || height <= 0) return
        val scale = minOf(bounds.width().toFloat() / width, bounds.height().toFloat() / height)
        val scaledWidth = (width * scale).roundToInt().coerceAtLeast(1)
        val scaledHeight = (height * scale).roundToInt().coerceAtLeast(1)
        val left = bounds.left + (bounds.width() - scaledWidth) / 2
        val top = bounds.top + (bounds.height() - scaledHeight) / 2
        drawable.setBounds(left, top, left + scaledWidth, top + scaledHeight)
    }

    override fun draw(canvas: Canvas) {
        val drawable = image
        val alpha = fade.imageAlpha(drawable != null, !TimelineRenderingScope.isManualDrawing())
        if (alpha < 255) {
            drawWithAlpha(canvas, 255 - alpha) {
                val layout = questionMark
                canvas.translate(bounds.exactCenterX() - layout.width / 2f, bounds.exactCenterY() - layout.height / 2f)
                layout.draw(canvas)
            }
        }
        if (alpha > 0 && drawable != null) drawWithAlpha(canvas, alpha) { drawable.draw(canvas) }
    }

    private inline fun drawWithAlpha(canvas: Canvas, alpha: Int, draw: () -> Unit) {
        val combinedAlpha = alpha * opacity / 255
        val save = if (combinedAlpha == 255) canvas.save() else canvas.saveLayerAlpha(
                bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(),
                combinedAlpha, Canvas.ALL_SAVE_FLAG
        )
        draw()
        canvas.restoreToCount(save)
    }

    override fun setAlpha(alpha: Int) {
        opacity = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        filter = colorFilter
        resource?.colorFilter = colorFilter
        cachedFrame?.colorFilter = colorFilter
        invalidateSelf()
    }

    override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun invalidateDrawable(who: Drawable) = invalidateSelf()
    override fun scheduleDrawable(who: Drawable, what: Runnable, time: Long) = scheduleSelf(what, time)
    override fun unscheduleDrawable(who: Drawable, what: Runnable) = unscheduleSelf(what)
}

private fun ImageView.emoteDrawable(sizeDp: Int, mxcUrl: String?): EmoteImageDrawable {
    val size = (sizeDp * resources.displayMetrics.density).roundToInt()
    return EmoteImageDrawable(size, EmoteFrameCache.get(mxcUrl)?.toDrawable(resources))
}

internal fun GlideRequest<Drawable>.intoEmote(view: ImageView, sizeDp: Int, mxcUrl: String?) {
    val display = view.emoteDrawable(sizeDp, mxcUrl)
    into(object : AnimatedContentImageViewTarget(view, animate = true) {
        override fun onLoadStarted(placeholder: Drawable?) = super.onLoadStarted(display)
        override fun onLoadFailed(errorDrawable: Drawable?) = super.onLoadFailed(display)
        override fun setResource(resource: Drawable?) {
            if (resource != null) display.setImage(resource)
            view.setImageDrawable(display)
        }

        override fun onLoadCleared(placeholder: Drawable?) {
            super.onLoadCleared(placeholder)
            display.setImage(null)
        }
    })
}

internal fun GlideRequest<Bitmap>.intoStillEmote(view: ImageView, sizeDp: Int, mxcUrl: String?) {
    val display = view.emoteDrawable(sizeDp, mxcUrl)
    into(object : BitmapImageViewTarget(view) {
        override fun onLoadStarted(placeholder: Drawable?) = super.onLoadStarted(display)
        override fun onLoadFailed(errorDrawable: Drawable?) = super.onLoadFailed(display)
        override fun setResource(resource: Bitmap?) {
            display.setImage(resource?.toDrawable(view.resources))
            view.setImageDrawable(display)
        }
    })
}
