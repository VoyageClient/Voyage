/*
 * Copyright 2022-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.list.home

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.ConcatAdapter.Config.StableIdMode
import androidx.recyclerview.widget.LinearLayoutManager
import com.airbnb.epoxy.OnModelBuildFinishedListener
import com.airbnb.mvrx.fragmentViewModel
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import im.vector.app.core.epoxy.LayoutManagerStateRestorer
import im.vector.app.core.extensions.cleanup
import im.vector.app.core.platform.StateView
import im.vector.app.core.platform.VectorBaseFragment
import im.vector.app.core.resources.UserPreferencesProvider
import im.vector.app.core.utils.FirstItemUpdatedObserver
import im.vector.app.databinding.FragmentRoomListBinding
import im.vector.app.features.home.room.list.RoomListAnimator
import im.vector.app.features.home.room.list.RoomListListener
import im.vector.app.features.home.room.list.actions.RoomListQuickActionsBottomSheet
import im.vector.app.features.home.room.list.actions.RoomListQuickActionsSharedAction
import im.vector.app.features.home.room.list.actions.RoomListQuickActionsSharedActionViewModel
import im.vector.app.features.home.room.list.actions.RoomSectionBottomSheet
import im.vector.app.features.home.room.list.actions.RoomTagBottomSheet
import im.vector.app.features.home.room.list.home.header.HomeRoomFilterTab
import im.vector.app.features.home.room.list.home.header.HomeRoomsHeadersController
import im.vector.app.features.home.room.list.home.invites.InvitesActivity
import im.vector.app.features.home.room.list.sections.RoomSectionDialogs
import im.vector.app.features.room.LeaveRoomPrompt
import im.vector.lib.strings.CommonStrings
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.sample
import org.matrix.android.sdk.api.debug.DebugLog
import org.matrix.android.sdk.api.session.room.model.RoomSummary
import org.matrix.android.sdk.api.session.room.model.SpaceChildInfo
import org.matrix.android.sdk.api.session.room.model.tag.RoomTag
import org.matrix.android.sdk.api.session.room.notification.RoomNotificationState
import javax.inject.Inject

@AndroidEntryPoint
class HomeRoomListFragment :
        VectorBaseFragment<FragmentRoomListBinding>(),
        RoomListListener {

    @Inject lateinit var userPreferencesProvider: UserPreferencesProvider
    @Inject lateinit var headersController: HomeRoomsHeadersController
    @Inject lateinit var roomsController: HomeFilteredRoomsController
    @Inject lateinit var pgpDecryptor: im.vector.app.features.pgp.PgpDecryptor
    @Inject lateinit var messageTranslationStore: im.vector.app.features.translation.MessageTranslationStore
    @Inject lateinit var pgpKeyStore: im.vector.app.features.pgp.PgpKeyStore
    @Inject lateinit var matrixItemColorProvider: im.vector.app.features.home.room.detail.timeline.helper.MatrixItemColorProvider
    @Inject lateinit var codeBlockHighlighter: im.vector.app.features.html.highlight.CodeBlockHighlighter
    @Inject lateinit var vectorPreferences: im.vector.app.features.settings.VectorPreferences

    private val roomListViewModel: HomeRoomListViewModel by fragmentViewModel()
    private lateinit var sharedQuickActionsViewModel: RoomListQuickActionsSharedActionViewModel
    private var concatAdapter = ConcatAdapter(
            ConcatAdapter.Config.Builder()
                    .setIsolateViewTypes(true)
                    .setStableIdMode(StableIdMode.ISOLATED_STABLE_IDS).build(),
            emptyList()
    )
    private lateinit var firstItemObserver: FirstItemUpdatedObserver
    private var modelBuildListener: OnModelBuildFinishedListener? = null

    private lateinit var stateRestorer: LayoutManagerStateRestorer
    private var forcedRebuildPending = false

    override fun getBinding(inflater: LayoutInflater, container: ViewGroup?): FragmentRoomListBinding {
        return FragmentRoomListBinding.inflate(inflater, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        views.stateView.contentView = views.roomListView
        views.stateView.state = StateView.State.Loading
        setupObservers()
        setupRecyclerView()
    }

    override fun onStart() {
        super.onStart()

        // Local rooms should not exist anymore when the room list is shown
        roomListViewModel.handle(HomeRoomListAction.DeleteAllLocalRoom)
    }

    override fun onResume() {
        super.onResume()
        // Linked rooms can gain metadata while this list is paused without changing the source room summaries.
        val pillsInvalidated = roomsController.invalidatePillPreviews()
        if (pillsInvalidated || forcedRebuildPending) {
            DebugLog.i { "ROOMPREVIEWDBG resume layout=new pillsInvalidated=$pillsInvalidated pending=$forcedRebuildPending" }
            requestForcedRebuild("resume")
        }
    }

    // A forced rebuild re-renders every loaded room on the main thread (seconds on a large account),
    // so a list hidden behind another screen defers it to onResume instead of freezing that screen.
    private fun requestForcedRebuildWhenVisible(reason: String) {
        if (viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            requestForcedRebuild(reason)
        } else {
            DebugLog.i { "ROOMPREVIEWDBG rebuild deferred layout=new reason=$reason" }
            forcedRebuildPending = true
        }
    }

    private fun requestForcedRebuild(reason: String) {
        DebugLog.i { "ROOMPREVIEWDBG rebuild layout=new reason=$reason" }
        forcedRebuildPending = false
        roomsController.requestForcedModelBuild()
    }

    private fun setupObservers() {
        sharedQuickActionsViewModel = activityViewModelProvider[RoomListQuickActionsSharedActionViewModel::class.java]
        sharedQuickActionsViewModel
                .stream()
                .onEach(::handleQuickActions)
                .launchIn(viewLifecycleOwner.lifecycleScope)

        // Re-render last-message previews once a PGP body finishes decrypting.
        pgpDecryptor.updates
                .sample(300)
                .onEach { requestForcedRebuildWhenVisible("pgp-decrypted") }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        // Same when a last message gets translated / untranslated.
        messageTranslationStore.updates
                .sample(300)
                .onEach { requestForcedRebuildWhenVisible("translation") }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        // Flip the room-list PGP lock the moment the global/per-room toggle changes.
        pgpKeyStore.changes
                .onEach { requestForcedRebuildWhenVisible("pgp-key") }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        vectorPreferences.roomBadgeChanges()
                .onEach { requestForcedRebuildWhenVisible("room-badge") }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        // A preview's pills are built when the model is, so a recolor needs the models rebuilt and
        // not merely re-bound like the rest of the list.
        matrixItemColorProvider.changes
                .drop(1)
                .onEach { requestForcedRebuildWhenVisible("name-colors") }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        // Recolor the code in previews right away, while settings is still in front, so it never shows the swap.
        codeBlockHighlighter.paletteChanges
                .drop(1)
                .onEach { requestForcedRebuild("code-palette") }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        roomListViewModel.observeViewEvents {
            when (it) {
                is HomeRoomListViewEvents.Loading -> showLoading(it.message)
                is HomeRoomListViewEvents.Failure -> showFailure(it.throwable)
                is HomeRoomListViewEvents.SelectRoom -> handleSelectRoom(it, it.isInviteAlreadyAccepted)
                is HomeRoomListViewEvents.PromptDeleteSection -> {
                    RoomSectionDialogs.showDeleteDialog(requireContext(), it.isEmpty) {
                        roomListViewModel.handle(HomeRoomListAction.DeleteSection(it.tag))
                    }
                }
                is HomeRoomListViewEvents.Done -> Unit
            }
        }
    }

    private suspend fun handleQuickActions(quickAction: RoomListQuickActionsSharedAction) {
        when (quickAction) {
            is RoomListQuickActionsSharedAction.NotificationsAllNoisy -> {
                roomListViewModel.handle(HomeRoomListAction.ChangeRoomNotificationState(quickAction.roomId, RoomNotificationState.ALL_MESSAGES_NOISY))
            }
            is RoomListQuickActionsSharedAction.NotificationsAll -> {
                roomListViewModel.handle(HomeRoomListAction.ChangeRoomNotificationState(quickAction.roomId, RoomNotificationState.ALL_MESSAGES))
            }
            is RoomListQuickActionsSharedAction.NotificationsMentionsOnly -> {
                roomListViewModel.handle(HomeRoomListAction.ChangeRoomNotificationState(quickAction.roomId, RoomNotificationState.MENTIONS_ONLY))
            }
            is RoomListQuickActionsSharedAction.NotificationsMute -> {
                roomListViewModel.handle(HomeRoomListAction.ChangeRoomNotificationState(quickAction.roomId, RoomNotificationState.MUTE))
            }
            is RoomListQuickActionsSharedAction.Settings -> {
                navigator.openRoomProfile(requireActivity(), quickAction.roomId)
            }
            is RoomListQuickActionsSharedAction.Favorite -> {
                roomListViewModel.handle(HomeRoomListAction.ToggleTag(quickAction.roomId, RoomTag.ROOM_TAG_FAVOURITE))
            }
            is RoomListQuickActionsSharedAction.LowPriority -> {
                roomListViewModel.handle(HomeRoomListAction.ToggleTag(quickAction.roomId, RoomTag.ROOM_TAG_LOW_PRIORITY))
            }
            is RoomListQuickActionsSharedAction.Tag -> {
                RoomTagBottomSheet.newInstance(quickAction.roomId)
                        .show(childFragmentManager, "ROOM_TAG")
            }
            is RoomListQuickActionsSharedAction.Sections -> {
                RoomSectionBottomSheet.newInstance(quickAction.roomId)
                        .show(childFragmentManager, "ROOM_SECTION")
            }
            is RoomListQuickActionsSharedAction.MarkUnread -> {
                roomListViewModel.handle(HomeRoomListAction.SetMarkedUnread(quickAction.roomId, true))
            }
            is RoomListQuickActionsSharedAction.MarkRead -> {
                roomListViewModel.handle(HomeRoomListAction.MarkRoomAsRead(quickAction.roomId))
            }
            is RoomListQuickActionsSharedAction.Leave -> {
                promptLeaveRoom(quickAction.roomId)
            }
            is RoomListQuickActionsSharedAction.Forget -> {
                MaterialAlertDialogBuilder(requireContext())
                        .setTitle(CommonStrings.room_list_quick_actions_forget)
                        .setMessage(CommonStrings.room_forget_prompt_msg)
                        .setPositiveButton(CommonStrings.room_list_quick_actions_forget) { _, _ ->
                            roomListViewModel.handle(HomeRoomListAction.ForgetRoom(quickAction.roomId))
                        }
                        .setNegativeButton(CommonStrings.action_cancel, null)
                        .show()
            }
        }
    }

    private fun setupRecyclerView() {
        views.stateView.state = StateView.State.Content
        val layoutManager = LinearLayoutManager(requireContext())
        firstItemObserver = FirstItemUpdatedObserver(layoutManager) {
            layoutManager.scrollToPosition(0)
        }
        stateRestorer = LayoutManagerStateRestorer(layoutManager).register()
        views.roomListView.layoutManager = layoutManager
        views.roomListView.itemAnimator = RoomListAnimator()
        layoutManager.recycleChildrenOnDetach = true

        modelBuildListener = OnModelBuildFinishedListener { it.dispatchTo(stateRestorer) }

        roomListViewModel.onEach(HomeRoomListViewState::headersData) {
            headersController.submitData(it)
        }
        roomListViewModel.filteredPagedRoomSummariesLive.livePagedList.observe(viewLifecycleOwner) { roomsList ->
            roomsController.submitRoomsList(roomsList)
        }

        roomListViewModel.filteredPagedRoomSummariesLive.liveBoundaries.observe(viewLifecycleOwner) {
            roomsController.boundaryChange(it)
        }

        roomListViewModel.onEach(HomeRoomListViewState::emptyState) { emptyState ->
            roomsController.submitEmptyStateData(emptyState)
        }

        setUpAdapters()

        views.roomListView.adapter = concatAdapter

        concatAdapter.registerAdapterDataObserver(firstItemObserver)
    }

    override fun invalidate() = Unit

    private fun setUpAdapters() {
        val headersAdapter = headersController.also { controller ->
            controller.invitesClickListener = ::onInvitesCounterClicked
            controller.onFilterChangedListener = ::onRoomFilterChanged
            controller.onSectionLongPressListener = ::onSectionLongPressed
            controller.onCreateSectionListener = ::onCreateSectionClicked
            controller.recentsRoomListener = this
        }.adapter

        val roomsAdapter = roomsController
                .also { controller ->
                    controller.listener = this
                }.adapter

        concatAdapter.addAdapter(headersAdapter)
        concatAdapter.addAdapter(roomsAdapter)
    }

    private suspend fun promptLeaveRoom(roomId: String) {
        val warning = roomListViewModel.getLeaveRoomWarning(roomId)
        LeaveRoomPrompt.show(requireContext(), warning) {
            roomListViewModel.handle(HomeRoomListAction.LeaveRoom(roomId))
        }
    }

    private fun onInvitesCounterClicked() {
        startActivity(Intent(activity, InvitesActivity::class.java))
    }

    private fun onRoomFilterChanged(filter: HomeRoomFilterTab) {
        roomListViewModel.handle(HomeRoomListAction.ChangeRoomFilter(filter))
    }

    private fun onCreateSectionClicked() {
        RoomSectionDialogs.showNameDialog(requireContext(), CommonStrings.room_section_create_title, initialName = null) { name ->
            roomListViewModel.handle(HomeRoomListAction.CreateSection(name))
        }
    }

    private fun onSectionLongPressed(section: HomeRoomFilterTab.Section) {
        MaterialAlertDialogBuilder(requireContext())
                .setTitle(section.name)
                .setItems(
                        arrayOf(
                                getString(CommonStrings.room_section_rename),
                                getString(CommonStrings.room_section_move_up),
                                getString(CommonStrings.room_section_move_down),
                                getString(CommonStrings.room_section_delete),
                        )
                ) { _, which ->
                    when (which) {
                        0 -> RoomSectionDialogs.showNameDialog(requireContext(), CommonStrings.room_section_rename, section.name) { name ->
                            roomListViewModel.handle(HomeRoomListAction.RenameSection(section.tag, name))
                        }
                        1 -> roomListViewModel.handle(HomeRoomListAction.MoveSection(section.tag, up = true))
                        2 -> roomListViewModel.handle(HomeRoomListAction.MoveSection(section.tag, up = false))
                        else -> roomListViewModel.handle(HomeRoomListAction.RequestDeleteSection(section.tag))
                    }
                }
                .show()
    }

    private fun handleSelectRoom(event: HomeRoomListViewEvents.SelectRoom, isInviteAlreadyAccepted: Boolean) {
        navigator.openRoom(
                context = requireActivity(),
                roomId = event.roomSummary.roomId,
                isInviteAlreadyAccepted = isInviteAlreadyAccepted,
        )
    }

    override fun onDestroyView() {
        views.roomListView.cleanup()

        headersController.recentsRoomListener = null
        headersController.invitesClickListener = null
        headersController.onFilterChangedListener = null
        headersController.onSectionLongPressListener = null
        headersController.onCreateSectionListener = null

        roomsController.listener = null

        concatAdapter.unregisterAdapterDataObserver(firstItemObserver)

        super.onDestroyView()
    }

    // region RoomListListener

    override fun onRoomVisibilityChanged(roomId: String, visible: Boolean) {
        roomListViewModel.handle(HomeRoomListAction.RoomVisibilityChanged(roomId, visible))
    }

    override fun onRoomClicked(room: RoomSummary) {
        roomListViewModel.handle(HomeRoomListAction.SelectRoom(room))
    }

    override fun onRoomLongClicked(room: RoomSummary): Boolean {
        userPreferencesProvider.neverShowLongClickOnRoomHelpAgain()
        RoomListQuickActionsBottomSheet
                .newInstance(room.roomId)
                .show(childFragmentManager, "ROOM_LIST_QUICK_ACTIONS")
        return true
    }

    override fun onRejectRoomInvitation(room: RoomSummary) = Unit

    override fun onAcceptRoomInvitation(room: RoomSummary) = Unit

    override fun onJoinSuggestedRoom(room: SpaceChildInfo) = Unit

    override fun onSuggestedRoomClicked(room: SpaceChildInfo) = Unit

    // endregion
}
