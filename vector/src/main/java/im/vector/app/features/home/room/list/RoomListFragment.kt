/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.list

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Parcelable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.airbnb.epoxy.EpoxyController
import com.airbnb.epoxy.OnModelBuildFinishedListener
import com.airbnb.mvrx.args
import com.airbnb.mvrx.fragmentViewModel
import com.airbnb.mvrx.withState
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import im.vector.app.R
import im.vector.app.core.epoxy.LayoutManagerStateRestorer
import im.vector.app.core.extensions.cleanup
import im.vector.app.core.platform.OnBackPressed
import im.vector.app.core.platform.StateView
import im.vector.app.core.platform.VectorBaseFragment
import im.vector.app.core.resources.UserPreferencesProvider
import im.vector.app.core.utils.PerfTrace
import im.vector.app.databinding.FragmentRoomListBinding
import im.vector.app.features.home.RoomListDisplayMode
import im.vector.app.features.home.room.filtered.FilteredRoomFooterItem
import im.vector.app.features.home.room.list.actions.RoomListQuickActionsBottomSheet
import im.vector.app.features.home.room.list.actions.RoomListQuickActionsSharedAction
import im.vector.app.features.home.room.list.actions.RoomListQuickActionsSharedActionViewModel
import im.vector.app.features.home.room.list.actions.RoomSectionBottomSheet
import im.vector.app.features.home.room.list.actions.RoomTagBottomSheet
import im.vector.app.features.home.room.list.sections.RoomSectionDialogs
import im.vector.app.features.home.room.list.widget.NotifsFabMenuView
import im.vector.app.features.invite.BulkInviteActions
import im.vector.app.features.matrixto.OriginOfMatrixTo
import im.vector.app.features.notifications.NotificationDrawerManager
import im.vector.app.features.room.LeaveRoomPrompt
import im.vector.lib.strings.CommonStrings
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import org.matrix.android.sdk.api.debug.DebugLog
import org.matrix.android.sdk.api.extensions.orTrue
import org.matrix.android.sdk.api.session.room.RoomSummaryQueryParams
import org.matrix.android.sdk.api.session.room.model.Membership
import org.matrix.android.sdk.api.session.room.model.RoomSummary
import org.matrix.android.sdk.api.session.room.model.SpaceChildInfo
import org.matrix.android.sdk.api.session.room.model.tag.RoomTag
import org.matrix.android.sdk.api.session.room.notification.RoomNotificationState
import javax.inject.Inject

@Parcelize
data class RoomListParams(
        val displayMode: RoomListDisplayMode
) : Parcelable

