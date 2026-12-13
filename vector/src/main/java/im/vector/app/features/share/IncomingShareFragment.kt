/*
 * Copyright 2020-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.share

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.annotation.StringRes
import com.airbnb.mvrx.fragmentViewModel
import com.airbnb.mvrx.withState
import dagger.hilt.android.AndroidEntryPoint
import im.vector.app.R
import im.vector.app.core.extensions.registerStartForActivityResult
import im.vector.app.core.platform.VectorBaseFragment
import im.vector.app.core.platform.VectorMenuProvider
import im.vector.app.databinding.ActivityFilteredRoomsBinding
import im.vector.app.features.attachments.ShareIntentHandler
import im.vector.app.features.attachments.preview.AttachmentsPreviewActivity
import im.vector.app.features.attachments.preview.AttachmentsPreviewArgs
import im.vector.app.features.home.room.filtered.setupRoomPicker
import im.vector.app.features.home.room.list.RoomListFragment
import im.vector.lib.strings.CommonStrings
import org.matrix.android.sdk.api.session.room.model.RoomSummary
import javax.inject.Inject

@AndroidEntryPoint
class IncomingShareFragment :
        VectorBaseFragment<ActivityFilteredRoomsBinding>(),
        VectorMenuProvider,
        RoomListFragment.SelectionHost {

    @Inject lateinit var shareIntentHandler: ShareIntentHandler

    private val viewModel: IncomingShareViewModel by fragmentViewModel()
    private var isForwardMode = false
    private val selections = PendingCheckboxSelections()
    override val selectedRoomIds = selections.selectedIds

    override fun getBinding(inflater: LayoutInflater, container: ViewGroup?): ActivityFilteredRoomsBinding {
        return ActivityFilteredRoomsBinding.inflate(inflater, container, false)
    }

    override fun getMenuRes() = R.menu.menu_incoming_share

    override fun handlePrepareMenu(menu: Menu) {
        val sendItem = menu.findItem(R.id.incomingShareSend) ?: return
        val enabled = withState(viewModel) { it.selectedRoomIds.isNotEmpty() }
        sendItem.isEnabled = enabled
        sendItem.icon?.mutate()?.setAlpha(if (enabled) 255 else 100)
        // Long-press forwards without saying where the message came from; the action view only exists post-layout.
        if (isForwardMode) {
            views.filteredRoomsToolbar.post {
                views.filteredRoomsToolbar.findViewById<View>(R.id.incomingShareSend)?.setOnLongClickListener {
                    val allowed = withState(viewModel) { it.selectedRoomIds.isNotEmpty() }
                    if (allowed) viewModel.handle(IncomingShareAction.ShareToSelectedRooms(silent = true))
                    allowed
                }
            }
        }
    }

    override fun handleMenuItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.incomingShareSend -> {
                viewModel.handle(IncomingShareAction.ShareToSelectedRooms())
                true
            }
            else -> false
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        views.setupRoomPicker(childFragmentManager, multiSelect = true)
        setupToolbar(views.filteredRoomsToolbar)
        viewModel.onEach(IncomingShareViewState::selectedRoomIds) { invalidateOptionsMenu() }

        viewModel.observeViewEvents {
            when (it) {
                is IncomingShareViewEvents.ShareToRoom -> handleShareToRoom(it)
                is IncomingShareViewEvents.EditMediaBeforeSending -> handleEditMediaBeforeSending(it)
                is IncomingShareViewEvents.MultipleRoomsShareDone -> handleMultipleRoomsShareDone(it)
                is IncomingShareViewEvents.ForwardDone -> {
                    it.roomId?.let { roomId ->
                        navigator.openRoom(
                                context = requireActivity(),
                                roomId = roomId,
                        )
                    }
                    requireActivity().finish()
                }
                IncomingShareViewEvents.ForwardFailed -> {
                    Toast.makeText(requireContext(), CommonStrings.unable_to_send_message, Toast.LENGTH_LONG).show()
                    requireActivity().finish()
                }
            }
        }

        val intent = vectorBaseActivity.intent
        val forwardItems = IncomingShareActivity.forwardItems(intent)
        isForwardMode = forwardItems != null
        if (isForwardMode) {
            views.filteredRoomsToolbar.setNavigationIcon(R.drawable.ic_back_24dp)
            views.filteredRoomsToolbar.setNavigationOnClickListener { requireActivity().finish() }
        }
        val isShareManaged = if (isForwardMode) {
            viewModel.handle(IncomingShareAction.UpdateSharedData(SharedData.Forward(forwardItems!!)))
            true
        } else when (intent?.action) {
            Intent.ACTION_SEND -> {
                val isShareManaged = handleIncomingShareIntent(intent)
                // Direct share
                if (intent.hasExtra(Intent.EXTRA_SHORTCUT_ID)) {
                    val roomId = intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID)!!
                    viewModel.handle(IncomingShareAction.ShareToRoom(roomId))
                }
                isShareManaged
            }
            Intent.ACTION_SEND_MULTIPLE -> handleIncomingShareIntent(intent)
            else -> false
        }

        if (!isShareManaged) {
            cannotManageShare(CommonStrings.error_handling_incoming_share)
        }
    }

    private fun handleIncomingShareIntent(intent: Intent) = shareIntentHandler.handleIncomingShareIntent(
            intent,
            onFile = {
                val sharedData = SharedData.Attachments(it)
                viewModel.handle(IncomingShareAction.UpdateSharedData(sharedData))
            },
            onPlainText = {
                val sharedData = SharedData.Text(it)
                viewModel.handle(IncomingShareAction.UpdateSharedData(sharedData))
            }
    )

    private fun handleMultipleRoomsShareDone(viewEvent: IncomingShareViewEvents.MultipleRoomsShareDone) {
        requireActivity().let { activity ->
            viewEvent.roomId?.let { roomId ->
                navigator.openRoom(
                        context = activity,
                        roomId = roomId,
                )
            }
            activity.finish()
        }
    }

    private fun handleEditMediaBeforeSending(event: IncomingShareViewEvents.EditMediaBeforeSending) {
        val args = AttachmentsPreviewArgs(event.contentAttachmentData)
        attachmentPreviewActivityResultLauncher.launch(AttachmentsPreviewActivity.newIntent(requireContext(), args))
    }

    private val attachmentPreviewActivityResultLauncher = registerStartForActivityResult {
        val data = it.data ?: return@registerStartForActivityResult
        if (it.resultCode == Activity.RESULT_OK) {
            val sendData = AttachmentsPreviewActivity.getOutput(data)
            val captions = AttachmentsPreviewActivity.getCaptionsOutput(data)
            val spoilers = AttachmentsPreviewActivity.getSpoilersOutput(data)
            viewModel.handle(IncomingShareAction.UpdateSharedData(SharedData.Attachments(sendData, captions, spoilers)))
            // Whichever attachments the sender wanted untouched say so themselves.
            viewModel.handle(IncomingShareAction.ShareMedia(keepOriginalSize = false))
        }
    }

    private fun handleShareToRoom(event: IncomingShareViewEvents.ShareToRoom) {
        navigator.openRoomForSharingAndFinish(requireActivity(), event.roomSummary.roomId, event.sharedData)
    }

    private fun cannotManageShare(@StringRes messageResId: Int) {
        Toast.makeText(requireContext(), messageResId, Toast.LENGTH_LONG).show()
        requireActivity().finish()
    }

    override fun invalidate() = withState(viewModel) {
        selections.commit(it.selectedRoomIds)
    }

    override fun onRoomToggled(room: RoomSummary) {
        selections.toggle(room.roomId)
        viewModel.handle(IncomingShareAction.SelectRoom(room))
    }
}
