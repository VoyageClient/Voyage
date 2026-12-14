/*
 * Copyright 2022-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.composer

import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.text.buildSpannedString
import androidx.core.view.isVisible
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import com.airbnb.mvrx.fragmentViewModel
import com.airbnb.mvrx.parentFragmentViewModel
import com.airbnb.mvrx.withState
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import im.vector.app.R
import im.vector.app.core.date.DateFormatKind
import im.vector.app.core.date.VectorDateFormatter
import im.vector.app.core.error.fatalError
import im.vector.app.core.extensions.bodyName
import im.vector.app.core.extensions.getVectorLastMessageContent
import im.vector.app.core.extensions.hideKeyboard
import im.vector.app.core.extensions.orEmpty
import im.vector.app.core.extensions.registerStartForActivityResult
import im.vector.app.core.extensions.showKeyboard
import im.vector.app.core.glide.GlideApp
import im.vector.app.core.hardware.vibrate
import im.vector.app.core.platform.VectorBaseFragment
import im.vector.app.core.platform.showOptimizedSnackbar
import im.vector.app.core.resources.BuildMeta
import im.vector.app.core.utils.ExpandingBottomSheetBehavior
import im.vector.app.core.utils.KeyboardDebug
import im.vector.app.core.utils.PERMISSIONS_FOR_VOICE_MESSAGE
import im.vector.app.core.utils.checkPermissions
import im.vector.app.core.utils.clearStaleFocus
import im.vector.app.core.utils.onPermissionDeniedDialog
import im.vector.app.core.utils.registerForPermissionsResult
import im.vector.app.databinding.FragmentComposerBinding
import im.vector.app.features.VectorFeatures
import im.vector.app.features.attachments.AttachmentType
import im.vector.app.features.attachments.AttachmentTypeSelectorSharedAction
import im.vector.app.features.attachments.AttachmentTypeSelectorSharedActionViewModel
import im.vector.app.features.attachments.AttachmentTypeSelectorView
import im.vector.app.features.attachments.AttachmentTypeSelectorViewModel
import im.vector.app.features.attachments.AttachmentsHelper
import im.vector.app.features.attachments.ShareIntentHandler
import im.vector.app.features.attachments.preview.AttachmentsPreviewActivity
import im.vector.app.features.attachments.preview.AttachmentsPreviewArgs
import im.vector.app.features.attachments.toGroupedContentAttachmentData
import im.vector.app.features.bulk.BulkActionQueue
import im.vector.app.features.command.Command
import im.vector.app.features.command.ParsedCommand
import im.vector.app.features.delayedevents.ScheduleTimePicker
import im.vector.app.features.delayedevents.ScheduleTimePicker.HOUR_MS
import im.vector.app.features.devtools.RoomDevToolViewState
import im.vector.app.features.home.AvatarRenderer
import im.vector.app.features.home.room.detail.AutoCompleter
import im.vector.app.features.home.room.detail.MediaCaption
import im.vector.app.features.home.room.detail.RoomDetailAction
import im.vector.app.features.home.room.detail.TimelineFragment
import im.vector.app.features.home.room.detail.TimelineScrollDebug
import im.vector.app.features.home.room.detail.TimelineViewModel
import im.vector.app.features.home.room.detail.composer.link.SetLinkFragment
import im.vector.app.features.home.room.detail.composer.sed.SED_MATCH_TIMEOUT_MS
import im.vector.app.features.home.room.detail.composer.sed.SedExpression
import im.vector.app.features.home.room.detail.composer.sed.SedParseResult
import im.vector.app.features.home.room.detail.composer.sed.SedScriptResult
import im.vector.app.features.home.room.detail.composer.sed.SedTimeoutException
import im.vector.app.features.home.room.detail.composer.sed.parseSed
import im.vector.app.features.home.room.detail.composer.voice.VoiceDraftCaption
import im.vector.app.features.home.room.detail.composer.voice.VoiceMessageRecorderView
import im.vector.app.features.home.room.detail.timeline.action.MessageSharedActionViewModel
import im.vector.app.features.home.room.detail.timeline.helper.AudioMessagePlaybackTracker
import im.vector.app.features.home.room.detail.upgrade.MigrateRoomBottomSheet
import im.vector.app.features.html.PillImageSpan
import im.vector.app.features.html.expandPillSpans
import im.vector.app.features.html.setPillSpan
import im.vector.app.features.imagepack.edit.ImagePackProgressDialog
import im.vector.app.features.imagepack.picker.StickerPickerBottomSheet
import im.vector.app.features.location.LocationSharingMode
import im.vector.app.features.matrixto.OriginOfMatrixTo
import im.vector.app.features.media.MediaContentRevealManager
import im.vector.app.features.media.MxcMediaOpener
import im.vector.app.features.permalink.NavigationInterceptor
import im.vector.app.features.permalink.PermalinkHandler
import im.vector.app.features.poll.PollMode
import im.vector.app.features.reactions.EmojiKeyboardController
import im.vector.app.features.redaction.MassRedactionManager
import im.vector.app.features.redaction.preservation.RedactedContentRevealManager
import im.vector.app.features.roommemberprofile.HomeserverInfoCollector
import im.vector.app.features.settings.VectorPreferences
import im.vector.app.features.share.SharedData
import im.vector.app.features.themes.ThemeUtils
import im.vector.app.features.voice.VoiceFailure
import im.vector.lib.strings.CommonStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.matrix.android.sdk.api.MatrixPatterns.getServerName
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.content.ContentAttachmentData
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.events.model.isEdition
import org.matrix.android.sdk.api.session.events.model.isThread
import org.matrix.android.sdk.api.session.permalinks.PermalinkData
import org.matrix.android.sdk.api.session.permalinks.PermalinkParser
import org.matrix.android.sdk.api.session.room.getTimelineEvent
import org.matrix.android.sdk.api.session.room.model.Membership
import org.matrix.android.sdk.api.session.room.model.RoomType
import org.matrix.android.sdk.api.session.room.model.message.ImageInfo
import org.matrix.android.sdk.api.session.room.model.message.MessageStickerContent
import org.matrix.android.sdk.api.session.room.model.message.MessageType
import org.matrix.android.sdk.api.session.room.model.message.MessageWithAttachmentContent
import org.matrix.android.sdk.api.session.room.model.message.isForward
import org.matrix.android.sdk.api.session.room.model.relation.MassRedactionRange
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import org.matrix.android.sdk.api.session.room.timeline.getTextEditableContent
import org.matrix.android.sdk.api.util.MatrixItem
import org.matrix.android.sdk.api.util.toRoomAliasMatrixItem
import reactivecircus.flowbinding.android.view.focusChanges
import reactivecircus.flowbinding.android.widget.textChanges
import timber.log.Timber
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

@AndroidEntryPoint
class MessageComposerFragment : VectorBaseFragment<FragmentComposerBinding>(), AttachmentsHelper.Callback, AttachmentTypeSelectorView.Callback {

    companion object {
        private const val ircPattern = " (IRC)"
        private const val SED_SCAN_LIMIT = 200
        private val SED_TARGET_MSG_TYPES = setOf(MessageType.MSGTYPE_TEXT, MessageType.MSGTYPE_EMOTE, MessageType.MSGTYPE_NOTICE)
    }

    @Inject lateinit var autoCompleterFactory: AutoCompleter.Factory
    @Inject lateinit var avatarRenderer: AvatarRenderer
    @Inject lateinit var shareIntentHandler: ShareIntentHandler
    @Inject lateinit var vectorPreferences: VectorPreferences
    @Inject lateinit var vectorFeatures: VectorFeatures
    @Inject lateinit var buildMeta: BuildMeta
    @Inject lateinit var session: Session
    @Inject lateinit var dateFormatter: VectorDateFormatter
    @Inject lateinit var emoteShortcodeProcessor: im.vector.app.features.imagepack.EmoteShortcodeProcessor
    @Inject lateinit var emojiPickerSectionFactory: im.vector.app.features.reactions.EmojiPickerSectionFactory
    @Inject lateinit var mediaContentRevealManager: MediaContentRevealManager
    @Inject lateinit var messageTranslationStore: im.vector.app.features.translation.MessageTranslationStore
    @Inject lateinit var bulkActionQueue: BulkActionQueue
    @Inject lateinit var redactedContentRevealManager: RedactedContentRevealManager
    @Inject lateinit var pgpKeyStore: im.vector.app.features.pgp.PgpKeyStore
    @Inject lateinit var permalinkHandler: PermalinkHandler
    @Inject lateinit var audioMessagePlaybackTracker: AudioMessagePlaybackTracker
    @Inject lateinit var homeserverInfoCollector: HomeserverInfoCollector
    @Inject lateinit var mxcMediaOpener: MxcMediaOpener

    private val roomId: String get() = withState(timelineViewModel) { it.roomId }

    private val autoCompleters: MutableMap<EditText, AutoCompleter> = hashMapOf()

    // Custom inline emoji+emote keyboard, works on all API levels (the old vanniktech popup needed API 21+).
    private var emojiKeyboardController: EmojiKeyboardController? = null

    // Back closes the emoji panel and the keyboard together, straight back to the timeline.
    private val closeEmojiPanelOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            emojiKeyboardController?.close()
        }
    }
    private var composerHadFocus = false

    private val glideRequests by lazy {
        GlideApp.with(this)
    }

    private val isEmojiKeyboardVisible: Boolean
        get() = vectorPreferences.showEmojiKeyboard()

    private var lockSendButton = false

    // Set while clearing the composer for a media send, so the stale sendMode (still holding the sent
    // caption until popDraft resets it) isn't re-applied over the cleared box. See renderRegularMode.
    private var suppressStaleComposerRender = false

    /** True while the composer shows a reply/edit/quote, whose text is the mode's rather than the user's. */
    private var composerInSpecialMode = false

    private lateinit var attachmentsHelper: AttachmentsHelper
    private val attachmentTypeSelector: AttachmentTypeSelectorView get() = views.attachmentTypeSelector
    private var bottomSheetBehavior: ExpandingBottomSheetBehavior<View>? = null

    private val timelineViewModel: TimelineViewModel by parentFragmentViewModel()
    private val messageComposerViewModel: MessageComposerViewModel by parentFragmentViewModel()
    private lateinit var sharedActionViewModel: MessageSharedActionViewModel
    private val attachmentViewModel: AttachmentTypeSelectorViewModel by fragmentViewModel()
    private val attachmentActionsViewModel: AttachmentTypeSelectorSharedActionViewModel by viewModels()

    private val composer: MessageComposerView get() = views.composerLayout

    override fun getBinding(inflater: LayoutInflater, container: ViewGroup?): FragmentComposerBinding {
        return FragmentComposerBinding.inflate(inflater, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch { emojiPickerSectionFactory.warm(roomId) }

        sharedActionViewModel = activityViewModelProvider.get(MessageSharedActionViewModel::class.java)

        attachmentsHelper = AttachmentsHelper(requireContext(), this, buildMeta).register()

        setupBottomSheet()
        setupComposer()
        setupVoiceRecorder()
        setupEmojiButton()
        setupStickerPicker()

        if (vectorPreferences.useClassicComposer()) {
            val background = ThemeUtils.getColor(requireContext(), im.vector.lib.ui.styles.R.attr.vctr_toolbar_background)
            views.root.setBackgroundColor(background)
            // The layout defaults to the timeline color for the modern composer; classic is toolbar-colored
            // all the way up to its separator, so the two must not differ or the seam shows as a band.
            views.composerLayout.setBackgroundColor(background)
            attachmentTypeSelector.applyClassicComposerStyle()
        }

        attachmentTypeSelector.callback = this
        attachmentTypeSelector.setAttachmentVisibility(AttachmentType.LOCATION, vectorFeatures.isLocationSharingEnabled())
        // No maplibre below API 21: keep the entry visible but dimmed and inert.
        attachmentTypeSelector.setAttachmentEnabled(AttachmentType.LOCATION, Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP)
        attachmentTypeSelector.setAttachmentVisibility(AttachmentType.POLL, !isThreadTimeLine())

        val closeSelectorOnBack = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = attachmentTypeSelector.hide()
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, closeSelectorOnBack)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, closeEmojiPanelOnBack)
        attachmentTypeSelector.onOpenChanged = { isOpen -> closeSelectorOnBack.isEnabled = isOpen }
        dismissSelectorOnTouchOutside()

        messageComposerViewModel.observeViewEvents {
            // Every view event but the send-button animation is a terminal outcome of the in-flight
            // send or command, including the ones that end in a dialog or a navigation instead of a
            // SendMessageResult. Releasing here keeps the composer from staying locked forever.
            if (it !is MessageComposerViewEvents.AnimateSendButtonVisibility) {
                lockSendButton = false
            }
            when (it) {
                is MessageComposerViewEvents.JoinRoomCommandSuccess -> handleJoinedToAnotherRoom(it)
                is MessageComposerViewEvents.SlashCommandConfirmationRequest -> handleSlashCommandConfirmationRequest(it)
                is MessageComposerViewEvents.TelegramExportProgress -> renderTelegramExportProgress(it)
                is MessageComposerViewEvents.TelegramExportEnded -> {
                    telegramExportEnded = true
                    if (!telegramExportErrorPending) dismissTelegramExportDialog()
                }
                is MessageComposerViewEvents.SendMessageResult -> renderSendMessageResult(it)
                is MessageComposerViewEvents.ShowMessage -> showSnackWithMessage(it.message)
                is MessageComposerViewEvents.MessageScheduled -> {
                    composer.renderComposerMode(MessageComposerMode.Normal(""))
                    showSnackWithMessage(getString(CommonStrings.schedule_message_success, dateFormatter.format(it.sendTs, DateFormatKind.DEFAULT_DATE_AND_TIME)))
                }
                is MessageComposerViewEvents.ScheduleFailed -> showErrorInSnackbar(it.throwable)
                is MessageComposerViewEvents.ShowRoomUpgradeDialog -> handleShowRoomUpgradeDialog(it)
                is MessageComposerViewEvents.AnimateSendButtonVisibility -> handleSendButtonVisibilityChanged(it)
                is MessageComposerViewEvents.OpenRoomMemberProfile -> openRoomMemberProfile(it.userId)
                is MessageComposerViewEvents.OpenMedia -> openMedia(it)
                is MessageComposerViewEvents.ShowMassRedactConfirmation -> handleMassRedactConfirmation(it)
                is MessageComposerViewEvents.OpenRoomLink -> handleOpenRoomLink(it)
                is MessageComposerViewEvents.VoicePlaybackOrRecordingFailure -> {
                    if (it.throwable is VoiceFailure.UnableToRecord) {
                        onCannotRecord()
                    }
                    showErrorInSnackbar(it.throwable)
                }
                is MessageComposerViewEvents.InsertUserDisplayName -> insertUserDisplayNameInTextEditor(it.userId)
                is MessageComposerViewEvents.JumpToEvent -> handleJumpToEvent(it)
                is MessageComposerViewEvents.JumpToPermalink -> handleJumpToPermalink(it)
                is MessageComposerViewEvents.LaunchPgpInteraction -> launchPgpInteraction(it.pendingIntent)
            }
        }

        val initialState = withState(messageComposerViewModel) { it }
        (composer as? View)?.isVisible = initialState.isComposerVisible
        renderRoomEncryption(initialState)
        renderVoiceRecorder(initialState)
        renderSendMode(initialState)
        var renderedMode = initialState.sendMode to initialState.isComposerVisible
        messageComposerViewModel.onEach(MessageComposerViewState::sendMode, MessageComposerViewState::canSendMessage) { _, _ ->
            val state = withState(messageComposerViewModel) { it }
            val mode = state.sendMode to state.isComposerVisible
            if (mode != renderedMode) {
                renderSendMode(state)
                renderedMode = mode
            }
        }

        // Re-render the reply preview's media when the user reveals hidden media elsewhere (e.g. in
        // the timeline) so it updates in place rather than only after re-opening the reply.
        mediaContentRevealManager.revealedEvents
                .onEach { composer.refreshRelatedMessageMedia() }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        // The preview's target can change without its event changing: translated or untranslated, or a
        // redaction revealed or hidden again.
        merge(messageTranslationStore.updates, redactedContentRevealManager.revealChanges)
                .onEach { eventId -> rerenderSpecialModeFor(eventId) }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        attachmentActionsViewModel.stream()
                .filterIsInstance<AttachmentTypeSelectorSharedAction.SelectAttachmentTypeAction>()
                .onEach { onTypeSelected(it.attachmentType) }
                .launchIn(lifecycleScope)

        messageComposerViewModel.stateFlow.map { it.isFullScreen }
                .distinctUntilChanged()
                .onEach { isFullScreen ->
                    val state = if (isFullScreen) ExpandingBottomSheetBehavior.State.Expanded else ExpandingBottomSheetBehavior.State.Collapsed
                    bottomSheetBehavior?.setState(state)
                }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        if (savedInstanceState == null) {
            handleShareData()
        }
    }

    override fun onResume() {
        super.onResume()

        emojiKeyboardController?.onResume()
        audioMessagePlaybackTracker.track(AudioMessagePlaybackTracker.RECORDING_ID, views.composerLayout.voiceRecorderView)
        restoreComposerFocusIfLost()
        // Focus restoration by the window itself lands after onResume, so re-check once it has settled.
        (composer as? View)?.post { if (view != null) restoreComposerFocusIfLost() }
    }

    // Coming back from background can leave the IME up with nothing focused — or with a selectable
    // message body focused, which can't be typed into — so typing goes nowhere.
    private fun restoreComposerFocusIfLost() {
        if (!isResumed || (composer as? View)?.isVisible != true) return
        val focused = view?.rootView?.findFocus()
        if (focused === composer.editText) return
        if (composerHadFocus && focused?.onCheckIsTextEditor() != true) {
            composer.editText.requestFocus()
        }
    }

    override fun onPause() {
        super.onPause()

        emojiKeyboardController?.onPause()
        audioMessagePlaybackTracker.untrack(AudioMessagePlaybackTracker.RECORDING_ID, views.composerLayout.voiceRecorderView)
        audioMessagePlaybackTracker.pauseAllPlaybacks()
        if (dismissViewLoadingOnPause) {
            dismissViewLoadingOnPause = false
            dismissLoadingDialog()
            slashCommandLoadingShown = false
        }

        withState(messageComposerViewModel) {
            when {
                it.isVoiceRecording && requireActivity().isChangingConfigurations -> {
                    // we're rotating, maintain any active recordings
                }
                else -> {
                    messageComposerViewModel.handle(MessageComposerAction.OnEntersBackground(composer.getDraftContent().toString()))
                }
            }
        }
    }

    override fun onDestroyView() {
        dismissTelegramExportDialog()
        slashCommandLoadingShown = false
        // Before super: dismissing the autocomplete popups calls back into the composer views.
        emojiKeyboardController?.destroy()
        emojiKeyboardController = null
        autoCompleters.values.forEach(AutoCompleter::clear)
        autoCompleters.clear()
        // A recording saved as the room's voice draft must outlive the room screen, or reopening it finds no file.
        val keepsVoiceDraft = withState(messageComposerViewModel) { it.isVoiceRecording || it.sendMode is SendMode.Voice }
        messageComposerViewModel.endAllVoiceActions(deleteRecord = !keepsVoiceDraft)

        super.onDestroyView()
    }

    override fun invalidate() = withState(
            messageComposerViewModel, attachmentViewModel
    ) { messageComposerState, _ ->
        (composer as? View)?.isVisible = messageComposerState.isComposerVisible
        renderRoomEncryption(messageComposerState)
        renderVoiceRecorder(messageComposerState)
        renderSendButtonVisibility(messageComposerState)
    }

    private fun renderRoomEncryption(state: MessageComposerViewState) {
        composer.renderRoomEncryption(
                isEncrypted = state.isRoomEncrypted == true,
                trustLevel = state.roomEncryptionTrustLevel,
                isPgp = state.isRoomEncrypted == false && pgpKeyStore.isEnabled && pgpKeyStore.isRoomPgpEnabled(state.roomId),
        )
    }

    private fun renderVoiceRecorder(state: MessageComposerViewState) {
        views.composerLayout.voiceRecorderView.render(state.voiceRecordingUiState)
        views.composerLayout.renderVoiceMode(state.isComposerVisible && state.isVoiceRecording)
    }

    private fun renderSendMode(state: MessageComposerViewState) {
        // The classic composer swaps the send and save icons when changing modes.
        if (!state.isSendButtonVisible) renderSendButtonVisibility(state)
        if (!state.isComposerVisible) return
        when (val mode = state.sendMode) {
            is SendMode.Regular -> renderRegularMode(mode.text)
            is SendMode.Edit -> renderSpecialMode(MessageComposerMode.Edit(mode.timelineEvent, mode.text))
            is SendMode.Reply -> renderSpecialMode(MessageComposerMode.Reply(mode.timelineEvent, mode.text))
            is SendMode.Voice -> renderVoiceMessageMode(mode.text)
        }
        if (state.isSendButtonVisible) renderSendButtonVisibility(state)
    }

    private fun setupVoiceRecorder() {
        views.composerLayout.voiceRecorderView.callback = object : VoiceMessageRecorderView.Callback {
            override fun onVoicePlaybackButtonClicked() {
                messageComposerViewModel.handle(MessageComposerAction.PlayOrPauseRecordingPlayback)
            }

            override fun onDeleteVoiceMessage() {
                messageComposerViewModel.handle(MessageComposerAction.EndRecordingVoiceMessage(isCancelled = true, rootThreadEventId = rootThreadEventId()))
                messageComposerViewModel.handle(MessageComposerAction.OnVoiceRecordingUiStateChanged(VoiceMessageRecorderView.RecordingUiState.Idle))
            }

            override fun onRecordingWaveformClicked() = pauseVoiceRecording()

            override fun onVoiceWaveformTouchedUp(percentage: Float, duration: Int) {
                messageComposerViewModel.handle(MessageComposerAction.VoiceWaveformTouchedUp(AudioMessagePlaybackTracker.RECORDING_ID, duration, percentage))
            }

            override fun onVoiceWaveformMoved(percentage: Float, duration: Int) {
                messageComposerViewModel.handle(MessageComposerAction.VoiceWaveformTouchedUp(AudioMessagePlaybackTracker.RECORDING_ID, duration, percentage))
            }
        }
    }

    private fun pauseVoiceRecording() {
        messageComposerViewModel.handle(MessageComposerAction.PauseRecordingVoiceMessage)
        messageComposerViewModel.handle(MessageComposerAction.OnVoiceRecordingUiStateChanged(VoiceMessageRecorderView.RecordingUiState.Draft))
    }

    private fun rootThreadEventId(): String? = withState(messageComposerViewModel) { it.rootThreadEventId }

    private fun renderSendButtonVisibility(state: MessageComposerViewState) {
        renderMicrophoneVisibility(state)
        val recorderClaimsSlot = vectorPreferences.isVoiceMessageButtonEnabled() &&
                state.voiceRecordingUiState !is VoiceMessageRecorderView.RecordingUiState.Recording
        composer.sendButton.visibility = when {
            state.isSendButtonVisible -> View.VISIBLE
            recorderClaimsSlot -> View.INVISIBLE
            else -> View.GONE
        }
    }

    private fun setupStickerPicker() {
        childFragmentManager.setFragmentResultListener(StickerPickerBottomSheet.RESULT_KEY, viewLifecycleOwner) { _, bundle ->
            val url = bundle.getString(StickerPickerBottomSheet.BUNDLE_URL) ?: return@setFragmentResultListener
            val width = bundle.getInt(StickerPickerBottomSheet.BUNDLE_WIDTH)
            val height = bundle.getInt(StickerPickerBottomSheet.BUNDLE_HEIGHT)
            val size = bundle.getLong(StickerPickerBottomSheet.BUNDLE_SIZE)
            // Only send info when we actually know the dimensions; otherwise omit it rather than send zeros.
            val info = if (width > 0 && height > 0) {
                ImageInfo(
                        mimeType = bundle.getString(StickerPickerBottomSheet.BUNDLE_MIME),
                        width = width,
                        height = height,
                        size = size,
                )
            } else {
                null
            }
            val content = MessageStickerContent(
                    body = bundle.getString(StickerPickerBottomSheet.BUNDLE_BODY) ?: "",
                    info = info,
                    url = url,
            )
            messageComposerViewModel.handle(MessageComposerAction.SendSticker(content))
        }
    }

    private fun setupBottomSheet() {
        val parentView = view?.parent as? View ?: return
        bottomSheetBehavior = ExpandingBottomSheetBehavior.from(parentView)?.apply {
            applyInsetsToContentViewWhenCollapsed = true
            topOffset = 22
            useScrimView = true
            scrimViewTranslationZ = 8
            minCollapsedHeight = { -1 }
            isDraggable = false
            callback = object : ExpandingBottomSheetBehavior.Callback {
                override fun onStateChanged(state: ExpandingBottomSheetBehavior.State) {
                    // Dragging is disabled while the composer is collapsed
                    bottomSheetBehavior?.isDraggable = state != ExpandingBottomSheetBehavior.State.Collapsed

                    val setFullScreen = when (state) {
                        ExpandingBottomSheetBehavior.State.Collapsed -> false
                        ExpandingBottomSheetBehavior.State.Expanded -> true
                        else -> return
                    }

                    messageComposerViewModel.handle(MessageComposerAction.SetFullScreen(setFullScreen))
                }

                override fun onSlidePositionChanged(view: View, yPosition: Float) = Unit
            }
        }
    }

    // Permission denial stays silent so it does not cover the composer.
    private val permissionVoiceMessageLauncher = registerForPermissionsResult { _, _ -> }

    private fun renderMicrophoneVisibility(state: MessageComposerViewState) {
        val visible = vectorPreferences.isVoiceMessageButtonEnabled() && state.isVoiceMessageRecorderVisible && !state.isVoiceRecording
        composer.microphoneButton.isVisible = visible
    }

    private fun setupComposer() {
        composer.microphoneButton.setOnClickListener {
            withState(messageComposerViewModel) { state ->
                if (state.isComposerVisible && !state.isVoiceRecording &&
                        checkPermissions(PERMISSIONS_FOR_VOICE_MESSAGE, requireActivity(), permissionVoiceMessageLauncher)) {
                    messageComposerViewModel.handle(MessageComposerAction.StartRecordingVoiceMessage)
                    vibrate(requireContext())
                }
            }
        }
        val composerEditText = composer.editText
        composerEditText.setHint(CommonStrings.room_message_placeholder)
        views.composerLayout.roomId = roomId
        views.composerLayout.isThreadTimeline = isThreadTimeLine()

        initAutoCompleter(composer.editText)

        observerUserTyping()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            composerEditText.setUseIncognitoKeyboard(vectorPreferences.useIncognitoKeyboard())
        }
        composerEditText.setSendMessageWithEnter(vectorPreferences.sendMessageWithEnter())

        composerEditText.setOnEditorActionListener { v, actionId, keyEvent ->
            val imeActionId = actionId and EditorInfo.IME_MASK_ACTION
            val isSendAction = EditorInfo.IME_ACTION_DONE == imeActionId || EditorInfo.IME_ACTION_SEND == imeActionId
            // Add external keyboard functionality (to send messages)
            val externalKeyboardPressedEnter = null != keyEvent &&
                    !keyEvent.isShiftPressed &&
                    keyEvent.keyCode == KeyEvent.KEYCODE_ENTER &&
                    resources.configuration.keyboard != Configuration.KEYBOARD_NOKEYS
            val sendMessageWithEnter = externalKeyboardPressedEnter && vectorPreferences.sendMessageWithEnter()
            val result = if (isSendAction || sendMessageWithEnter) {
                sendTextMessage(v.text.expandPillSpans())
                true
            } else false
            result
        }

        composer.emojiButton?.isVisible = vectorPreferences.showEmojiKeyboard()

        val showKeyboard = withState(timelineViewModel) { it.showKeyboardWhenPresented }
        if (isThreadTimeLine() && showKeyboard) {
            // Show keyboard when the user started a thread
            composerEditText.showKeyboard(andRequestFocus = true)
        }
        composer.callback = object : Callback {
            override fun onAddAttachment() {
                attachmentTypeSelector.show(composer.attachmentButton)
            }

            override fun onExpandOrCompactChange() {
                composer.emojiButton?.isVisible = isEmojiKeyboardVisible
            }

            override fun onSendMessage(text: CharSequence) = withState(messageComposerViewModel) { state ->
                if (state.isVoiceRecording) {
                    messageComposerViewModel.handle(
                            MessageComposerAction.EndRecordingVoiceMessage(isCancelled = false, rootThreadEventId = state.rootThreadEventId)
                    )
                } else {
                    sendTextMessage(text, composer.formattedText)
                    if (state.isFullScreen) {
                        messageComposerViewModel.handle(MessageComposerAction.SetFullScreen(false))
                    }
                }
            }

            override fun onSendLongPressed(text: CharSequence): Boolean = withState(messageComposerViewModel) { state ->
                if (!state.canScheduleMessages || state.sendMode !is SendMode.Regular || state.isInThreadTimeline() ||
                        state.isVoiceRecording || text.isBlank()) {
                    return@withState false
                }
                val formattedText = composer.formattedText
                (parentFragment as TimelineFragment).openAfterKeyboardDismissal {
                    if (!isAdded || view == null) return@openAfterKeyboardDismissal
                    ScheduleTimePicker.show(
                            context = requireContext(),
                            title = getString(CommonStrings.schedule_message_title),
                            presets = listOf(
                                    ScheduleTimePicker.Preset(getString(CommonStrings.schedule_preset_in_1_hour), ScheduleTimePicker.inMillis(HOUR_MS)),
                                    ScheduleTimePicker.Preset(getString(CommonStrings.schedule_preset_in_3_hours), ScheduleTimePicker.inMillis(3 * HOUR_MS)),
                                    ScheduleTimePicker.Preset(getString(CommonStrings.schedule_preset_in_12_hours), ScheduleTimePicker.inMillis(12 * HOUR_MS)),
                                    ScheduleTimePicker.Preset(getString(CommonStrings.schedule_preset_in_24_hours), ScheduleTimePicker.inMillis(24 * HOUR_MS)),
                            ),
                            maxDelayMs = state.maxEventDelayMs,
                    ) { sendTs ->
                        sendTs ?: return@show
                        val pilled = text.pillifyRemainingMentions { session.roomService().getRoomSummary(it)?.toRoomAliasMatrixItem() }
                        val autoMarkdown = formattedText == null && vectorPreferences.isMarkdownEnabled()
                        messageComposerViewModel.handle(MessageComposerAction.ScheduleMessage(pilled, formattedText, autoMarkdown, sendTs))
                    }
                }
                true
            }

            override fun onCloseRelatedMessage() {
                messageComposerViewModel.handle(MessageComposerAction.EnterRegularMode(false))
            }

            override fun onRelatedMessageClicked(eventId: String) {
                timelineViewModel.handle(RoomDetailAction.NavigateToEvent(eventId, highlight = true))
            }

            override fun onRichContentSelected(contentUri: Uri): Boolean {
                return sendUri(contentUri)
            }

            override fun onTextChanged(text: CharSequence) {
                attachmentTypeSelector.hide()
                messageComposerViewModel.handle(MessageComposerAction.OnTextChanged(composer.formattedText ?: text))
            }

            override fun onFullScreenModeChanged() = withState(messageComposerViewModel) { state ->
                messageComposerViewModel.handle(MessageComposerAction.SetFullScreen(!state.isFullScreen))
            }

            override fun onSetLink(isTextSupported: Boolean, initialLink: String?) {
                SetLinkFragment.show(isTextSupported, initialLink, childFragmentManager)
            }

            override fun onSoftKeyboardRequested() {
                emojiKeyboardController?.dismiss()
            }
        }
    }

    private fun initAutoCompleter(editText: EditText) {
        if (autoCompleters.containsKey(editText)) return
        // Hosted by the timeline, not this fragment: the lists sit above the composer rather than inside it.
        val suggestions = parentFragment?.view?.findViewById<ViewGroup>(R.id.autocompleteContainer) ?: return

        autoCompleters[editText] =
                autoCompleterFactory.create(roomId, isThreadTimeLine())
                        .also {
                            it.isEmojiAutocompleteSuppressed = { emojiKeyboardController?.isShowing == true }
                            it.onSuggestionsVisibilityChanged = { shown -> views.composerLayout.suppressTopDivider(shown) }
                            it.setup(editText, suggestions, composerSurface = views.composerLayout.composerSurface)
                        }
    }

    private fun sendTextMessage(rawText: CharSequence, formattedText: String? = null) {
        // A mention the composer had no terminator to pill (one typed at the very end) still sends as one.
        val text = rawText.pillifyRemainingMentions { session.roomService().getRoomSummary(it)?.toRoomAliasMatrixItem() }
        if (lockSendButton) {
            Timber.w("Send button is locked")
            return
        }
        // Empty submissions are normally ignored, but editing a media caption to empty is how the
        // caption is removed, so allow it in that single case.
        val isMediaCaptionEdit = withState(messageComposerViewModel) {
            (it.sendMode as? SendMode.Edit)?.timelineEvent?.getVectorLastMessageContent() is MessageWithAttachmentContent
        }
        if (text.isNotBlank() || isMediaCaptionEdit) {
            val sedOutcome = trySedReplacement(text)
            if (sedOutcome == SedOutcome.FAILED) {
                // Keep the composer text so the expression can be corrected.
                return
            }
            im.vector.app.core.utils.PerfTrace.report("send.tap", 0)
            composer.renderComposerMode(MessageComposerMode.Normal(""))
            lockSendButton = true
            when {
                // The substitution was already dispatched as an edit or a notice.
                sedOutcome == SedOutcome.SENT -> Unit
                formattedText != null ->
                    messageComposerViewModel.handle(MessageComposerAction.SendMessage(text, formattedText, false))
                else ->
                    messageComposerViewModel.handle(MessageComposerAction.SendMessage(text, null, vectorPreferences.isMarkdownEnabled()))
            }
            emojiKeyboardController?.dismiss()
            TimelineScrollDebug.log {
                "send tapped jumpToBottomOnSend=${vectorPreferences.jumpToBottomOnSend()} sed=$sedOutcome composerH=${views.root.height}"
            }
            if (vectorPreferences.jumpToBottomOnSend()) {
                timelineViewModel.handle(RoomDetailAction.JumpToBottom)
            }
        }
    }

    private enum class SedOutcome { NOT_SED, SENT, FAILED }

    private fun trySedReplacement(text: CharSequence): SedOutcome {
        if (!vectorPreferences.isSedReplacementEnabled()) return SedOutcome.NOT_SED
        // In PGP mode the bodies are armored blocks, and an edit or notice would put the correction in
        // the clear next to them.
        if (pgpKeyStore.isEnabled && pgpKeyStore.isRoomPgpEnabled(roomId)) return SedOutcome.NOT_SED
        val sendMode = withState(messageComposerViewModel) { it.sendMode }
        if (sendMode !is SendMode.Regular && sendMode !is SendMode.Reply) return SedOutcome.NOT_SED
        val script = when (val parsed = parseSed(text)) {
            SedParseResult.NotSed -> return SedOutcome.NOT_SED
            is SedParseResult.Invalid -> {
                displayCommandError(getString(CommonStrings.sed_error_invalid, parsed.reason))
                return SedOutcome.FAILED
            }
            is SedParseResult.Parsed -> parsed.script
        }

        // Replying aims the substitution at that message alone — never fall back to another one. The
        // target was captured when reply mode was entered, so re-resolve it: it may have been edited
        // since, and the substitution must run on the latest content.
        val replyTarget = (sendMode as? SendMode.Reply)?.timelineEvent
                ?.let { session.roomService().getRoom(roomId)?.getTimelineEvent(it.eventId) ?: it }
        val candidates = replyTarget?.let { listOf(it) }
                ?: timelineViewModel.timeline?.getSnapshot()?.take(SED_SCAN_LIMIT).orEmpty()
        var target: TimelineEvent? = null
        var applied: SedScriptResult.Applied? = null
        // A later step that failed where the first one matched, so the error can name it.
        var failedStep: SedExpression? = null
        try {
            // One budget for the whole scan, not per candidate.
            val deadline = System.currentTimeMillis() + SED_MATCH_TIMEOUT_MS
            for (event in candidates) {
                val body = event.sedSourceBody() ?: continue
                when (val result = script.apply(body, deadline)) {
                    is SedScriptResult.Applied -> {
                        target = event
                        applied = result
                        break
                    }
                    is SedScriptResult.NoMatch -> if (failedStep == null && result.step !== script.steps.first()) failedStep = result.step
                }
            }
        } catch (failure: SedTimeoutException) {
            displayCommandError(getString(CommonStrings.sed_error_timeout))
            return SedOutcome.FAILED
        }
        if (target == null || applied == null) {
            val error = when {
                failedStep != null -> getString(CommonStrings.sed_error_step_no_match, failedStep.source)
                replyTarget != null -> getString(CommonStrings.sed_error_reply_no_match)
                else -> getString(CommonStrings.sed_error_no_match)
            }
            displayCommandError(error)
            return SedOutcome.FAILED
        }

        val isOwnMessage = target.root.senderId == session.myUserId
        val isEmote = target.getVectorLastMessageContent()?.msgType == MessageType.MSGTYPE_EMOTE
        val prefix = if (!isOwnMessage && isEmote) "* ${target.senderInfo.disambiguatedDisplayName} " else ""
        messageComposerViewModel.handle(
                MessageComposerAction.SendSedReplacement(
                        targetEventId = target.eventId,
                        newBody = prefix + applied.text,
                        formattedBody = if (!isOwnMessage && script.highlight) applied.highlightedHtml(prefix) else null,
                )
        )
        return SedOutcome.SENT
    }

    private fun TimelineEvent.sedSourceBody(): String? {
        if (root.getClearType() != EventType.MESSAGE || root.isRedacted()) return null
        // MSC4553: readers ignore edits to a forward.
        if (root.getClearContent().isForward()) return null
        // Edit events sit in the snapshot (they are only hidden at render time). Substituting on one
        // would replace the "* new text" fallback and relate to the edit rather than to the message —
        // target the original instead, whose content already resolves to the latest edit.
        if (root.isEdition()) return null
        // Thread replies are in the main timeline's snapshot but not shown there; don't match one from
        // a composer the user can't see it in.
        if (root.isThread() && !isThreadTimeLine() && vectorPreferences.areThreadMessagesEnabled()) return null
        val content = getVectorLastMessageContent() ?: return null
        // Media is matchable through its caption only — getTextEditableContent gives "" for a bare filename.
        if (content !is MessageWithAttachmentContent && content.msgType !in SED_TARGET_MSG_TYPES) return null
        return getTextEditableContent(formatted = false).takeIf { it.isNotEmpty() }
    }

    private fun sendUri(uri: Uri): Boolean {
        val shareIntent = Intent(Intent.ACTION_SEND, uri)
        val isHandled = shareIntentHandler.handleIncomingShareIntent(shareIntent, ::onContentAttachmentsReady, onPlainText = {
            fatalError("Should not happen as we're generating a File based share Intent", vectorPreferences.failFast())
        })
        if (!isHandled) {
            Toast.makeText(requireContext(), CommonStrings.error_handling_incoming_share, Toast.LENGTH_SHORT).show()
        }
        return isHandled
    }

    private fun renderRegularMode(content: CharSequence) {
        // After a media send we clear the box, but sendMode still holds the just-sent caption until
        // popDraft resets it — an intermediate state emission would otherwise re-apply it over the
        // cleared composer. Swallow that one stale non-empty render, then stop once sendMode settles to "".
        if (suppressStaleComposerRender) {
            if (content.isBlank()) suppressStaleComposerRender = false else return
        }
        // After sending, popDraft emits Regular("") here; on a slow device the user may have already typed
        // into the cleared composer, so don't re-apply "" over it. (sendTextMessage does the real clear.)
        // Leaving reply/edit is not that race though: what the box holds is the mode's own text,
        // and an edit which took over an empty composer has an empty composer to give back.
        if (content.isBlank() && !composer.text.isNullOrBlank() && !composerInSpecialMode) return
        composerInSpecialMode = false
        autoCompleters.values.forEach(AutoCompleter::exitSpecialMode)
        composer.renderComposerMode(MessageComposerMode.Normal(content))
    }

    private fun rerenderSpecialModeFor(eventId: String) = withState(messageComposerViewModel) { state ->
        when (val mode = state.sendMode) {
            is SendMode.Edit -> mode.timelineEvent.takeIf { it.eventId == eventId }
                    ?.let { renderSpecialMode(MessageComposerMode.Edit(it, mode.text)) }
            is SendMode.Reply -> mode.timelineEvent.takeIf { it.eventId == eventId }
                    ?.let { renderSpecialMode(MessageComposerMode.Reply(it, mode.text)) }
            else -> Unit
        }
    }

    private fun renderSpecialMode(mode: MessageComposerMode.Special) {
        // Entering reply/edit/quote means we're past any send-clear; don't keep swallowing renders.
        suppressStaleComposerRender = false
        composerInSpecialMode = true
        // The funnel for swipe-to-reply and every other route into reply/edit/quote.
        attachmentTypeSelector.hide()
        val allowCommands = mode is MessageComposerMode.Reply
        autoCompleters.values.forEach { it.enterSpecialMode(allowCommands) }
        composer.renderComposerMode(mode)
    }

    private fun observerUserTyping() {
        if (isThreadTimeLine()) return
        composer.editText.textChanges()
                .skipInitialValue()
                .debounce(300)
                .map { it.isNotEmpty() }
                .onEach {
                    Timber.d("Typing: User is typing: $it")
                    messageComposerViewModel.handle(MessageComposerAction.UserIsTyping(it))
                }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        composer.editText.focusChanges()
                .onEach { hasFocus ->
                    KeyboardDebug.log { "Composer focus=$hasFocus hadFocus=$composerHadFocus ${KeyboardDebug.state(composer.editText)}" }
                    // Focus lost to something that can't be typed into (a selectable message body,
                    // or nothing at all once a selection ends) still counts as ours to take back.
                    if (hasFocus) composerHadFocus = true
                    else if (composerHadFocus) composerHadFocus = view?.rootView?.findFocus() !is EditText
                    timelineViewModel.handle(RoomDetailAction.ComposerFocusChange(hasFocus))
                }
                .launchIn(viewLifecycleOwner.lifecycleScope)
    }

    private fun focusComposerAndShowKeyboard() {
        if ((composer as? View)?.isVisible == true) {
            composer.editText.showKeyboard(andRequestFocus = true)
        }
    }

    private fun handleSendButtonVisibilityChanged(event: MessageComposerViewEvents.AnimateSendButtonVisibility) {
        withState(messageComposerViewModel) { state ->
            composer.microphoneButton.isVisible = !event.isVisible && vectorPreferences.isVoiceMessageButtonEnabled() &&
                    state.isComposerVisible && !state.isVoiceRecording
        }
        if (event.isVisible) {
            composer.sendButton.alpha = 0f
            composer.sendButton.isVisible = true
            composer.sendButton.animate().alpha(1f).setDuration(150).start()
        } else {
            val isRecording = withState(messageComposerViewModel) {
                it.voiceRecordingUiState is VoiceMessageRecorderView.RecordingUiState.Recording
            }
            val recorderClaimsSlot = vectorPreferences.isVoiceMessageButtonEnabled() && !isRecording
            composer.sendButton.visibility = if (recorderClaimsSlot) View.INVISIBLE else View.GONE
        }
    }

    private fun renderVoiceMessageMode(content: String) {
        VoiceDraftCaption.read(content)?.let { composer.setTextIfDifferent(it) }
        ContentAttachmentData.fromJsonString(content)?.let { audioAttachmentData ->
            messageComposerViewModel.handle(MessageComposerAction.InitializeVoiceRecorder(audioAttachmentData))
        }
    }

    fun dismissKeyboard() {
        composerHadFocus = false
        composer.editText.clearFocus()
        emojiKeyboard().close()
    }

    fun restoreKeyboardOnReturn() {
        emojiKeyboard().restoreKeyboardOnReturn()
    }

    private fun emojiKeyboard(): EmojiKeyboardController {
        return emojiKeyboardController ?: EmojiKeyboardController(
                activity = requireActivity(),
                panelHost = (parentFragment as TimelineFragment).emojiPanelHost,
                editText = composer.editText,
                roomId = roomId,
                sectionFactory = emojiPickerSectionFactory,
                scope = viewLifecycleOwner.lifecycleScope,
                onKeyboardDismissed = {
                    composerHadFocus = false
                },
                onVisibilityChanged = { visible ->
                    closeEmojiPanelOnBack.isEnabled = visible
                    composer.emojiButton?.apply {
                        contentDescription = getString(if (visible) CommonStrings.a11y_close_emoji_picker else CommonStrings.a11y_open_emoji_picker)
                        setImageResource(if (visible) R.drawable.ic_keyboard else R.drawable.ic_insert_emoji)
                    }
                    // A `:` popup already on screen would sit over the panel and pull the soft keyboard
                    // back to the front with it.
                    if (visible) autoCompleters[composer.editText]?.dismissEmojiPopup()
                },
                onPanelDrawnChanged = { drawn -> (parentFragment as? TimelineFragment)?.isEmojiPanelDrawn = drawn },
        ).also { emojiKeyboardController = it }
    }

    private fun setupEmojiButton() {
        val emojiButton = composer.emojiButton ?: return
        emojiButton.debouncedClicks {
            emojiKeyboard().toggle()
        }
        // So the first tap doesn't pay for the inflate, the emoji-data parse and the pack aggregation.
        views.root.post { if (view != null) emojiKeyboard().prewarm() }
        // Tapping the input returns to normal keyboard typing: dismiss the emoji panel (the soft
        // keyboard is still open behind it).
        composer.editText.setOnTouchListener { v, event ->
            val action = event.actionMasked
            if (KeyboardDebug.enabled && (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
                KeyboardDebug.log { "Composer touch ${KeyboardDebug.touchAction(action)} panel=${emojiKeyboardController?.isShowing} ${KeyboardDebug.state(v)}" }
                // The tap's own showSoftInput runs after this listener; check whether it took.
                if (action == MotionEvent.ACTION_UP) v.postDelayed({ KeyboardDebug.log { "Composer touch settled ${KeyboardDebug.state(v)}" } }, 600L)
            }
            // Lets the tap's own requestFocus reconnect the IME.
            if (action == MotionEvent.ACTION_DOWN) v.clearStaleFocus()
            if (emojiKeyboardController?.isShowing == true) emojiKeyboardController?.dismiss()
            false
        }
    }

    private fun onCannotRecord() {
        // Update the UI, cancel the animation
        messageComposerViewModel.handle(MessageComposerAction.OnVoiceRecordingUiStateChanged(VoiceMessageRecorderView.RecordingUiState.Idle))
    }

    private fun handleJoinedToAnotherRoom(action: MessageComposerViewEvents.JoinRoomCommandSuccess) {
        composer.setTextIfDifferent("")
        navigator.openRoom(vectorBaseActivity, action.roomId)
    }

    // Ends a /join that couldn't join directly. The command is done either way, so clear it like the
    // joined case does: left in the composer, every later send re-runs it instead of sending a message.
    private fun handleOpenRoomLink(action: MessageComposerViewEvents.OpenRoomLink) {
        dismissLoadingDialog()
        slashCommandLoadingShown = false
        composer.setTextIfDifferent("")
        showCommandPopup {
            navigator.openMatrixToBottomSheet(requireActivity(), action.link, OriginOfMatrixTo.LINK)
        }
    }

    private fun handleSlashCommandConfirmationRequest(action: MessageComposerViewEvents.SlashCommandConfirmationRequest) {
        when (action.parsedCommand) {
            is ParsedCommand.UnignoreUser -> promptUnignoreUser(action.parsedCommand)
            else -> TODO("Add case for ${action.parsedCommand.javaClass.simpleName}")
        }
    }

    private fun promptUnignoreUser(command: ParsedCommand.UnignoreUser) {
        showCommandPopup {
            MaterialAlertDialogBuilder(requireActivity())
                    .setTitle(CommonStrings.room_participants_action_unignore_title)
                    .setMessage(getString(CommonStrings.settings_unignore_user, command.userId))
                    .setPositiveButton(CommonStrings.unignore) { _, _ ->
                        messageComposerViewModel.handle(MessageComposerAction.SlashCommandConfirmed(command))
                    }
                    .setNegativeButton(CommonStrings.action_cancel, null)
                    .show()
        }
    }

    private var telegramExportDialog: ImagePackProgressDialog? = null
    private var latestTelegramExportProgress: MessageComposerViewEvents.TelegramExportProgress? = null
    private var telegramExportEnded = false
    private var telegramExportErrorPending = false
    private var keyboardWasVisibleBeforeCommandLoading = false
    private var dismissViewLoadingOnPause = false
    private var slashCommandLoadingShown = false

    private fun renderTelegramExportProgress(progress: MessageComposerViewEvents.TelegramExportProgress) {
        telegramExportEnded = false
        latestTelegramExportProgress = progress
        if (telegramExportDialog == null) {
            showCommandPopup {
                val dialog = ImagePackProgressDialog(requireContext(), CommonStrings.image_pack_exporting_title) {
                    messageComposerViewModel.handle(MessageComposerAction.CancelTelegramExport)
                }.also { telegramExportDialog = it }
                val latest = latestTelegramExportProgress
                latest?.packName?.let { name ->
                    dialog.update(getString(CommonStrings.image_pack_telegram_downloading, name, latest.done, latest.total), latest.done, latest.total)
                }
                if (telegramExportEnded) dismissTelegramExportDialog()
            }
        } else {
            progress.packName?.let { name ->
                telegramExportDialog?.update(getString(CommonStrings.image_pack_telegram_downloading, name, progress.done, progress.total), progress.done, progress.total)
            }
        }
    }

    private fun dismissTelegramExportDialog() {
        telegramExportEnded = true
        telegramExportErrorPending = false
        latestTelegramExportProgress = null
        telegramExportDialog?.dismiss()
        telegramExportDialog = null
    }

    private fun renderSendMessageResult(sendMessageResult: MessageComposerViewEvents.SendMessageResult) {
        when (sendMessageResult) {
            is MessageComposerViewEvents.SlashCommandLoading -> {
                keyboardWasVisibleBeforeCommandLoading = (parentFragment as TimelineFragment).isKeyboardVisible()
                if (keyboardWasVisibleBeforeCommandLoading) {
                    dismissKeyboard()
                    view?.hideKeyboard()
                    restoreKeyboardOnReturn()
                }
                showLoading(null)
                slashCommandLoadingShown = true
            }
            is MessageComposerViewEvents.SlashCommandError -> {
                displayCommandError(getString(CommonStrings.command_problem_with_parameters, sendMessageResult.command.command))
            }
            is MessageComposerViewEvents.SlashCommandUnknown -> {
                displayCommandError(getString(CommonStrings.unrecognized_command, sendMessageResult.command))
            }
            is MessageComposerViewEvents.SlashCommandUnknownGradient -> {
                displayCommandError(unknownGradientMessage(sendMessageResult.label, sendMessageResult.available))
            }
            is MessageComposerViewEvents.SlashCommandResultOk -> {
                handleSlashCommandResultOk(sendMessageResult.parsedCommand)
            }
            is MessageComposerViewEvents.SlashCommandResultError -> {
                if (latestTelegramExportProgress != null) telegramExportErrorPending = true
                displayCommandError(errorFormatter.toHumanReadable(sendMessageResult.throwable))
            }
            is MessageComposerViewEvents.SlashCommandNotImplemented -> {
                displayCommandError(getString(CommonStrings.not_implemented))
            }
            is MessageComposerViewEvents.SlashCommandNotSupportedInThreads -> {
                displayCommandError(getString(CommonStrings.command_not_supported_in_threads, sendMessageResult.command.command))
            }
        }
    }

    private fun handleSlashCommandResultOk(parsedCommand: ParsedCommand) {
        if (parsedCommand !is ParsedCommand.ViewFile) {
            dismissLoadingDialog()
            slashCommandLoadingShown = false
        }
        composer.setTextIfDifferent("")
        when (parsedCommand) {
            is ParsedCommand.DevTools -> {
                navigator.openDevTools(requireContext(), roomId)
            }
            is ParsedCommand.ServerInfo -> {
                showCommandPopup {
                    homeserverInfoCollector.showDialog(
                            requireContext(),
                            viewLifecycleOwner,
                            parsedCommand.serverName ?: session.myUserId.getServerName(),
                            onDismiss = { composer.editText.showKeyboard(andRequestFocus = true) }
                    )
                }
            }
            is ParsedCommand.SendCustomEvent -> {
                navigator.openDevTools(requireContext(), roomId, RoomDevToolViewState.SendTarget.MESSAGE)
            }
            is ParsedCommand.SendCustomStateEvent -> {
                navigator.openDevTools(requireContext(), roomId, RoomDevToolViewState.SendTarget.STATE)
            }
            is ParsedCommand.SetMarkdown -> {
                showSnackWithMessage(getString(if (parsedCommand.enable) CommonStrings.markdown_has_been_enabled else CommonStrings.markdown_has_been_disabled))
            }
            else -> Unit
        }
    }

    private fun openMedia(action: MessageComposerViewEvents.OpenMedia) {
        val restoreKeyboard = keyboardWasVisibleBeforeCommandLoading
        keyboardWasVisibleBeforeCommandLoading = false
        (parentFragment as TimelineFragment).openAfterKeyboardDismissal(restoreKeyboardOnReturn = restoreKeyboard) {
            if (!isAdded || view == null) return@openAfterKeyboardDismissal
            if (mxcMediaOpener.open(requireActivity(), roomId, action.media, views.root)) {
                dismissViewLoadingOnPause = true
            } else {
                dismissLoadingDialog()
                slashCommandLoadingShown = false
            }
        }
    }

    private fun unknownGradientMessage(label: String, available: List<String>): String {
        if (available.isNotEmpty()) {
            return getString(CommonStrings.command_gradient_unknown, label, available.joinToString(", "))
        }
        val settingsPath = listOf(
                CommonStrings.title_activity_settings,
                CommonStrings.settings_preferences,
                CommonStrings.settings_category_message_composer,
                CommonStrings.gradient_settings_title,
        ).joinToString(" → ") { getString(it) }
        return getString(CommonStrings.command_gradient_unknown_none, label, settingsPath)
    }

    private fun displayCommandError(message: String) {
        showCommandPopup {
            MaterialAlertDialogBuilder(requireActivity())
                    .setTitle(CommonStrings.command_error)
                    .setMessage(message)
                    .setPositiveButton(CommonStrings.ok, null)
                    .show()
            if (slashCommandLoadingShown) {
                slashCommandLoadingShown = false
                dismissLoadingDialog()
            }
            if (telegramExportErrorPending) {
                telegramExportErrorPending = false
                // Keep the export window focused until the error dialog owns focus.
                dismissTelegramExportDialog()
            }
        }
    }

    private fun showCommandPopup(show: () -> Unit) {
        (parentFragment as TimelineFragment).openAfterKeyboardDismissal {
            if (isAdded && view != null) show()
        }
    }

    private fun showSnackWithMessage(message: String) {
        // Anchor above the composer so PGP/command feedback sits at the bottom and tracks the keyboard.
        view?.showOptimizedSnackbar(message, anchorView = views.composerLayout.takeIf { it.isVisible })
    }

    private fun handleShowRoomUpgradeDialog(roomDetailViewEvents: MessageComposerViewEvents.ShowRoomUpgradeDialog) {
        showCommandPopup {
            val tag = MigrateRoomBottomSheet::javaClass.name
            val roomId = withState(timelineViewModel) { it.roomId }
            MigrateRoomBottomSheet.newInstance(roomId, roomDetailViewEvents.newVersion)
                    .show(parentFragmentManager, tag)
        }
    }

    private fun handleMassRedactConfirmation(event: MessageComposerViewEvents.ShowMassRedactConfirmation) {
        val target = if (event.displayName != event.userId) "${event.displayName} (${event.userId})" else event.userId
        showCommandPopup {
            MaterialAlertDialogBuilder(requireActivity())
                    .setTitle(CommonStrings.mass_redaction_confirmation_title)
                    .setMessage(massRedactionConfirmationMessage(target, event.range))
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val result = bulkActionQueue.startMassRedaction(roomId, event.userId, event.displayName, event.delayMs, event.range)
                        if (result == MassRedactionManager.StartResult.AlreadyRunning) {
                            MaterialAlertDialogBuilder(requireActivity())
                                    .setTitle(CommonStrings.dialog_title_error)
                                    .setMessage(CommonStrings.mass_redaction_already_running)
                                    .setPositiveButton(android.R.string.ok, null)
                                    .show()
                        }
                    }
                    .setNegativeButton(CommonStrings.action_cancel, null)
                    .show()
        }
    }

    private fun massRedactionConfirmationMessage(target: String, range: MassRedactionRange): String {
        val format = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        val from = range.fromTs?.let { format.format(Date(it)) }
        val to = range.toTs?.let { format.format(Date(it)) }
        val message = when {
            from != null && to != null -> getString(CommonStrings.mass_redaction_confirmation_message_between, target, from, to)
            from != null -> getString(CommonStrings.mass_redaction_confirmation_message_after, target, from)
            to != null -> getString(CommonStrings.mass_redaction_confirmation_message_before, target, to)
            else -> getString(CommonStrings.mass_redaction_confirmation_message, target)
        }
        val scope = if (range.messagesOnly) {
            CommonStrings.mass_redaction_confirmation_scope_messages
        } else {
            CommonStrings.mass_redaction_confirmation_scope_all
        }
        return "$message\n\n${getString(scope)}"
    }

    private fun openRoomMemberProfile(userId: String) {
        navigator.openRoomMemberProfile(userId = userId, roomId = roomId, context = requireActivity())
    }

    private fun handleJumpToEvent(event: MessageComposerViewEvents.JumpToEvent) {
        val eventId = event.eventId
        if (eventId == null && !event.toRoomStart) {
            event.notFoundMessage?.let { showSnackWithMessage(it) }
            return
        }
        timelineViewModel.handle(RoomDetailAction.NavigateToEvent(eventId, highlight = true, toRoomStart = event.toRoomStart))
    }

    private fun handleJumpToPermalink(event: MessageComposerViewEvents.JumpToPermalink) {
        viewLifecycleOwner.lifecycleScope.launch {
            val link = PermalinkParser.parse(event.link) as? PermalinkData.RoomLink
            val targetRoomId = if (link?.isRoomAlias == true) {
                try {
                    session.roomService().getRoomIdByAlias(link.roomIdOrAlias, true).getOrNull()?.roomId
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    null
                }
            } else link?.roomIdOrAlias
            val summary = targetRoomId?.let { session.roomService().getRoomSummary(it) }
            val opensSheet = targetRoomId != null && summary?.membership != Membership.BAN &&
                    (summary?.membership != Membership.JOIN || summary.roomType == RoomType.SPACE)
            val navigate = suspend {
                val isHandled = permalinkHandler.launch(requireActivity(), event.link, object : NavigationInterceptor {
                    override fun navToRoom(roomId: String?, eventId: String?, deepLink: Uri?, rootThreadEventId: String?): Boolean {
                        if (roomId != this@MessageComposerFragment.roomId || eventId == null) return false
                        timelineViewModel.handle(RoomDetailAction.NavigateToEvent(eventId, highlight = true))
                        return true
                    }
                })
                if (!isHandled) {
                    showSnackWithMessage(getString(CommonStrings.permalink_malformed))
                }
            }
            if (opensSheet) showCommandPopup { viewLifecycleOwner.lifecycleScope.launch { navigate() } }
            else navigate()
        }
    }

    private val contentAttachmentActivityResultLauncher = registerStartForActivityResult { activityResult ->
        val data = activityResult.data ?: return@registerStartForActivityResult
        if (activityResult.resultCode == Activity.RESULT_OK) {
            val attachments = AttachmentsPreviewActivity.getOutput(data)
            // Whichever attachments the sender wanted untouched say so themselves.
            dispatchSendMedia(
                    attachments = attachments,
                    compressBeforeSending = attachments.any { it.type != ContentAttachmentData.Type.VOICE_MESSAGE },
                    previewCaptions = AttachmentsPreviewActivity.getCaptionsOutput(data),
                    previewSpoilers = AttachmentsPreviewActivity.getSpoilersOutput(data),
            )
        }
    }

    // Used for the sign-key passphrase prompt; OpenKeychain caches it, then the user resends.
    private val pgpInteractionLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        // No-op: OpenKeychain has cached the passphrase; the user re-triggers the send.
    }

    private fun launchPgpInteraction(pendingIntent: PendingIntent) {
        try {
            pgpInteractionLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
        } catch (failure: Throwable) {
            Timber.w(failure, "Failed to launch OpenKeychain PendingIntent")
        }
    }

    // AttachmentsHelper.Callback
    override fun onContentAttachmentsReady(attachments: List<ContentAttachmentData>) {
        val grouped = attachments.toGroupedContentAttachmentData()
        if (grouped.notPreviewables.isNotEmpty()) {
            // Send the not previewable attachments right now (?)
            dispatchSendMedia(grouped.notPreviewables, false)
        }
        if (grouped.previewables.isNotEmpty()) {
            // The composer's text carries over as the caption, whether it was typed or an edit put it there.
            val args = AttachmentsPreviewArgs(grouped.previewables, composer.text?.toString())
            contentAttachmentActivityResultLauncher.launch(AttachmentsPreviewActivity.newIntent(requireContext(), args))
        }
    }

    private fun dispatchSendMedia(
            attachments: List<ContentAttachmentData>,
            compressBeforeSending: Boolean,
            previewCaptions: List<String>? = null,
            previewSpoilers: List<Boolean>? = null,
    ) = withState(messageComposerViewModel) { state ->
        val replyToEvent = (state.sendMode as? SendMode.Reply)?.timelineEvent
        // Picking media while editing puts it in place of what the message held, caption and all.
        val editedEvent = (state.sendMode as? SendMode.Edit)?.timelineEvent
        val rawCaption = composer.text ?: ""
        fun resolve(text: CharSequence?): MediaCaption {
            val caption = text?.takeIf { it.isNotBlank() }?.let { SpannableString(emoteShortcodeProcessor.process(roomId, it)) }
            val formatted = composer.formattedText?.takeIf { caption != null && text.toString() == rawCaption.toString() }
            val outcome = resolveCaptionCommand(
                    state,
                    caption,
                    formatted,
                    caption != null && formatted == null && vectorPreferences.isMarkdownEnabled(),
            )
            return MediaCaption(outcome.text, outcome.formatted, outcome.autoMarkdown)
        }
        // A gallery repeats its shared caption in the preview, so resolve it only once.
        val resolvedByText = mutableMapOf<String, MediaCaption>()
        val perAttachment = previewCaptions?.map { text -> resolvedByText.getOrPut(text) { resolve(text) } }
        val resolved = if (perAttachment != null) {
            perAttachment.lastOrNull { !it.text.isNullOrBlank() } ?: MediaCaption(null)
        } else {
            resolve(rawCaption)
        }
        timelineViewModel.handle(
                RoomDetailAction.SendMedia(
                        attachments = attachments,
                        compressBeforeSending = compressBeforeSending,
                        replyToEvent = replyToEvent,
                        captionText = resolved.text,
                        captionFormattedText = resolved.formatted,
                        autoMarkdown = resolved.autoMarkdown,
                        editedEventId = editedEvent?.eventId,
                        captions = perAttachment,
                        spoilers = previewSpoilers,
                )
        )
        if (editedEvent != null || replyToEvent != null || previewCaptions?.any { it.isNotBlank() } == true || rawCaption.isNotBlank()) {
            suppressStaleComposerRender = true
            composer.setTextIfDifferent("")
            composer.renderComposerMode(MessageComposerMode.Normal(""))
            messageComposerViewModel.handle(MessageComposerAction.OnAttachmentsSent)
        }
    }

    override fun onAttachmentError(throwable: Throwable) {
        showFailure(throwable)
    }

    // AttachmentTypeSelectorView.Callback
    private val typeSelectedActivityResultLauncher = registerForPermissionsResult { allGranted, deniedPermanently ->
        if (allGranted) {
            val pendingType = attachmentsHelper.pendingType
            if (pendingType != null) {
                attachmentsHelper.pendingType = null
                launchAttachmentProcess(pendingType)
            }
        } else {
            if (deniedPermanently) {
                activity?.onPermissionDeniedDialog(CommonStrings.denied_permission_generic)
            }
            cleanUpAfterPermissionNotGranted()
        }
    }

    private fun launchAttachmentProcess(type: AttachmentType) {
        when (type) {
            AttachmentType.CAMERA -> attachmentsHelper.openCamera(
                    activity = requireActivity(),
                    vectorPreferences = vectorPreferences,
                    cameraActivityResultLauncher = attachmentCameraActivityResultLauncher,
                    cameraVideoActivityResultLauncher = attachmentCameraVideoActivityResultLauncher
            )
            AttachmentType.FILE -> attachmentsHelper.selectFile(attachmentFileActivityResultLauncher)
            AttachmentType.GALLERY -> attachmentsHelper.selectGallery(attachmentMediaActivityResultLauncher)
            AttachmentType.VOICE_FILE -> attachmentsHelper.selectVoiceFile(attachmentVoiceFileActivityResultLauncher)
            AttachmentType.STICKER -> timelineViewModel.handle(RoomDetailAction.SelectStickerAttachment)
            AttachmentType.STICKER_LOCAL -> StickerPickerBottomSheet.show(childFragmentManager, roomId)
            AttachmentType.POLL -> navigator.openCreatePoll(requireContext(), roomId, null, PollMode.CREATE)
            AttachmentType.LOCATION -> {
                navigator
                        .openLocationSharing(
                                context = requireContext(),
                                roomId = roomId,
                                mode = LocationSharingMode.STATIC_SHARING,
                                initialLocationData = null,
                                locationOwnerId = session.myUserId
                        )
            }
        }
    }

    override fun onTypeSelected(type: AttachmentType) {
        val select = {
            if (checkPermissions(type.permissions, requireActivity(), typeSelectedActivityResultLauncher)) {
                launchAttachmentProcess(type)
            } else {
                attachmentsHelper.pendingType = type
            }
        }
        (parentFragment as? TimelineFragment)?.openAfterKeyboardDismissal(open = select) ?: select()
    }

    private val attachmentFileActivityResultLauncher = registerStartForActivityResult {
        if (it.resultCode == Activity.RESULT_OK) {
            attachmentsHelper.onFileResult(it.data)
        }
    }

    private val attachmentVoiceFileActivityResultLauncher = registerStartForActivityResult { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerStartForActivityResult
        val data = result.data ?: return@registerStartForActivityResult
        val attachments = attachmentsHelper.processVoiceFileResult(data)
        if (attachments.isEmpty()) return@registerStartForActivityResult
        val args = AttachmentsPreviewArgs(attachments, composer.text?.toString())
        contentAttachmentActivityResultLauncher.launch(AttachmentsPreviewActivity.newIntent(requireContext(), args))
    }

    /**
     * In Regular send mode, route a media caption through the slash-command parser: message commands
     * rewrite the caption, action commands (e.g. /kick) run and drop the caption. Other send modes
     * (reply/edit/quote) keep the caption literal.
     */
    private fun resolveCaptionCommand(
            state: MessageComposerViewState,
            caption: CharSequence?,
            formatted: String?,
            autoMarkdown: Boolean,
    ): CaptionCommandResolution.Caption {
        if (caption == null || state.sendMode !is SendMode.Regular) {
            return CaptionCommandResolution.Caption(caption, formatted, autoMarkdown)
        }
        return when (val outcome = messageComposerViewModel.resolveCaptionCommand(caption, formatted, state.isInThreadTimeline())) {
            is CaptionCommandResolution.Caption -> outcome
            CaptionCommandResolution.CommandExecuted -> CaptionCommandResolution.Caption(null, null, false)
        }
    }

    private val attachmentMediaActivityResultLauncher = registerStartForActivityResult {
        if (it.resultCode == Activity.RESULT_OK) {
            attachmentsHelper.onMediaResult(it.data)
        }
    }

    private val attachmentCameraActivityResultLauncher = registerStartForActivityResult {
        if (it.resultCode == Activity.RESULT_OK) {
            attachmentsHelper.onCameraResult()
        }
    }

    private val attachmentCameraVideoActivityResultLauncher = registerStartForActivityResult {
        if (it.resultCode == Activity.RESULT_OK) {
            attachmentsHelper.onCameraVideoResult()
        }
    }

    private fun cleanUpAfterPermissionNotGranted() {
        // Reset all pending data
        timelineViewModel.pendingAction = null
        attachmentsHelper.pendingType = null
    }

    private fun handleShareData() {
        when (val sharedData = withState(timelineViewModel) { it.sharedData }) {
            is SharedData.Text -> {
                messageComposerViewModel.handle(MessageComposerAction.OnTextChanged(sharedData.text))
                messageComposerViewModel.handle(MessageComposerAction.EnterRegularMode(fromSharing = true))
            }
            is SharedData.Attachments -> {
                // open share edition
                onContentAttachmentsReady(sharedData.attachmentData)
            }
            // Forwards are sent directly from the room picker and never reach the composer.
            is SharedData.Forward -> Unit
            null -> Timber.v("No share data to process")
        }
    }

    @SuppressLint("SetTextI18n")
    private fun insertUserDisplayNameInTextEditor(userId: String) {
        val startToCompose = composer.text.isNullOrBlank()

        if (startToCompose &&
                userId == session.myUserId) {
            // Empty composer, current user: start an emote
            composer.editText.setText("${Command.EMOTE.command} ")
            composer.editText.setSelection(Command.EMOTE.command.length + 1)
        } else {
            val roomMember = timelineViewModel.getMember(userId)
            val pillName = sanitizeDisplayName(roomMember?.displayName ?: userId)
            // The pill draws over this text, so it is only what the plain-text body will carry.
            val bodyName = sanitizeDisplayName(roomMember?.bodyName() ?: userId)
            val span = PillImageSpan(
                    glideRequests,
                    avatarRenderer,
                    requireContext(),
                    MatrixItem.UserItem(userId, pillName, roomMember?.avatarUrl),
                    bodyText = bodyName,
                    roomId = roomId,
            ).also { it.bind(composer.editText) }
            val pill = buildSpannedString {
                append(bodyName)
                setPillSpan(span, 0, bodyName.length)
                append(" ")
            }
            if (startToCompose && bodyName.startsWith("/")) {
                // Ensure displayName will not be interpreted as a Slash command
                composer.editText.append("\\")
            }
            // Always use EditText.getText().insert for adding pills as TextView.append doesn't appear
            // to upgrade to BufferType.Spannable as hinted at in the docs:
            // https://developer.android.com/reference/android/widget/TextView#append(java.lang.CharSequence)
            composer.editText.text.insert(composer.editText.selectionStart, pill)
        }
        focusComposerAndShowKeyboard()
    }

    /**
     * Sanitize the display name.
     *
     * @param displayName the display name to sanitize
     * @return the sanitized display name
     */
    private fun sanitizeDisplayName(displayName: String): String {
        if (displayName.endsWith(ircPattern)) {
            return displayName.substring(0, displayName.length - ircPattern.length)
        }

        return displayName
    }

    /**
     * Returns true if the current room is a Thread room, false otherwise.
     */
    /**
     * The selector sits in the composer's layout, so it can't see touches landing anywhere else. Watch
     * them at the activity, where every touch passes, without consuming any.
     */
    private fun dismissSelectorOnTouchOutside() {
        vectorBaseActivity.observeTouchEvents(viewLifecycleOwner) { event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN &&
                    attachmentTypeSelector.isOpen &&
                    !attachmentTypeSelector.containsScreenPoint(event.rawX, event.rawY)) {
                attachmentTypeSelector.hide()
            }
        }
    }

    private fun isThreadTimeLine(): Boolean = withState(timelineViewModel) { it.isThreadTimeline() }

    /** Set whether the keyboard should disable personalized learning. */
    @RequiresApi(Build.VERSION_CODES.O)
    private fun EditText.setUseIncognitoKeyboard(useIncognitoKeyboard: Boolean) {
        imeOptions = if (useIncognitoKeyboard) {
            imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        } else {
            imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING.inv()
        }
    }

    /** Set whether enter should send the message or add a new line. */
    private fun EditText.setSendMessageWithEnter(sendMessageWithEnter: Boolean) {
        if (sendMessageWithEnter) {
            inputType = inputType and EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE.inv()
            imeOptions = imeOptions or EditorInfo.IME_ACTION_SEND
        } else {
            inputType = inputType or EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = imeOptions and EditorInfo.IME_ACTION_SEND.inv()
        }
    }
}
