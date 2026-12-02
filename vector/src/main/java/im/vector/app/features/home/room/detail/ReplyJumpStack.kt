/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail

// A source is only remembered once the jump to its target landed; jumping to the current top consumes it.
class ReplyJumpStack {
    private val sources = ArrayDeque<String>()
    private var pendingSource: String? = null
    private var pendingTarget: String? = null

    val top: String? get() = sources.lastOrNull()
    val isEmpty: Boolean get() = sources.isEmpty()

    fun capture(sourceEventId: String?, targetEventId: String, chain: Boolean) {
        if (!chain) sources.clear()
        pendingSource = sourceEventId
        pendingTarget = targetEventId
    }

    fun onNavigate(targetEventId: String) {
        if (pendingTarget != targetEventId) clearPending()
    }

    fun onLanded(eventId: String?, exact: Boolean) {
        if (eventId == null || eventId != pendingTarget) return
        if (exact) {
            if (sources.lastOrNull() == eventId) sources.removeLast()
            pendingSource?.takeIf { it != sources.lastOrNull() }?.let { sources.addLast(it) }
        }
        clearPending()
    }

    fun pop(): String? = sources.removeLastOrNull()

    fun dropWhile(scrolledPast: (String) -> Boolean) {
        while (sources.isNotEmpty() && scrolledPast(sources.last())) sources.removeLast()
    }

    fun clear() {
        sources.clear()
        clearPending()
    }

    private fun clearPending() {
        pendingSource = null
        pendingTarget = null
    }
}
