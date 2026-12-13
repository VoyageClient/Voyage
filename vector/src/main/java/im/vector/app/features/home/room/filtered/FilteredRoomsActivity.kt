/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.filtered

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.widget.SearchView
import androidx.fragment.app.FragmentManager
import dagger.hilt.android.AndroidEntryPoint
import im.vector.app.core.extensions.commitTransaction
import im.vector.app.core.extensions.toMvRxBundle
import im.vector.app.core.platform.VectorBaseActivity
import im.vector.app.databinding.ActivityFilteredRoomsBinding
import im.vector.app.features.home.RoomListDisplayMode
import im.vector.app.features.home.room.detail.timeline.tools.setupUserTextInput
import im.vector.app.features.home.room.list.RoomListFragment
import im.vector.app.features.home.room.list.RoomListParams

@AndroidEntryPoint
class FilteredRoomsActivity : VectorBaseActivity<ActivityFilteredRoomsBinding>() {

    override fun getBinding() = ActivityFilteredRoomsBinding.inflate(layoutInflater)

    override fun getCoordinatorLayout() = views.coordinatorLayout

    override val rootView: View
        get() = views.coordinatorLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupToolbar(views.filteredRoomsToolbar)
                .allowBack()
        views.setupRoomPicker(supportFragmentManager)
        views.filteredRoomsSearchView.requestFocus()
    }

    companion object {
        fun newIntent(context: Context): Intent {
            return Intent(context, FilteredRoomsActivity::class.java)
        }
    }
}

internal fun ActivityFilteredRoomsBinding.setupRoomPicker(manager: FragmentManager, multiSelect: Boolean = false) {
    val containerId = filteredRoomsFragmentContainer.id
    if (manager.findFragmentById(containerId) == null) {
        val params = RoomListParams(RoomListDisplayMode.FILTERED, multiSelect)
        manager.commitTransaction {
            replace(containerId, RoomListFragment::class.java, params.toMvRxBundle())
        }
    }
    filteredRoomsSearchView.setupUserTextInput()
    filteredRoomsSearchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
        override fun onQueryTextSubmit(query: String) = true

        override fun onQueryTextChange(newText: String): Boolean {
            (manager.findFragmentById(containerId) as? RoomListFragment)?.filterRoomsWith(newText)
            return true
        }
    })
}
