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
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.widget.TextView
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.ViewCompat
import com.bumptech.glide.request.target.SimpleTarget
import com.bumptech.glide.request.transition.Transition
import im.vector.app.R
import im.vector.app.core.glide.GlideApp
import im.vector.app.core.glide.SourceApngDrawable
import im.vector.app.core.ui.PerformanceMode
import im.vector.app.features.home.room.detail.timeline.render.TimelineRenderingScope
import im.vector.app.features.imagepack.EmoteFrameCache
import im.vector.app.features.reactions.EmojiDrawView
import im.vector.lib.core.utils.epoxy.charsequence.ContentHashedSpan
import org.matrix.android.sdk.api.session.room.send.MatrixEmoteSpan
import java.lang.ref.WeakReference
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Reserves a square the height of the surrounding text so emotes fit without reflowing the message.
 */
class EmoteImageSpan(
        override val shortcode: String,
        override val mxcUrl: String,
        override val body: String?,
        private val resolvedUrl: String?,
        private val bitmapProvider: (() -> Bitmap?)? = null,
) : ReplacementSpan(), MatrixEmoteSpan, ContentHashedSpan {

    companion object {
        fun setDebugPlaceholders(enabled: Boolean) = EmoteFade.setDebugPlaceholders(enabled)
    }

    override fun contentHash(): Int = mxcUrl.hashCode()

    internal fun copyForBinding() = EmoteImageSpan(shortcode, mxcUrl, body, resolvedUrl, bitmapProvider)

    internal fun isBoundElsewhere(view: TextView): Boolean = tv != null && tv?.get() !== view

    private var drawable: Drawable? = null
    private var cachedFrame: Drawable? = null
    private var frameCached = false
    private var tv: WeakReference<TextView>? = null
    private var framePosted = false
    private val fade = EmoteFade {
        // Updating a selectable span can reflow the text synchronously.
        val view = tv?.get()
        if (view?.containsSpan(this) == true && !framePosted) {
            framePosted = true
            ViewCompat.postOnAnimation(view) {
                framePosted = false
                repaint()
            }
        }
    }

    // We draw the drawable ourselves (not via an ImageView), so we must relay its frame invalidations to
    // the TextView and drive scheduled frames — otherwise animated WebP/GIF emotes never advance (and some
    // don't render their first frame at all until started).
    private val drawableCallback = object : Drawable.Callback {
        override fun invalidateDrawable(who: Drawable) {
            repaint()
        }

        override fun scheduleDrawable(who: Drawable, what: Runnable, time: Long) {
            tv?.get()?.postDelayed(what, time - SystemClock.uptimeMillis())
        }

        override fun unscheduleDrawable(who: Drawable, what: Runnable) {
            tv?.get()?.removeCallbacks(what)
        }
    }

    private val target = object : SimpleTarget<Drawable>() {
        override fun onResourceReady(resource: Drawable, transition: Transition<in Drawable>?) {
            drawable = resource
            resource.callback = drawableCallback
            (resource as? Animatable)?.start()
            repaint()
        }
    }

    private val bitmapTarget = object : SimpleTarget<Bitmap>() {
        override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
            val textView = tv?.get() ?: return
            drawable = BitmapDrawable(textView.resources, resource)
            cachedFrame = null
            EmoteFrameCache.put(mxcUrl, resource)
            frameCached = true
            repaint()
        }
    }

    private fun repaint() {
        tv?.get()?.takeIf { it.containsSpan(this) }?.repaintSpan(this)
    }

    private fun TextView.containsSpan(span: EmoteImageSpan): Boolean =
            ((text as? Spanned)?.getSpanStart(span) ?: -1) >= 0

    internal fun bind(textView: TextView) {
        if (tv?.get() !== textView) {
            tv = WeakReference(textView)
            fade.bind()
        }
        if (bitmapProvider != null) return
        if (drawable == null && cachedFrame == null) {
            cachedFrame = EmoteFrameCache.get(mxcUrl)?.toDrawable(textView.resources)
            frameCached = cachedFrame != null
        }
        if (PerformanceMode.enabled) {
            // An animated emote redraws its whole TextView every frame; decode a single static frame instead.
            GlideApp.with(textView).asBitmap().load(resolvedUrl).into(bitmapTarget)
        } else {
            GlideApp.with(textView).load(resolvedUrl).into(target)
        }
    }

    // Exactly the line's integer metrics, so emotes on consecutive lines tile with no seam.
    private fun boxSize(paintFm: Paint.FontMetricsInt): Int {
        return (paintFm.descent - paintFm.ascent).coerceAtLeast(1)
    }

    private val placeholderDst = RectF()

    // The "❓" fallback is itself an emoji, which drawText can't render under Twemoji; use its sprite then.
    private fun drawPlaceholder(canvas: Canvas, x: Float, y: Int, paint: Paint) {
        val sprite = EmojiDrawView.twemojiResolver?.invoke(EMOTE_PLACEHOLDER)
        if (sprite == null) {
            canvas.drawText(EMOTE_PLACEHOLDER, 0, EMOTE_PLACEHOLDER.length, x, y.toFloat(), paint)
            return
        }
        val paintFm = paint.fontMetricsInt
        val box = boxSize(paintFm)
        val boxTop = (y + paintFm.ascent).toFloat()
        placeholderDst.set(x, boxTop, x + box, boxTop + box)
        canvas.drawBitmap(sprite, null, placeholderDst, paint)
    }

    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        val paintFm = paint.fontMetricsInt
        if (fm != null) {
            fm.ascent = paintFm.ascent
            fm.top = fm.ascent
            fm.descent = paintFm.descent
            fm.bottom = fm.descent
        }
        return boxSize(paintFm)
    }

    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val dr = if (bitmapProvider == null) {
            drawable?.takeUnless { it is SourceApngDrawable && !it.hasFrame }
                    ?.also { cachedFrame = null } ?: cachedFrame
        } else {
            bitmapProvider.invoke()?.let { BitmapDrawable(it) }
        }
        val imageAlpha = fade.imageAlpha(dr != null, tv?.get() != null && !TimelineRenderingScope.isManualDrawing())
        if (imageAlpha < 255) {
            if (imageAlpha == 0) {
                drawPlaceholder(canvas, x, y, paint)
            } else {
                val box = boxSize(paint.fontMetricsInt)
                val layer = canvas.saveLayerAlpha(x, y - box.toFloat(), x + box, y + box.toFloat(), 255 - imageAlpha, Canvas.ALL_SAVE_FLAG)
                drawPlaceholder(canvas, x, y, paint)
                canvas.restoreToCount(layer)
            }
        }
        if (dr == null || imageAlpha == 0) return
        if (bitmapProvider == null && !frameCached) {
            // Animated emotes can deliver a drawable before decoding the first frame.
            EmoteFrameCache.snapshot(dr)?.let {
                EmoteFrameCache.put(mxcUrl, it)
                frameCached = true
            }
        }
        val paintFm = paint.fontMetricsInt
        val box = boxSize(paintFm)
        // Fit-centre within the reserved square, preserving aspect ratio.
        val intrinsicW = dr.intrinsicWidth.takeIf { it > 0 } ?: box
        val intrinsicH = dr.intrinsicHeight.takeIf { it > 0 } ?: box
        val scale = min(box.toFloat() / intrinsicW, box.toFloat() / intrinsicH)
        val w = (intrinsicW * scale).roundToInt().coerceAtLeast(1)
        val h = (intrinsicH * scale).roundToInt().coerceAtLeast(1)
        dr.setBounds(0, 0, w, h)
        val left = x + (box - w) / 2f
        val imageTop = y + paintFm.ascent + (box - h) / 2f
        if (imageAlpha < 255) {
            // Glide can share a drawable between spans. Apply opacity only to this draw.
            canvas.saveLayerAlpha(left, imageTop, left + w, imageTop + h, imageAlpha, Canvas.ALL_SAVE_FLAG)
        } else {
            canvas.save()
        }
        canvas.translate(left, imageTop)
        dr.draw(canvas)
        canvas.restore()
    }
}

