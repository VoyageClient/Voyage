/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.media

import android.graphics.Canvas
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.graphics.drawable.TransitionDrawable
import android.os.SystemClock
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.request.transition.Transition
import com.bumptech.glide.request.transition.TransitionFactory
import org.matrix.android.sdk.api.debug.DebugLog

/**
 * @param placeholder the request's own placeholder, used as the outgoing layer when the view has
 * nothing on it.
 */
class BlurFadeOutTransitionFactory(
        private val durationMs: Int,
        private val placeholder: Drawable? = null,
) : TransitionFactory<Drawable> {

    override fun build(dataSource: DataSource, isFirstResource: Boolean): Transition<Drawable> =
            Transition { current, adapter ->
                val shown = adapter.currentDrawable
                val previous = (if (shown == null || shown === current) placeholder else shown)?.takeIf { it !== current }
                DebugLog.i { "MEDIADBG fade from=$dataSource first=$isFirstResource shown=${shown?.javaClass?.simpleName}" +
                                " previous=${previous?.javaClass?.simpleName} current=${current.javaClass.simpleName} ms=$durationMs " +
                                "animate=${dataSource != DataSource.MEMORY_CACHE && previous != null}" }
                // A memory hit has no visible wait. Fading it would introduce a loading placeholder
                // on every recycled-view bind, even though the decoded image is already available.
                val drawable = when {
                    dataSource == DataSource.MEMORY_CACHE || previous == null -> current
                    current is Animatable -> AnimatedMediaCrossFade(previous, current, durationMs)
                    else -> TransitionDrawable(arrayOf(previous, current)).apply {
                        isCrossFadeEnabled = true
                        startTransition(durationMs)
                    }
                }
                adapter.setDrawable(drawable)
                true
            }
}

// TransitionDrawable resets child alpha immediately after draw(). A platform GIF can render its
// frame later on the render thread, by which time that alpha is already back at full opacity.
private class AnimatedMediaCrossFade(previous: Drawable, current: Drawable, private val durationMs: Int) :
        TransitionDrawable(arrayOf(previous, current)) {

    private var startedAt = -1L

    override fun draw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        if (startedAt < 0) startedAt = now
        val elapsed = now - startedAt
        val current = getDrawable(1)
        if (elapsed >= durationMs) {
            current.draw(canvas)
            return
        }

        val alpha = (255L * elapsed / durationMs).toInt()
        val previous = getDrawable(0)
        previous.alpha = 255 - alpha
        previous.draw(canvas)
        previous.alpha = 255
        if (alpha > 0) {
            val bounds = current.bounds
            @Suppress("DEPRECATION")
            val layer = canvas.saveLayerAlpha(
                    bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(),
                    alpha, Canvas.ALL_SAVE_FLAG,
            )
            current.draw(canvas)
            canvas.restoreToCount(layer)
        }
        invalidateSelf()
    }
}
