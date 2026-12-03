/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.room.send

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipCompressionTrackerTest {

    private val tracker = SkipCompressionTracker()

    @Test
    fun `a request for any of the echoes skips the shared upload`() {
        tracker.request("\$echo2")

        assertTrue(tracker.isRequested(listOf("\$echo1", "\$echo2")))
        assertFalse(tracker.isRequested(listOf("\$other")))
    }

    @Test
    fun `waiting resumes once the echo is requested`() = runTest {
        val waiting = async { tracker.awaitRequest(listOf("\$echo1")) }
        yield()
        assertFalse(waiting.isCompleted)

        tracker.request("\$other")
        yield()
        assertFalse(waiting.isCompleted)

        tracker.request("\$echo1")
        waiting.await()
    }

    @Test
    fun `clearing forgets the request`() {
        tracker.request("\$echo1")
        tracker.clear(listOf("\$echo1"))

        assertFalse(tracker.isRequested(listOf("\$echo1")))
    }
}
