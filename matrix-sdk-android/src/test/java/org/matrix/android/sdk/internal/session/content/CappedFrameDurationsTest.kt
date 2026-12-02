/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.content

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class CappedFrameDurationsTest {

    @Test
    fun `halving the rate merges every other frame into its predecessor`() {
        val capped = cappedFrameDurations(IntArray(6) { 20 }, 25)
        assertArrayEquals(intArrayOf(40, 0, 40, 0, 40, 0), capped)
    }

    @Test
    fun `a cap above the source rate keeps every frame`() {
        val source = intArrayOf(100, 50, 200, 10)
        assertArrayEquals(source, cappedFrameDurations(source, 120))
    }

    @Test
    fun `total duration is preserved for uneven timing`() {
        val source = intArrayOf(33, 34, 33, 33, 34, 33, 100, 10, 10, 10)
        val capped = cappedFrameDurations(source, 12)
        assertEquals(source.sum(), capped.sum())
        assertEquals(source[0] > 0, capped[0] > 0)
    }
}
