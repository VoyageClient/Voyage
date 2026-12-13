/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.share

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// Keep immediate taps visible until the asynchronously delivered view state catches up.
class PendingCheckboxSelections {
    private val pending = mutableMapOf<String, Boolean>()
    private var committed: Set<String> = emptySet()
    private val current = MutableStateFlow(emptySet<String>())
    val selectedIds: StateFlow<Set<String>> = current

    fun isTicked(id: String) = id in current.value

    fun toggle(id: String) {
        pending[id] = !isTicked(id)
        current.value = applyTo(committed)
    }

    fun commit(selection: Set<String>) {
        committed = selection
        pending.entries.removeAll { (id, ticked) -> selection.contains(id) == ticked }
        current.value = applyTo(selection)
    }

    fun applyTo(selection: Set<String>): Set<String> {
        if (pending.isEmpty()) return selection
        return selection.toMutableSet().apply {
            pending.forEach { (id, ticked) -> if (ticked) add(id) else remove(id) }
        }
    }
}
