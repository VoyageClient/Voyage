/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.list

import android.widget.ImageView
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.isVisible
import im.vector.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

fun ImageView.renderRoomSelectionCheckbox(isSelected: Boolean) {
    val res = if (isSelected) R.drawable.ic_checkbox_selection_on else R.drawable.ic_checkbox_selection_off
    setImageDrawable(AppCompatResources.getDrawable(context, res))
}

data class RoomSelection(val roomId: String, val selectedIds: StateFlow<Set<String>>)

class RoomSelectionCheckbox(private val view: ImageView) {
    private var job: Job? = null

    fun bind(selection: RoomSelection?, scope: CoroutineScope) {
        job?.cancel()
        view.isVisible = selection != null
        if (selection == null) return
        job = scope.launch(Dispatchers.Main.immediate) {
            selection.selectedIds.map { selection.roomId in it }.distinctUntilChanged().collect {
                view.renderRoomSelectionCheckbox(it)
            }
        }
    }
}
