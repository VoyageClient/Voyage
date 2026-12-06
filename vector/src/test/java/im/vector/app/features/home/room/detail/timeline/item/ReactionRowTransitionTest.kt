/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.item

import android.animation.ValueAnimator
import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.isVisible
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ReactionRowTransitionTest {

    @Test
    fun additionMakesSpaceBeforeRevealingThePills() {
        val fixture = Fixture()
        fixture.show(emptyList())
        fixture.layout()
        fixture.show(listOf("👍"))

        assertEquals(0f, fixture.row.alpha, 0f)
        assertEquals(0, fixture.row.layoutParams.height)

        fixture.layout()
        fixture.seekToMiddle()
        assertEquals(0f, fixture.row.alpha, 0f)
        assertTrue(fixture.row.layoutParams.height in 1 until 40)

        fixture.finishPhase()
        fixture.seekToMiddle()
        assertTrue(fixture.row.alpha > 0f && fixture.row.alpha < 1f)
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, fixture.row.layoutParams.height)
        fixture.finishPhase()
        assertEquals(1f, fixture.row.alpha, 0f)
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, fixture.row.layoutParams.height)
        assertEquals(1, fixture.row.childCount)
    }

    @Test
    fun removalFadesThePillsBeforeCollapsingTheSpace() {
        val fixture = Fixture()
        fixture.show(listOf("👍"))
        fixture.layout()
        fixture.show(emptyList())

        fixture.seekToMiddle()
        assertTrue(fixture.row.alpha > 0f && fixture.row.alpha < 1f)
        assertEquals(1, fixture.row.childCount)
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, fixture.row.layoutParams.height)

        fixture.finishPhase()
        fixture.seekToMiddle()
        assertEquals(0f, fixture.row.alpha, 0f)
        assertEquals(0, fixture.row.childCount)
        assertTrue(fixture.row.layoutParams.height in 1 until 40)

        fixture.finishPhase()
        assertFalse(fixture.row.isVisible)
        assertEquals(1f, fixture.row.alpha, 0f)
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, fixture.row.layoutParams.height)
    }

    @Test
    fun detachingFinishesAPendingReactionChange() {
        val fixture = Fixture()
        fixture.show(listOf("👍"))
        fixture.layout()
        fixture.show(emptyList())
        fixture.parent.removeView(fixture.row)

        assertEquals(0, fixture.row.childCount)
        assertFalse(fixture.row.isVisible)
        assertEquals(1f, fixture.row.alpha, 0f)
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, fixture.row.layoutParams.height)
    }

    private class Fixture {
        private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val parent = FrameLayout(activity)
        val row = FrameLayout(activity)
        private val transition: ReactionRowTransition

        init {
            activity.setContentView(parent)
            parent.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            ReflectionHelpers.setStaticField(ValueAnimator::class.java, "sDurationScale", 1f)
            transition = ReactionRowTransition(row)
        }

        fun show(keys: List<String>) {
            transition.update(keys) {
                row.removeAllViews()
                keys.forEach {
                    row.addView(View(activity), FrameLayout.LayoutParams(40, 40))
                }
            }
        }

        fun layout() {
            val size = View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY)
            parent.measure(size, size)
            parent.layout(0, 0, 240, 240)
            parent.viewTreeObserver.dispatchOnPreDraw()
        }

        fun seekToMiddle() {
            val animator = activeAnimator()
            animator.currentPlayTime = animator.duration / 2
        }

        fun finishPhase() = activeAnimator().end()

        private fun activeAnimator(): ValueAnimator =
                checkNotNull(ReflectionHelpers.getField<ValueAnimator?>(transition, "animator")) {
                    "No running animation. Height: ${row.layoutParams.height}, width: ${row.width}, alpha: ${row.alpha}"
                }
    }
}
