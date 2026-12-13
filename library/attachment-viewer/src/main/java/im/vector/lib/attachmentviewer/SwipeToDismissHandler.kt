/*
 * Copyright 2020-2024 New Vector Ltd.
 * Copyright 2018 stfalcon.com
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.lib.attachmentviewer

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.AccelerateInterpolator

internal class SwipeToDismissHandler(
        private val swipeView: View,
        private val onDismiss: () -> Unit,
        private val onSwipeViewMove: (translationY: Float) -> Unit,
        private val shouldAnimateDismiss: () -> Boolean
) {

    private var animation: ValueAnimator? = null

    fun dragTo(translationY: Float) {
        animation?.cancel()
        moveTo(translationY)
    }

    private fun moveTo(translationY: Float) {
        swipeView.translationY = translationY
        onSwipeViewMove(translationY)
    }

    fun release() {
        val height = swipeView.height
        val target = when {
            swipeView.translationY < -height / 4 -> -height.toFloat()
            swipeView.translationY > height / 4 -> height.toFloat()
            else -> 0f
        }
        if (target != 0f && !shouldAnimateDismiss()) {
            onDismiss()
            return
        }

        val animator = ValueAnimator.ofFloat(swipeView.translationY, target)
        animation = animator
        animator.duration = 200L
        animator.interpolator = AccelerateInterpolator()
        animator.addUpdateListener { moveTo(it.animatedValue as Float) }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animator: Animator) {
                animation = null
            }

            override fun onAnimationEnd(animator: Animator) {
                if (animation !== animator) return
                animation = null
                if (target != 0f) onDismiss()
            }
        })
        animator.start()
    }
}
