/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.reactions

import org.amshove.kluent.shouldBeEqualTo
import org.junit.Test

class KeyboardSpaceTrackerTest {

    private val tracker = KeyboardSpaceTracker()

    @Test
    fun `insets path reports the root padding beyond the navigation bar`() {
        insets(top = TOP, bottom = NAV) shouldBeEqualTo 0
        insets(top = TOP, bottom = KEYBOARD) shouldBeEqualTo KEYBOARD - NAV
        insets(top = TOP, bottom = NAV) shouldBeEqualTo 0
    }

    @Test
    fun `stale landscape top padding after rotating back does not shorten later strips`() {
        insets(top = TOP, bottom = KEYBOARD)
        // First portrait passes still carry landscape's status-bar padding.
        insets(top = LANDSCAPE_TOP, bottom = NAV)
        insets(top = TOP, bottom = KEYBOARD) shouldBeEqualTo KEYBOARD - NAV

        insets(top = TOP, bottom = NAV) shouldBeEqualTo 0
    }

    @Test
    fun `insets path ignores a window that shrinks without a keyboard`() {
        insets(top = TOP, bottom = NAV)
        // A multi-window divider drag keeps the width.
        tracker.measure(WIDTH, windowHeight = 1500, rootPaddingBottom = NAV, navigationBarInset = NAV, windowResizesForIme = false) shouldBeEqualTo 0
    }

    @Test
    fun `adjustResize path measures how far the window shrank`() {
        resized(windowHeight = SCREEN - NAV) shouldBeEqualTo 0
        resized(windowHeight = SCREEN - KEYBOARD) shouldBeEqualTo KEYBOARD - NAV
        resized(windowHeight = SCREEN - NAV) shouldBeEqualTo 0
    }

    @Test
    fun `adjustResize path starts over at a new width`() {
        resized(windowHeight = SCREEN - NAV)
        tracker.measure(SCREEN, windowHeight = 1080 - 617, rootPaddingBottom = 0, navigationBarInset = 0, windowResizesForIme = true) shouldBeEqualTo 0
    }

    private fun insets(top: Int, bottom: Int): Int {
        val incoming = SCREEN - top - bottom
        return tracker.measure(WIDTH, incoming + top + bottom, rootPaddingBottom = bottom, navigationBarInset = NAV, windowResizesForIme = false)
    }

    private fun resized(windowHeight: Int) =
            tracker.measure(WIDTH, windowHeight, rootPaddingBottom = 0, navigationBarInset = 0, windowResizesForIme = true)

    companion object {
        private const val WIDTH = 1080
        private const val SCREEN = 2400
        private const val TOP = 121
        private const val LANDSCAPE_TOP = 74
        private const val NAV = 63
        private const val KEYBOARD = 842
    }
}
