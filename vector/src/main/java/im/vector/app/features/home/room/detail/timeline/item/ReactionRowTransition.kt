/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.item

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.ViewGroup
import androidx.core.view.OneShotPreDrawListener
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible

internal class ReactionRowTransition(private val row: ViewGroup) : View.OnAttachStateChangeListener {

    private val naturalHeight = row.layoutParams.height
    private val naturalMargin = (row.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
    private var targetKeys: List<String>? = null
    private var pendingBind: (() -> Unit)? = null
    private var preDraw: OneShotPreDrawListener? = null
    private var animator: ValueAnimator? = null

    init {
        row.addOnAttachStateChangeListener(this)
    }

    override fun onViewAttachedToWindow(view: View) = Unit

    override fun onViewDetachedFromWindow(view: View) {
        pendingBind?.invoke()
        cancel()
        restoreLayout()
        row.isVisible = !targetKeys.isNullOrEmpty()
    }

    fun update(keys: List<String>, bind: () -> Unit) {
        if (keys == targetKeys) {
            if (pendingBind == null) bind() else pendingBind = bind
            return
        }

        val shouldAnimate = targetKeys != null &&
                ViewCompat.isAttachedToWindow(row) &&
                (row.parent as? View)?.let(ViewCompat::isLaidOut) == true
        val height = if (row.isVisible) row.layoutParams.height.takeIf { it >= 0 } ?: row.height else 0
        val margin = if (row.isVisible) (row.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0 else 0
        val alpha = row.alpha
        cancel()
        targetKeys = keys

        if (!shouldAnimate) {
            bind()
            restoreLayout()
            row.isVisible = keys.isNotEmpty()
            return
        }

        pendingBind = bind
        if (height > 0 && alpha > 0f) {
            animate(FADE_OUT_MS, { row.alpha = alpha * (1f - it) }) { replaceContent(keys, height, margin) }
        } else {
            replaceContent(keys, height, margin)
        }
    }

    private fun replaceContent(keys: List<String>, fromHeight: Int, fromMargin: Int) {
        row.alpha = 0f
        setSize(fromHeight, fromMargin)
        pendingBind?.invoke()
        pendingBind = null
        row.isVisible = true
        if (keys.isEmpty()) {
            resize(fromHeight, fromMargin, 0, 0) {
                row.isVisible = false
                restoreLayout()
            }
        } else {
            // A previously hidden row needs a layout pass to receive its actual available width.
            preDraw = OneShotPreDrawListener.add(row) {
                preDraw = null
                row.measure(
                        View.MeasureSpec.makeMeasureSpec(row.width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                resize(fromHeight, fromMargin, row.measuredHeight, naturalMargin) {
                    setSize(naturalHeight, naturalMargin)
                    animate(FADE_IN_MS, { row.alpha = it }) { row.alpha = 1f }
                }
            }
        }
    }

    private fun resize(fromHeight: Int, fromMargin: Int, height: Int, margin: Int, finished: () -> Unit) {
        if (fromHeight == height && fromMargin == margin) {
            finished()
            return
        }
        animate(RESIZE_MS, { fraction ->
            setSize(
                    fromHeight + ((height - fromHeight) * fraction).toInt(),
                    fromMargin + ((margin - fromMargin) * fraction).toInt(),
            )
        }, finished)
    }

    private fun setSize(height: Int, margin: Int) {
        val params = row.layoutParams
        val margins = params as? ViewGroup.MarginLayoutParams
        if (params.height == height && (margins == null || margins.bottomMargin == margin)) return
        params.height = height
        margins?.bottomMargin = margin
        row.layoutParams = params
    }

    private fun animate(durationMs: Long, frame: (Float) -> Unit, finished: () -> Unit) {
        val animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            addUpdateListener { frame(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    animator = null
                    finished()
                }
            })
        }
        animator = animation
        animation.start()
    }

    fun reset() {
        row.removeOnAttachStateChangeListener(this)
        cancel()
        targetKeys = null
        restoreLayout()
    }

    private fun restoreLayout() {
        setSize(naturalHeight, naturalMargin)
        row.alpha = 1f
    }

    private fun cancel() {
        animator?.removeAllListeners()
        animator?.cancel()
        animator = null
        preDraw?.removeListener()
        preDraw = null
        pendingBind = null
    }

    private companion object {
        const val FADE_OUT_MS = 90L
        const val RESIZE_MS = 200L
        const val FADE_IN_MS = 120L
    }
}
