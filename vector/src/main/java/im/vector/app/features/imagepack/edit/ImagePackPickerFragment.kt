/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.imagepack.edit

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.SearchView
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import com.airbnb.mvrx.args
import dagger.hilt.android.AndroidEntryPoint
import im.vector.app.R
import im.vector.app.core.extensions.cleanup
import im.vector.app.core.extensions.configureWith
import im.vector.app.core.platform.VectorBaseFragment
import im.vector.app.databinding.FragmentIncomingShareBinding
import im.vector.app.features.home.room.detail.timeline.tools.setupUserTextInput
import im.vector.lib.strings.CommonStrings
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import javax.inject.Inject

@AndroidEntryPoint
class ImagePackPickerFragment : VectorBaseFragment<FragmentIncomingShareBinding>(), ImagePackListController.Listener {

    @Inject lateinit var controller: ImagePackListController

    private val pageArgs: ImagePackListArgs by args()
    private val pickerViewModel: ImagePackPickerViewModel by viewModels()

    override fun getBinding(inflater: LayoutInflater, container: ViewGroup?) =
            FragmentIncomingShareBinding.inflate(inflater, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        controller.listener = this
        views.incomingShareRoomList.configureWith(controller)
        views.incomingShareToolbar.setNavigationIcon(R.drawable.ic_back_24dp)
        views.incomingShareToolbar.setNavigationOnClickListener { requireActivity().finish() }
        views.incomingShareSearchView.queryHint = getString(CommonStrings.attachment_viewer_search_packs)
        views.incomingShareSearchView.setupUserTextInput()
        views.incomingShareSearchView.setQuery(pickerViewModel.query, false)
        views.incomingShareSearchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String) = true

            override fun onQueryTextChange(newText: String): Boolean {
                pickerViewModel.query = newText.trim()
                render()
                return true
            }
        })
        render()
        pickerViewModel.state.onEach { render() }
                .launchIn(viewLifecycleOwner.lifecycleScope)
        pickerViewModel.start(pageArgs.pickerSourceRoomId)
    }

    private fun render() {
        val current = pickerViewModel.state.value.data
        if (current == null) {
            controller.setData(null)
            return
        }
        val query = pickerViewModel.query
        val filtered = if (query.isEmpty()) current.packs else current.packs.filter { pack ->
            val name = if (pack.roomId == null) getString(CommonStrings.image_pack_personal_pack) else pack.displayName.orEmpty()
            name.contains(query, ignoreCase = true) || pack.roomDisplayName.orEmpty().contains(query, ignoreCase = true)
        }
        controller.setData(current.copy(packs = filtered, loading = pickerViewModel.state.value.loading))
    }

    override fun onPackClicked(pack: ManagedPack) {
        (requireActivity() as ImagePackListActivity).openStickerEditor(pack)
    }

    override fun onGlobalToggled(pack: ManagedPack, enabled: Boolean) = Unit
    override fun onCreateAccountPack() = Unit
    override fun onCreateRoomPack() = Unit
    override fun onImportPack() = Unit
    override fun onImportTelegram() = Unit

    override fun onDestroyView() {
        controller.listener = null
        views.incomingShareRoomList.cleanup()
        super.onDestroyView()
    }
}