@AndroidEntryPoint
class RoomListFragment :
        VectorBaseFragment<FragmentRoomListBinding>(),
        RoomListListener,
        OnBackPressed,
        FilteredRoomFooterItem.Listener,
        NotifsFabMenuView.Listener {

    @Inject lateinit var pagedControllerFactory: RoomSummaryPagedControllerFactory
    @Inject lateinit var pgpDecryptor: im.vector.app.features.pgp.PgpDecryptor
    @Inject lateinit var messageTranslationStore: im.vector.app.features.translation.MessageTranslationStore
    @Inject lateinit var pgpKeyStore: im.vector.app.features.pgp.PgpKeyStore
    @Inject lateinit var matrixItemColorProvider: im.vector.app.features.home.room.detail.timeline.helper.MatrixItemColorProvider
    @Inject lateinit var codeBlockHighlighter: im.vector.app.features.html.highlight.CodeBlockHighlighter
    @Inject lateinit var vectorPreferences: im.vector.app.features.settings.VectorPreferences
    @Inject lateinit var notificationDrawerManager: NotificationDrawerManager
    @Inject lateinit var footerController: RoomListFooterController
    @Inject lateinit var userPreferencesProvider: UserPreferencesProvider
    @Inject lateinit var bulkInviteActions: BulkInviteActions

    private var modelBuildListener: OnModelBuildFinishedListener? = null
    private lateinit var sharedActionViewModel: RoomListQuickActionsSharedActionViewModel
    private val roomListParams: RoomListParams by args()
    private val roomListViewModel: RoomListViewModel by fragmentViewModel()
    private lateinit var stateRestorer: LayoutManagerStateRestorer

    override fun getBinding(inflater: LayoutInflater, container: ViewGroup?): FragmentRoomListBinding {
        return FragmentRoomListBinding.inflate(inflater, container, false)
    }

    data class SectionKey(
            val name: String,
            val isExpanded: Boolean,
            val notifyOfLocalEcho: Boolean
    )

    data class SectionAdapterInfo(
            var section: SectionKey,
            val sectionHeaderAdapter: SectionHeaderAdapter,
            val contentEpoxyController: EpoxyController
    )

    private val adapterInfosList = mutableListOf<SectionAdapterInfo>()
    private var concatAdapter: ConcatAdapter? = null
    private var boundSections: List<RoomsSection> = emptyList()
    private val itemCountJobs = mutableListOf<Job>()
    private var adapterSwapPending = false
    private var sectionReorderInProgress = false
    private var forcedRebuildPending = false
    private var sectionReorderAdapter: SectionReorderAdapter? = null
    private var fingerDown = false
    private val sectionItemTouchHelper by lazy { ItemTouchHelper(SectionReorderCallback()) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    // super.onViewCreated runs inside onViewCreatedBody; lint cannot see through the tracing wrapper.
    @SuppressLint("MissingSuperCall")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val perfMarker = PerfTrace.mark("roomlist.onViewCreated")
        try {
            onViewCreatedBody(view, savedInstanceState)
        } finally {
            perfMarker.end()
        }
    }

    private fun onViewCreatedBody(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        views.stateView.contentView = views.roomListView
        views.stateView.state = StateView.State.Loading
        setupCreateRoomButton()
        PerfTrace.time("roomlist.setupRecyclerView") { setupRecyclerView() }
        sharedActionViewModel = activityViewModelProvider.get(RoomListQuickActionsSharedActionViewModel::class.java)
        roomListViewModel.observeViewEvents {
            when (it) {
                is RoomListViewEvents.Loading -> showLoading(it.message)
                is RoomListViewEvents.Failure -> showFailure(it.throwable)
                is RoomListViewEvents.SelectRoom -> handleSelectRoom(it, it.isInviteAlreadyAccepted)
                is RoomListViewEvents.Done -> Unit
                is RoomListViewEvents.NavigateToMxToBottomSheet -> handleShowMxToLink(it.link)
                is RoomListViewEvents.SectionsRebuilt -> {
                    clearSectionAdapters()
                    buildSectionAdapters(deferSwap = true)
                }
                is RoomListViewEvents.SectionsRenamed -> {
                    boundSections.forEachIndexed { index, section ->
                        val newName = section.customTag?.let { tag -> it.names[tag] } ?: return@forEachIndexed
                        adapterInfosList.getOrNull(index)?.sectionHeaderAdapter?.updateSection { data -> data.copy(name = newName) }
                    }
                }
            }
        }

        views.createChatFabMenu.listener = this

        sharedActionViewModel
                .stream()
                .onEach { handleQuickActions(it) }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        // Re-render last-message previews once a PGP body finishes decrypting. Forced: the room
        // summaries are unchanged, so a plain requestModelBuild() would diff to a no-op and the
        // preview would stay as the raw armored ciphertext.
        pgpDecryptor.updates
                .sample(300)
                .onEach { requestForcedRebuildWhenVisible("pgp-decrypted") }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        // Same forced rebuild when a last message gets translated / untranslated.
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

        roomListViewModel.onEach(RoomListViewState::roomMembershipChanges) { ms ->
            // it's for invites local echo
            adapterInfosList.filter { it.section.notifyOfLocalEcho }
                    .onEach {
                        (it.contentEpoxyController as? RoomSummaryPagedController)?.roomChangeMembershipStates = ms
                    }
        }
    }

    override fun onStart() {
        super.onStart()

        // Local rooms should not exist anymore when the room list is shown
        roomListViewModel.handle(RoomListAction.DeleteAllLocalRoom)
    }

    override fun onResume() {
        super.onResume()
        // Linked rooms can gain metadata while this list is paused without changing the source room summaries.
        val pillsInvalidated = pagedControllerFactory.invalidatePillPreviews()
        if (pillsInvalidated || forcedRebuildPending) {
            DebugLog.i { "ROOMPREVIEWDBG resume layout=legacy pillsInvalidated=$pillsInvalidated pending=$forcedRebuildPending" }
            requestForcedRebuild("resume")
        }
    }

    // A forced rebuild re-renders every loaded room on the main thread (seconds on a large account),
    // so a list hidden behind another screen defers it to onResume instead of freezing that screen.
    private fun requestForcedRebuildWhenVisible(reason: String) {
        if (viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            requestForcedRebuild(reason)
        } else {
            DebugLog.i { "ROOMPREVIEWDBG rebuild deferred layout=legacy reason=$reason" }
            forcedRebuildPending = true
        }
    }

    private fun requestForcedRebuild(reason: String) {
        DebugLog.i { "ROOMPREVIEWDBG rebuild layout=legacy reason=$reason" }
        forcedRebuildPending = false
        adapterInfosList.forEach { (it.contentEpoxyController as? RoomSummaryPagedController)?.requestForcedRebuild() }
    }

    private fun refreshCollapseStates() {
        // Everything is force-collapsed while a section drag is running; restore only when it ends.
        if (sectionReorderInProgress) return
        // A still-loading section may yet become visible, so count it as present when deciding
        // collapsability. Otherwise every section reads as hidden during load, is deemed
        // non-collapsable, and is force-expanded — flashing the saved-collapsed sections open
        // until their data streams in.
        val sectionsCount = adapterInfosList.count {
            !it.sectionHeaderAdapter.roomsSectionData.isHidden || it.sectionHeaderAdapter.roomsSectionData.isLoading
        }
        roomListViewModel.sections.forEachIndexed { index, roomsSection ->
            // A LiveData with a cached value dispatches synchronously from observe() while
            // buildSectionAdapters() is still appending, so the list may be shorter than sections.
            val actualBlock = adapterInfosList.getOrNull(index) ?: return@forEachIndexed
            val isRoomSectionCollapsable = sectionsCount > 1
            // The saved/live state is the source of truth. A lone (non-collapsable) section is always shown
            // expanded for usability, but we never write that back so the user's saved choice survives.
            val savedExpanded = roomsSection.isExpanded.value.orTrue()
            val effectiveExpanded = savedExpanded || !isRoomSectionCollapsable
            actualBlock.contentEpoxyController.setCollapsed(!effectiveExpanded)
            actualBlock.section = actualBlock.section.copy(isExpanded = effectiveExpanded)
            actualBlock.sectionHeaderAdapter.updateSection {
                it.copy(
                        isExpanded = effectiveExpanded,
                        isCollapsable = isRoomSectionCollapsable
                )
            }
        }
    }

    override fun showFailure(throwable: Throwable) {
        showErrorInSnackbar(throwable)
    }

    private fun handleShowMxToLink(link: String) {
        navigator.openMatrixToBottomSheet(requireActivity(), link, OriginOfMatrixTo.ROOM_LIST)
    }

    override fun onDestroyView() {
        adapterInfosList.onEach { it.contentEpoxyController.removeModelBuildListener(modelBuildListener) }
        adapterInfosList.clear()
        boundSections = emptyList()
        itemCountJobs.forEach { it.cancel() }
        itemCountJobs.clear()
        sectionReorderInProgress = false
        sectionReorderAdapter = null
        adapterSwapPending = false
        modelBuildListener = null
        views.roomListView.cleanup()
        footerController.listener = null
        // TODO Cleanup listener on the ConcatAdapter's adapters?
        stateRestorer.clear()
        views.createChatFabMenu.listener = null
        concatAdapter = null
        super.onDestroyView()
    }

    private fun handleSelectRoom(event: RoomListViewEvents.SelectRoom, isInviteAlreadyAccepted: Boolean) {
        navigator.openRoom(
                context = requireActivity(),
                roomId = event.roomSummary.roomId,
                isInviteAlreadyAccepted = isInviteAlreadyAccepted,
        )
    }

    private fun setupCreateRoomButton() {
        when (roomListParams.displayMode) {
            RoomListDisplayMode.NOTIFICATIONS,
            RoomListDisplayMode.ALL -> views.createChatFabMenu.isVisible = true
            RoomListDisplayMode.PEOPLE -> views.createChatRoomButton.isVisible = true
            RoomListDisplayMode.ROOMS -> views.createGroupRoomButton.isVisible = true
            RoomListDisplayMode.FILTERED -> Unit // No button in this mode
        }

        views.createChatRoomButton.debouncedClicks {
            fabCreateDirectChat()
        }
        views.createGroupRoomButton.debouncedClicks {
            fabOpenRoomDirectory()
        }

        // Hide FAB when list is scrolling
        views.roomListView.addOnScrollListener(
                object : RecyclerView.OnScrollListener() {
                    override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                        views.createChatFabMenu.removeCallbacks(showFabRunnable)

                        when (newState) {
                            RecyclerView.SCROLL_STATE_IDLE -> {
                                views.createChatFabMenu.postDelayed(showFabRunnable, 250)
                            }
                            RecyclerView.SCROLL_STATE_DRAGGING,
                            RecyclerView.SCROLL_STATE_SETTLING -> {
                                when (roomListParams.displayMode) {
                                    RoomListDisplayMode.NOTIFICATIONS,
                                    RoomListDisplayMode.ALL -> views.createChatFabMenu.hide()
                                    RoomListDisplayMode.PEOPLE -> views.createChatRoomButton.hide()
                                    RoomListDisplayMode.ROOMS -> views.createGroupRoomButton.hide()
                                    RoomListDisplayMode.FILTERED -> Unit
                                }
                            }
                        }
                    }
                })
    }

    fun filterRoomsWith(filter: String) {
        // Scroll the list to top
        views.roomListView.scrollToPosition(0)

        roomListViewModel.handle(RoomListAction.FilterWith(filter))
    }

    // FilteredRoomFooterItem.Listener
    override fun createRoom(initialName: String) {
        navigator.openCreateRoom(requireActivity(), initialName)
    }

    override fun createDirectChat() {
        navigator.openCreateDirectRoom(requireActivity())
    }

    override fun openRoomDirectory(initialFilter: String) {
        navigator.openRoomDirectory(requireActivity(), initialFilter)
    }

    // NotifsFabMenuView.Listener
    override fun fabCreateDirectChat() {
        navigator.openCreateDirectRoom(requireActivity())
    }

    override fun fabOpenRoomDirectory() {
        navigator.openRoomDirectory(requireActivity(), "")
    }

    private fun setupRecyclerView() {
        val layoutManager = LinearLayoutManager(requireContext())
        stateRestorer = LayoutManagerStateRestorer(layoutManager).register()
        views.roomListView.layoutManager = layoutManager
        views.roomListView.itemAnimator = RoomListAnimator()
        layoutManager.recycleChildrenOnDetach = true

        modelBuildListener = OnModelBuildFinishedListener { it.dispatchTo(stateRestorer) }

        views.roomListView.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> fingerDown = true
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> fingerDown = false
                }
                return false
            }
        })
        sectionItemTouchHelper.attachToRecyclerView(views.roomListView)

        buildSectionAdapters()
    }

    /**
     * [deferSwap] keeps the previous (frozen) adapter on screen until every rebuilt section has
     * delivered its first data, so a live section rebuild doesn't flash an empty list.
     */
    private fun buildSectionAdapters(deferSwap: Boolean = false) {
        val concatAdapter = ConcatAdapter()

        val newBoundSections = roomListViewModel.sections
        boundSections = newBoundSections
        // Only paged/list sections reliably emit; the suggested-rooms flow may stay silent until a
        // space change and would otherwise pin every rebuild on the fallback timeout.
        var awaitingSections = newBoundSections.count { it.livePages != null || it.liveList != null }
        var swapped = false
        adapterSwapPending = deferSwap

        fun performSwap() {
            if (swapped || view == null || boundSections !== newBoundSections) return
            swapped = true
            adapterSwapPending = false
            this.concatAdapter = concatAdapter
            views.roomListView.adapter = concatAdapter
            checkEmptyState()
        }

        // One extra frame so the epoxy controllers' async model builds land before the swap.
        fun onSectionLoaded() {
            if (!deferSwap || swapped) return
            awaitingSections--
            if (awaitingSections <= 0) views.roomListView.postDelayed({ performSwap() }, 100)
        }

        newBoundSections.forEachIndexed { index, section ->
            var sectionLoaded = false
            fun notifySectionLoaded() {
                if (!sectionLoaded) {
                    sectionLoaded = true
                    onSectionLoaded()
                }
            }
            val sectionAdapter = SectionHeaderAdapter(
                    SectionHeaderAdapter.RoomsSectionData(section.sectionName, isCustom = section.customTag != null),
                    onClickAction = {
                        // getOrNull: a click on a still-displayed old header can land while a rebuild
                        // has already cleared the list and not yet swapped the new adapters in.
                        if (adapterInfosList.getOrNull(index)?.sectionHeaderAdapter?.roomsSectionData?.isCollapsable == true) {
                            roomListViewModel.handle(RoomListAction.ToggleSection(section))
                        }
                    },
                    onLongClickAction = section.customTag?.let { _ -> { headerView -> beginSectionDrag(headerView) } },
                    onRenameAction = section.customTag?.let { tag -> { promptRenameSection(tag, section.sectionName) } },
                    onDeleteAction = section.customTag?.let { tag -> { promptDeleteSection(tag, section) } },
                    onMoreAction = section.queryParams
                            ?.takeIf { it.value.memberships == listOf(Membership.INVITE) }
                            ?.let { query -> { anchor -> showInvitesSectionMenu(anchor, query.value) } }
            )
            val contentAdapter =
                    when {
                        section.livePages != null -> {
                            pagedControllerFactory.createRoomSummaryPagedController(roomListParams.displayMode)
                                    .also { controller ->
                                        section.livePages.observe(viewLifecycleOwner) { pl ->
                                            controller.submitList(pl)
                                            sectionAdapter.updateSection {
                                                it.copy(
                                                        isHidden = pl.isEmpty(),
                                                        isLoading = false
                                                )
                                            }
                                            refreshCollapseStates()
                                            checkEmptyState()
                                            notifySectionLoaded()
                                        }
                                        observeItemCount(section, sectionAdapter)
                                        section.notificationCount.observe(viewLifecycleOwner) { counts ->
                                            sectionAdapter.updateSection {
                                                it.copy(
                                                        notificationCount = counts.totalCount,
                                                        isHighlighted = counts.isHighlight,
                                                )
                                            }
                                        }
                                        section.isExpanded.observe(viewLifecycleOwner) {
                                            refreshCollapseStates()
                                        }
                                        controller.listener = this
                                    }
                        }
                        section.liveSuggested != null -> {
                            pagedControllerFactory.createSuggestedRoomListController()
                                    .also { controller ->
                                        section.liveSuggested.observe(viewLifecycleOwner) { info ->
                                            controller.setData(info)
                                            sectionAdapter.updateSection {
                                                it.copy(
                                                        isHidden = info.rooms.isEmpty(),
                                                        isLoading = false
                                                )
                                            }
                                            refreshCollapseStates()
                                            checkEmptyState()
                                        }
                                        observeItemCount(section, sectionAdapter)
                                        section.isExpanded.observe(viewLifecycleOwner) {
                                            refreshCollapseStates()
                                        }
                                        controller.listener = this
                                    }
                        }
                        else -> {
                            pagedControllerFactory.createRoomSummaryListController(roomListParams.displayMode)
                                    .also { controller ->
                                        section.liveList?.observe(viewLifecycleOwner) { list ->
                                            controller.setData(list)
                                            sectionAdapter.updateSection {
                                                it.copy(
                                                        isHidden = list.isEmpty(),
                                                        isLoading = false,
                                                )
                                            }
                                            refreshCollapseStates()
                                            checkEmptyState()
                                            notifySectionLoaded()
                                        }
                                        observeItemCount(section, sectionAdapter)
                                        section.notificationCount.observe(viewLifecycleOwner) { counts ->
                                            sectionAdapter.updateSection {
                                                it.copy(
                                                        notificationCount = counts.totalCount,
                                                        isHighlighted = counts.isHighlight
                                                )
                                            }
                                        }
                                        section.isExpanded.observe(viewLifecycleOwner) {
                                            refreshCollapseStates()
                                        }
                                        controller.listener = this
                                    }
                        }
                    }
            adapterInfosList.add(
                    SectionAdapterInfo(
                            SectionKey(
                                    // Start as expanded to match the freshly-created content controller; refreshCollapseStates()
                                    // then diffs against the (possibly persisted-collapsed) section state and collapses if needed.
                                    name = section.sectionName,
                                    isExpanded = true,
                                    notifyOfLocalEcho = section.notifyOfLocalEcho
                            ),
                            sectionAdapter,
                            contentAdapter
                    )
            )
            concatAdapter.addAdapter(sectionAdapter)
            concatAdapter.addAdapter(contentAdapter.adapter)
        }

        // Add the footer controller
        footerController.listener = this
        concatAdapter.addAdapter(footerController.adapter)

        if (deferSwap) {
            // In case some section never emits, swap anyway rather than freezing the old list.
            views.roomListView.postDelayed({ performSwap() }, 1500)
        } else {
            performSwap()
        }
    }

    private fun clearSectionAdapters() {
        boundSections.forEach { section ->
            section.livePages?.removeObservers(viewLifecycleOwner)
            section.liveList?.removeObservers(viewLifecycleOwner)
            section.liveSuggested?.removeObservers(viewLifecycleOwner)
            section.notificationCount.removeObservers(viewLifecycleOwner)
            section.isExpanded.removeObservers(viewLifecycleOwner)
        }
        boundSections = emptyList()
        itemCountJobs.forEach { it.cancel() }
        itemCountJobs.clear()
        adapterInfosList.onEach { it.contentEpoxyController.removeModelBuildListener(modelBuildListener) }
        adapterInfosList.clear()
    }

    private fun promptRenameSection(tag: String, currentName: String) {
        RoomSectionDialogs.showNameDialog(requireContext(), CommonStrings.room_section_rename, currentName) { name ->
            roomListViewModel.handle(RoomListAction.RenameSection(tag, name))
        }
    }

    private fun showInvitesSectionMenu(anchor: View, query: RoomSummaryQueryParams) {
        PopupMenu(requireContext(), anchor, Gravity.NO_GRAVITY, androidx.appcompat.R.attr.actionOverflowMenuStyle, 0).apply {
            menu.add(0, 0, 0, CommonStrings.invites_accept_all)
            menu.add(0, 1, 1, CommonStrings.invites_reject_all)
            setOnMenuItemClickListener { item ->
                bulkInviteActions.start(accept = item.itemId == 0, queryParams = query)
                true
            }
            show()
        }
    }

    private fun promptDeleteSection(tag: String, section: RoomsSection) {
        val isEmpty = section.livePages?.value?.isEmpty() ?: true
        RoomSectionDialogs.showDeleteDialog(requireContext(), isEmpty) {
            roomListViewModel.handle(RoomListAction.DeleteSection(tag))
        }
    }

    private fun reorderTagFor(adapter: RecyclerView.Adapter<*>?): String? {
        val index = adapterInfosList.indexOfFirst { it.sectionHeaderAdapter === adapter }
        return boundSections.getOrNull(index)?.reorderTag
    }

    /**
     * Reorder mode swaps the whole list for this flat headers-only adapter, so moves are plain
     * notifyItemMoved calls that the item animator renders as smooth slides — the same mechanics as
     * the space list / image pack reordering. Non-reorderable sections are shown as fixed context
     * rows; the real list (with untouched expand states) comes back once the drag ends.
     */
    private class SectionReorderAdapter(private val rows: MutableList<Row>) : RecyclerView.Adapter<SectionHeaderAdapter.VH>() {

        data class Row(val data: SectionHeaderAdapter.RoomsSectionData, val reorderTag: String?)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SectionHeaderAdapter.VH =
                SectionHeaderAdapter.VH.create(
                        parent, onClickAction = {}, onLongClickAction = null, onRenameAction = null, onDeleteAction = null, onMoreAction = null
                )

        override fun onBindViewHolder(holder: SectionHeaderAdapter.VH, position: Int) = holder.bind(rows[position].data)

        override fun getItemCount() = rows.size

        fun reorderTagAt(position: Int): String? = rows.getOrNull(position)?.reorderTag

        fun currentOrder(): List<String> = rows.mapNotNull { it.reorderTag }

        fun move(from: Int, to: Int) {
            rows.add(to, rows.removeAt(from))
            notifyItemMoved(from, to)
        }
    }

    private inner class SectionReorderCallback : ItemTouchHelper.Callback() {

        private var initialElevation: Float? = null

        // Drags are started manually by beginSectionDrag once the reorder adapter is in place.
        override fun isLongPressDragEnabled() = false

        override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
            val adapter = sectionReorderAdapter ?: return 0
            if (viewHolder.bindingAdapter !== adapter) return 0
            if (adapter.reorderTagAt(viewHolder.bindingAdapterPosition) == null) return 0
            return makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0)
        }

        override fun canDropOver(recyclerView: RecyclerView, current: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
            return sectionReorderAdapter?.reorderTagAt(target.bindingAdapterPosition) != null
        }

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                viewHolder.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                initialElevation = ViewCompat.getElevation(viewHolder.itemView)
                ViewCompat.setElevation(viewHolder.itemView, 6f)
            }
        }

        override fun onMove(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
            val adapter = sectionReorderAdapter ?: return false
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from == -1 || to == -1) return false
            adapter.move(from, to)
            return true
        }

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            ViewCompat.setElevation(viewHolder.itemView, initialElevation ?: 0f)
            if (!sectionReorderInProgress) return
            val newOrder = sectionReorderAdapter?.currentOrder().orEmpty()
            val changed = newOrder != boundSections.mapNotNull { it.reorderTag }
            // Post: swapping the adapter inside clearView would clash with the drop-settle animation.
            views.roomListView.post {
                endSectionReorder()
                if (changed) {
                    roomListViewModel.handle(RoomListAction.SetSectionOrder(newOrder))
                }
            }
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
    }

    private fun beginSectionDrag(headerView: View) {
        if (sectionReorderInProgress) return
        val headerAdapter = views.roomListView.findContainingViewHolder(headerView)?.bindingAdapter as? SectionHeaderAdapter ?: return
        if (reorderTagFor(headerAdapter) == null) return
        val oldTop = headerView.top
        var draggedIndex = -1
        val rows = mutableListOf<SectionReorderAdapter.Row>()
        adapterInfosList.forEachIndexed { index, info ->
            val data = info.sectionHeaderAdapter.roomsSectionData
            if (data.isHidden) return@forEachIndexed
            if (info.sectionHeaderAdapter === headerAdapter) draggedIndex = rows.size
            rows += SectionReorderAdapter.Row(
                    data.copy(isExpanded = false, isCollapsable = false, isCustom = false),
                    boundSections.getOrNull(index)?.reorderTag
            )
        }
        if (draggedIndex == -1) return
        sectionReorderInProgress = true
        val reorderAdapter = SectionReorderAdapter(rows)
        sectionReorderAdapter = reorderAdapter
        fadeRoomList(toAlpha = 0f) {
            if (view == null || sectionReorderAdapter !== reorderAdapter) return@fadeRoomList
            // The room list deliberately runs with moveDuration = 0 (sync updates shouldn't jiggle);
            // shuffle mode needs real move animations for the rows sliding around the drag.
            views.roomListView.itemAnimator = DefaultItemAnimator()
            views.roomListView.adapter = reorderAdapter
            (views.roomListView.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(draggedIndex, oldTop)
            fadeRoomList(toAlpha = 1f) { onReorderAdapterShown(reorderAdapter, draggedIndex) }
        }
    }

    // ViewPropertyAnimator.withEndAction needs API 16; the listener variant runs everywhere.
    private fun fadeRoomList(toAlpha: Float, endAction: (() -> Unit)? = null) {
        views.roomListView.animate()
                .alpha(toAlpha)
                .setDuration(REORDER_FADE_MS)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (view != null) views.roomListView.animate().setListener(null)
                        endAction?.invoke()
                    }
                })
                .start()
    }

    private fun onReorderAdapterShown(reorderAdapter: SectionReorderAdapter, draggedIndex: Int) {
        if (view == null || sectionReorderAdapter !== reorderAdapter) return
        // The long-press may have been released before the reorder adapter settled; starting a drag
        // then would leave shuffle mode stuck until the next tap.
        if (!fingerDown) {
            endSectionReorder()
            return
        }
        val viewHolder = views.roomListView.findViewHolderForAdapterPosition(draggedIndex)
        if (viewHolder != null) {
            sectionItemTouchHelper.startDrag(viewHolder)
        } else {
            endSectionReorder()
        }
    }

    private fun endSectionReorder() {
        sectionReorderInProgress = false
        sectionReorderAdapter = null
        if (view == null) return
        fadeRoomList(toAlpha = 0f) {
            if (view == null) return@fadeRoomList
            views.roomListView.itemAnimator = RoomListAnimator()
            views.roomListView.adapter = concatAdapter
            refreshCollapseStates()
            fadeRoomList(toAlpha = 1f)
        }
    }

    private val showFabRunnable = Runnable {
        if (isAdded) {
            when (roomListParams.displayMode) {
                RoomListDisplayMode.NOTIFICATIONS,
                RoomListDisplayMode.ALL -> views.createChatFabMenu.show()
                RoomListDisplayMode.PEOPLE -> views.createChatRoomButton.show()
                RoomListDisplayMode.ROOMS -> views.createGroupRoomButton.show()
                RoomListDisplayMode.FILTERED -> Unit
            }
        }
    }

    private fun observeItemCount(section: RoomsSection, sectionAdapter: SectionHeaderAdapter) {
        itemCountJobs += lifecycleScope.launch {
            section.itemCount
                    .flowWithLifecycle(lifecycle, Lifecycle.State.STARTED)
                    .filter { it > 0 }
                    .collect { count ->
                        sectionAdapter.updateSection {
                            it.copy(itemCount = count)
                        }
                    }
        }
    }

    private suspend fun handleQuickActions(quickAction: RoomListQuickActionsSharedAction) {
        // Hidden tab fragments keep their observers live (see HomeDetailFragment.updateSelectedFragment),
        // so each previously visited tab would repeat the action.
        if (isHidden) return
        when (quickAction) {
            is RoomListQuickActionsSharedAction.NotificationsAllNoisy -> {
                roomListViewModel.handle(RoomListAction.ChangeRoomNotificationState(quickAction.roomId, RoomNotificationState.ALL_MESSAGES_NOISY))
            }
            is RoomListQuickActionsSharedAction.NotificationsAll -> {
                roomListViewModel.handle(RoomListAction.ChangeRoomNotificationState(quickAction.roomId, RoomNotificationState.ALL_MESSAGES))
            }
            is RoomListQuickActionsSharedAction.NotificationsMentionsOnly -> {
                roomListViewModel.handle(RoomListAction.ChangeRoomNotificationState(quickAction.roomId, RoomNotificationState.MENTIONS_ONLY))
            }
            is RoomListQuickActionsSharedAction.NotificationsMute -> {
                roomListViewModel.handle(RoomListAction.ChangeRoomNotificationState(quickAction.roomId, RoomNotificationState.MUTE))
            }
            is RoomListQuickActionsSharedAction.Settings -> {
                navigator.openRoomProfile(requireActivity(), quickAction.roomId)
            }
            is RoomListQuickActionsSharedAction.Favorite -> {
                roomListViewModel.handle(RoomListAction.ToggleTag(quickAction.roomId, RoomTag.ROOM_TAG_FAVOURITE))
            }
            is RoomListQuickActionsSharedAction.LowPriority -> {
                roomListViewModel.handle(RoomListAction.ToggleTag(quickAction.roomId, RoomTag.ROOM_TAG_LOW_PRIORITY))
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
                roomListViewModel.handle(RoomListAction.SetMarkedUnread(quickAction.roomId, true))
            }
            is RoomListQuickActionsSharedAction.MarkRead -> {
                roomListViewModel.handle(RoomListAction.MarkRoomAsRead(quickAction.roomId))
            }
            is RoomListQuickActionsSharedAction.Leave -> {
                promptLeaveRoom(quickAction.roomId)
            }
            is RoomListQuickActionsSharedAction.Forget -> {
                promptForgetRoom(quickAction.roomId)
            }
        }
    }

    private fun promptForgetRoom(roomId: String) {
        MaterialAlertDialogBuilder(requireContext())
                .setTitle(CommonStrings.room_list_quick_actions_forget)
                .setMessage(CommonStrings.room_forget_prompt_msg)
                .setPositiveButton(CommonStrings.room_list_quick_actions_forget) { _, _ ->
                    roomListViewModel.handle(RoomListAction.ForgetRoom(roomId))
                }
                .setNegativeButton(CommonStrings.action_cancel, null)
                .show()
    }

    private suspend fun promptLeaveRoom(roomId: String) {
        val warning = roomListViewModel.getLeaveRoomWarning(roomId)
        LeaveRoomPrompt.show(requireContext(), warning) {
            roomListViewModel.handle(RoomListAction.LeaveRoom(roomId))
        }
    }

    override fun invalidate() = withState(roomListViewModel) { state ->
        footerController.setData(state)
        checkEmptyState()
    }

    private fun checkEmptyState() {
        // While a rebuilt adapter waits to be swapped in, its still-loading sections would read as
        // "all hidden" and flash the empty state over the frozen list.
        if (adapterSwapPending) return
        val isInitialSyncInProgress = withState(roomListViewModel) { it.isInitialSyncInProgress }
        val shouldShowEmpty = adapterInfosList.all { it.sectionHeaderAdapter.roomsSectionData.isHidden } &&
                !adapterInfosList.any { it.sectionHeaderAdapter.roomsSectionData.isLoading } &&
                (!isInitialSyncInProgress ||
                        roomListParams.displayMode == RoomListDisplayMode.ROOMS ||
                        roomListParams.displayMode == RoomListDisplayMode.PEOPLE)
        if (shouldShowEmpty) {
            val emptyState = when (roomListParams.displayMode) {
                RoomListDisplayMode.NOTIFICATIONS -> {
                    StateView.State.Empty(
                            title = getString(CommonStrings.room_list_catchup_empty_title),
                            image = ContextCompat.getDrawable(requireContext(), R.drawable.ic_noun_party_popper),
                            message = getString(CommonStrings.room_list_catchup_empty_body)
                    )
                }
                RoomListDisplayMode.PEOPLE,
                RoomListDisplayMode.ROOMS,
                RoomListDisplayMode.ALL ->
                    StateView.State.Empty()
                RoomListDisplayMode.FILTERED ->
                    // Always display the content in this mode, because if the footer
                    StateView.State.Content
            }
            views.stateView.state = emptyState
        } else {
            // is there something to show already?
            if (adapterInfosList.any { !it.sectionHeaderAdapter.roomsSectionData.isHidden }) {
                views.stateView.state = StateView.State.Content
            } else {
                views.stateView.state = StateView.State.Loading
            }
        }
    }

    override fun onBackPressed(toolbarButton: Boolean): Boolean {
        if (views.createChatFabMenu.onBackPressed()) {
            return true
        }
        return false
    }

    // RoomSummaryController.Callback **************************************************************

    override fun onRoomVisibilityChanged(roomId: String, visible: Boolean) {
        roomListViewModel.handle(RoomListAction.RoomVisibilityChanged(roomId, visible))
    }

    override fun onRoomClicked(room: RoomSummary) {
        roomListViewModel.handle(RoomListAction.SelectRoom(room))
    }

    override fun onRoomLongClicked(room: RoomSummary): Boolean {
        userPreferencesProvider.neverShowLongClickOnRoomHelpAgain()
        // Watched rooms have no local Room object, which the quick-actions sheet requires;
        // the only action anyway is to stop watching.
        if (room.membership == Membership.NONE && room.isWatched) {
            MaterialAlertDialogBuilder(requireContext())
                    .setTitle(CommonStrings.room_list_quick_actions_stop_watching)
                    .setMessage(room.displayName)
                    .setPositiveButton(CommonStrings.room_list_quick_actions_stop_watching) { _, _ ->
                        roomListViewModel.handle(RoomListAction.StopWatchingRoom(room.roomId))
                    }
                    .setNegativeButton(CommonStrings.action_cancel, null)
                    .show()
            return true
        }
        withState(roomListViewModel) {
            // refresh footer
            footerController.setData(it)
        }
        RoomListQuickActionsBottomSheet
                .newInstance(room.roomId)
                .show(childFragmentManager, "ROOM_LIST_QUICK_ACTIONS")
        return true
    }

    override fun onAcceptRoomInvitation(room: RoomSummary) {
        notificationDrawerManager.updateEvents { it.clearMemberShipNotificationForRoom(room.roomId) }
        roomListViewModel.handle(RoomListAction.AcceptInvitation(room))
    }

    override fun onJoinSuggestedRoom(room: SpaceChildInfo) {
        roomListViewModel.handle(RoomListAction.JoinSuggestedRoom(room.childRoomId, room.viaServers))
    }

    override fun onSuggestedRoomClicked(room: SpaceChildInfo) {
        roomListViewModel.handle(RoomListAction.ShowRoomDetails(room.childRoomId, room.viaServers))
    }

    override fun onRejectRoomInvitation(room: RoomSummary) {
        notificationDrawerManager.updateEvents { it.clearMemberShipNotificationForRoom(room.roomId) }
        roomListViewModel.handle(RoomListAction.RejectInvitation(room))
    }

    private companion object {
        const val REORDER_FADE_MS = 120L
    }
}
