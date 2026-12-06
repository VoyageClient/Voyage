/*
 * Copyright 2020-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.search

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.airbnb.mvrx.Fail
import com.airbnb.mvrx.Loading
import com.airbnb.mvrx.Success
import com.airbnb.mvrx.args
import com.airbnb.mvrx.fragmentViewModel
import com.airbnb.mvrx.withState
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import im.vector.app.R
import im.vector.app.core.dialogs.ConfirmationDialogBuilder
import im.vector.app.core.extensions.cleanup
import im.vector.app.core.extensions.configureWith
import im.vector.app.core.extensions.hideKeyboard
import im.vector.app.core.extensions.registerStartForActivityResult
import im.vector.app.core.extensions.trackItemsVisibilityChange
import im.vector.app.core.platform.StateView
import im.vector.app.core.platform.VectorBaseFragment
import im.vector.app.core.platform.showOptimizedSnackbar
import im.vector.app.core.resources.ColorProvider
import im.vector.app.core.utils.JsonViewerActions
import im.vector.app.core.utils.PERMISSIONS_FOR_WRITING_FILES
import im.vector.app.core.utils.checkPermissions
import im.vector.app.core.utils.copyToClipboard
import im.vector.app.core.utils.createJSonViewerStyleProvider
import im.vector.app.core.utils.isTappableLink
import im.vector.app.core.utils.onPermissionDeniedDialog
import im.vector.app.core.utils.openUrlInExternalBrowser
import im.vector.app.core.utils.registerForPermissionsResult
import im.vector.app.core.utils.revokeReadUriPermission
import im.vector.app.core.utils.toast
import im.vector.app.databinding.FragmentSearchBinding
import im.vector.app.features.audio.AudioGalleryData
import im.vector.app.features.audio.AudioPlaybackController
import im.vector.app.features.crypto.keysbackup.restore.KeysBackupRestoreActivity
import im.vector.app.features.home.room.detail.arguments.PendingEventAction
import im.vector.app.features.home.room.detail.composer.AudioMessageHelper
import im.vector.app.features.home.room.detail.timeline.action.EventSharedAction
import im.vector.app.features.home.room.detail.timeline.action.MessageActionsBottomSheet
import im.vector.app.features.home.room.detail.timeline.action.MessageMediaActions
import im.vector.app.features.home.room.detail.timeline.action.MessageSharedActionViewModel
import im.vector.app.features.home.room.detail.timeline.edithistory.ViewEditHistoryBottomSheet
import im.vector.app.features.home.room.detail.timeline.helper.PollVotersFactory
import im.vector.app.features.home.room.detail.timeline.helper.ReactionsSummaryFactory
import im.vector.app.features.home.room.detail.timeline.item.MessageInformationData
import im.vector.app.features.home.room.detail.timeline.reactions.ViewReactionsBottomSheet
import im.vector.app.features.home.room.threads.arguments.ThreadTimelineArgs
import im.vector.app.features.media.AttachmentData
import im.vector.app.features.media.ImageContentRenderer
import im.vector.app.features.media.VideoContentRenderer
import im.vector.app.features.media.hasPoster
import im.vector.app.features.permalink.openPermalinkInApp
import im.vector.app.features.reactions.EmojiReactionPickerActivity
import im.vector.app.features.redaction.preservation.RedactedContentRepository
import im.vector.app.features.redaction.preservation.RedactedContentRevealManager
import im.vector.app.features.settings.VectorPreferences
import im.vector.lib.strings.CommonStrings
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.parcelize.Parcelize
import org.billcarsonfr.jsonviewer.JSonViewerDialog
import org.billcarsonfr.jsonviewer.JSonViewerValueKind
import org.billcarsonfr.jsonviewer.JSonViewerValueListener
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.events.model.Event
import org.matrix.android.sdk.api.session.events.model.getRootThreadEventId
import org.matrix.android.sdk.api.session.getRoom
import org.matrix.android.sdk.api.session.room.getTimelineEvent
import org.matrix.android.sdk.api.session.room.model.message.MessageAudioContent
import org.matrix.android.sdk.api.session.room.model.message.MessageImageInfoContent
import org.matrix.android.sdk.api.session.room.model.message.MessageVideoContent
import org.matrix.android.sdk.api.session.room.model.message.MessageWithAttachmentContent
import javax.inject.Inject

@Parcelize
data class SearchArgs(
        val roomId: String,
        val roomDisplayName: String?,
        val roomAvatarUrl: String?,
        val archiveId: String? = null,
) : Parcelable

@AndroidEntryPoint
class SearchFragment :
        VectorBaseFragment<FragmentSearchBinding>(),
        StateView.EventCallback,
        SearchResultController.Listener,
        JSonViewerValueListener {

    @Inject lateinit var jsonViewerActions: JsonViewerActions
    @Inject lateinit var controller: SearchResultController
    @Inject lateinit var session: Session
    @Inject lateinit var pollVotersFactory: PollVotersFactory
    @Inject lateinit var audioMessageHelper: AudioMessageHelper
    @Inject lateinit var audioPlaybackController: AudioPlaybackController
    @Inject lateinit var colorProvider: ColorProvider
    @Inject lateinit var messageTranslationStore: im.vector.app.features.translation.MessageTranslationStore
    @Inject lateinit var redactedContentRepository: RedactedContentRepository
    @Inject lateinit var redactedContentRevealManager: RedactedContentRevealManager
    @Inject lateinit var messageMediaActions: MessageMediaActions
    @Inject lateinit var reactionsSummaryFactory: ReactionsSummaryFactory
    @Inject lateinit var vectorPreferences: VectorPreferences
    private val fragmentArgs: SearchArgs by args()
    private val searchViewModel: SearchViewModel by fragmentViewModel()
    private lateinit var sharedActionViewModel: MessageSharedActionViewModel

    private var actionsTargetEventId: String? = null

    private val emojiPicker = registerStartForActivityResult { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val eventId = EmojiReactionPickerActivity.getOutputEventId(result.data)
            val reaction = EmojiReactionPickerActivity.getOutputReaction(result.data)
            if (eventId != null && reaction != null) onToggleReaction(eventId, reaction, true)
        }
    }

    private val savePermission = registerForPermissionsResult { granted, deniedPermanently ->
        val pending = sharedActionViewModel.pendingAction
        sharedActionViewModel.pendingAction = null
        if (granted) {
            pending?.let(::handleSharedAction)
        } else if (deniedPermanently) {
            activity?.onPermissionDeniedDialog(CommonStrings.denied_permission_generic)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        searchViewModel.observeViewEvents { event ->
            when (event) {
                is SearchViewEvents.Failure -> Unit
                is SearchViewEvents.MessageActionFailed -> {
                    reactionsSummaryFactory.clearPendingToggles()
                    showErrorInSnackbar(event.throwable)
                }
                is SearchViewEvents.RevokeFilePermission -> requireContext().revokeReadUriPermission(event.uri)
                SearchViewEvents.KeyRequested -> view?.showOptimizedSnackbar(getString(CommonStrings.e2e_re_request_encryption_key_dialog_content))
            }
        }
    }

    override fun onJsonValueDoubleTapped(kind: JSonViewerValueKind, value: String) {
        jsonViewerActions.open(this, fragmentArgs.roomId, kind, value)
    }

    override fun getBinding(inflater: LayoutInflater, container: ViewGroup?): FragmentSearchBinding {
        return FragmentSearchBinding.inflate(inflater, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        views.stateView.contentView = views.searchResultRecycler
        views.stateView.eventCallback = this

        sharedActionViewModel = activityViewModelProvider.get(MessageSharedActionViewModel::class.java)
        sharedActionViewModel
                .stream()
                .onEach(::handleSharedAction)
                .launchIn(viewLifecycleOwner.lifecycleScope)
        merge(messageTranslationStore.updates, redactedContentRepository.contentResolved, redactedContentRevealManager.revealChanges)
                .onEach { eventId ->
                    withState(searchViewModel) { state ->
                        if (state.searchResult.any { it.event.eventId == eventId }) controller.setData(state)
                    }
                }
                .launchIn(viewLifecycleOwner.lifecycleScope)
        redactedContentRepository.failures
                .filter { failure ->
                    failure.roomId == fragmentArgs.roomId &&
                            withState(searchViewModel) { state -> state.searchResult.any { it.event.eventId == failure.eventId } }
                }
                .debounce(300)
                .onEach { view.showOptimizedSnackbar(getString(it.reason.messageRes)) }
                .launchIn(viewLifecycleOwner.lifecycleScope)
        messageTranslationStore.errors
                .onEach { requireActivity().toast(it) }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        configureRecyclerView()
    }

    private fun configureRecyclerView() {
        controller.start(fragmentArgs.roomId, viewLifecycleOwner.lifecycleScope)
        views.searchResultRecycler.trackItemsVisibilityChange()
        views.searchResultRecycler.configureWith(controller)
        (views.searchResultRecycler.layoutManager as? LinearLayoutManager)?.stackFromEnd = true
        controller.listener = this
        views.searchResultRecycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) (activity as? SearchActivity)?.onResultsDragged()
            }
        })
        // When the keyboard closes the viewport grows, but the stacked-from-end layout keeps its
        // anchor and leaves a keyboard-sized blank band at the top; re-anchor to the bottom.
        views.searchResultRecycler.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
            val oldHeight = oldBottom - oldTop
            if (oldHeight in 1 until (bottom - top) && !v.canScrollVertically(1)) {
                v.post {
                    val lastIndex = (controller.adapter.itemCount) - 1
                    if (lastIndex >= 0 && view != null) views.searchResultRecycler.scrollToPosition(lastIndex)
                }
            }
        }
    }

    override fun onDestroyView() {
        views.searchResultRecycler.cleanup()
        controller.stop()
        super.onDestroyView()
    }

    override fun invalidate() = withState(searchViewModel) { state ->
        if (state.searchResult.isNullOrEmpty()) {
            when (state.asyncSearchRequest) {
                is Loading -> {
                    views.stateView.state = StateView.State.Loading
                }
                is Fail -> {
                    views.stateView.state = StateView.State.Error(errorFormatter.toHumanReadable(state.asyncSearchRequest.error))
                }
                is Success -> {
                    views.stateView.state = StateView.State.Empty(
                            title = getString(CommonStrings.search_no_results),
                            image = ContextCompat.getDrawable(requireContext(), R.drawable.ic_search_no_results)
                    )
                }
                else -> Unit
            }
        } else {
            controller.setData(state)
            views.stateView.state = StateView.State.Content
        }
    }

    fun search(query: String) {
        view?.hideKeyboard()
        searchViewModel.handle(SearchAction.SearchWith(query))
    }

    override fun onRetryClicked() {
        searchViewModel.handle(SearchAction.Retry)
    }

    override fun onItemClicked(event: Event) =
            navigateToEvent(event)

    override fun onThreadSummaryClicked(event: Event) {
        navigateToEvent(event, true)
    }

    /**
     * Navigate and highlight the event. If this is a thread event,
     * user will be redirected to the appropriate thread room
     * @param event the event to navigate and highlight
     * @param forceNavigateToThread force navigate within the thread (ex. when user clicks on thread summary)
     */
    private fun navigateToEvent(event: Event, forceNavigateToThread: Boolean = false) {
        val roomId = event.roomId ?: return
        val rootThreadEventId = if (forceNavigateToThread) {
            event.eventId
        } else {
            event.getRootThreadEventId()
        }

        rootThreadEventId?.let { openThread(roomId, it, event.eventId) } ?: openRoom(roomId, event.eventId)
    }

    private fun openThread(roomId: String, rootThreadEventId: String, eventId: String?) {
        val threadTimelineArgs = ThreadTimelineArgs(
                roomId = roomId,
                displayName = fragmentArgs.roomDisplayName,
                avatarUrl = fragmentArgs.roomAvatarUrl,
                roomEncryptionTrustLevel = null,
                rootThreadEventId = rootThreadEventId
        )
        navigator.openThread(requireContext(), threadTimelineArgs, eventId)
    }

    private fun openRoom(roomId: String, eventId: String?) {
        navigator.openRoom(
                context = requireContext(),
                roomId = roomId,
                eventId = eventId,
        )
    }

    override fun loadMore() {
        searchViewModel.handle(SearchAction.LoadMore)
    }

    override fun onImageMessageClicked(
            messageImageContent: MessageImageInfoContent,
            mediaData: ImageContentRenderer.Data,
            view: View,
            inMemory: List<AttachmentData>
    ) {
        navigator.openMediaViewer(
                activity = requireActivity(),
                roomId = fragmentArgs.roomId,
                mediaData = mediaData,
                view = view,
                // The room attachment provider only knows locally cached events, so a crawled
                // search hit isn't found and the viewer would open on the first room attachment.
                inMemory = inMemory.ifEmpty { listOf(mediaData) },
                // A search hit stands on its own rather than being one of the room's media.
                standalonePreview = true,
        ) { }
    }

    override fun onVideoMessageClicked(
            messageVideoContent: MessageVideoContent,
            mediaData: VideoContentRenderer.Data,
            view: View,
            inMemory: List<AttachmentData>
    ) {
        navigator.openMediaViewer(
                activity = requireActivity(),
                roomId = fragmentArgs.roomId,
                mediaData = mediaData,
                view = view,
                // A hit stands on its own; a gallery's tile pages over that gallery's items.
                inMemory = inMemory.ifEmpty { listOf(mediaData) },
                standalonePreview = inMemory.isEmpty(),
                morphFromView = mediaData.hasPoster,
        ) { }
    }

    override fun onAudioMessageClicked(data: AudioGalleryData) {
        audioPlaybackController.playAudio(data)
    }

    override fun onVoiceControlButtonClicked(stableId: String, eventId: String, messageAudioContent: MessageAudioContent) {
        audioMessageHelper.stopPlayback(includeMessagePlayback = false)
        audioPlaybackController.playOrPause(fragmentArgs.roomId, stableId, messageAudioContent, eventId)
    }

    override fun onAudioSeekBarMovedTo(eventId: String, duration: Int, percentage: Float) {
        audioMessageHelper.movePlaybackTo(eventId, percentage, duration)
    }

    override fun onAvatarClicked(userId: String) {
        navigator.openRoomMemberProfile(userId, fragmentArgs.roomId, requireContext())
    }

    override fun onVoteToPoll(pollEventId: String, optionId: String) {
        searchViewModel.handle(SearchAction.VoteToPoll(pollEventId, optionId))
    }

    override fun onPollOptionLongClicked(pollStartEventId: String, optionId: String, optionAnswer: String): Boolean {
        pollVotersFactory.show(this, fragmentArgs.roomId, pollStartEventId, optionId, optionAnswer)
        return true
    }

    override fun onAddReaction(eventId: String) {
        if (searchViewModel.canReact()) emojiPicker.launch(EmojiReactionPickerActivity.intent(requireContext(), eventId, fragmentArgs.roomId))
    }

    override fun onToggleReaction(eventId: String, reaction: String, add: Boolean) {
        if (!searchViewModel.canReact()) {
            reactionsSummaryFactory.clearPendingToggles()
            controller.refreshResults()
            return
        }
        reactionsSummaryFactory.onReactionToggled(eventId, reaction, add)
        searchViewModel.handleMessageAction(EventSharedAction.QuickReact(eventId, reaction, add))
    }

    override fun onViewReactions(informationData: MessageInformationData) {
        ViewReactionsBottomSheet.newInstance(fragmentArgs.roomId, informationData)
                .show(requireActivity().supportFragmentManager, "DISPLAY_REACTIONS")
    }

    override fun onEventLongClicked(informationData: MessageInformationData, galleryItemIndex: Int?): Boolean {
        view?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        actionsTargetEventId = informationData.eventId
        MessageActionsBottomSheet
                .newInstance(fragmentArgs.roomId, informationData, false, galleryItemIndex)
                .show(requireActivity().supportFragmentManager, "MESSAGE_CONTEXTUAL_ACTIONS")
        return true
    }

    private fun handleSharedAction(action: EventSharedAction) {
        when (action) {
            is EventSharedAction.Copy -> copyAndNotify(action.content)
            is EventSharedAction.CopyEventId -> copyAndNotify(action.eventId)
            is EventSharedAction.CopyPermalink -> {
                val permalink = session.permalinkService().createPermalink(fragmentArgs.roomId, action.eventId)
                copyAndNotify(permalink.orEmpty())
            }
            is EventSharedAction.ViewSource -> showJsonDialog(action.content)
            is EventSharedAction.ViewDecryptedSource -> showJsonDialog(action.content)
            is EventSharedAction.Translate -> messageTranslationStore.translate(action.eventId, action.source, action.text, action.formattedBody)
            is EventSharedAction.Untranslate -> messageTranslationStore.untranslate(action.eventId)
            is EventSharedAction.RevealRedacted -> redactedContentRevealManager.setRevealedWithEdits(fragmentArgs.roomId, action.eventId, true)
            is EventSharedAction.HideRedacted -> redactedContentRevealManager.setRevealedWithEdits(fragmentArgs.roomId, action.eventId, false)
            is EventSharedAction.OpenUserProfile -> onAvatarClicked(action.userId)
            is EventSharedAction.ViewReactions -> onViewReactions(action.messageInformationData)
            is EventSharedAction.ViewEditHistory ->
                ViewEditHistoryBottomSheet.newInstance(fragmentArgs.roomId, action.messageInformationData)
                        .show(requireActivity().supportFragmentManager, "DISPLAY_EDITS")
            is EventSharedAction.JumpToRelation -> {
                val targetThreadRootId = session.getRoom(fragmentArgs.roomId)
                        ?.getTimelineEvent(action.targetEventId)
                        ?.root
                        ?.getRootThreadEventId()
                val threadRootId = targetThreadRootId ?: action.sourceThreadRootEventId?.takeIf { it == action.targetEventId }
                if (threadRootId != null) {
                    openThread(fragmentArgs.roomId, threadRootId,
                            if (targetThreadRootId != null) action.targetEventId else action.sourceEventId)
                } else {
                    openRoom(fragmentArgs.roomId, action.targetEventId)
                }
            }
            is EventSharedAction.OnUrlClicked -> {
                if (!openPermalinkInApp(requireContext(), action.url)) {
                    openUrlInExternalBrowser(requireContext(), action.url)
                }
            }
            is EventSharedAction.OnUrlLongClicked -> copyUrl(action.url)
            EventSharedAction.UseKeyBackup -> startActivity(KeysBackupRestoreActivity.intent(requireContext()))
            EventSharedAction.ViewInRoom -> actionsTargetEventId?.let { openRoom(fragmentArgs.roomId, it) }
            is EventSharedAction.Reply -> openComposer(action.eventId, PendingEventAction.REPLY)
            is EventSharedAction.ReplyInThread -> openComposer(action.eventId, PendingEventAction.REPLY_IN_THREAD)
            is EventSharedAction.Edit -> openComposer(action.eventId, PendingEventAction.EDIT)
            is EventSharedAction.Forward -> messageMediaActions.forward(this, action)
            is EventSharedAction.Share -> messageMediaActions.share(this, action.messageContent, ::showErrorInSnackbar)
            is EventSharedAction.Save -> saveAttachments(action, listOf(action.messageContent))
            is EventSharedAction.SaveAll -> saveAttachments(action, action.items)
            is EventSharedAction.AddReaction -> onAddReaction(action.eventId)
            is EventSharedAction.QuickReact -> onToggleReaction(action.eventId, action.clickedOn, action.add)
            is EventSharedAction.Redact -> redactMessage(action)
            is EventSharedAction.EndPoll -> confirmAction(
                    action,
                    CommonStrings.end_poll_confirmation_title,
                    CommonStrings.end_poll_confirmation_description,
                    CommonStrings.end_poll_confirmation_approve_button,
                    im.vector.lib.ui.styles.R.style.ThemeOverlay_Vector_MaterialAlertDialog,
            )
            is EventSharedAction.IgnoreUser -> if (action.senderId != null) confirmAction(
                    action,
                    CommonStrings.room_participants_action_ignore_title,
                    CommonStrings.room_participants_action_ignore_prompt_msg,
                    CommonStrings.room_participants_action_ignore,
                    im.vector.lib.ui.styles.R.style.ThemeOverlay_Vector_MaterialAlertDialog_Destructive,
            )
            is EventSharedAction.Resend,
            is EventSharedAction.Pin,
            is EventSharedAction.Unpin,
            is EventSharedAction.ReRequestKey,
            is EventSharedAction.SkipCompression -> searchViewModel.handleMessageAction(action)
            is EventSharedAction.Select, EventSharedAction.Separator -> Unit
        }
    }

    private fun openComposer(eventId: String, action: PendingEventAction) {
        navigator.openRoom(requireContext(), fragmentArgs.roomId, eventId, pendingEventAction = action)
    }

    private fun saveAttachments(action: EventSharedAction, items: List<MessageWithAttachmentContent>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                !checkPermissions(PERMISSIONS_FOR_WRITING_FILES, requireActivity(), savePermission)) {
            sharedActionViewModel.pendingAction = action
            return
        }
        messageMediaActions.save(this, items, ::showErrorInSnackbar)
    }

    private fun redactMessage(action: EventSharedAction.Redact) {
        val failed = session.getRoom(fragmentArgs.roomId)?.getTimelineEvent(action.eventId)?.root?.sendState?.hasFailed() == true
        if (failed || vectorPreferences.skipRedactionConfirmation()) {
            searchViewModel.redactMessage(action.eventId, reason = null)
        } else {
            ConfirmationDialogBuilder.show(
                    activity = requireActivity(),
                    askForReason = action.askForReason,
                    confirmationRes = action.dialogDescriptionRes,
                    positiveRes = CommonStrings.action_redact,
                    reasonHintRes = CommonStrings.redact_event_dialog_reason_hint,
                    titleRes = action.dialogTitleRes,
            ) { reason -> searchViewModel.redactMessage(action.eventId, reason) }
        }
    }

    private fun confirmAction(action: EventSharedAction, title: Int, description: Int, positive: Int, theme: Int) {
        MaterialAlertDialogBuilder(requireContext(), theme)
                .setTitle(title)
                .setMessage(description)
                .setNegativeButton(CommonStrings.action_cancel, null)
                .setPositiveButton(positive) { _, _ -> searchViewModel.handleMessageAction(action) }
                .show()
    }

    override fun onUrlLongClicked(url: String): Boolean {
        copyUrl(url)
        return true
    }

    private fun copyUrl(url: String) {
        if (url.isTappableLink()) copyToClipboard(requireContext(), url, true, CommonStrings.link_copied_to_clipboard)
    }

    private fun copyAndNotify(content: String) {
        copyToClipboard(requireContext(), content, false)
        view?.showOptimizedSnackbar(getString(CommonStrings.copied_to_clipboard))
    }

    private fun showJsonDialog(content: String) {
        JSonViewerDialog.newInstance(content, -1, createJSonViewerStyleProvider(colorProvider))
                .show(childFragmentManager, "JSON_VIEWER")
    }
}