/**
 * Loads the images for any custom-emote spans in this TextView's text (e.g. a room-list preview),
 * so they render inline instead of showing the bare U+FFFC placeholder.
 */
fun TextView.bindEmoteImageSpans() {
    val spanned = text as? Spanned ?: return
    spanned.copyEmoteImageSpans { it.isBoundElsewhere(this) }?.let { text = it }
    val current = text as? Spanned ?: return
    current.getSpans(0, current.length, EmoteImageSpan::class.java).forEach { it.bind(this) }
}

internal fun Spanned.copyEmoteImageSpans(shouldCopy: (EmoteImageSpan) -> Boolean = { true }): SpannableStringBuilder? {
    val emotes = getSpans(0, length, EmoteImageSpan::class.java).filter(shouldCopy)
    if (emotes.isEmpty()) return null
    return SpannableStringBuilder(this).apply {
        emotes.forEach { span ->
            removeSpan(span)
            setSpan(
                    span.copyForBinding(),
                    this@copyEmoteImageSpans.getSpanStart(span),
                    this@copyEmoteImageSpans.getSpanEnd(span),
                    this@copyEmoteImageSpans.getSpanFlags(span)
            )
        }
    }
}

/**
 * Drops the style's extra line spacing while [text] holds emotes, so a picture drawn with several lines of
 * emotes stacks flush. Call before changing the text size: on API < 16 the default is derived from it.
 */
fun TextView.applyEmoteLineSpacing(text: CharSequence?) {
    val default = getTag(R.id.emote_default_line_spacing) as? Float
            ?: (lineHeight - paint.getFontMetricsInt(null)).toFloat().also { setTag(R.id.emote_default_line_spacing, it) }
    val hasEmotes = (text as? Spanned)?.let { it.getSpans(0, it.length, MatrixEmoteSpan::class.java).isNotEmpty() } == true
    setLineSpacing(if (hasEmotes) 0f else default, 1f)
}
