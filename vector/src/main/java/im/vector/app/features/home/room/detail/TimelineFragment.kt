/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.os.SystemClock
import android.text.method.LinkMovementMethod
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.addCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.view.menu.MenuBuilder
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.graphics.drawable.toDrawable
import androidx.core.net.toUri
import androidx.core.util.Pair
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.forEach
import androidx.core.view.isEmpty
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.setFragmentResultListener
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.transition.ChangeBounds
import androidx.transition.TransitionManager
import com.airbnb.epoxy.EpoxyModel
import com.airbnb.epoxy.EpoxyViewHolder
import com.airbnb.epoxy.EpoxyVisibilityTracker
import com.airbnb.epoxy.OnModelBuildFinishedListener
import com.airbnb.epoxy.addGlidePreloader
import com.airbnb.epoxy.glidePreloader
import com.airbnb.mvrx.Fail
import com.airbnb.mvrx.args
import com.airbnb.mvrx.fragmentViewModel
import com.airbnb.mvrx.withState
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import im.vector.app.R
import im.vector.app.core.date.VectorDateFormatter
import im.vector.app.core.dialogs.ConfirmationDialogBuilder
import im.vector.app.core.dialogs.GalleryOrCameraDialogHelper
import im.vector.app.core.dialogs.GalleryOrCameraDialogHelperFactory
import im.vector.app.core.epoxy.LayoutManagerStateRestorer
import im.vector.app.core.extensions.applyThemeShapeColorCompat
import im.vector.app.core.extensions.backgroundCompat
import im.vector.app.core.extensions.cleanup
import im.vector.app.core.extensions.collectBatched
import im.vector.app.core.extensions.commitTransaction
import im.vector.app.core.extensions.getVectorLastMessageContent
import im.vector.app.core.extensions.hideKeyboard
import im.vector.app.core.extensions.registerStartForActivityResult
import im.vector.app.core.extensions.setTextOrHide
import im.vector.app.core.files.asExternallyShareable
import im.vector.app.core.glide.GlideApp
import im.vector.app.core.glide.GlideRequests
import im.vector.app.core.intent.getFilenameFromUri
import im.vector.app.core.intent.getMimeTypeFromUri
import im.vector.app.core.platform.ButtonStateView
import im.vector.app.core.platform.SystemBarDebug
import im.vector.app.core.platform.VectorBaseBottomSheetDialogFragment
import im.vector.app.core.platform.VectorBaseFragment
import im.vector.app.core.platform.VectorMenuProvider
import im.vector.app.core.platform.showOptimizedSnackbar
import im.vector.app.core.resources.ColorProvider
import im.vector.app.core.resources.UserPreferencesProvider
import im.vector.app.core.ui.views.FailedMessagesWarningView
import im.vector.app.core.ui.views.MassRedactionBannerView
import im.vector.app.core.ui.views.NotificationAreaView
import im.vector.app.core.ui.views.PinnedMessagesBannerView
import im.vector.app.core.ui.views.UserIdentityWarningView
import im.vector.app.core.ui.views.badgeTrustLevel
import im.vector.app.core.ui.views.renderRoomAvatarBadges
import im.vector.app.core.utils.Debouncer
import im.vector.app.core.utils.DimensionConverter
import im.vector.app.core.utils.ExpandingBottomSheetBehavior
import im.vector.app.core.utils.KeyboardDebug
import im.vector.app.core.utils.KeyboardStateUtils
import im.vector.app.core.utils.PERMISSIONS_FOR_WRITING_FILES
import im.vector.app.core.utils.PerfTrace
import im.vector.app.core.utils.checkPermissions
import im.vector.app.core.utils.copyToClipboard
import im.vector.app.core.utils.createJSonViewerStyleProvider
import im.vector.app.core.utils.createUIHandler
import im.vector.app.core.utils.hideImeQuickly
import im.vector.app.core.utils.isTappableLink
import im.vector.app.core.utils.onPermissionDeniedDialog
import im.vector.app.core.utils.openExternalLinkWithConfirmation
import im.vector.app.core.utils.openLocation
import im.vector.app.core.utils.registerForPermissionsResult
import im.vector.app.core.utils.safeStartActivity
import im.vector.app.core.utils.saveMedia
import im.vector.app.core.utils.shareMedia
import im.vector.app.core.utils.shareText
import im.vector.app.core.utils.startInstallFromSourceIntent
import im.vector.app.core.utils.toast
import im.vector.app.databinding.FragmentTimelineBinding
import im.vector.app.features.VectorFeatures
import im.vector.app.features.attachments.ShareIntentHandler
import im.vector.app.features.audio.AudioGalleryData
import im.vector.app.features.audio.AudioPlaybackBannerBinder
import im.vector.app.features.audio.AudioPlaybackController
import im.vector.app.features.bulk.BulkActionQueue
import im.vector.app.features.crypto.keysbackup.restore.KeysBackupRestoreActivity
import im.vector.app.features.crypto.verification.user.UserVerificationBottomSheet
import im.vector.app.features.delayedevents.ScheduledMessagesDialog
import im.vector.app.features.home.AvatarRenderer
import im.vector.app.features.home.room.detail.arguments.PendingEventAction
import im.vector.app.features.home.room.detail.arguments.TimelineArgs
import im.vector.app.features.home.room.detail.composer.CanSendStatus
import im.vector.app.features.home.room.detail.composer.MessageComposerAction
import im.vector.app.features.home.room.detail.composer.MessageComposerFragment
import im.vector.app.features.home.room.detail.composer.MessageComposerViewModel
import im.vector.app.features.home.room.detail.error.RoomNotFound
import im.vector.app.features.home.room.detail.timeline.TimelineEventController
import im.vector.app.features.home.room.detail.timeline.action.ActionPermissions
import im.vector.app.features.home.room.detail.timeline.action.EventSharedAction
import im.vector.app.features.home.room.detail.timeline.action.MessageActionEligibility
import im.vector.app.features.home.room.detail.timeline.action.MessageActionsBottomSheet
import im.vector.app.features.home.room.detail.timeline.action.MessageSharedActionViewModel
import im.vector.app.features.home.room.detail.timeline.action.canBeEditedBy
import im.vector.app.features.home.room.detail.timeline.action.jumpToRelationAction
import im.vector.app.features.home.room.detail.timeline.edithistory.ViewEditHistoryBottomSheet
import im.vector.app.features.home.room.detail.timeline.format.DebugNoticePronouns
import im.vector.app.features.home.room.detail.timeline.format.DisplayableEventFormatter
import im.vector.app.features.home.room.detail.timeline.helper.AudioMessagePlaybackTracker
import im.vector.app.features.home.room.detail.timeline.helper.FloatingDateHeader
import im.vector.app.features.home.room.detail.timeline.helper.MatrixItemColorProvider
import im.vector.app.features.home.room.detail.timeline.helper.ReactionsSummaryFactory
import im.vector.app.features.home.room.detail.timeline.item.AbsMessageItem
import im.vector.app.features.home.room.detail.timeline.item.BaseEventItem
import im.vector.app.features.home.room.detail.timeline.item.ItemWithEvents
import im.vector.app.features.home.room.detail.timeline.item.MessageImageVideoItem
import im.vector.app.features.home.room.detail.timeline.item.MessageInformationData
import im.vector.app.features.home.room.detail.timeline.item.ReadReceiptData
import im.vector.app.features.home.room.detail.timeline.pgp.PgpDecryptionRetriever
import im.vector.app.features.home.room.detail.timeline.reactions.ViewReactionsBottomSheet
import im.vector.app.features.home.room.detail.timeline.readreceipts.DisplayReadReceiptsBottomSheet
import im.vector.app.features.home.room.detail.timeline.render.ProcessBodyOfReplyToEventUseCase
import im.vector.app.features.home.room.detail.timeline.reply.ReplyPreviewRetriever
import im.vector.app.features.home.room.detail.timeline.selection.BulkCopyFormatter
import im.vector.app.features.home.room.detail.timeline.selection.TimelineSelection
import im.vector.app.features.home.room.detail.timeline.selection.TimelineSelectionDecoration
import im.vector.app.features.home.room.detail.timeline.selection.TimelineSelectionTouchListener
import im.vector.app.features.home.room.detail.timeline.tools.LinkClickSourceHolder
import im.vector.app.features.home.room.detail.timeline.tools.clampForMaxLines
import im.vector.app.features.home.room.detail.timeline.tools.prepareForDisplay
import im.vector.app.features.home.room.detail.timeline.url.PreviewUrlRetriever
import im.vector.app.features.home.room.detail.upgrade.MigrateRoomBottomSheet
import im.vector.app.features.home.room.detail.views.RoomDetailLazyLoadedViews
import im.vector.app.features.home.room.detail.widget.RoomWidgetsBottomSheet
import im.vector.app.features.home.room.threads.ThreadsManager
import im.vector.app.features.home.room.threads.arguments.ThreadTimelineArgs
import im.vector.app.features.html.EventHtmlRenderer
import im.vector.app.features.invite.VectorInviteView
import im.vector.app.features.location.LocationSharingMode
import im.vector.app.features.location.toLocationData
import im.vector.app.features.media.AttachmentData
import im.vector.app.features.media.ImageContentRenderer
import im.vector.app.features.media.MediaContentRevealManager
import im.vector.app.features.media.MxcMediaOpener
import im.vector.app.features.media.VideoContentRenderer
import im.vector.app.features.media.hasPoster
import im.vector.app.features.media.isMediaHiddenInRoom
import im.vector.app.features.media.shouldHideAvatars
import im.vector.app.features.notifications.NotificationDrawerManager
import im.vector.app.features.notifications.NotificationUtils
import im.vector.app.features.permalink.NavigationInterceptor
import im.vector.app.features.permalink.PermalinkFactory
import im.vector.app.features.permalink.PermalinkHandler
import im.vector.app.features.poll.PollMode
import im.vector.app.features.reactions.EmojiPanelHostLayout
import im.vector.app.features.reactions.EmojiReactionPickerActivity
import im.vector.app.features.redaction.MassRedactionBannerBinder
import im.vector.app.features.redaction.preservation.RedactedContentRepository
import im.vector.app.features.redaction.preservation.RedactedContentRestorer
import im.vector.app.features.redaction.preservation.RedactedContentRevealManager
import im.vector.app.features.redaction.preservation.RedactionPreservationSettings
import im.vector.app.features.redaction.preservation.RevealFailure
import im.vector.app.features.roomprofile.RoomProfileActivity
import im.vector.app.features.session.coroutineScope
import im.vector.app.features.settings.MediaPreviewMode
import im.vector.app.features.settings.MessageSwipeAction
import im.vector.app.features.settings.VectorPreferences
import im.vector.app.features.settings.VectorSettingsActivity
import im.vector.app.features.share.ForwardItem
import im.vector.app.features.share.ForwardPayloadHolder
import im.vector.app.features.share.IncomingShareActivity
import im.vector.app.features.share.forwardPayload
import im.vector.app.features.spaces.share.ShareSpaceBottomSheet
import im.vector.app.features.themes.ThemeUtils
import im.vector.app.features.timelineexport.TimelineExportActivity
import im.vector.app.features.timelineexport.TimelineExportDraft
import im.vector.app.features.timelineexport.TimelineExportStore
import im.vector.app.features.widgets.WidgetActivity
import im.vector.app.features.widgets.WidgetArgs
import im.vector.app.features.widgets.WidgetKind
import im.vector.app.features.widgets.permissions.RoomWidgetPermissionBottomSheet
import im.vector.lib.core.utils.timer.Clock
import im.vector.lib.strings.CommonPlurals
import im.vector.lib.strings.CommonStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.billcarsonfr.jsonviewer.JSonViewerDialog
import org.billcarsonfr.jsonviewer.JSonViewerValueKind
import org.billcarsonfr.jsonviewer.JSonViewerValueListener
import org.matrix.android.sdk.api.debug.DebugLog
import org.matrix.android.sdk.api.debug.DiagnosticContext
import org.matrix.android.sdk.api.debug.NetworkDiagnostics
import org.matrix.android.sdk.api.extensions.tryOrNull
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.events.model.Event
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.events.model.content.EncryptedEventContent
import org.matrix.android.sdk.api.session.events.model.getRelationContent
import org.matrix.android.sdk.api.session.events.model.getRootThreadEventId
import org.matrix.android.sdk.api.session.events.model.toModel
import org.matrix.android.sdk.api.session.getRoom
import org.matrix.android.sdk.api.session.profile.IdentityPresentation
import org.matrix.android.sdk.api.session.profile.ProfileOverrides
import org.matrix.android.sdk.api.session.room.getTimelineEvent
import org.matrix.android.sdk.api.session.room.members.ChangeMembershipState
import org.matrix.android.sdk.api.session.room.model.Membership
import org.matrix.android.sdk.api.session.room.model.RoomSummary
import org.matrix.android.sdk.api.session.room.model.message.MessageAudioContent
import org.matrix.android.sdk.api.session.room.model.message.MessageBeaconInfoContent
import org.matrix.android.sdk.api.session.room.model.message.MessageEmoteContent
import org.matrix.android.sdk.api.session.room.model.message.MessageImageInfoContent
import org.matrix.android.sdk.api.session.room.model.message.MessageLocationContent
import org.matrix.android.sdk.api.session.room.model.message.MessageNoticeContent
import org.matrix.android.sdk.api.session.room.model.message.MessageStickerContent
import org.matrix.android.sdk.api.session.room.model.message.MessageTextContent
import org.matrix.android.sdk.api.session.room.model.message.MessageVerificationRequestContent
import org.matrix.android.sdk.api.session.room.model.message.MessageVideoContent
import org.matrix.android.sdk.api.session.room.model.message.MessageWithAttachmentContent
import org.matrix.android.sdk.api.session.room.model.message.getFileName
import org.matrix.android.sdk.api.session.room.model.tombstone.RoomTombstoneContent
import org.matrix.android.sdk.api.session.room.send.SendState
import org.matrix.android.sdk.api.session.room.timeline.Timeline
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import org.matrix.android.sdk.api.session.room.timeline.getLastEditNewContent
import org.matrix.android.sdk.api.session.room.timeline.isRootThread
import org.matrix.android.sdk.api.session.widgets.model.WidgetType
import org.matrix.android.sdk.api.util.MatrixItem
import org.matrix.android.sdk.api.util.MimeTypes
import org.matrix.android.sdk.api.util.RoomOpenTrace
import org.matrix.android.sdk.api.util.toMatrixItem
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject

@AndroidEntryPoint
class TimelineFragment :
        VectorBaseFragment<FragmentTimelineBinding>(),
        TimelineEventController.Callback,
        VectorInviteView.Callback,
        GalleryOrCameraDialogHelper.Listener,
        VectorMenuProvider,
        JSonViewerValueListener {

    @Inject lateinit var audioPlaybackController: AudioPlaybackController
    @Inject lateinit var messageActionEligibility: MessageActionEligibility
    @Inject lateinit var bulkActionQueue: BulkActionQueue
    @Inject lateinit var shadowBanState: im.vector.app.features.session.ShadowBanState
    @Inject lateinit var session: Session
    @Inject lateinit var avatarRenderer: AvatarRenderer
    @Inject lateinit var avatarSizeProvider: im.vector.app.features.home.room.detail.timeline.helper.AvatarSizeProvider
    @Inject lateinit var reactionsSummaryFactory: ReactionsSummaryFactory
    @Inject lateinit var pollVotersFactory: im.vector.app.features.home.room.detail.timeline.helper.PollVotersFactory
    @Inject lateinit var pgpDecryptor: im.vector.app.features.pgp.PgpDecryptor
    @Inject lateinit var messageTranslationStore: im.vector.app.features.translation.MessageTranslationStore
    @Inject lateinit var pgpKeyStore: im.vector.app.features.pgp.PgpKeyStore
    @Inject lateinit var timelineEventController: TimelineEventController
    @Inject lateinit var permalinkHandler: PermalinkHandler
    @Inject lateinit var notificationDrawerManager: NotificationDrawerManager
    @Inject lateinit var eventHtmlRenderer: EventHtmlRenderer
    @Inject lateinit var processBodyOfReplyToEventUseCase: ProcessBodyOfReplyToEventUseCase
    @Inject lateinit var vectorPreferences: VectorPreferences
    @Inject lateinit var redactedContentRevealManager: RedactedContentRevealManager
    @Inject lateinit var redactedContentRepository: RedactedContentRepository
    @Inject lateinit var redactedContentRestorer: RedactedContentRestorer
    @Inject lateinit var redactionPreservationSettings: RedactionPreservationSettings
    @Inject lateinit var threadsManager: ThreadsManager
    @Inject lateinit var colorProvider: ColorProvider
    @Inject lateinit var dimensionConverter: DimensionConverter
    @Inject lateinit var userPreferencesProvider: UserPreferencesProvider
    @Inject lateinit var notificationUtils: NotificationUtils
    @Inject lateinit var matrixItemColorProvider: MatrixItemColorProvider
    @Inject lateinit var codeBlockHighlighter: im.vector.app.features.html.highlight.CodeBlockHighlighter
    @Inject lateinit var imageContentRenderer: ImageContentRenderer
    @Inject lateinit var mediaContentRevealManager: MediaContentRevealManager
    @Inject lateinit var roomDetailPendingActionStore: RoomDetailPendingActionStore
    @Inject lateinit var audioMessagePlaybackTracker: AudioMessagePlaybackTracker
    @Inject lateinit var shareIntentHandler: ShareIntentHandler
    @Inject lateinit var clock: Clock
    @Inject lateinit var vectorFeatures: VectorFeatures
    @Inject lateinit var galleryOrCameraDialogHelperFactory: GalleryOrCameraDialogHelperFactory
    @Inject lateinit var permalinkFactory: PermalinkFactory
    @Inject lateinit var displayableEventFormatter: DisplayableEventFormatter
    @Inject lateinit var dateFormatter: VectorDateFormatter
    @Inject lateinit var mxcMediaOpener: MxcMediaOpener

    companion object {
        private const val JSON_VIEWER_TAG = "JSON_VIEWER"
        private const val MESSAGE_ACTIONS_TAG = "MESSAGE_CONTEXTUAL_ACTIONS"
        private const val COMPOSER_SLIDE_MS = 220L
        private const val REMOVED_REASON_MAX_LINES = 3

        // How long an action carried in from another screen waits for its event to be paginated in.
        private const val PENDING_ACTION_EVENT_TIMEOUT_MS = 10_000L
        private const val PENDING_ACTION_POLL_MS = 200L

        // ~2 dropped frames at 60fps; gaps this large between scroll callbacks indicate a stall worth logging.
        private const val SCROLL_JANK_FRAME_MS = 32L

        // Ceiling on how long a batched model invalidation may be deferred while its stream keeps
        // trickling. Long enough to still collapse a burst, short enough that nothing visibly sticks
        // on a placeholder.
        private const val INVALIDATE_MAX_DEFER_MS = 1000L
    }

    private lateinit var galleryOrCameraDialogHelper: GalleryOrCameraDialogHelper

    private val timelineArgs: TimelineArgs by args()

    private val timelineViewModel: TimelineViewModel by fragmentViewModel()
    private val messageComposerViewModel: MessageComposerViewModel by fragmentViewModel()
    private val debouncer = Debouncer(createUIHandler())
    private val itemVisibilityTracker = EpoxyVisibilityTracker()
    private val pendingProfileOverrideUsers = mutableSetOf<String>()
    private val pendingProfileColorUsers = mutableSetOf<String>()
    private val pendingPronounUsers = mutableSetOf<String>()
    private val pendingProfileUsers = mutableSetOf<String>()

    private lateinit var scrollOnNewMessageCallback: ScrollOnNewMessageCallback
    private lateinit var scrollOnHighlightedEventCallback: ScrollOnHighlightedEventCallback
    private var floatingDateHeader: FloatingDateHeader? = null

    /** Hosts the strip below the composer that the emoji panel reserves; see EmojiKeyboardController. */
    val emojiPanelHost: EmojiPanelHostLayout get() = views.root

    var isEmojiPanelDrawn = false
        set(value) {
            if (field == value) return
            field = value
            tintNavigationBar()
        }

    // The navigation-bar strip continues whichever surface sits at the bottom of the screen.
    private fun tintNavigationBar() {
        val coversScreen = views.roomNotFound.isVisible || lazyLoadedViews.inviteView(false)?.isVisible == true
        vectorBaseActivity.tintNavigationBarStrip(
                when {
                    coversScreen -> ThemeUtils.getColor(requireContext(), android.R.attr.colorBackground)
                    views.roomPreviewJoinBar.isVisible -> ThemeUtils.getColor(requireContext(), im.vector.lib.ui.styles.R.attr.vctr_toolbar_background)
                    isNotificationAreaAtBottom() -> ThemeUtils.getColor(requireContext(), im.vector.lib.ui.styles.R.attr.vctr_keys_backup_banner_accent_color)
                    timelineViewModel.selection.isActive || isEmojiPanelDrawn || !views.composerContainer.isVisible || !isComposerOnScreen() ->
                        ThemeUtils.getColor(requireContext(), android.R.attr.colorBackground)
                    vectorPreferences.useClassicComposer() -> ThemeUtils.getColor(requireContext(), im.vector.lib.ui.styles.R.attr.vctr_toolbar_background)
                    else -> Color.TRANSPARENT
                }
        )
    }

    // The banner and composer turn visible some layout passes before they reach the bottom edge.
    private fun isNotificationAreaAtBottom(): Boolean {
        val banner = views.notificationAreaView
        return banner.isVisible && banner.height > 0 && windowTop(banner) + banner.height >= coordinatorBottom()
    }

    private fun isComposerOnScreen(): Boolean {
        val composer = views.composerContainer
        return composer.height > 0 && windowTop(composer) < coordinatorBottom()
    }

    private fun coordinatorBottom() = windowTop(views.coordinatorLayout) + views.coordinatorLayout.height

    private fun windowTop(view: View): Int = IntArray(2).also { view.getLocationInWindow(it) }[1]

    override fun getBinding(inflater: LayoutInflater, container: ViewGroup?): FragmentTimelineBinding {
        return FragmentTimelineBinding.inflate(inflater, container, false)
    }

    override fun getMenuRes() = R.menu.menu_timeline

    // The translucent media viewer pauses the timeline while its toolbar is still visible.
    override fun menuLifecycleState() = Lifecycle.State.STARTED

    private lateinit var sharedActionViewModel: MessageSharedActionViewModel
    private lateinit var sharedActivityActionViewModel: RoomDetailSharedActionViewModel

    private lateinit var layoutManager: LinearLayoutManager
    private lateinit var jumpToBottomViewVisibilityManager: JumpToBottomViewVisibilityManager

    private var timelineHasContent = false
    private var timelineHeldForModal = false

    private var selectionPermissions = ActionPermissions()
    private var dragBaseSelection: Map<String, TimelineEvent> = emptyMap()
    private var dragSelects = true
    @Inject lateinit var timelineExportStore: TimelineExportStore
    private var restoringExportSelection = false
    private var exportSelectionSaveJob: Job? = null
    @Volatile private var exportSelectionRevision = 0L
    private var exportResumable = false
    private val exportActivityLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.data?.getBooleanExtra(TimelineExportActivity.EXTRA_DISCARDED, false) == true) timelineViewModel.selection.clear() else restoreExportSelection()
    }
    private var selectionDecoration: TimelineSelectionDecoration? = null
    private var selectionTouchListener: TimelineSelectionTouchListener? = null
    private var rootBottomMarginBeforeSelection = 0
    private var composerSlideAnimator: ValueAnimator? = null
    private var selectionWasActive = false
    private val replyJumpStack = ReplyJumpStack()
    private var modelBuildListener: OnModelBuildFinishedListener? = null

    // Effective media-preview mode at the last resume, to detect an edit made in the room profile.
    private var lastMediaPreviewMode: MediaPreviewMode? = null
    private var lastTimelineVisibility: List<Boolean>? = null
    private var pinnedBannerJumpApplied = false
    private var renderedPins: List<TimelineEvent>? = null
    private var renderedPinsDirect = false
    private var renderedPinsAvatars = false

    private lateinit var keyboardStateUtils: KeyboardStateUtils

    private val lazyLoadedViews = RoomDetailLazyLoadedViews()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        galleryOrCameraDialogHelper = galleryOrCameraDialogHelperFactory.create(this)
        setFragmentResultListener(MigrateRoomBottomSheet.REQUEST_KEY) { _, bundle ->
            bundle.getString(MigrateRoomBottomSheet.BUNDLE_KEY_REPLACEMENT_ROOM)?.let { replacementRoomId ->
                timelineViewModel.handle(RoomDetailAction.RoomUpgradeSuccess(replacementRoomId))
            }
        }

        if (childFragmentManager.findFragmentById(R.id.composerContainer) == null) {
            childFragmentManager.commitTransaction {
                replace(R.id.composerContainer, MessageComposerFragment())
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) = PerfTrace.time("timeline.onViewCreated") {
        super.onViewCreated(view, savedInstanceState)
        sharedActionViewModel = activityViewModelProvider.get(MessageSharedActionViewModel::class.java)
        sharedActivityActionViewModel = activityViewModelProvider.get(RoomDetailSharedActionViewModel::class.java)
        keyboardStateUtils = KeyboardStateUtils(requireActivity())
        lazyLoadedViews.bind(views)
        setupToolbar(views.roomToolbar)
                .allowBack()
        PerfTrace.time("timeline.setupRecyclerView") { setupRecyclerView() }
        setupSelection()
        tintNavigationBar()
        val retintOnMove = View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (top != oldTop || bottom != oldBottom) tintNavigationBar()
        }
        views.notificationAreaView.addOnLayoutChangeListener(retintOnMove)
        views.rootConstraintLayout.addOnLayoutChangeListener(retintOnMove)
        views.composerContainer.addOnLayoutChangeListener(retintOnMove)
        vectorBaseActivity.excludeFromGlobalColorRefresh(views.timelineRecyclerView)
        setupNotificationView()
        setupJumpToReadMarkerView()
        setupJumpToBottomView()
        setupTypingIndicator()
        setupPinnedMessagesBanner()
        setupMassRedactionBanner()
        views.syncStateView.bindShadowBanSuspected(viewLifecycleOwner, shadowBanState.isSuspected(session.myUserId))
        AudioPlaybackBannerBinder.bind(views.audioPlaybackBanner, this, audioPlaybackController) { openAfterKeyboardDismissal(open = it) }
        setupUserIdentityWarning()
        setupLiveLocationIndicator()
        setupBackPressHandling()
        setupSuggestionsStacking()
        observeRedactionRevealChanges()
        observeRedactionRevealFailures()

        views.includeRoomToolbar.roomToolbarContentView.debouncedClicks {
            navigator.openRoomProfile(requireActivity(), timelineArgs.roomId)
        }

        sharedActionViewModel
                .stream()
                .onEach {
                    handleActions(it)
                }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        if (savedInstanceState == null) {
            timelineArgs.pendingEventAction?.let { runPendingEventAction(it) }
        }

        // When an on-demand reply-target fetch completes (success or failure), drop any
        // cached model referencing it and rebuild so the synthetic block in the timeline
        // settles on either the real preview or the unresolved-event explanation.
        processBodyOfReplyToEventUseCase.resolvedReplyTargets
                .onEach { eventId -> timelineEventController.invalidateEventCache(eventId) }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        // When a PGP body finishes decrypting (or fails), rebuild just that item so it settles on
        // the plaintext / placeholder. OpenKeychain may also hand back a PendingIntent (passphrase,
        // key picker) — launch it, then retry on return.
        // A room full of PGP messages decrypts in a burst; invalidating per event would grab the
        // model-build lock (contended with the build thread) and schedule a full rebuild once per
        // event, convoying the main thread into an ANR. Accumulate eventIds and flush in batches.
        viewLifecycleOwner.lifecycleScope.launch {
            // Every rebuild pass costs ~4ms x (events in room) in unavoidable Epoxy enrich overhead
            // regardless of how many items actually changed, so the lever is pass COUNT, not item
            // count: a whole decrypt burst collapses into one batched rebuild once it settles rather
            // than a pass per event. The deferral is capped so a continuous trickle still flushes.
            timelineViewModel.pgpDecryptionRetriever.decrypted
                    .collectBatched(quietMs = 200, maxDeferMs = INVALIDATE_MAX_DEFER_MS) { batch ->
                        timelineEventController.invalidateEventCaches(batch)
                    }
        }

        timelineViewModel.pgpDecryptionRetriever.interaction
                .onEach { pendingIntent -> launchPgpPendingIntent(pendingIntent) }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        viewLifecycleOwner.lifecycleScope.launch {
            messageTranslationStore.updates
                    .collectBatched(quietMs = 100, maxDeferMs = INVALIDATE_MAX_DEFER_MS) { batch ->
                        timelineEventController.invalidateEventCaches(batch)
                        // Replies quoting a translated event render its translation in their header;
                        // re-deliver their state too, since an unchanged Epoxy model never re-binds.
                        timelineEventController.invalidateReplyEventCaches()
                        timelineViewModel.replyPreviewRetriever.onQuotedContentChanged(batch)
                    }
        }
        messageTranslationStore.errors
                .onEach { showSnackWithMessage(it) }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        // A sender's MSC4247 pronouns are fetched lazily; when they land, rebuild that sender's
        // notices so "changed their avatar" settles on the gendered wording. Batch like PGP above.
        viewLifecycleOwner.lifecycleScope.launch {
            session.profileService().getPronounsUpdateFlow()
                    .collectBatched(quietMs = 200, maxDeferMs = INVALIDATE_MAX_DEFER_MS) { batch ->
                        pendingPronounUsers.addAll(batch)
                        flushPendingProfileChanges()
                    }
        }
        DebugNoticePronouns.enabled
                .drop(1)
                .onEach { timelineEventController.invalidateAllCache() }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        // A forward's original sender may share no room with us, so their name only arrives with their profile.
        viewLifecycleOwner.lifecycleScope.launch {
            session.profileService().getProfileUpdateFlow()
                    .collectBatched(quietMs = 200, maxDeferMs = INVALIDATE_MAX_DEFER_MS) { batch ->
                        // The same fetch brings their color; mark it for fading now, or this rebind would
                        // snap it in ahead of the color pipeline's own (later) batch.
                        batch.forEach { matrixItemColorProvider.profileColorLoaded(it) }
                        pendingProfileUsers.addAll(batch)
                        flushPendingProfileChanges()
                    }
        }

        ProfileOverrides.changes
                .onEach { changedUsers ->
                    pendingProfileOverrideUsers.addAll(changedUsers)
                    flushPendingProfileChanges()
                }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        // Anonymization settings can rename anyone shown here; only those whose presentation changed are rebuilt.
        var shownIdentity = IdentityPresentation.config()
        IdentityPresentation.changes
                .drop(1)
                .onEach {
                    val current = IdentityPresentation.config()
                    val people = timelineEventController.selectionSnapshot()
                            .flatMapTo(HashSet()) { event -> event.readReceipts.map { it.roomMember.userId } + event.senderInfo.userId }
                    people.filterTo(pendingProfileOverrideUsers) {
                        IdentityPresentation.presentation(shownIdentity, it, timelineArgs.roomId) != IdentityPresentation.presentation(current, it, timelineArgs.roomId)
                    }
                    shownIdentity = current
                    DebugLog.i { "IDPDBG fragment change room=${timelineArgs.roomId} users=${pendingProfileOverrideUsers.size} resumed=${lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)}" }
                    flushPendingProfileChanges()
                }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        // Code is colored into the models, so a palette change rebuilds them, while settings is still in front.
        codeBlockHighlighter.paletteChanges
                .drop(1)
                .onEach {
                    renderedPins = null
                    timelineEventController.invalidateAllCache()
                }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        // Cached Epoxy models need invalidation to rebind sender colors without replacing their holders.
        var lastProfileColorGeneration = matrixItemColorProvider.changes.value
        matrixItemColorProvider.changes
                .onEach { generation ->
                    if (generation == lastProfileColorGeneration) return@onEach
                    views.typingIndicatorView.refreshNameColors()
                    val changedProfiles = matrixItemColorProvider.changedProfileIdsSince(lastProfileColorGeneration)
                    lastProfileColorGeneration = generation
                    if (changedProfiles.isNotEmpty()) {
                        pendingProfileColorUsers.addAll(changedProfiles)
                        flushPendingProfileChanges()
                    }
                }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        // When a reply target (or any non-timeline-body) PGP block finishes decrypting, rebuild so
        // reply headers settle on the plaintext.
        pgpDecryptor.updates
                // Only reply-preview headers depend on this shared decryptor (message bodies update
                // via the retriever path above), so wait for the burst to settle then invalidate
                // ONLY reply items — invalidateAllCache here rebuilt + rebound every visible item.
                .debounce(300)
                .onEach { timelineEventController.invalidateReplyEventCaches() }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        // Toggling PGP (global enable or this room's send toggle) must immediately update the lock
        // in the toolbar shield slot and re-evaluate message bubbles, without waiting for a Matrix
        // state change.
        pgpKeyStore.changes
                .onEach {
                    withState(timelineViewModel) { renderToolbar(it.asyncRoomSummary(), it.isRoomPreview) }
                    timelineEventController.invalidateAllCache()
                }
                .launchIn(viewLifecycleOwner.lifecycleScope)

        timelineViewModel.onEach(RoomDetailViewState::canShowJumpToReadMarker, RoomDetailViewState::unreadState) { _, _ ->
            updateJumpToReadMarkerViewVisibility()
        }

        timelineViewModel.onEach(
                RoomDetailViewState::syncState,
                RoomDetailViewState::incrementalSyncRequestState,
                RoomDetailViewState::pushCounter
        ) { syncState, incrementalSyncStatus, pushCounter ->
            views.syncStateView.render(
                    syncState,
                    incrementalSyncStatus,
                    pushCounter,
                    vectorPreferences.developerShowDebugInfo()
            )
        }

        timelineViewModel.observeViewEvents {
            when (it) {
                is RoomDetailViewEvents.Failure -> displayErrorMessage(it)
                is RoomDetailViewEvents.OnNewTimelineEvents -> scrollOnNewMessageCallback.addNewTimelineEventIds(it.eventIds)
                is RoomDetailViewEvents.JumpToBottom -> jumpToBottom()
                is RoomDetailViewEvents.ActionSuccess -> displayRoomDetailActionSuccess(it)
                is RoomDetailViewEvents.ActionFailure -> displayRoomDetailActionFailure(it)
                is RoomDetailViewEvents.ShowMessage -> showSnackWithMessage(it.message)
                is RoomDetailViewEvents.NavigateToEvent -> navigateToEvent(it)
                is RoomDetailViewEvents.NavigateToThreadEvent -> navigateToThreadTimeline(it.rootThreadEventId, eventIdToNavigate = it.eventId)
                is RoomDetailViewEvents.DownloadFileState -> handleDownloadFileState(it)
                is RoomDetailViewEvents.ShowE2EErrorMessage -> displayE2eError(it)
                RoomDetailViewEvents.DisplayPromptForIntegrationManager -> displayPromptForIntegrationManager()
                is RoomDetailViewEvents.OpenStickerPicker -> openStickerPicker(it)
                is RoomDetailViewEvents.DisplayEnableIntegrationsWarning -> displayDisabledIntegrationDialog()
                is RoomDetailViewEvents.OpenIntegrationManager -> openIntegrationManager()
                is RoomDetailViewEvents.OpenFile -> openAfterKeyboardDismissal { startOpenFileIntent(it) }
                RoomDetailViewEvents.OpenActiveWidgetBottomSheet -> onViewWidgetsClicked()
                is RoomDetailViewEvents.ShowInfoOkDialog -> showDialogWithMessage(it.message)
                is RoomDetailViewEvents.ShowWaitingView -> vectorBaseActivity.showWaitingView(it.text)
                RoomDetailViewEvents.HideWaitingView -> vectorBaseActivity.hideWaitingView()
                is RoomDetailViewEvents.RequestNativeWidgetPermission -> requestNativeWidgetPermission(it)
                is RoomDetailViewEvents.OpenRoom -> handleOpenRoom(it)
                is RoomDetailViewEvents.OpenRoomPreviewFallback -> {
                    navigator.openRoomPreview(requireActivity(), it.roomPreviewData)
                    requireActivity().finish()
                }
                RoomDetailViewEvents.OpenInvitePeople -> navigator.openInviteUsersToRoom(requireActivity(), timelineArgs.roomId)
                RoomDetailViewEvents.OpenSetRoomAvatarDialog -> galleryOrCameraDialogHelper.show()
                RoomDetailViewEvents.OpenRoomProfile -> handleOpenRoomSettings()
                is RoomDetailViewEvents.ShowRoomAvatarFullScreen -> it.matrixItem?.let { item ->
                    navigator.openBigImageViewer(requireActivity(), item)
                }
                RoomDetailViewEvents.RoomReplacementStarted -> handleRoomReplacement()
                is RoomDetailViewEvents.RevokeFilePermission -> revokeFilePermission(it)
            }
        }
        RoomOpenTrace.stage("fragment.onViewCreated")
    }

    private var firstPaintTraced = false

    private fun traceFirstPaintedTimeline() {
        if (firstPaintTraced || !timelineEventController.hasBuiltTimelineModels) return
        val recyclerView = views.timelineRecyclerView
        recyclerView.post {
            if (firstPaintTraced || recyclerView.isEmpty()) return@post
            firstPaintTraced = true
            RoomOpenTrace.end("timeline.painted", "children=${recyclerView.childCount}")
        }
    }

    private var suggestionsStackLayoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null

    private fun setupSuggestionsStacking() {
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            if (view == null) return@OnGlobalLayoutListener
            syncSuggestionsMargin()
        }
        suggestionsStackLayoutListener = listener
        views.composerContainer.viewTreeObserver.addOnGlobalLayoutListener(listener)
    }

    // Sits directly on top of the composer, whatever height it currently is.
    private fun syncSuggestionsMargin() {
        val composerHeight = childFragmentManager.findFragmentById(R.id.composerContainer)?.view?.height
                ?.takeIf { it > 0 }
                ?: resources.getDimensionPixelSize(im.vector.lib.ui.styles.R.dimen.composer_min_height)
        val suggestions = views.autocompleteContainer
        (suggestions.layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
            if (params.bottomMargin != composerHeight) {
                params.bottomMargin = composerHeight
                suggestions.layoutParams = params
            }
        }
    }

    private fun setupBackPressHandling() {
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner) {
            if (timelineViewModel.selection.isActive) {
                timelineViewModel.selection.clear()
                return@addCallback
            }
            withState(messageComposerViewModel) { state ->
                if (state.isFullScreen) {
                    messageComposerViewModel.handle(MessageComposerAction.SetFullScreen(false))
                } else {
                    remove() // Remove callback to avoid infinite loop
                    @Suppress("DEPRECATION")
                    requireActivity().onBackPressed()
                }
            }
        }
    }

    private fun handleRoomReplacement() {
        // this will join a new room, it can take time and might fail
        // so we need to report progress and retry
        val tag = JoinReplacementRoomBottomSheet::javaClass.name
        JoinReplacementRoomBottomSheet().show(childFragmentManager, tag)
    }

    override fun onImageReady(uri: Uri?) {
        uri ?: return
        timelineViewModel.handle(
                RoomDetailAction.SetAvatarAction(
                        newAvatarUri = uri,
                        newAvatarFileName = getFilenameFromUri(requireContext(), uri) ?: UUID.randomUUID().toString()
                )
        )
    }

    private fun handleOpenRoomSettings(directAccess: Int? = null) {
        navigator.openRoomProfile(
                requireContext(),
                timelineArgs.roomId,
                directAccess
        )
    }

    private fun handleOpenRoom(openRoom: RoomDetailViewEvents.OpenRoom) {
        navigator.openRoom(requireContext(), openRoom.roomId, null)
        if (openRoom.closeCurrentRoom) {
            requireActivity().finish()
        }
    }

    private fun handleShowLocationPreview(locationContent: MessageLocationContent, senderId: String) {
        val isSelfLocation = locationContent.isSelfLocation()
        navigator
                .openLocationSharing(
                        context = requireContext(),
                        roomId = timelineArgs.roomId,
                        mode = LocationSharingMode.PREVIEW,
                        initialLocationData = locationContent.toLocationData(),
                        locationOwnerId = if (isSelfLocation) senderId else null
                )
    }

    private fun navigateToLiveLocationMap() {
        navigator.openLiveLocationMap(
                context = requireContext(),
                roomId = timelineArgs.roomId
        )
    }

    private fun displayErrorMessage(error: RoomDetailViewEvents.Failure) {
        if (error.showInDialog) displayErrorDialog(error.throwable) else showErrorInSnackbar(error.throwable)
    }

    private fun requestNativeWidgetPermission(it: RoomDetailViewEvents.RequestNativeWidgetPermission) {
        val tag = RoomWidgetPermissionBottomSheet::class.java.name
        val dFrag = childFragmentManager.findFragmentByTag(tag) as? RoomWidgetPermissionBottomSheet
        if (dFrag != null && dFrag.dialog?.isShowing == true && !dFrag.isRemoving) {
            return
        } else {
            RoomWidgetPermissionBottomSheet.newInstance(
                    WidgetArgs(
                            baseUrl = it.domain,
                            kind = WidgetKind.ROOM,
                            roomId = timelineArgs.roomId,
                            widgetId = it.widget.widgetId
                    )
            ).apply {
                directListener = { granted ->
                    if (granted) {
                        timelineViewModel.handle(
                                RoomDetailAction.EnsureNativeWidgetAllowed(
                                        widget = it.widget,
                                        userJustAccepted = true,
                                        grantedEvents = it.grantedEvents
                                )
                        )
                    }
                }
            }
                    .show(childFragmentManager, tag)
        }
    }

    private val integrationManagerActivityResultLauncher = registerStartForActivityResult {
        // Noop
    }

    private fun openIntegrationManager(screen: String? = null) {
        navigator.openIntegrationManager(
                context = requireContext(),
                activityResultLauncher = integrationManagerActivityResultLauncher,
                roomId = timelineArgs.roomId,
                integId = null,
                screen = screen
        )
    }

    private fun createFailedMessagesWarningCallback(): FailedMessagesWarningView.Callback {
        return object : FailedMessagesWarningView.Callback {
            override fun onDeleteAllClicked() {
                MaterialAlertDialogBuilder(requireContext())
                        .setTitle(CommonStrings.event_status_delete_all_failed_dialog_title)
                        .setMessage(getString(CommonStrings.event_status_delete_all_failed_dialog_message))
                        .setNegativeButton(CommonStrings.no, null)
                        .setPositiveButton(CommonStrings.yes) { _, _ ->
                            timelineViewModel.handle(RoomDetailAction.RemoveAllFailedMessages)
                        }
                        .show()
            }

            override fun onRetryClicked() {
                timelineViewModel.handle(RoomDetailAction.ResendAll)
            }
        }
    }

    private fun setupLiveLocationIndicator() {
        views.liveLocationStatusIndicator.stopButton.debouncedClicks {
            timelineViewModel.handle(RoomDetailAction.StopLiveLocationSharing)
        }
        views.liveLocationStatusIndicator.debouncedClicks {
            navigateToLiveLocationMap()
        }
    }

    private fun openStickerPicker(event: RoomDetailViewEvents.OpenStickerPicker) {
        navigator.openStickerPicker(requireContext(), stickerActivityResultLauncher, timelineArgs.roomId, event.widget)
    }

    private fun startOpenFileIntent(action: RoomDetailViewEvents.OpenFile) {
        if (action.mimeType == MimeTypes.Apk) {
            installApk(action)
        } else {
            openFile(action)
        }
    }

    private fun openFile(action: RoomDetailViewEvents.OpenFile) {
        // A still-sending attachment is opened straight from the copy we hold, and that path cannot
        // be handed to another app as-is.
        val uri = action.uri.asExternallyShareable(requireContext())
        val intent = Intent(Intent.ACTION_VIEW).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                setDataAndTypeAndNormalize(uri, action.mimeType)
            } else {
                setDataAndType(uri, action.mimeType)
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        requireActivity().safeStartActivity(intent)
    }

    private fun installApk(action: RoomDetailViewEvents.OpenFile) {
        val safeContext = context ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (!safeContext.packageManager.canRequestPackageInstalls()) {
                timelineViewModel.pendingEvent = action
                startInstallFromSourceIntent(safeContext, installApkActivityResultLauncher)
            } else {
                openFile(action)
            }
        } else {
            openFile(action)
        }
    }

    private val installApkActivityResultLauncher = registerStartForActivityResult { activityResult ->
        if (activityResult.resultCode == Activity.RESULT_OK) {
            timelineViewModel.pendingEvent?.let {
                if (it is RoomDetailViewEvents.OpenFile) {
                    openFile(it)
                }
            }
        } else {
            // User cancelled
        }
        timelineViewModel.pendingEvent = null
    }

    // OpenKeychain hands back a PendingIntent (passphrase / key picker) when it needs the user
    // before it can decrypt. After the prompt, retry the unresolved PGP bodies.
    private val pgpInteractionLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            timelineViewModel.pgpDecryptionRetriever.clearUnresolved()
            timelineEventController.invalidateAllCache()
        }
    }

    private fun launchPgpPendingIntent(pendingIntent: android.app.PendingIntent) {
        try {
            pgpInteractionLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
        } catch (failure: Throwable) {
            Timber.w(failure, "Failed to launch OpenKeychain PendingIntent")
        }
    }

    private fun displayPromptForIntegrationManager() {
        // The Sticker picker widget is not installed yet. Propose the user to install it
        val builder = MaterialAlertDialogBuilder(requireContext())
        val v: View = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_no_sticker_pack, null)
        builder
                .setView(v)
                .setPositiveButton(CommonStrings.yes) { _, _ ->
                    // Open integration manager, to the sticker installation page
                    openIntegrationManager(
                            screen = WidgetType.StickerPicker.preferred
                    )
                }
                .setNegativeButton(CommonStrings.no, null)
                .show()
    }

    private fun handleSpaceShare() {
        timelineArgs.openShareSpaceForId?.let { spaceId ->
            ShareSpaceBottomSheet.show(childFragmentManager, spaceId, true)
        }
    }

    override fun onDestroyView() {
        if (::scrollOnHighlightedEventCallback.isInitialized) scrollOnHighlightedEventCallback.dispose()
        composerSlideAnimator?.cancel()
        composerSlideAnimator = null
        selectionDecoration?.dispose()
        selectionDecoration = null
        selectionTouchListener?.let { views.timelineRecyclerView.removeOnItemTouchListener(it) }
        selectionTouchListener = null
        TransitionManager.endTransitions(views.coordinatorLayout)
        renderedPins = null
        floatingDateHeader?.release()
        floatingDateHeader = null
        mediaContentRevealManager.clearAll()
        suggestionsStackLayoutListener?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                views.composerContainer.viewTreeObserver.removeOnGlobalLayoutListener(it)
            } else {
                @Suppress("DEPRECATION")
                views.composerContainer.viewTreeObserver.removeGlobalOnLayoutListener(it)
            }
        }
        suggestionsStackLayoutListener = null
        lazyLoadedViews.unBind()
        timelineEventController.callback = null
        timelineEventController.removeModelBuildListener(modelBuildListener)
        modelBuildListener = null
        debouncer.cancelAll()
        views.timelineRecyclerView.cleanup()
        super.onDestroyView()
    }

    override fun onDestroy() {
        timelineViewModel.handle(RoomDetailAction.ExitTrackingUnreadMessagesState)
        super.onDestroy()
    }

    private fun setupMassRedactionBanner() {
        views.massRedactionBanner.callback = object : MassRedactionBannerView.Callback {
            override fun onMassRedactionPauseToggled() {
                timelineViewModel.handle(RoomDetailAction.MassRedactionPauseToggle)
            }

            override fun onMassRedactionCancelled() {
                val kind = bulkActionQueue.activeKind() ?: return
                MassRedactionBannerBinder.confirmCancel(requireActivity(), kind) {
                    timelineViewModel.handle(RoomDetailAction.MassRedactionCancel)
                }
            }
        }
    }

    private fun setupUserIdentityWarning() {
        views.userIdentityWarningView.callback = object : UserIdentityWarningView.Callback {
            override fun onUserIdentityWarningDismissed(userId: String) {
                timelineViewModel.handle(RoomDetailAction.DismissUserIdentityChange(userId))
            }
        }
    }

    private fun renderUserIdentityWarning(prompt: UserIdentityChangePrompt?) {
        if (prompt == null) {
            views.userIdentityWarningView.isVisible = false
            return
        }
        views.userIdentityWarningView.isVisible = true
        views.userIdentityWarningView.render(prompt, avatarRenderer, timelineArgs.roomId)
    }

    private fun setupPinnedMessagesBanner() {
        views.pinnedMessagesBanner.callback = object : PinnedMessagesBannerView.Callback {
            override fun onPinnedMessageClicked(eventId: String) {
                timelineViewModel.handle(RoomDetailAction.NavigateToEvent(eventId, highlight = true))
            }

            override fun onViewAllPinnedMessagesClicked() {
                navigator.openRoomProfile(
                        requireContext(),
                        timelineArgs.roomId,
                        RoomProfileActivity.EXTRA_DIRECT_ACCESS_ROOM_PINNED
                )
            }
        }
        views.timelineRecyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            private var userInitiated = false

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                KeyboardDebug.log { "Timeline scroll ${KeyboardDebug.scrollState(newState)} ${KeyboardDebug.state(recyclerView)}" }
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    userInitiated = true
                } else if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    if (userInitiated) dropScrolledPastReplySources()
                    userInitiated = false
                }
            }

            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                // Only follow user scrolls; programmatic scrolls (e.g. banner tap jumps) must not
                // override the tap-to-cycle selection.
                if (userInitiated) {
                    withState(timelineViewModel) { updatePinnedMessagesBannerSelection(it) }
                }
            }
        })
    }

    private fun renderPinnedMessagesBanner(state: RoomDetailViewState) {
        val pinnedEvents = state.pinnedEvents
        if (isThreadTimeLine() || !vectorPreferences.showPinnedMessagesBanner() || pinnedEvents.isEmpty()) {
            views.pinnedMessagesBanner.isVisible = false
            renderedPins = null
            return
        }
        val roomSummary = state.asyncRoomSummary()
        val isDirect = roomSummary?.isDirect ?: false
        val loadAvatars = !shouldHideAvatars(roomSummary, vectorPreferences)
        val previous = renderedPins
        if (previous != null && isDirect == renderedPinsDirect && loadAvatars == renderedPinsAvatars &&
                previous.size == pinnedEvents.size && previous.indices.all { previous[it] === pinnedEvents[it] }) return
        renderedPins = pinnedEvents
        renderedPinsDirect = isDirect
        renderedPinsAvatars = loadAvatars
        views.pinnedMessagesBanner.render(
                eventIds = pinnedEvents.map { it.eventId },
                loadMentionAvatars = loadAvatars,
        ) { eventId ->
            pinnedEvents.firstOrNull { it.eventId == eventId }
                    ?.let {
                        PinnedMessagesBannerView.Preview(
                                text = displayableEventFormatter.format(it, isDm = isDirect, appendAuthor = true),
                                isRedacted = it.root.isRedacted()
                        )
                    }
                    ?: PinnedMessagesBannerView.Preview("", isRedacted = false)
        }
        // When opening the room directly at a pinned event (e.g. from the pinned list), suggest the
        // next pin from there right away, instead of staying on the newest until the user scrolls.
        if (!pinnedBannerJumpApplied) {
            pinnedBannerJumpApplied = true
            views.pinnedMessagesBanner.advancePast(timelineArgs.eventId)
        }
    }

    // View-based selection driven by user scroll (tap-cycling is handled inside the banner itself).
    // Show the most recent pinned message still on screen; advance to the older one only once the
    // current pin has left the screen toward the newest side. At the bottom this is the latest pin;
    // scrolled above all pins it clamps to the oldest one. Uses timestamps rather than adapter
    // positions, because pinned messages are often not loaded in the current timeline window.
    private fun updatePinnedMessagesBannerSelection(state: RoomDetailViewState) {
        val pinnedEvents = state.pinnedEvents
        if (pinnedEvents.isEmpty() || !views.pinnedMessagesBanner.isVisible) return
        val firstVisiblePosition = layoutManager.findFirstVisibleItemPosition()
        if (firstVisiblePosition == RecyclerView.NO_POSITION) return
        val newestVisibleTs = timelineEventController.getNewestVisibleEvent(firstVisiblePosition)?.root?.originServerTs ?: return
        // The most recent pin not newer than the newest visible message = the latest pin you have
        // not scrolled below. If every pin is newer (you scrolled above them all), clamp to oldest.
        val selected = pinnedEvents
                .filter { (it.root.originServerTs ?: 0) <= newestVisibleTs }
                .maxByOrNull { it.root.originServerTs ?: 0 }
                ?: pinnedEvents.minByOrNull { it.root.originServerTs ?: 0 }
                ?: return
        views.pinnedMessagesBanner.setSelectedEventId(selected.eventId)
    }

    private fun jumpToBottom() {
        TimelineScrollDebug.log {
            "jumpToBottom live=${timelineViewModel.timeline?.isLive} ${TimelineScrollDebug.state(views.timelineRecyclerView, layoutManager)} " +
                    "caller=${TimelineScrollDebug.caller()}"
        }
        timelineViewModel.cancelPendingNavigation()
        clearReplyJumpSource()
        scrollOnHighlightedEventCallback.cancel()
        timelineEventController.setBuildFocusEventId(null)
        // Save without ending tracking: what is read at the bottom must still move the marker.
        timelineViewModel.handle(RoomDetailAction.PersistReadMarker)
        views.jumpToBottomView.visibility = View.INVISIBLE
        // The scroll listener ignores programmatic scrolls.
        withState(timelineViewModel) { state ->
            state.pinnedEvents.maxByOrNull { it.root.originServerTs ?: 0 }
                    ?.let { views.pinnedMessagesBanner.setSelectedEventId(it.eventId) }
        }
        if (timelineViewModel.timeline?.isLive == false) {
            scrollOnNewMessageCallback.forceScrollOnNextUpdate()
            // Snap to the newest loaded row right away: the restart's list replacement takes a
            // moment, and leaving the viewport deep in the list shows a page of stale rows first.
            views.timelineRecyclerView.stopScroll()
            layoutManager.scrollToPositionWithOffset(0, 0)
            timelineViewModel.timeline?.restartWithEventId(null)
        } else {
            layoutManager.scrollToPositionWithOffset(0, 0)
        }
    }

    private fun captureReplyJumpSource(sourceEventId: String?, targetEventId: String) {
        replyJumpStack.capture(sourceEventId, targetEventId, chain = vectorPreferences.jumpBackThroughReplyChain())
    }

    private fun clearReplyJumpSource() {
        replyJumpStack.clear()
    }

    // Like Telegram Desktop: a return point the user scrolled down past by hand is spent.
    private fun dropScrolledPastReplySources() {
        if (replyJumpStack.isEmpty || !vectorPreferences.jumpBackThroughReplyChain()) return
        val recyclerView = views.timelineRecyclerView
        val lastVisible = layoutManager.findLastVisibleItemPosition()
        if (lastVisible == RecyclerView.NO_POSITION) return
        replyJumpStack.dropWhile { eventId ->
            val position = timelineEventController.searchPositionOfEvent(eventId) ?: return@dropWhile false
            if (position > lastVisible) return@dropWhile true
            val row = layoutManager.findViewByPosition(position) ?: return@dropWhile false
            (row.top + row.bottom) / 2 < recyclerView.height / 2
        }
    }

    private fun setupTypingIndicator() {
        views.typingIndicatorView.onShownHeightChanged = { views.jumpToBottomView.translationY = -it.toFloat() }
        views.typingIndicatorView.setOnClickListener {
            val typingUsers = views.typingIndicatorView.shownUsers.map { user ->
                ReadReceiptData(
                        userId = user.userId,
                        avatarUrl = user.avatarUrl,
                        displayName = user.disambiguatedDisplayName,
                        timestamp = 0L,
                        colorOnLight = user.colorPreference?.onLight,
                        colorOnDark = user.colorPreference?.onDark,
                        avatarDecryption = user.avatarDecryption,
                )
            }
            if (typingUsers.isEmpty()) return@setOnClickListener
            DisplayReadReceiptsBottomSheet.newTypingUsersInstance(getString(CommonStrings.typing_users_title), typingUsers)
                    .show(requireActivity().supportFragmentManager, "DISPLAY_TYPING_USERS")
        }
    }

    private fun setupJumpToBottomView() {
        views.jumpToBottomView.visibility = View.INVISIBLE
        views.jumpToBottomView.debouncedClicks {
            val sourceId = if (vectorPreferences.jumpBackToReplySource()) replyJumpStack.pop() else null
            // Always an explicit jump, even when the source is already on screen: it re-highlights the
            // row and expands the merged run it may sit in, neither of which a plain scroll-to-bottom does.
            if (sourceId != null) {
                timelineViewModel.handle(RoomDetailAction.NavigateToEvent(sourceId, highlight = true))
            } else {
                jumpToBottom()
            }
        }
        views.jumpToBottomView.setOnLongClickListener {
            jumpToBottom()
            true
        }

        jumpToBottomViewVisibilityManager = JumpToBottomViewVisibilityManager(
                views.jumpToBottomView,
                debouncer,
                views.timelineRecyclerView,
                layoutManager,
                isTimelineLive = { !timelineHasContent || timelineViewModel.timeline?.isLive != false },
                onReachedLiveEdge = { clearReplyJumpSource() },
                isJumping = { scrollOnHighlightedEventCallback.isSettling() },
        )
    }

    private fun setupJumpToReadMarkerView() {
        // The chip's rounded MaterialShapeDrawable background is drawn with clipPath, which a
        // hardware-accelerated canvas ignores before API 18 (JELLY_BEAN_MR2), leaving no background.
        // Render it into a software layer there so the pill shows.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.JELLY_BEAN_MR2) {
            views.jumpToReadMarkerView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        }
        views.jumpToReadMarkerView.debouncedClicks {
            onJumpToReadMarkerClicked()
        }
        views.jumpToReadMarkerView.setOnCloseIconClickListener {
            timelineViewModel.handle(RoomDetailAction.MarkAllAsRead)
        }
    }

    private fun navigateToEvent(action: RoomDetailViewEvents.NavigateToEvent) {
        replyJumpStack.onNavigate(action.eventId)
        // Highlight state arrives asynchronously; prioritize building the target's models now.
        timelineEventController.setBuildFocusEventId(action.eventId)
        scrollOnNewMessageCallback.cancelPendingScroll()
        scrollOnHighlightedEventCallback.scheduleScrollTo(action.eventId, preferReadMarker = action.isFirstUnreadEvent, origin = action.diagnosticOrigin)
        action.highlightNonce?.let { timelineEventController.highlightVisibleEvent(views.timelineRecyclerView, action.eventId, it) }
        jumpToBottomViewVisibilityManager.maybeShowJumpToBottomViewVisibility()
        session.userService().getUser(session.myUserId)?.toMatrixItem()?.let {
            avatarRenderer.preloadAvatarAtSize(it, views.timelineRecyclerView, avatarSizeProvider.avatarSize)
        }
    }

    private fun handleDownloadFileState(action: RoomDetailViewEvents.DownloadFileState) {
        val activity = requireActivity()
        if (action.throwable != null) {
            activity.toast(errorFormatter.toHumanReadable(action.throwable))
        }
//        else if (action.file != null) {
//            addEntryToDownloadManager(activity, action.file, action.mimeType ?: "application/octet-stream")?.let {
//                // This is a temporary solution to help users find downloaded files
//                // there is a better way to do that
//                // On android Q+ this method returns the file URI, on older
//                // it returns null, and the download manager handles the notification
//                notificationUtils.buildDownloadFileNotification(
//                        it,
//                        action.file.name ?: "file",
//                        action.mimeType ?: "application/octet-stream"
//                ).let { notification ->
//                    notificationUtils.showNotificationMessage("DL", action.file.absolutePath.hashCode(), notification)
//                }
//            }
//        }
    }

    private fun setupNotificationView() {
        views.roomPreviewJoinButton.commonClicked = {
            withState(timelineViewModel) { state ->
                // The bar's primary button is Accept while invited, Join/Rejoin otherwise.
                if (state.asyncRoomSummary()?.membership == Membership.INVITE) {
                    timelineViewModel.handle(RoomDetailAction.AcceptInvite)
                } else {
                    timelineViewModel.handle(RoomDetailAction.JoinPreviewedRoom)
                }
            }
        }
        views.roomPreviewDeclineButton.commonClicked = { timelineViewModel.handle(RoomDetailAction.RejectInvite) }
        views.notificationAreaView.delegate = object : NotificationAreaView.Delegate {
            override fun onMisconfiguredEncryptionClicked() {
                timelineViewModel.handle(RoomDetailAction.OnClickMisconfiguredEncryption)
            }
        }
    }

    private fun renderTombstoneBanner(tombstoneEvent: Event?) {
        if (tombstoneEvent == null) {
            views.tombstoneBanner.isVisible = false
            views.pinnedMessagesBanner.setTopDividerVisible(false)
            return
        }
        val replacementRoomId = tombstoneEvent.getClearContent().toModel<RoomTombstoneContent>()?.replacementRoomId
        views.tombstoneBanner.isVisible = true
        views.tombstoneBannerText.setText(
                if (replacementRoomId.isNullOrEmpty()) {
                    CommonStrings.room_tombstone_banner_message
                } else {
                    CommonStrings.room_tombstone_banner_message_with_replacement
                }
        )
        views.tombstoneBannerJoinButton.isVisible = !replacementRoomId.isNullOrEmpty()
        views.tombstoneBannerJoinButton.debouncedClicks {
            timelineViewModel.handle(RoomDetailAction.JoinAndOpenReplacementRoom)
        }
        // The pinned banner sits directly below; add a divider between the two when both are shown.
        views.pinnedMessagesBanner.setTopDividerVisible(views.pinnedMessagesBanner.isVisible)
    }

    @SuppressLint("RestrictedApi")
    override fun handlePostCreateMenu(menu: Menu) {
        if (isThreadTimeLine()) {
            if (menu is MenuBuilder) menu.setOptionalIconsVisible(true)
        }
        // We use a custom layout for this menu item, so we need to set a ClickListener
        menu.findItem(R.id.open_matrix_apps)?.let { menuItem ->
            menuItem.actionView?.setOnClickListener {
                handleMenuItemSelected(menuItem)
            }
        }
        // Custom thread notification menu item
        menu.findItem(R.id.menu_timeline_thread_list)?.let { menuItem ->
            menuItem.actionView?.setOnClickListener {
                handleMenuItemSelected(menuItem)
            }
        }
    }

    override fun handlePrepareMenu(menu: Menu) {
        menu.forEach {
            it.isVisible = timelineViewModel.isMenuItemVisible(it.itemId)
        }
        menu.findItem(R.id.timeline_resume_export)?.isVisible = exportResumable

        withState(timelineViewModel) { state ->
            val matrixAppsMenuItem = menu.findItem(R.id.open_matrix_apps)
            val widgetsCount = state.activeRoomWidgets.invoke()?.size ?: 0
            if (widgetsCount == 0) {
                // icon should be default color no badge
                val actionView = matrixAppsMenuItem.actionView
                actionView
                        ?.findViewById<ImageView>(R.id.action_view_icon_image)
                        ?.setColorFilter(ThemeUtils.getColor(requireContext(), im.vector.lib.ui.styles.R.attr.vctr_content_secondary))
                actionView?.findViewById<TextView>(R.id.cart_badge)?.isVisible = false
                matrixAppsMenuItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            } else {
                val actionView = matrixAppsMenuItem.actionView
                actionView
                        ?.findViewById<ImageView>(R.id.action_view_icon_image)
                        ?.setColorFilter(colorProvider.getColorFromAttribute(com.google.android.material.R.attr.colorPrimary))
                actionView?.findViewById<TextView>(R.id.cart_badge)?.setTextOrHide("$widgetsCount")
                @Suppress("AlwaysShowAction")
                matrixAppsMenuItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            }

            // Handle custom threads badge notification
            updateMenuThreadNotificationBadge(menu, state)
        }
    }

    override fun handleMenuItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.timeline_resume_export -> {
                openTimelineExport()
                true
            }
            R.id.timeline_anonymization -> {
                navigator.openRoomProfile(requireContext(), timelineArgs.roomId, RoomProfileActivity.EXTRA_DIRECT_ACCESS_ROOM_ANONYMIZATION)
                true
            }
            R.id.invite -> {
                navigator.openInviteUsersToRoom(requireActivity(), timelineArgs.roomId)
                true
            }
            R.id.timeline_setting -> {
                navigator.openRoomProfile(requireActivity(), timelineArgs.roomId)
                true
            }
            R.id.open_matrix_apps -> {
                timelineViewModel.handle(RoomDetailAction.ManageIntegrations)
                true
            }
            R.id.menu_timeline_thread_list -> {
                navigateToThreadList()
                true
            }
            R.id.search -> {
                handleSearchAction()
                true
            }
            R.id.scheduled_messages -> {
                ScheduledMessagesDialog(this, session, dateFormatter, errorFormatter, timelineArgs.roomId) { body ->
                    messageComposerViewModel.handle(MessageComposerAction.OnTextChanged(body))
                    messageComposerViewModel.handle(MessageComposerAction.EnterRegularMode(fromSharing = true))
                }.show()
                true
            }
            R.id.dev_tools -> {
                navigator.openDevTools(requireContext(), timelineArgs.roomId)
                true
            }
            R.id.menu_thread_timeline_copy_link -> {
                getRootThreadEventId()?.let {
                    val permalink = permalinkFactory.createPermalink(timelineArgs.roomId, it)
                    copyToClipboard(requireContext(), permalink, false)
                    showSnackWithMessage(getString(CommonStrings.copied_to_clipboard))
                }
                true
            }
            R.id.menu_thread_timeline_view_in_room -> {
                handleViewInRoomAction()
                true
            }
            R.id.menu_thread_timeline_share -> {
                getRootThreadEventId()?.let {
                    val permalink = permalinkFactory.createPermalink(timelineArgs.roomId, it)
                    shareText(requireContext(), permalink)
                }
                true
            }
            else -> false
        }
    }

    /**
     * Update menu thread notification badge appropriately.
     */
    @SuppressLint("SetTextI18n")
    private fun updateMenuThreadNotificationBadge(menu: Menu, state: RoomDetailViewState) {
        val menuThreadList = menu.findItem(R.id.menu_timeline_thread_list).actionView
        val badgeFrameLayout = menuThreadList?.findViewById<FrameLayout>(R.id.threadNotificationBadgeFrameLayout) ?: return
        val badgeTextView = menuThreadList.findViewById<TextView>(R.id.threadNotificationBadgeTextView)

        val unreadThreadMessages = state.threadNotificationBadgeState.numberOfLocalUnreadThreads
        val userIsMentioned = state.threadNotificationBadgeState.isUserMentioned

        if (unreadThreadMessages > 0) {
            badgeFrameLayout.isVisible = true
            badgeTextView.text = "$unreadThreadMessages"
            val badgeDrawable = DrawableCompat.wrap(badgeFrameLayout.background)
            val color = ContextCompat.getColor(
                    requireContext(),
                    if (userIsMentioned) im.vector.lib.ui.styles.R.color.palette_vermilion else im.vector.lib.ui.styles.R.color.palette_gray_200
            )
            DrawableCompat.setTint(badgeDrawable, color)
            badgeFrameLayout.backgroundCompat = badgeDrawable
        } else {
            badgeFrameLayout.isVisible = false
        }
    }

    /**
     * View and highlight the original root thread message in the main timeline.
     */
    private fun handleViewInRoomAction() {
        getRootThreadEventId()?.let {
            val newRoom = timelineArgs.copy(threadTimelineArgs = null, eventId = it)
            context?.let { con ->
                val intent = RoomDetailActivity.newIntent(con, newRoom, false)
                intent.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
                con.startActivity(intent)
            }
        }
    }

    private fun handleSearchAction() = withState(timelineViewModel) { state ->
        navigator.openSearch(
                context = requireContext(),
                roomId = timelineArgs.roomId,
                roomDisplayName = state.asyncRoomSummary()?.displayName,
                roomAvatarUrl = state.asyncRoomSummary()?.avatarUrl
        )
    }

    private fun displayDisabledIntegrationDialog() {
        MaterialAlertDialogBuilder(requireActivity())
                .setTitle(CommonStrings.disabled_integration_dialog_title)
                .setMessage(CommonStrings.disabled_integration_dialog_content)
                .setPositiveButton(CommonStrings.settings) { _, _ ->
                    navigator.openSettings(requireActivity(), VectorSettingsActivity.EXTRA_DIRECT_ACCESS_GENERAL)
                }
                .setNegativeButton(CommonStrings.action_cancel, null)
                .show()
    }

    override fun onStart() {
        super.onStart()
        Timber.i("SYNCDBG ui room ${timelineArgs.roomId} started heldForModal=$timelineHeldForModal")
        // A sheet dismissed while the room was away takes its release listener with it.
        timelineHeldForModal = false
        if (!views.timelineRecyclerView.isComputingLayout) views.timelineRecyclerView.suppressLayout(false)
        timelineEventController.setPaused(false)
        timelineViewModel.timeline?.setPaused(false)
        scrollOnHighlightedEventCallback.setPaused(false)
    }

    override fun onStop() {
        Timber.i("SYNCDBG ui room ${timelineArgs.roomId} stopped")
        timelineViewModel.handle(RoomDetailAction.PersistReadMarker)
        scrollOnHighlightedEventCallback.setPaused(true)
        // Backstacked/hidden rooms must not keep burning the shared epoxy thread on every new event —
        // nor the SDK's single DB thread on snapshot rebuilds (two stacked copies of a room halve
        // the visible one's throughput).
        timelineEventController.setPaused(true)
        timelineViewModel.timeline?.setPaused(true)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refreshExportResumable()
        restoreToolbarBackground()
        renderedPins = null
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.lifecycle.withResumed { flushPendingProfileChanges() }
        }
        itemVisibilityTracker.attach(views.timelineRecyclerView)
        notificationDrawerManager.setCurrentRoom(timelineArgs.roomId)
        notificationDrawerManager.setCurrentThread(timelineArgs.threadTimelineArgs?.rootThreadEventId)
        roomDetailPendingActionStore.data?.let { handlePendingAction(it) }
        roomDetailPendingActionStore.data = null
        refreshOnMediaVisibilityChange()
        refreshOnTimelineVisibilityChange()
        views.pinnedMessagesBanner.bindPreviewSpans()
    }

    private fun restoreToolbarBackground() {
        val color = MaterialColors.getColor(views.roomToolbar, im.vector.lib.ui.styles.R.attr.vctr_toolbar_background)
        DebugLog.i {
            "SYSBARDBG room toolbar resume: toolbar=${SystemBarDebug.view(views.roomToolbar)} appBar=${SystemBarDebug.view(views.appBarLayout)} " +
                    "host=${SystemBarDebug.view(views.root)} restoring=${SystemBarDebug.color(color)}"
        }
        // Keep the toolbar fill independent of Material's stateful surface drawable.
        views.appBarLayout.backgroundCompat = color.toDrawable()
        views.roomToolbar.backgroundCompat = color.toDrawable()
    }

    private fun flushPendingProfileChanges() {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            return
        }
        if (pendingProfileUsers.isNotEmpty() || pendingProfileOverrideUsers.isNotEmpty() ||
                pendingProfileColorUsers.isNotEmpty() || pendingPronounUsers.isNotEmpty()) renderedPins = null
        if (pendingProfileUsers.isNotEmpty()) {
            val users = pendingProfileUsers.toSet()
            timelineEventController.invalidateForwardsFrom(users)
            timelineViewModel.replyPreviewRetriever.onForwardedSendersResolved(users)
            pendingProfileUsers.clear()
        }
        if (pendingProfileOverrideUsers.isEmpty() && pendingProfileColorUsers.isEmpty() && pendingPronounUsers.isEmpty()) return
        val overrides = pendingProfileOverrideUsers.toSet()
        val refreshReplies = overrides.isNotEmpty() || pendingProfileColorUsers.isNotEmpty()
        val senders = overrides + pendingProfileColorUsers + pendingPronounUsers
        pendingProfileOverrideUsers.clear()
        pendingProfileColorUsers.clear()
        pendingPronounUsers.clear()
        if (overrides.isNotEmpty()) timelineViewModel.replyPreviewRetriever.onProfileOverridesChanged(overrides)
        timelineEventController.invalidateProfileEventCaches(senders, refreshReplies)
    }

    /**
     * Media visibility is read when a model is built, and the room profile — where the per-room
     * override lives — is edited without this fragment being recreated, so a changed setting would
     * otherwise not show until the room is reopened.
     */
    private fun refreshOnMediaVisibilityChange() {
        val mode = vectorPreferences.getMediaPreviewMode(timelineArgs.roomId)
        if (lastMediaPreviewMode != null && lastMediaPreviewMode != mode) {
            timelineEventController.invalidateAllCache()
        }
        lastMediaPreviewMode = mode
    }

    private fun refreshOnTimelineVisibilityChange() {
        val visibility = VectorPreferences.TimelineVisibilityRule.values().map {
            vectorPreferences.timelineVisibility(it, timelineArgs.roomId)
        } + listOf(
                vectorPreferences.showMessageTimestamps(),
                redactionPreservationSettings.preserveRedactedFor(timelineArgs.roomId),
                redactionPreservationSettings.preserveOwnRedactedFor(timelineArgs.roomId),
        )
        if (lastTimelineVisibility != null && lastTimelineVisibility != visibility) {
            timelineEventController.invalidateAllCache()
        }
        lastTimelineVisibility = visibility
    }

    private fun handlePendingAction(roomDetailPendingAction: RoomDetailPendingAction) {
        when (roomDetailPendingAction) {
            RoomDetailPendingAction.DoNothing -> Unit
            is RoomDetailPendingAction.JumpToReadReceipt ->
                timelineViewModel.handle(RoomDetailAction.JumpToReadReceipt(roomDetailPendingAction.userId))
            is RoomDetailPendingAction.JumpToEvent ->
                timelineViewModel.handle(RoomDetailAction.NavigateToEvent(roomDetailPendingAction.eventId, highlight = true))
            is RoomDetailPendingAction.MentionUser ->
                messageComposerViewModel.handle(MessageComposerAction.InsertUserDisplayName(roomDetailPendingAction.userId))
            is RoomDetailPendingAction.OpenRoom ->
                handleOpenRoom(RoomDetailViewEvents.OpenRoom(roomDetailPendingAction.roomId, roomDetailPendingAction.closeCurrentRoom))
        }
    }

    override fun onPause() {
        flushExportSelection()
        super.onPause()
        itemVisibilityTracker.detach(views.timelineRecyclerView)
        notificationDrawerManager.setCurrentRoom(null)
        notificationDrawerManager.setCurrentThread(null)
    }

    private val emojiActivityResultLauncher = registerStartForActivityResult { activityResult ->
        if (activityResult.resultCode == Activity.RESULT_OK) {
            val eventId = EmojiReactionPickerActivity.getOutputEventId(activityResult.data)
            val reaction = EmojiReactionPickerActivity.getOutputReaction(activityResult.data)
            if (eventId != null && reaction != null && timelineViewModel.canSendReaction()) {
                reactionsSummaryFactory.onReactionToggled(eventId, reaction, addedByMe = true)
                timelineViewModel.handle(RoomDetailAction.SendReaction(eventId, reaction))
            }
        }
    }

    private val stickerActivityResultLauncher = registerStartForActivityResult { activityResult ->
        val data = activityResult.data ?: return@registerStartForActivityResult
        if (activityResult.resultCode == Activity.RESULT_OK) {
            WidgetActivity.getOutput(data).toModel<MessageStickerContent>()
                    ?.let { content ->
                        messageComposerViewModel.handle(MessageComposerAction.SendSticker(content))
                    }
        }
    }

// PRIVATE METHODS *****************************************************************************

    /** A pool that keeps up to 25 holders per view type (the framework default of 5 forces re-inflation). */
    private fun deepRecycledViewPool() = object : RecyclerView.RecycledViewPool() {
        override fun putRecycledView(scrap: RecyclerView.ViewHolder) {
            setMaxRecycledViews(scrap.itemViewType, 25)
            super.putRecycledView(scrap)
        }
    }

    private fun setupRecyclerView() {
        timelineEventController.callback = this
        timelineEventController.timeline = timelineViewModel.timeline

        layoutManager = object : LinearLayoutManager(requireContext(), RecyclerView.VERTICAL, true) {
            // Starting a selection focuses the message text, and the focus scroll then yanks a tall
            // message to the top under the user's finger. That scroll is never immediate, while long
            // screenshots scroll through here with immediate = true.
            override fun requestChildRectangleOnScreen(
                    parent: RecyclerView,
                    child: View,
                    rect: Rect,
                    immediate: Boolean,
                    focusedChildVisible: Boolean,
            ): Boolean = immediate && super.requestChildRectangleOnScreen(parent, child, rect, immediate, focusedChildVisible)

            private var lastLayoutTrace: String? = null

            override fun scrollToPositionWithOffset(position: Int, offset: Int) {
                TimelineScrollDebug.log { "lm.scrollToPositionWithOffset($position, $offset) caller=${TimelineScrollDebug.caller()}" }
                super.scrollToPositionWithOffset(position, offset)
            }

            override fun scrollToPosition(position: Int) {
                TimelineScrollDebug.log { "lm.scrollToPosition($position) caller=${TimelineScrollDebug.caller()}" }
                super.scrollToPosition(position)
            }

            override fun onRestoreInstanceState(state: Parcelable?) {
                TimelineScrollDebug.log { "lm.onRestoreInstanceState caller=${TimelineScrollDebug.caller()}" }
                super.onRestoreInstanceState(state)
            }

            override fun onLayoutCompleted(state: RecyclerView.State) {
                super.onLayoutCompleted(state)
                if (DebugLog.enabled && view != null) {
                    val trace = TimelineScrollDebug.state(views.timelineRecyclerView, this)
                    if (trace != lastLayoutTrace) {
                        lastLayoutTrace = trace
                        TimelineScrollDebug.log { "layout itemCount=${state.itemCount} structureChanged=${state.didStructureChange()} $trace" }
                    }
                }
                updateJumpToReadMarkerViewVisibility()
                jumpToBottomViewVisibilityManager.maybeShowJumpToBottomViewVisibilityWithDelay()
            }
        }.apply {
            // For local rooms, pin the view's content to the top edge (the layout is reversed)
            stackFromEnd = isLocalRoom()
        }
        val stateRestorer = LayoutManagerStateRestorer(layoutManager).register()
        scrollOnNewMessageCallback = ScrollOnNewMessageCallback(
                views.timelineRecyclerView,
                layoutManager,
                timelineEventController,
                isTimelineLive = { timelineViewModel.timeline?.isLive == true },
                isJumping = { ::scrollOnHighlightedEventCallback.isInitialized && scrollOnHighlightedEventCallback.isSettling() },
                onScrollToLatest = { scrollOnHighlightedEventCallback.cancel() },
        )
        scrollOnHighlightedEventCallback = ScrollOnHighlightedEventCallback(
                views.timelineRecyclerView,
                layoutManager,
                timelineEventController,
                onLanded = { eventId, exact ->
                    replyJumpStack.onLanded(eventId, exact)
                    jumpToBottomViewVisibilityManager.maybeShowJumpToBottomViewVisibilityWithDelay()
                    timelineViewModel.onJumpToEventLanded(eventId, DiagnosticContext.current())
                },
        )
        views.timelineRecyclerView.layoutManager = layoutManager
        views.timelineRecyclerView.itemAnimator = null
        views.timelineRecyclerView.setHasFixedSize(true)
        // Message binds cost 5-40ms each; keep more offscreen holders bound so direction changes and
        // small scrolls rebind less on the main thread.
        views.timelineRecyclerView.setItemViewCacheSize(12)
        // Profiling a fling showed the biggest main-thread cost was holder churn: every message
        // layout+stub combo is its own view type, and the default pool keeps only 5 of each, so fast
        // scrolling destroyed and re-inflated message views continuously (and generated GC pressure).
        views.timelineRecyclerView.setRecycledViewPool(deepRecycledViewPool())
        // Time-to-first-models: how long after onViewCreated until Epoxy delivers the first
        // built model list. This is what the user sees as the "blank timeline" period on
        // room open / rotation.
        val firstModelsMarker = PerfTrace.mark("timeline.firstModels")
        var firstModelsReported = false
        modelBuildListener = OnModelBuildFinishedListener {
            if (!firstModelsReported) {
                firstModelsReported = true
                firstModelsMarker.end()
                RoomOpenTrace.stage("epoxy.firstBuildFinished")
            }
            traceFirstPaintedTimeline()
            it.dispatchTo(stateRestorer)
            it.dispatchTo(scrollOnNewMessageCallback)
            it.dispatchTo(scrollOnHighlightedEventCallback)
        }
        timelineEventController.addModelBuildListener(modelBuildListener)
        views.timelineRecyclerView.adapter = timelineEventController.adapter

        // Feed the timeline the live-edge hint driving its shown-window cap (position 0/1 can be the
        // typing/loading item, so "at bottom" tolerates one offset).
        views.timelineRecyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            private var wasAtLiveEdge = true
            private var lastFocusFirstVis = -1
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                // While a jump-to-event is settling the list is transiently tiny (it fits on screen, so
                // position 0 is "visible") — reporting live-edge then lets the window cap clip the jump
                // target back out. Ignore until the jump lands and the user actually scrolls.
                if (scrollOnHighlightedEventCallback.isSettling()) return
                val firstVis = layoutManager.findFirstVisibleItemPosition()
                // Position 0 can be a forward loading spinner deep in history (non-live timeline) —
                // reporting live-edge there lets the window cap slide the anchor under the reader.
                val atLiveEdge = firstVis <= 1 && timelineViewModel.timeline?.isLive != false
                if (atLiveEdge != wasAtLiveEdge) {
                    wasAtLiveEdge = atLiveEdge
                    timelineViewModel.timeline?.setViewAtLiveEdge(atLiveEdge)
                }
                if (firstVis != lastFocusFirstVis) {
                    lastFocusFirstVis = firstVis
                    timelineEventController.setBuildFocusEventId(
                            if (atLiveEdge) null else timelineEventController.getNewestVisibleEvent(firstVis)?.eventId
                    )
                }
            }
        })

        if (vectorPreferences.showFloatingDateHeader()) {
            floatingDateHeader = FloatingDateHeader(
                    views.floatingDateView,
                    layoutManager,
                    timelineEventController.adapter,
                    obstruction = views.jumpToReadMarkerView,
            ).also { views.timelineRecyclerView.addOnScrollListener(it) }
        }

        // The banner check reads scroll position but is otherwise only re-run on layout/unread changes
        views.timelineRecyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) updateJumpToReadMarkerViewVisibility()
            }
        })

        if (DebugLog.enabled) {
            views.timelineRecyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                private var draggedDy = 0

                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) draggedDy = 0
                    TimelineScrollDebug.log {
                        "scrollState=$newState userDy=$draggedDy ${TimelineScrollDebug.state(recyclerView, layoutManager)}"
                    }
                }

                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (recyclerView.scrollState != RecyclerView.SCROLL_STATE_IDLE) {
                        draggedDy += dy
                    } else if (dy != 0) {
                        TimelineScrollDebug.log { "idle scroll dy=$dy ${TimelineScrollDebug.state(recyclerView, layoutManager)}" }
                    }
                }
            })
            views.timelineRecyclerView.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (bottom - top != oldBottom - oldTop || top != oldTop) {
                    TimelineScrollDebug.log {
                        "rv bounds $oldTop..$oldBottom -> $top..$bottom (h ${oldBottom - oldTop}->${bottom - top}) " +
                                TimelineScrollDebug.state(v as RecyclerView, layoutManager)
                    }
                }
            }
        }

        // onScrolled fires ~once per frame during a fling, so a large gap between callbacks is a dropped frame.
        if (PerfTrace.isEnabled) {
            views.timelineRecyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                private var lastFrameMs = 0L
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_IDLE) lastFrameMs = 0L
                }

                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    val previous = lastFrameMs
                    lastFrameMs = now
                    if (previous != 0L) {
                        val gap = now - previous
                        if (gap >= SCROLL_JANK_FRAME_MS) {
                            PerfTrace.report("timeline.scroll.jankFrame", gap)
                        }
                    }
                }
            })
        }

        run {
            val swipeHandler = object : RoomMessageTouchHelperCallback.Handler {
                private fun eventIdOf(model: EpoxyModel<*>): String? =
                        (model as? AbsMessageItem)?.attributes?.informationData?.eventId
                                ?: (model as? ItemWithEvents)?.getEventIds()?.firstOrNull()

                private fun timelineEventOf(model: EpoxyModel<*>): TimelineEvent? {
                    val eventId = eventIdOf(model) ?: return null
                    return timelineViewModel.timeline?.getSnapshot()?.firstOrNull { it.eventId == eventId }
                }

                override fun performAction(model: EpoxyModel<*>, action: MessageSwipeAction) {
                    if (action !in availableActions(model, setOf(action))) return
                    val event = timelineEventOf(model) ?: return
                    val eventId = event.eventId
                    when (action) {
                        MessageSwipeAction.NONE -> Unit
                        MessageSwipeAction.REPLY -> handleActions(EventSharedAction.Reply(eventId))
                        MessageSwipeAction.SELECT -> toggleSelection(eventId)
                        MessageSwipeAction.COPY -> {
                            val shown = shownContentOf(event)
                            val content = shown.getVectorLastMessageContent() ?: return
                            viewLifecycleOwner.lifecycleScope.launch {
                                val body = messageActionEligibility.copyBody(shown, content, mentionsAsIds = true)
                                handleActions(EventSharedAction.Copy(body))
                            }
                        }
                        MessageSwipeAction.REACT -> handleActions(EventSharedAction.AddReaction(eventId))
                        MessageSwipeAction.TRANSLATE -> {
                            val shown = shownContentOf(event)
                            viewLifecycleOwner.lifecycleScope.launch {
                                messageActionEligibility.translationAction(shown)?.let { handleActions(it) }
                            }
                        }
                        MessageSwipeAction.REPLY_IN_THREAD -> handleActions(EventSharedAction.ReplyInThread(eventId, startsThread = !event.isRootThread()))
                        MessageSwipeAction.SHARE -> {
                            shownContentOf(event).getVectorLastMessageContent()?.let { handleActions(EventSharedAction.Share(eventId, it)) }
                        }
                        MessageSwipeAction.EDIT -> handleActions(EventSharedAction.Edit(eventId, event.root.getClearType()))
                        MessageSwipeAction.PERMALINK -> handleActions(EventSharedAction.CopyPermalink(eventId))
                        MessageSwipeAction.PIN -> handleActions(messageActionEligibility.pinAction(timelineArgs.roomId, eventId))
                        MessageSwipeAction.REDACT -> handleActions(redactAction(eventId, event))
                        MessageSwipeAction.FORWARD -> {
                            val shown = shownContentOf(event)
                            handleActions(EventSharedAction.Forward(eventId, shown.root.getClearType(), messageActionEligibility.forwardPayload(shown)))
                        }
                    }
                }

                override fun availableActions(model: EpoxyModel<*>, candidates: Set<MessageSwipeAction>): Set<MessageSwipeAction> {
                    if (timelineViewModel.selection.isActive) return emptySet()
                    val event = timelineEventOf(model) ?: return emptySet()
                    val permissions by lazy { messageActionEligibility.roomPermissions(timelineArgs.roomId) }
                    val writable = !withState(timelineViewModel) { it.isReadOnlyTimeline() }
                    val shown by lazy { shownContentOf(event) }
                    return candidates.filterTo(mutableSetOf()) { action ->
                        when {
                            action == MessageSwipeAction.NONE -> false
                            action == MessageSwipeAction.SELECT -> selectableEventIdOf(model) != null
                            event.root.sendState != SendState.SYNCED -> false
                            else -> when (action) {
                                MessageSwipeAction.NONE, MessageSwipeAction.SELECT -> false
                                MessageSwipeAction.PERMALINK -> true
                                MessageSwipeAction.COPY -> messageActionEligibility.canCopy(shown)
                                MessageSwipeAction.REACT -> writable && permissions.canReact
                                MessageSwipeAction.TRANSLATE -> messageActionEligibility.canTranslate(shown)
                                MessageSwipeAction.REPLY_IN_THREAD -> messageActionEligibility.canReplyInThread(
                                        event, event.getVectorLastMessageContent(), writable && permissions.canSendMessage, isThreadTimeLine(),
                                )
                                MessageSwipeAction.SHARE -> {
                                    val content = shown.getVectorLastMessageContent()
                                    messageActionEligibility.canShare(content?.msgType) && !messageActionEligibility.isFailedMedia(content)
                                }
                                MessageSwipeAction.FORWARD -> messageActionEligibility.canForward(shown)
                                MessageSwipeAction.REPLY -> writable && messageActionEligibility.canReply(
                                        event, event.getVectorLastMessageContent(), permissions,
                                )
                                MessageSwipeAction.EDIT -> writable && !event.root.isRedacted() &&
                                        event.canBeEditedBy(session.myUserId, permissions.canSendMessage)
                                MessageSwipeAction.REDACT -> writable && !event.root.isRedacted() && messageActionEligibility.canRedact(event, permissions)
                                MessageSwipeAction.PIN -> writable && permissions.canPinUnpin && messageActionEligibility.canPin(event)
                            }
                        }
                    }
                }

                // Its hold timer would otherwise fire mid-swipe and read the swipe as a hold.
                override fun onSwipeStarted() {
                    selectionTouchListener?.cancelGesture()
                }
            }
            val swipeCallback = RoomMessageTouchHelperCallback(
                    requireContext(), swipeHandler, clock, { vectorPreferences.messageSwipeBindings(timelineArgs.roomId) }
            )
            swipeCallback.attachToRecyclerView(views.timelineRecyclerView)
        }
        views.timelineRecyclerView.addGlidePreloader(
                epoxyController = timelineEventController,
                requestManager = GlideApp.with(this),
                preloader = glidePreloader { requestManager, epoxyModel: MessageImageVideoItem, _ ->
                    imageContentRenderer.createGlideRequest(
                            epoxyModel.mediaData,
                            ImageContentRenderer.Mode.THUMBNAIL,
                            requestManager as GlideRequests
                    )
                })
    }

    private fun updateJumpToReadMarkerViewVisibility() {
        if (isThreadTimeLine()) return
        viewLifecycleOwner.lifecycleScope.launch {
            withResumed {
                viewLifecycleOwner.lifecycleScope.launch {
                    val state = timelineViewModel.awaitState()
                    val showJumpToUnreadBanner = when (state.unreadState) {
                        UnreadState.Unknown,
                        UnreadState.HasNoUnread -> false
                        is UnreadState.ReadMarkerNotLoaded -> true
                        is UnreadState.HasUnread -> {
                            if (state.canShowJumpToReadMarker) {
                                val lastVisibleItem = layoutManager.findLastCompletelyVisibleItemPosition()
                                val positionOfReadMarker = withContext(Dispatchers.Default) {
                                    timelineEventController.getPositionOfReadMarker()
                                }
                                if (positionOfReadMarker == null) {
                                    false
                                } else {
                                    positionOfReadMarker > lastVisibleItem
                                }
                            } else {
                                false
                            }
                        }
                    }
                    val atLiveEdge = layoutManager.findFirstVisibleItemPosition() <= 1 && timelineViewModel.timeline?.isLive != false
                    val hideJumpToUnread = vectorPreferences.autoDismissJumpToUnread()
                    if (showJumpToUnreadBanner && atLiveEdge && hideJumpToUnread) {
                        timelineViewModel.handle(RoomDetailAction.MarkAllAsRead)
                    }
                    views.jumpToReadMarkerView.isVisible = showJumpToUnreadBanner && !hideJumpToUnread
                }
            }
        }
    }

    override fun invalidate() = withState(timelineViewModel, messageComposerViewModel) { mainState, messageComposerState ->
        // Rebuilding the action bar discards the thread action view during media transitions.
        views.roomToolbar.menu.takeIf { it.findItem(R.id.menu_timeline_thread_list) != null }?.let(::handlePrepareMenu)
        if (timelineHasContent != mainState.timelineHasContent) {
            timelineHasContent = mainState.timelineHasContent
            if (::jumpToBottomViewVisibilityManager.isInitialized) {
                jumpToBottomViewVisibilityManager.maybeShowJumpToBottomViewVisibility()
            }
        }
        if (mainState.asyncRoomSummary is Fail) {
            handleRoomSummaryFailure(mainState.asyncRoomSummary)
            return@withState
        }
        val summary = mainState.asyncRoomSummary()
        renderToolbar(summary, mainState.isRoomPreview)
        views.typingIndicatorView.showTypingUsers(summary?.typingUsers.orEmpty(), avatarRenderer, summary?.roomId)
        renderPinnedMessagesBanner(mainState)
        renderUserIdentityWarning(mainState.userIdentityChangePrompt)
        views.massRedactionBanner.render(mainState.bulkActionProgress)
        val showFailedSending = when (mainState.failedSendingFromTimeline) {
            null -> false
            true -> mainState.failedSendingText != null
            false -> mainState.hasFailedSending
        }
        if (showFailedSending) {
            lazyLoadedViews.failedMessagesWarningView(inflateIfNeeded = true, createFailedMessagesWarningCallback())?.apply {
                render(mainState.failedSendingText)
                isVisible = true
            }
        } else {
            lazyLoadedViews.failedMessagesWarningView(inflateIfNeeded = false)?.isVisible = false
        }
        val inviter = mainState.asyncInviter()
        val isRemovedRoom = summary?.isRemovedFromRoom == true &&
                (summary.membership == Membership.LEAVE || summary.membership == Membership.BAN)
        val isInvitePreview = summary?.membership == Membership.INVITE && inviter != null && mainState.timelineHasContent
        views.roomPreviewJoinBar.isVisible = (mainState.isRoomPreview && summary?.membership == Membership.NONE) || isRemovedRoom || isInvitePreview
        if (summary?.membership == Membership.JOIN) {
            views.jumpToBottomView.count = summary.notificationCount
            views.jumpToBottomView.drawBadge = summary.hasUnreadMessages
            timelineEventController.update(mainState)
            lazyLoadedViews.inviteView(false)?.isVisible = false

            renderComposerVisibility(messageComposerState.isComposerVisible)
            when (messageComposerState.canSendMessage) {
                CanSendStatus.Allowed -> {
                    NotificationAreaView.State.Hidden
                }
                CanSendStatus.NoPermission -> {
                    NotificationAreaView.State.NoPermissionToPost
                }
                is CanSendStatus.UnSupportedE2eAlgorithm -> {
                    NotificationAreaView.State.UnsupportedAlgorithm(mainState.isAllowedToSetupEncryption)
                }
            }.let {
                views.notificationAreaView.render(it)
            }
            renderTombstoneBanner(mainState.tombstoneEvent)
        } else if (mainState.isRoomPreview && summary?.membership == Membership.NONE) {
            timelineEventController.update(mainState)
            lazyLoadedViews.inviteView(false)?.isVisible = false
            views.hideComposerViews()
            view?.hideKeyboard()
            views.notificationAreaView.render(NotificationAreaView.State.Hidden)
            views.roomPreviewJoinPrompt.text =
                    getString(CommonStrings.room_preview_peek_join_prompt, summary.displayName).prepareForDisplay()
            views.roomPreviewDeclineButton.isVisible = false
            views.roomPreviewJoinButton.isVisible = true
            views.roomPreviewJoinButton.button.text = getString(CommonStrings.action_join)
            views.roomPreviewJoinButton.render(
                    when (mainState.changeMembershipState) {
                        is ChangeMembershipState.Joining -> ButtonStateView.State.Loading
                        is ChangeMembershipState.FailedJoining -> ButtonStateView.State.Error
                        else -> ButtonStateView.State.Button
                    }
            )
        } else if (summary != null && isInvitePreview && inviter != null) {
            // Previewable invite (world-readable history was seeded, or the room's history is
            // cached from before a kick/ban): frozen timeline + accept/decline bar instead of the
            // full-screen invite view.
            timelineEventController.update(mainState)
            lazyLoadedViews.inviteView(false)?.isVisible = false
            views.hideComposerViews()
            view?.hideKeyboard()
            views.notificationAreaView.render(NotificationAreaView.State.Hidden)
            views.roomPreviewJoinPrompt.text =
                    getString(CommonStrings.invited_by, inviter.displayName ?: inviter.userId).prepareForDisplay()
            views.roomPreviewDeclineButton.isVisible = true
            views.roomPreviewDeclineButton.render(
                    when (mainState.changeMembershipState) {
                        is ChangeMembershipState.Leaving -> ButtonStateView.State.Loading
                        is ChangeMembershipState.FailedLeaving -> ButtonStateView.State.Error
                        else -> ButtonStateView.State.Button
                    }
            )
            views.roomPreviewJoinButton.isVisible = true
            views.roomPreviewJoinButton.button.text = getString(CommonStrings.action_accept)
            views.roomPreviewJoinButton.render(
                    when (mainState.changeMembershipState) {
                        is ChangeMembershipState.Joining -> ButtonStateView.State.Loading
                        is ChangeMembershipState.FailedJoining -> ButtonStateView.State.Error
                        else -> ButtonStateView.State.Button
                    }
            )
        } else if (summary != null && isRemovedRoom) {
            timelineEventController.update(mainState)
            lazyLoadedViews.inviteView(false)?.isVisible = false
            views.hideComposerViews()
            view?.hideKeyboard()
            views.notificationAreaView.render(NotificationAreaView.State.Hidden)
            val kicked = summary.membership == Membership.LEAVE
            val by = mainState.removedFromRoomBy
            val prompt = buildString {
                append(
                        when {
                            kicked && mainState.removalCauseUnknown -> getString(CommonStrings.room_removed_unknown, summary.displayName)
                            kicked && by != null -> getString(CommonStrings.has_been_kicked, summary.displayName, by)
                            kicked -> getString(CommonStrings.room_removed_kicked_generic, summary.displayName)
                            by != null -> getString(CommonStrings.has_been_banned, summary.displayName, by)
                            else -> getString(CommonStrings.room_removed_banned_generic, summary.displayName)
                        }
                )
                mainState.removedFromRoomReason?.let {
                    append("\n").append(getString(CommonStrings.room_removed_reason, it).clampForMaxLines(REMOVED_REASON_MAX_LINES))
                }
            }
            views.roomPreviewJoinPrompt.text = prompt.prepareForDisplay()
            views.roomPreviewDeclineButton.isVisible = false
            // Rejoining is only meaningful after a kick; a ban would just be refused.
            views.roomPreviewJoinButton.isVisible = kicked
            if (kicked) {
                views.roomPreviewJoinButton.button.text = getString(CommonStrings.room_removed_rejoin)
                views.roomPreviewJoinButton.render(
                        when (mainState.changeMembershipState) {
                            is ChangeMembershipState.Joining -> ButtonStateView.State.Loading
                            is ChangeMembershipState.FailedJoining -> ButtonStateView.State.Error
                            else -> ButtonStateView.State.Button
                        }
                )
            }
        } else if (summary?.membership == Membership.INVITE && inviter != null) {
            views.hideComposerViews()
            lazyLoadedViews.inviteView(true)?.apply {
                callback = this@TimelineFragment
                isVisible = true
                render(inviter, VectorInviteView.Mode.LARGE, mainState.changeMembershipState)
                setOnClickListener(null)
            }
            Unit
        } else if (mainState.asyncInviter.complete) {
            vectorBaseActivity.finish()
        }
        tintNavigationBar()
        updateLiveLocationIndicator(mainState.isSharingLiveLocation)
    }

    private fun handleRoomSummaryFailure(asyncRoomSummary: Fail<RoomSummary>) {
        views.roomNotFound.isVisible = true
        tintNavigationBar()
        views.roomNotFoundText.text = when (asyncRoomSummary.error) {
            is RoomNotFound -> {
                getString(
                        CommonStrings.timeline_error_room_not_found,
                        if (vectorPreferences.developerMode()) {
                            "\nDeveloper info: $timelineArgs"
                        } else {
                            ""
                        }
                )
            }
            else -> errorFormatter.toHumanReadable(asyncRoomSummary.error)
        }
    }

    private fun updateLiveLocationIndicator(isSharingLiveLocation: Boolean) {
        views.liveLocationStatusIndicator.isVisible = isSharingLiveLocation
    }

    private fun FragmentTimelineBinding.hideComposerViews() {
        composerContainer.isVisible = false
        // CoordinatorLayout skips a GONE child's onLayoutChild, so the composer's behavior never clears the
        // bottom inset it reserved on the content view. Drop it so a composer-less screen (invite / read-only
        // room) fills the full height instead of leaving an empty band where the composer would sit.
        rootConstraintLayout.updateLayoutParams<CoordinatorLayout.LayoutParams> { bottomMargin = 0 }
    }

    private fun renderToolbar(roomSummary: RoomSummary?, isRoomPreview: Boolean) {
        when {
            isLocalRoom() -> {
                views.includeRoomToolbar.roomToolbarContentView.isVisible = false
                views.includeThreadToolbar.roomToolbarThreadConstraintLayout.isVisible = false
                setupToolbar(views.roomToolbar)
                        .setTitle(CommonStrings.room_member_open_or_create_dm)
                        .allowBack(useCross = true)
            }
            isThreadTimeLine() -> {
                views.includeRoomToolbar.roomToolbarContentView.isVisible = false
                views.includeThreadToolbar.roomToolbarThreadConstraintLayout.isVisible = true
                timelineArgs.threadTimelineArgs?.let {
                    val matrixItem = MatrixItem.RoomItem(it.roomId, it.displayName, it.avatarUrl)
                    avatarRenderer.render(matrixItem, views.includeThreadToolbar.roomToolbarThreadImageView)
                    views.includeThreadToolbar.roomToolbarThreadShieldImageView.renderRoomShield(
                            it.roomEncryptionTrustLevel,
                            isPgp = pgpKeyStore.isEnabled && pgpKeyStore.isRoomPgpEnabled(it.roomId),
                    )
                    views.includeThreadToolbar.roomToolbarThreadSubtitleTextView.text = it.displayName?.prepareForDisplay()
                }
                views.includeThreadToolbar.roomToolbarThreadTitleTextView.text = resources.getText(CommonStrings.thread_timeline_title)
            }
            else -> {
                views.includeRoomToolbar.roomToolbarContentView.isVisible = true
                views.includeThreadToolbar.roomToolbarThreadConstraintLayout.isVisible = false
                if (roomSummary == null) {
                    views.includeRoomToolbar.roomToolbarContentView.isClickable = false
                } else {
                    // Previews and frozen removed rooms open the (read-only) room profile from here too.
                    views.includeRoomToolbar.roomToolbarContentView.isClickable =
                            roomSummary.membership == Membership.JOIN || isRoomPreview || roomSummary.isRemovedFromRoom
                    views.includeRoomToolbar.roomToolbarTitleView.text = roomSummary.displayName.prepareForDisplay()
                    val toolbarMatrixItem = avatarRenderer.displayedItem(roomSummary).let {
                        if (roomSummary.membership == Membership.INVITE && vectorPreferences.hideInviteAvatars()) it.updateAvatar(null) else it
                    }
                    avatarRenderer.render(
                            toolbarMatrixItem,
                            views.includeRoomToolbar.roomToolbarAvatarImageView,
                            decodeSize = im.vector.lib.ui.styles.R.dimen.room_avatar_decode_size,
                    )
                    renderRoomAvatarBadges(
                            vectorPreferences.roomBadgeConfig(),
                            roomSummary.badgeTrustLevel(),
                            isPgp = pgpKeyStore.isEnabled && !roomSummary.isEncrypted && pgpKeyStore.isRoomPgpEnabled(roomSummary.roomId),
                            isPublic = roomSummary.isPublic,
                            isDirect = roomSummary.isDirect,
                            avatarShield = views.includeRoomToolbar.roomToolbarAvatarShield,
                            publicBadge = views.includeRoomToolbar.roomToolbarPublicImageView,
                            avatarView = views.includeRoomToolbar.roomToolbarAvatarImageView,
                            avatarShape = avatarRenderer.shapeFor(toolbarMatrixItem),
                    )
                    views.includeRoomToolbar.roomToolbarPublicImageView.applyThemeShapeColorCompat(android.R.attr.colorBackground)
                }
            }
        }
    }

    private fun displayE2eError(event: RoomDetailViewEvents.ShowE2EErrorMessage) {
        MaterialAlertDialogBuilder(requireActivity())
                .setMessage(listOfNotNull(event.message, event.technicalDetails).joinToString("\n\n"))
                .setPositiveButton(CommonStrings.ok, null)
                .show()
    }

    private fun promptConfirmationToRedactEvent(action: EventSharedAction.Redact) {
        ConfirmationDialogBuilder
                .show(
                        activity = requireActivity(),
                        askForReason = action.askForReason,
                        confirmationRes = action.dialogDescriptionRes,
                        positiveRes = CommonStrings.action_redact,
                        reasonHintRes = CommonStrings.redact_event_dialog_reason_hint,
                        titleRes = action.dialogTitleRes
                ) { reason ->
                    timelineViewModel.handle(RoomDetailAction.RedactAction(action.eventId, reason))
                }
    }

    private fun displayRoomDetailActionFailure(result: RoomDetailViewEvents.ActionFailure) {
        @StringRes val titleResId = when (result.action) {
            else -> CommonStrings.dialog_title_error
        }
        MaterialAlertDialogBuilder(requireActivity())
                .setTitle(titleResId)
                .setMessage(errorFormatter.toHumanReadable(result.throwable))
                .setPositiveButton(CommonStrings.ok, null)
                .show()
    }

    private fun displayRoomDetailActionSuccess(result: RoomDetailViewEvents.ActionSuccess) {
        when (val data = result.action) {
            is RoomDetailAction.RequestVerification -> {
                Timber.v("## SAS RequestVerification action $data")
                UserVerificationBottomSheet.verifyUser(
                        timelineArgs.roomId,
                        data.userId
                ).show(parentFragmentManager, "REQ")
            }
            is RoomDetailAction.AcceptVerificationRequest -> {
                Timber.v("## SAS AcceptVerificationRequest action $data")
                UserVerificationBottomSheet.verifyUser(
                        data.otherUserId,
                        data.transactionId
                ).show(parentFragmentManager, "REQ")
            }
            is RoomDetailAction.ResumeVerification -> {
                val otherUserId = data.otherUserId ?: return
                UserVerificationBottomSheet.verifyUser(
//                        roomId = timelineArgs.roomId,
                        otherUserId = otherUserId,
                        transactionId = data.transactionId,
                ).show(parentFragmentManager, "REQ")
            }
            else -> Unit
        }
    }

    // TimelineEventController.Callback ************************************************************
    override fun onUrlClicked(url: String, title: String): Boolean {
        viewLifecycleOwner.lifecycleScope.launch {
            val hostActivity = activity ?: return@launch
            val isManaged = permalinkHandler
                    .launch(hostActivity, url, object : NavigationInterceptor {
                        override fun navToRoom(roomId: String?, eventId: String?, deepLink: Uri?, rootThreadEventId: String?): Boolean {
                            // Same room?
                            if (roomId != timelineArgs.roomId) return false
                            // Navigation to same room
                            if (!isThreadTimeLine()) {
                                if (rootThreadEventId != null && userPreferencesProvider.areThreadMessagesEnabled()) {
                                    // Thread link, so PermalinkHandler will handle the navigation
                                    return false
                                }
                                return if (eventId == null) {
                                    showSnackWithMessage(getString(CommonStrings.navigate_to_room_when_already_in_the_room))
                                    true
                                } else {
                                    // Highlight and scroll to this event; remember the linking message so
                                    // the jump-to-bottom FAB can return to it (like the reply-header jump).
                                    captureReplyJumpSource(LinkClickSourceHolder.consume(), eventId)
                                    timelineViewModel.handle(RoomDetailAction.NavigateToEvent(eventId, true))
                                    true
                                }
                            } else {
                                return if (rootThreadEventId == getRootThreadEventId() && eventId == null) {
                                    showSnackWithMessage(getString(CommonStrings.navigate_to_thread_when_already_in_the_thread))
                                    true
                                } else if (rootThreadEventId == getRootThreadEventId() && eventId != null) {
                                    // we are in the same thread
                                    captureReplyJumpSource(LinkClickSourceHolder.consume(), eventId)
                                    timelineViewModel.handle(RoomDetailAction.NavigateToEvent(eventId, true))
                                    true
                                } else {
                                    false
                                }
                            }
                        }

                        override fun navToMemberProfile(userId: String, deepLink: Uri): Boolean {
                            openRoomMemberProfile(userId)
                            return true
                        }
                    })
            if (!isActive || !isAdded) return@launch
            if (!isManaged) {
                // A matrix.to / permalink that we recognise but couldn't resolve (e.g. offline). Opening it in a
                // browser doesn't help joining, so surface the error with a retry instead.
                if (isSupportedPermalink(url)) {
                    displayPermalinkRetryDialog(url, title)
                } else {
                    openExternalLinkWithConfirmation(requireActivity(), url, title)
                }
            }
        }
        // In fact it is always managed
        return true
    }

    private fun isSupportedPermalink(url: String): Boolean {
        val supportedHosts = resources.getStringArray(im.vector.app.config.R.array.permalink_supported_hosts)
        return session.permalinkService().isPermalinkSupported(supportedHosts, url)
    }

    private fun displayPermalinkRetryDialog(url: String, title: String) {
        MaterialAlertDialogBuilder(requireActivity())
                .setTitle(CommonStrings.dialog_title_error)
                .setMessage(CommonStrings.permalink_open_failed)
                .setPositiveButton(CommonStrings.global_retry) { _, _ ->
                    if (isAdded && view != null) onUrlClicked(url, title)
                }
                .setNegativeButton(CommonStrings.action_cancel, null)
                .show()
    }

    override fun onUrlLongClicked(url: String): Boolean {
        if (url != getString(CommonStrings.edited_suffix) && url.isTappableLink()) {
            // Copy the url to the clipboard
            copyToClipboard(requireContext(), url, true, CommonStrings.link_copied_to_clipboard)
        }
        return true
    }

    override fun onEventVisible(event: TimelineEvent) {
        timelineViewModel.handle(RoomDetailAction.TimelineEventTurnsVisible(event))
    }

    override fun onEventInvisible(event: TimelineEvent) {
        timelineViewModel.handle(RoomDetailAction.TimelineEventTurnsInvisible(event))
    }

    override fun onEncryptedMessageClicked(informationData: MessageInformationData, view: View) {
        vectorBaseActivity.notImplemented("encrypted message click")
    }

    private var openingAfterKeyboardDismissal = false
    private var pendingOpenAfterKeyboardDismissal: (() -> Unit)? = null
    private var pendingKeyboardRestore = false

    fun isKeyboardVisible(): Boolean {
        keyboardStateUtils.onGlobalLayout()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ViewCompat.getRootWindowInsets(requireView())?.isVisible(WindowInsetsCompat.Type.ime())
                    ?: keyboardStateUtils.isKeyboardShowing
        } else keyboardStateUtils.isKeyboardShowing
    }

    /** Slides the keyboard away before [open] covers the room, and brings it back once the room is on top again. */
    fun openAfterKeyboardDismissal(restoreKeyboardOnReturn: Boolean = false, open: () -> Unit) {
        if (openingAfterKeyboardDismissal) {
            pendingOpenAfterKeyboardDismissal = open
            pendingKeyboardRestore = pendingKeyboardRestore || restoreKeyboardOnReturn
            return
        }
        openingAfterKeyboardDismissal = true
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val keyboardWasVisible = restoreKeyboardOnReturn || isKeyboardVisible()
                if (keyboardWasVisible && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    withTimeoutOrNull(1000L) { requireActivity().window.hideImeQuickly(requireView()) }
                }
                val composer = childFragmentManager.findFragmentById(R.id.composerContainer) as? MessageComposerFragment
                composer?.dismissKeyboard()
                this@TimelineFragment.view?.hideKeyboard()
                // Let IME resizing finish before another window covers the room.
                withTimeoutOrNull(1000L) {
                    while (isKeyboardVisible() || vectorBaseActivity.isImeAnimating) delay(16L)
                }
                // One frame for the post-IME relayout.
                delay(16L)
                if (keyboardWasVisible || pendingKeyboardRestore) composer?.restoreKeyboardOnReturn()
                (pendingOpenAfterKeyboardDismissal ?: open)()
            } finally {
                pendingOpenAfterKeyboardDismissal = null
                pendingKeyboardRestore = false
                openingAfterKeyboardDismissal = false
            }
        }
    }

    override fun onImageMessageClicked(
            messageImageContent: MessageImageInfoContent,
            mediaData: ImageContentRenderer.Data,
            view: View,
            inMemory: List<AttachmentData>
    ) {
        openAfterKeyboardDismissal {
            navigator.openMediaViewer(
                    activity = requireActivity(),
                    roomId = timelineArgs.roomId,
                    mediaData = mediaData,
                    view = view,
                    inMemory = inMemory,
                    roomMedia = timelineViewModel.roomAttachmentEvents,
            ) { pairs ->
                pairs.add(Pair(views.roomToolbar, ViewCompat.getTransitionName(views.roomToolbar) ?: ""))
                pairs.add(Pair(views.composerContainer, ViewCompat.getTransitionName(views.composerContainer) ?: ""))
            }
        }
    }

    override fun onVideoMessageClicked(
            messageVideoContent: MessageVideoContent,
            mediaData: VideoContentRenderer.Data,
            view: View,
            inMemory: List<AttachmentData>
    ) {
        val tappedAt = SystemClock.elapsedRealtime()
        DebugLog.i { "VIDEODBG stage=tap" }
        openAfterKeyboardDismissal {
            DebugLog.i { "VIDEODBG stage=launch elapsedMs=${SystemClock.elapsedRealtime() - tappedAt}" }
            navigator.openMediaViewer(
                    activity = requireActivity(),
                    roomId = timelineArgs.roomId,
                    mediaData = mediaData,
                    view = view,
                    inMemory = inMemory,
                    roomMedia = timelineViewModel.roomAttachmentEvents,
                    morphFromView = mediaData.hasPoster,
            ) { pairs ->
                pairs.add(Pair(views.roomToolbar, ViewCompat.getTransitionName(views.roomToolbar) ?: ""))
                pairs.add(Pair(views.composerContainer, ViewCompat.getTransitionName(views.composerContainer) ?: ""))
            }
        }
    }

    override fun onLoadMore(direction: Timeline.Direction) {
        timelineViewModel.handle(RoomDetailAction.LoadMoreTimelineEvents(direction))
    }

    override fun onAddMoreReaction(event: TimelineEvent) {
        openEmojiReactionPicker(event.eventId)
    }

    override fun onEventCellClicked(informationData: MessageInformationData, messageContent: Any?, view: View) {
        when (messageContent) {
            is MessageVerificationRequestContent -> {
                timelineViewModel.handle(RoomDetailAction.ResumeVerification(informationData.eventId, null))
            }
            is MessageWithAttachmentContent -> {
                val action = RoomDetailAction.DownloadOrOpen(informationData.eventId, informationData.senderId, messageContent)
                timelineViewModel.handle(action)
            }
            is EncryptedEventContent -> {
                timelineViewModel.handle(RoomDetailAction.TapOnFailedToDecrypt(informationData.eventId))
            }
            is MessageLocationContent -> {
                handleShowLocationPreview(messageContent, informationData.senderId)
            }
            is MessageBeaconInfoContent -> {
                navigateToLiveLocationMap()
            }
            else -> {
                Timber.d("No click action defined for this message content")
            }
        }
    }

    override fun onEventDoubleTapped(informationData: MessageInformationData) {
        val event = timelineEventController.findEventInSnapshot(informationData.eventId)
                ?: session.getRoom(timelineArgs.roomId)?.getTimelineEvent(informationData.eventId)
                ?: return
        val action = event.jumpToRelationAction(vectorPreferences.developerMode(), isThreadTimeLine()) ?: return
        handleActions(action)
    }

    override fun onEventLongClicked(informationData: MessageInformationData, messageContent: Any?, view: View): Boolean {
        // While selecting, the selection touch listener owns every gesture.
        if (timelineViewModel.selection.isActive) return true
        val roomId = timelineArgs.roomId
        this.view?.hideKeyboard()

        showMessageActions(MessageActionsBottomSheet.newInstance(roomId, informationData, isThreadTimeLine(), canSelect = true))

        return true
    }

    override fun onGalleryItemLongClicked(informationData: MessageInformationData, itemIndex: Int): Boolean {
        if (timelineViewModel.selection.isActive) return true
        this.view?.hideKeyboard()
        showMessageActions(
                MessageActionsBottomSheet.newInstance(timelineArgs.roomId, informationData, isThreadTimeLine(), galleryItemIndex = itemIndex)
        )
        return true
    }

    override fun onPollOptionLongClicked(pollStartEventId: String, optionId: String, optionAnswer: String): Boolean {
        pollVotersFactory.show(this, timelineArgs.roomId, pollStartEventId, optionId, optionAnswer)
        return true
    }

    /**
     * A timeline still streaming rows in spends the frames the opening sheet needs, which then draws
     * before the dim behind it lands and reads as the tint flickering off. Nothing under a modal sheet
     * has to stay live, so hold the pipeline until it is dismissed.
     */
    private fun showMessageActions(sheet: MessageActionsBottomSheet) {
        setTimelineHeldForModal(true)
        sheet.resultListener = object : VectorBaseBottomSheetDialogFragment.ResultListener {
            override fun onBottomSheetResult(resultCode: Int, data: Any?) {
                setTimelineHeldForModal(false)
            }
        }
        sheet.show(requireActivity().supportFragmentManager, MESSAGE_ACTIONS_TAG)
    }

    private fun setTimelineHeldForModal(held: Boolean) {
        if (timelineHeldForModal == held) return
        Timber.i("SYNCDBG ui room ${timelineArgs.roomId} timeline ${if (held) "held" else "released"} for a modal sheet")
        timelineHeldForModal = held
        timelineEventController.setPaused(held)
        timelineViewModel.timeline?.setPaused(held)
        // The sheet outlives this view when a rotation recreates the fragment underneath it.
        val recycler = view?.let { views.timelineRecyclerView } ?: return
        if (!recycler.isComputingLayout) recycler.suppressLayout(held)
    }

    override fun onThreadSummaryClicked(eventId: String, isRootThreadEvent: Boolean): Boolean {
        return if (vectorPreferences.areThreadMessagesEnabled() && isRootThreadEvent && !isThreadTimeLine()) {
            navigateToThreadTimeline(eventId)
            true
        } else {
            false
        }
    }

    override fun onAvatarClicked(informationData: MessageInformationData) {
        // roomDetailViewModel.handle(RoomDetailAction.RequestVerification(informationData.userId))
        openRoomMemberProfile(informationData.senderId)
    }

    private fun openRoomMemberProfile(userId: String) {
        navigator.openRoomMemberProfile(userId = userId, roomId = timelineArgs.roomId, context = requireActivity())
    }

    // Double taps in the view-source dialog.
    override fun onJsonValueDoubleTapped(kind: JSonViewerValueKind, value: String) {
        val permalink = when (kind) {
            JSonViewerValueKind.EVENT_ID -> session.permalinkService().createPermalink(timelineArgs.roomId, value, forceMatrixTo = true)
            JSonViewerValueKind.ROOM_ID -> session.permalinkService().createRoomPermalink(value, forceMatrixTo = true)
                    .takeIf { value != timelineArgs.roomId }
            JSonViewerValueKind.USER_ID -> {
                openRoomMemberProfile(value)
                return
            }
            JSonViewerValueKind.MXC_URL -> {
                viewMxcUrl(value)
                return
            }
            JSonViewerValueKind.TIMESTAMP -> return
        } ?: return
        (childFragmentManager.findFragmentByTag(JSON_VIEWER_TAG) as? JSonViewerDialog)?.dismiss()
        onUrlClicked(permalink, permalink)
    }

    private fun viewMxcUrl(mxcUrl: String) {
        showLoadingDialog()
        viewLifecycleOwner.lifecycleScope.launch {
            val media = try {
                mxcMediaOpener.download(mxcUrl)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Throwable) {
                dismissLoadingDialog()
                showFailure(failure)
                return@launch
            }
            dismissLoadingDialog()
            mxcMediaOpener.open(requireActivity(), timelineArgs.roomId, media, views.root)
        }
    }

    override fun onMemberNameClicked(informationData: MessageInformationData) {
        messageComposerViewModel.handle(MessageComposerAction.InsertUserDisplayName(informationData.senderId))
    }

    override fun onClickOnReactionPill(informationData: MessageInformationData, reaction: String, on: Boolean) {
        if (!timelineViewModel.canSendReaction()) {
            reactionsSummaryFactory.clearPendingToggles()
            timelineEventController.invalidateAllCache()
            return
        }
        reactionsSummaryFactory.onReactionToggled(informationData.eventId, reaction, on)
        if (on) {
            timelineViewModel.handle(RoomDetailAction.SendReaction(informationData.eventId, reaction))
        } else {
            timelineViewModel.handle(RoomDetailAction.UndoReaction(informationData.eventId, reaction))
        }
    }

    override fun onLongClickOnReactionPill(informationData: MessageInformationData, reaction: String) {
        ViewReactionsBottomSheet.newInstance(timelineArgs.roomId, informationData)
                .show(requireActivity().supportFragmentManager, "DISPLAY_REACTIONS")
    }

    override fun onEditedDecorationClicked(informationData: MessageInformationData) {
        ViewEditHistoryBottomSheet.newInstance(timelineArgs.roomId, informationData)
                .show(requireActivity().supportFragmentManager, "DISPLAY_EDITS")
    }

    override fun onTimelineItemAction(itemAction: RoomDetailAction) {
        timelineViewModel.handle(itemAction)
    }

    override fun getPreviewUrlRetriever(): PreviewUrlRetriever {
        return timelineViewModel.previewUrlRetriever
    }

    override fun getPgpDecryptionRetriever(): PgpDecryptionRetriever {
        return timelineViewModel.pgpDecryptionRetriever
    }

    override fun getReplyPreviewRetriever(): ReplyPreviewRetriever {
        return timelineViewModel.replyPreviewRetriever
    }

    fun showEventInChat(roomId: String, eventId: String): Boolean {
        if (!isVisible || timelineArgs.roomId != roomId) return false
        if (isThreadTimeLine()) {
            val target = session.getRoom(roomId)?.getTimelineEvent(eventId)?.root
                    ?: session.eventService().getEventFromCache(roomId, eventId)
            if (eventId != getRootThreadEventId() && target?.getRootThreadEventId() != getRootThreadEventId()) return false
        }
        timelineViewModel.handle(RoomDetailAction.NavigateToEvent(eventId, highlight = true))
        return true
    }

    override fun onRepliedToEventClicked(sourceEventId: String?, targetEventId: String) {
        val origin = DiagnosticContext.newOrigin("reply-tap")
        DiagnosticContext.run(origin) { NetworkDiagnostics.checkpoint("reply-tap", timelineArgs.roomId, targetEventId) }
        DebugLog.i {
            "NETDBG reply-config mediaHidden=${isMediaHiddenInRoom(timelineArgs.roomId, session, vectorPreferences)} " +
                    "avatarsHidden=${shouldHideAvatars(timelineArgs.roomId, session, vectorPreferences)} " +
                    "syncScope=${session.syncService().getRoomSyncScope()}"
        }
        captureReplyJumpSource(sourceEventId, targetEventId)
        timelineViewModel.handle(RoomDetailAction.NavigateToEvent(targetEventId, highlight = true, diagnosticOrigin = origin))
    }

    override fun onRoomCreateLinkClicked(url: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            withResumed {
                viewLifecycleOwner.lifecycleScope.launch {
                    permalinkHandler
                            .launch(requireActivity(), url, object : NavigationInterceptor {
                                override fun navToRoom(roomId: String?, eventId: String?, deepLink: Uri?, rootThreadEventId: String?): Boolean {
                                    requireActivity().finish()
                                    return false
                                }
                            })
                }
            }
        }
    }

    override fun onReadReceiptsClicked(readReceipts: List<ReadReceiptData>) {
        DisplayReadReceiptsBottomSheet.newInstance(readReceipts)
                .show(requireActivity().supportFragmentManager, "DISPLAY_READ_RECEIPTS")
    }

    override fun onReadMarkerVisible() {
        timelineViewModel.handle(RoomDetailAction.EnterTrackingUnreadMessagesState)
    }

    override fun onPreviewUrlClicked(url: String) {
        onUrlClicked(url, url)
    }

    override fun onPreviewUrlCloseClicked(eventId: String, url: String) {
        timelineViewModel.handle(RoomDetailAction.DoNotShowPreviewUrlFor(eventId, url))
    }

    override fun onPreviewUrlImageClicked(sharedView: View?, mxcUrl: String?, title: String?) {
        if (mxcUrl.isNullOrBlank()) return
        openAfterKeyboardDismissal {
            navigator.openBigImageViewer(requireActivity(), sharedView, mxcUrl, title)
        }
    }

    override fun onAudioMessageClicked(data: AudioGalleryData) {
        audioPlaybackController.playAudio(data)
    }

    override fun onVoiceControlButtonClicked(stableId: String, eventId: String, messageAudioContent: MessageAudioContent) {
        messageComposerViewModel.handle(MessageComposerAction.PlayOrPauseVoicePlayback(stableId, eventId, messageAudioContent))
    }

    override fun onVoiceWaveformTouchedUp(eventId: String, duration: Int, percentage: Float) {
        messageComposerViewModel.handle(MessageComposerAction.VoiceWaveformTouchedUp(eventId, duration, percentage))
    }

    override fun onVoiceWaveformMovedTo(eventId: String, duration: Int, percentage: Float) {
        messageComposerViewModel.handle(MessageComposerAction.VoiceWaveformMovedTo(eventId, duration, percentage))
    }

    override fun onAudioSeekBarMovedTo(eventId: String, duration: Int, percentage: Float) {
        messageComposerViewModel.handle(MessageComposerAction.AudioSeekBarMovedTo(eventId, duration, percentage))
    }

    private fun setupSelection() {
        val selection = timelineViewModel.selection
        val recycler = views.timelineRecyclerView
        val redactedRowTint = ThemeUtils.getColor(requireContext(), im.vector.lib.ui.styles.R.attr.vctr_redacted_background)
        selectionDecoration = TimelineSelectionDecoration(
                requireContext(),
                recycler,
                selection,
                selectableEventIdOf = { child -> selectableEventIdOfChild(child) },
                isMessageRow = { child -> modelOfChild(child) is BaseEventItem<*> },
                rowTintOf = { child ->
                    redactedRowTint.takeIf { (modelOfChild(child) as? AbsMessageItem<*>)?.attributes?.informationData?.isRevealedRedaction == true }
                },
        ).also { recycler.addItemDecoration(it) }
        selectionTouchListener = TimelineSelectionTouchListener(recycler, object : TimelineSelectionTouchListener.Callback {
            override fun isSelectionActive() = selection.isActive

            override fun selectableEventIdAt(adapterPosition: Int): String? =
                    tryOrNull { timelineEventController.adapter.getModelAtPosition(adapterPosition) }?.let { selectableEventIdOf(it) }

            override fun onTap(eventId: String) = toggleSelection(eventId)

            private var cachedAnchorPosition = RecyclerView.NO_POSITION

            // Called every frame of a drag: trust the last position while it still holds the event, and
            // only search the adapter when rows arriving above have moved it.
            override fun adapterPositionOf(eventId: String): Int? {
                val adapter = timelineEventController.adapter
                fun holds(position: Int) = tryOrNull { adapter.getModelAtPosition(position) }?.let { selectableEventIdOf(it) } == eventId
                if (cachedAnchorPosition in 0 until adapter.itemCount && holds(cachedAnchorPosition)) return cachedAnchorPosition
                return (0 until adapter.itemCount).firstOrNull { holds(it) }?.also { cachedAnchorPosition = it }
            }

            override fun onAnchorReleased() {
                selection.hold(false)
            }

            override fun onAnchor(anchorEventId: String) {
                selection.hold(true)
                dragBaseSelection = selection.selected.value
                // As in Telegram: starting on a selected message deselects what the drag passes over.
                dragSelects = anchorEventId !in dragBaseSelection
                recycler.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                applyDragRange(listOf(anchorEventId))
            }

            override fun onDragRange(eventIds: List<String>) = applyDragRange(eventIds)

            private fun applyDragRange(eventIds: List<String>) {
                val events = eventIds.flatMap { id -> eventsInSelectableRow(id) }.distinctBy { it.eventId }
                selection.applyRange(dragBaseSelection, events, dragSelects)
            }
        }).also { recycler.addOnItemTouchListener(it) }

        views.selectionToolbar.apply {
            inflateMenu(R.menu.menu_timeline_selection)
            navigationIcon = AppCompatResources.getDrawable(context, R.drawable.ic_close_24dp)?.mutate()?.let { icon ->
                DrawableCompat.wrap(icon).also { DrawableCompat.setTint(it, ThemeUtils.getColor(context, im.vector.lib.ui.styles.R.attr.vctr_content_secondary)) }
            }
            setNavigationContentDescription(CommonStrings.action_close)
            setNavigationOnClickListener { selection.clear() }
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.selection_export -> openTimelineExport()
                    R.id.selection_between -> selectBetween()
                    R.id.selection_copy -> copySelection()
                    R.id.selection_forward -> forwardSelection()
                    R.id.selection_redact -> redactSelection()
                    else -> return@setOnMenuItemClickListener false
                }
                true
            }
        }
        selectionWasActive = false
        combine(selection.selected, selection.held) { selected, _ -> selected }
                .onEach { selected ->
                    renderSelection(selected)
                    if (!restoringExportSelection) {
                        val revision = ++exportSelectionRevision
                        exportSelectionSaveJob?.cancel()
                        exportSelectionSaveJob = viewLifecycleOwner.lifecycleScope.launch {
                            delay(150)
                            withContext(Dispatchers.IO) {
                                persistExportSelection(selected) { revision == exportSelectionRevision }
                            }
                            refreshExportResumable()
                        }
                    }
                }
                .launchIn(viewLifecycleOwner.lifecycleScope)
    }

    // Runs for every visible row on every frame while selecting, so message rows skip the snapshot lookup.
    private fun selectableEventIdOf(model: EpoxyModel<*>): String? {
        if (model is AbsMessageItem<*>) return model.attributes.informationData.takeIf { it.sendState == SendState.SYNCED }?.eventId
        if (model !is ItemWithEvents || model !is BaseEventItem<*>) return null
        return model.getEventIds().firstOrNull { id -> timelineEventController.findEventInSnapshot(id)?.let { timelineViewModel.selection.canSelect(it) } == true }
    }

    private fun modelOfChild(child: View): EpoxyModel<*>? {
        val holder = views.timelineRecyclerView.getChildViewHolder(child) as? EpoxyViewHolder ?: return null
        return tryOrNull { holder.model }
    }

    private fun selectableEventIdOfChild(child: View): String? = modelOfChild(child)?.let { selectableEventIdOf(it) }

    private fun toggleSelection(eventId: String) {
        val selection = timelineViewModel.selection
        if (!selection.isActive) {
            eventsInSelectableRow(eventId).takeIf { it.isNotEmpty() }?.let(selection::replace)
            return
        }
        val event = selection.selected.value[eventId]
                ?: timelineEventController.findEventInSnapshot(eventId)?.takeIf { selection.canSelect(it) }
                ?: return
        val events = eventsInSelectableRow(event.eventId).ifEmpty { listOf(event) }
        val allSelected = events.all { it.eventId in selection }
        selection.applyRange(selection.selected.value, events, !allSelected)
    }

    private fun eventsInSelectableRow(eventId: String): List<TimelineEvent> {
        val position = timelineEventController.findEventPositionInAdapter(eventId)
        val model = position?.let { tryOrNull { timelineEventController.adapter.getModelAtPosition(it) } }
        val ids = (model as? ItemWithEvents)?.getEventIds()
                ?.takeIf { eventId in it } ?: listOf(eventId)
        return ids.mapNotNull { id ->
            (timelineViewModel.selection.selected.value[id] ?: timelineEventController.findEventInSnapshot(id))
                    ?.takeIf { timelineViewModel.selection.canSelect(it) }
        }
    }

    private fun renderSelection(selected: Map<String, TimelineEvent>) {
        val active = timelineViewModel.selection.isActive
        if (active && !selectionWasActive) {
            view?.hideKeyboard()
            selectionPermissions = readSelectionPermissions()
        }
        if (active != selectionWasActive) beginSelectionTransition()
        views.selectionToolbar.isVisible = active
        views.roomToolbar.isVisible = !active
        views.timelineRecyclerView.blocksChildTouches = active
        if (active) {
            views.selectionToolbar.title = resources.getQuantityString(CommonPlurals.timeline_selection_count, selected.size, selected.size)
            val abilities = selected.values.map { abilitiesOf(it) }
            views.selectionToolbar.menu.apply {
                findItem(R.id.selection_export)?.isVisible = selected.isNotEmpty()
                findItem(R.id.selection_copy)?.isVisible = abilities.any { it.copy }
                findItem(R.id.selection_forward)?.isVisible = abilities.all { it.forward }
                findItem(R.id.selection_redact)?.isVisible = selectionPermissions.canSendRedaction && abilities.all { it.redact }
            }
        } else {
            selectionAbilities.clear()
        }
        if (active != selectionWasActive) {
            animateComposerForSelection(active)
            withState(messageComposerViewModel) { renderComposerVisibility(it.isComposerVisible) }
            tintNavigationBar()
            selectionDecoration?.animateGutter(active)
        } else {
            views.timelineRecyclerView.invalidate()
        }
        selectionWasActive = active
    }

    // Gone rather than invisible while selecting, so the timeline takes the composer's space.
    private fun renderComposerVisibility(isComposerVisible: Boolean) {
        if (timelineViewModel.selection.isActive) {
            // Mid-slide the animation owns both; it ends in exactly this state.
            if (composerSlideAnimator == null) {
                views.composerContainer.isVisible = false
                views.rootConstraintLayout.updateLayoutParams<CoordinatorLayout.LayoutParams> { bottomMargin = 0 }
            }
        } else {
            views.composerContainer.isVisible = true
            views.composerContainer.isInvisible = !isComposerVisible
        }
    }

    private fun beginSelectionTransition() {
        val transition = ChangeBounds().apply {
            duration = COMPOSER_SLIDE_MS
            interpolator = DecelerateInterpolator(1.5f)
            addTarget(views.rootConstraintLayout)
            for (i in 0 until views.rootConstraintLayout.childCount) addTarget(views.rootConstraintLayout.getChildAt(i))
            for (i in 0 until views.timelineRecyclerView.childCount) addTarget(views.timelineRecyclerView.getChildAt(i))
        }
        TransitionManager.beginDelayedTransition(views.coordinatorLayout, transition)
    }

    // Commit the final geometry once; ChangeBounds animates it without remeasuring message text each frame.
    private fun animateComposerForSelection(selecting: Boolean) {
        val composer = views.composerContainer
        val behavior = ExpandingBottomSheetBehavior.from(composer)
        composerSlideAnimator?.cancel()
        if (selecting) {
            rootBottomMarginBeforeSelection = (views.rootConstraintLayout.layoutParams as CoordinatorLayout.LayoutParams).bottomMargin
        }
        val reserved = rootBottomMarginBeforeSelection
        behavior?.applyInsetsToContentViewWhenCollapsed = false
        val hiddenFrom = if (composer.isVisible) composer.translationY / reserved.coerceAtLeast(1) else 1f
        composer.isVisible = true
        views.rootConstraintLayout.updateLayoutParams<CoordinatorLayout.LayoutParams> { bottomMargin = if (selecting) 0 else reserved }
        composerSlideAnimator = ValueAnimator.ofFloat(hiddenFrom, if (selecting) 1f else 0f).apply {
            duration = COMPOSER_SLIDE_MS
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener {
                val hidden = it.animatedValue as Float
                composer.translationY = hidden * reserved
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (composerSlideAnimator === animation) composerSlideAnimator = null
                    if (cancelled || view == null) return
                    composer.translationY = 0f
                    if (selecting) {
                        composer.isVisible = false
                    } else {
                        behavior?.applyInsetsToContentViewWhenCollapsed = true
                        // Selection that outlived a rotation never saw the composer's margin; let the behavior set it.
                        if (reserved == 0) views.coordinatorLayout.requestLayout()
                    }
                }
            })
            start()
        }
    }

    private fun persistExportSelection(selected: Map<String, TimelineEvent>, isCurrent: () -> Boolean) = synchronized(timelineExportStore) {
        if (!isCurrent()) return@synchronized
        val threadId = timelineArgs.threadTimelineArgs?.rootThreadEventId
        val previous = timelineExportStore.read(session.myUserId, timelineArgs.roomId, threadId)
        if (selected.isEmpty()) {
            when {
                previous == null -> Unit
                !previous.started -> timelineExportStore.discard(previous.owner, previous.id)
                previous.selectionActive -> timelineExportStore.save(previous.copy(selectionActive = false,
                        updatedAt = maxOf(System.currentTimeMillis(), previous.updatedAt + 1)))
            }
            return@synchronized
        }
        val draft = previous ?: TimelineExportDraft(
                timelineExportStore.draftId(session.myUserId, timelineArgs.roomId, threadId), session.myUserId, timelineArgs.roomId, threadId)
        val ids = TimelineSelection.inTimelineOrder(selected.values).map { it.eventId }
        if (ids != draft.eventIds || !draft.selectionActive) timelineExportStore.save(draft.copy(eventIds = ids, selectionActive = true,
                updatedAt = maxOf(System.currentTimeMillis(), draft.updatedAt + 1)))
    }

    private fun refreshExportResumable() {
        if (view == null) return
        viewLifecycleOwner.lifecycleScope.launch {
            exportResumable = withContext(Dispatchers.IO) {
                timelineExportStore.read(session.myUserId, timelineArgs.roomId, timelineArgs.threadTimelineArgs?.rootThreadEventId)
                        ?.let { it.started && it.eventIds.isNotEmpty() } == true
            }
            views.roomToolbar.menu.findItem(R.id.timeline_resume_export)?.isVisible = exportResumable
        }
    }

    // Saves a selection change still waiting out its debounce, which the lifecycle scope would drop.
    private fun flushExportSelection() {
        val pending = exportSelectionSaveJob?.takeIf { it.isActive } ?: return
        pending.cancel()
        val revision = ++exportSelectionRevision
        val selected = timelineViewModel.selection.selected.value
        session.coroutineScope.launch(Dispatchers.IO) { persistExportSelection(selected) { revision == exportSelectionRevision } }
    }

    private fun restoreExportSelection() {
        if (view == null) return
        val selection = timelineViewModel.selection
        val before = selection.selected.value
        val beforeActive = selection.isActive
        viewLifecycleOwner.lifecycleScope.launch {
            val ids = withContext(Dispatchers.IO) {
                timelineExportStore.read(session.myUserId, timelineArgs.roomId, timelineArgs.threadTimelineArgs?.rootThreadEventId)
                        ?.takeIf { it.selectionActive }?.eventIds.orEmpty()
            }
            if (ids.isEmpty()) return@launch
            val shown = ids.associateWith { timelineEventController.findEventInSnapshot(it) }
            val missing = shown.filterValues { it == null }.keys
            val fetched = if (missing.isEmpty()) emptyMap() else withContext(Dispatchers.IO) {
                val timeline = session.getRoom(timelineArgs.roomId)?.timelineService()
                missing.mapNotNull { id -> timeline?.getTimelineEvent(id)?.let { id to it } }.toMap()
            }
            val events = ids.mapNotNull { shown[it] ?: fetched[it] }
            if (events.isEmpty() || selection.selected.value !== before || selection.isActive != beforeActive) return@launch
            restoringExportSelection = true
            selection.replace(events)
            restoringExportSelection = false
        }
    }

    private fun openTimelineExport() {
        exportSelectionSaveJob?.cancel()
        val revision = ++exportSelectionRevision
        val selected = timelineViewModel.selection.selected.value
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) { persistExportSelection(selected) { revision == exportSelectionRevision } }
            exportActivityLauncher.launch(TimelineExportActivity.intent(requireContext(), timelineArgs.roomId, timelineArgs.threadTimelineArgs?.rootThreadEventId))
        }
    }

    private fun selectBetween() {
        val ordered = TimelineSelection.inTimelineOrder(timelineEventController.selectionSnapshot())
        val selected = timelineViewModel.selection.selected.value.keys
        val indices = ordered.indices.filter { ordered[it].eventId in selected }
        if (indices.size < 2) return
        // The snapshot also holds events the timeline never draws (hidden types, aggregated relations).
        val shown = ordered.subList(indices.first(), indices.last() + 1).filter { timelineEventController.findEventPositionInAdapter(it.eventId) != null }
        timelineViewModel.selection.replace(timelineViewModel.selection.selected.value.values + shown)
    }

    private fun readSelectionPermissions(): ActionPermissions = messageActionEligibility.roomPermissions(timelineArgs.roomId)

    private fun selectedInTimelineOrder(): List<TimelineEvent> =
            TimelineSelection.inTimelineOrder(timelineViewModel.selection.selected.value.values)

    // What the timeline is showing for [event]: the recovered content of a revealed redaction.
    private fun shownContentOf(event: TimelineEvent): TimelineEvent = redactedContentRestorer.restoreEvent(event) ?: event

    private class SelectionAbilities(val event: TimelineEvent, val copy: Boolean, val forward: Boolean, val redact: Boolean)

    // Each check parses the message's content, and the toolbar asks about every selected message on every
    // change, so the answers are kept per event until the selection's copy of it is replaced.
    private val selectionAbilities = HashMap<String, SelectionAbilities>()

    private fun abilitiesOf(event: TimelineEvent): SelectionAbilities {
        selectionAbilities[event.eventId]?.takeIf { it.event === event }?.let { return it }
        val shown = shownContentOf(event)
        return SelectionAbilities(
                event = event,
                copy = messageActionEligibility.canCopy(shown),
                forward = messageActionEligibility.canForward(shown),
                // A revealed message is already redacted.
                redact = !event.root.isRedacted() && messageActionEligibility.canRedact(event, selectionPermissions),
        ).also { selectionAbilities[event.eventId] = it }
    }

    private fun copySelection() {
        val events = selectedInTimelineOrder().map { shownContentOf(it) }
        viewLifecycleOwner.lifecycleScope.launch {
            val entries = events.mapNotNull { event ->
                val content = event.getVectorLastMessageContent()?.takeIf { messageActionEligibility.canCopy(it.msgType, it) } ?: return@mapNotNull null
                BulkCopyFormatter.Entry(
                        senderId = event.root.senderId ?: event.senderInfo.userId,
                        senderName = messageActionEligibility.senderDisplayName(event),
                        body = messageActionEligibility.copyBody(event, content, mentionsAsIds = true),
                )
            }
            if (entries.isEmpty()) return@launch
            copyToClipboard(requireContext(), BulkCopyFormatter.format(entries, session.myUserId), false)
            showSnackWithMessage(getString(CommonStrings.copied_to_clipboard))
            timelineViewModel.selection.clear()
        }
    }

    private fun forwardSelection() {
        val items = selectedInTimelineOrder()
                .map { shownContentOf(it) }
                .filter { messageActionEligibility.canForward(it) }
                .map { event ->
                    ForwardItem(
                            eventType = event.root.getClearType(),
                            payloadId = ForwardPayloadHolder.put(messageActionEligibility.forwardPayload(event)),
                            sourceEventId = event.eventId,
                            sourceInReplyToEventId = event.root.getRelationContent()
                                    ?.takeIf { it.isFallingBack != true }
                                    ?.inReplyTo?.eventId,
                    )
                }
        if (items.isEmpty()) return
        startActivity(IncomingShareActivity.forwardIntent(requireContext(), items))
        timelineViewModel.selection.clear()
    }

    private fun redactSelection() {
        val events = selectedInTimelineOrder()
        if (events.isEmpty() || events.any { !abilitiesOf(it).redact }) return
        val eventIds = events.map { it.eventId }
        val redact = { reason: String? ->
            bulkActionQueue.enqueueRedact(timelineArgs.roomId, eventIds, reason)
            timelineViewModel.selection.clear()
        }
        if (vectorPreferences.skipRedactionConfirmation()) {
            redact(null)
            return
        }
        ConfirmationDialogBuilder.show(
                activity = requireActivity(),
                askForReason = events.any { it.root.senderId != session.myUserId },
                title = resources.getQuantityString(CommonPlurals.redact_messages_dialog_title, events.size, events.size),
                confirmationText = getString(CommonStrings.redact_messages_dialog_content),
                positiveRes = CommonStrings.action_redact,
                reasonHintRes = CommonStrings.redact_event_dialog_reason_hint,
        ) { reason -> redact(reason) }
    }

    private fun onForwardActionClicked(action: EventSharedAction.Forward) {
        val payloadId = ForwardPayloadHolder.put(action.content)
        startActivity(IncomingShareActivity.forwardIntent(requireContext(), action.eventType, payloadId))
    }

    private fun onShareActionClicked(action: EventSharedAction.Share) {
        when (action.messageContent) {
            is MessageTextContent, is MessageEmoteContent, is MessageNoticeContent -> shareText(requireContext(), action.messageContent.body)
            is MessageLocationContent -> {
                action.messageContent.toLocationData()?.let {
                    openLocation(requireActivity(), it.latitude, it.longitude)
                }
            }
            is MessageWithAttachmentContent -> {
                lifecycleScope.launch {
                    val result = runCatching { session.fileService().downloadFile(messageContent = action.messageContent) }
                    if (!isAdded) return@launch
                    result.fold(
                            { shareMedia(requireContext(), it, getMimeTypeFromUri(requireContext(), it.toUri())) },
                            { showErrorInSnackbar(it) }
                    )
                }
            }
        }
    }

    private val saveActionActivityResultLauncher = registerForPermissionsResult { allGranted, deniedPermanently ->
        if (allGranted) {
            sharedActionViewModel.pendingAction?.let {
                handleActions(it)
                sharedActionViewModel.pendingAction = null
            }
        } else {
            if (deniedPermanently) {
                activity?.onPermissionDeniedDialog(CommonStrings.denied_permission_generic)
            }
            cleanUpAfterPermissionNotGranted()
        }
    }

    private fun cleanUpAfterPermissionNotGranted() {
        // Reset all pending data
        timelineViewModel.pendingAction = null
    }

    private fun onSaveActionClicked(action: EventSharedAction.Save) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                !checkPermissions(PERMISSIONS_FOR_WRITING_FILES, requireActivity(), saveActionActivityResultLauncher)) {
            sharedActionViewModel.pendingAction = action
            return
        }
        session.coroutineScope.launch {
            val result = runCatching { session.fileService().downloadFile(messageContent = action.messageContent) }
            if (!isAdded) return@launch
            result.mapCatching {
                saveMedia(
                        context = requireContext(),
                        file = it,
                        title = action.messageContent.getFileName(),
                        mediaMimeType = action.messageContent.mimeType ?: getMimeTypeFromUri(requireContext(), it.toUri()),
                        notificationUtils = notificationUtils,
                        currentTimeMillis = clock.epochMillis()
                )
            }
                    .onFailure {
                        if (!isAdded) return@onFailure
                        showErrorInSnackbar(it)
                    }
        }
    }

    private fun onSaveAllActionClicked(action: EventSharedAction.SaveAll) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                !checkPermissions(PERMISSIONS_FOR_WRITING_FILES, requireActivity(), saveActionActivityResultLauncher)) {
            sharedActionViewModel.pendingAction = action
            return
        }
        session.coroutineScope.launch {
            action.items.forEach { item ->
                val result = runCatching { session.fileService().downloadFile(messageContent = item) }
                if (!isAdded) return@launch
                result.mapCatching {
                    saveMedia(
                            context = requireContext(),
                            file = it,
                            title = item.getFileName(),
                            mediaMimeType = item.mimeType ?: getMimeTypeFromUri(requireContext(), it.toUri()),
                            notificationUtils = notificationUtils,
                            currentTimeMillis = clock.epochMillis()
                    )
                }
                        .onFailure {
                            if (!isAdded) return@onFailure
                            showErrorInSnackbar(it)
                        }
            }
        }
    }

    // An action chosen on another screen (a search result) that needed this one to carry it out. The
    // event is rebuilt from the room so the action gets the same content the timeline would give it,
    // waiting for it to land: a search hit is often only fetched by the pagination this screen starts.
    private fun runPendingEventAction(pending: PendingEventAction) {
        val eventId = timelineArgs.eventId ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val event = withTimeoutOrNull(PENDING_ACTION_EVENT_TIMEOUT_MS) {
                var candidate = session.getRoom(timelineArgs.roomId)?.getTimelineEvent(eventId)
                while (candidate == null) {
                    delay(PENDING_ACTION_POLL_MS)
                    candidate = session.getRoom(timelineArgs.roomId)?.getTimelineEvent(eventId)
                }
                candidate
            } ?: return@launch
            handleActions(pending.toSharedAction(eventId, event) ?: return@launch)
        }
    }

    private fun PendingEventAction.toSharedAction(eventId: String, event: TimelineEvent): EventSharedAction? {
        val messageContent = event.getVectorLastMessageContent()
        return when (this) {
            PendingEventAction.REPLY -> EventSharedAction.Reply(eventId)
            PendingEventAction.REPLY_IN_THREAD -> EventSharedAction.ReplyInThread(eventId, startsThread = event.root.getRootThreadEventId() == null)
            PendingEventAction.EDIT -> EventSharedAction.Edit(eventId, event.root.getClearType())
            PendingEventAction.REACT -> EventSharedAction.AddReaction(eventId)
            PendingEventAction.FORWARD -> event.takeIf { it.root.getClearType() in setOf(EventType.MESSAGE, EventType.STICKER) }?.let {
                EventSharedAction.Forward(
                        eventId,
                        it.root.getClearType(),
                        session.forwardPayload(it.root, it.getLastEditNewContent()),
                )
            }
            PendingEventAction.SHARE -> messageContent?.let { EventSharedAction.Share(eventId, it) }
            PendingEventAction.SAVE -> (messageContent as? MessageWithAttachmentContent)?.let { EventSharedAction.Save(eventId, it) }
            PendingEventAction.REDACT -> redactAction(eventId, event)
            PendingEventAction.RESEND -> EventSharedAction.Resend(eventId)
            PendingEventAction.PIN -> EventSharedAction.Pin(eventId)
            PendingEventAction.UNPIN -> EventSharedAction.Unpin(eventId)
            PendingEventAction.END_POLL -> EventSharedAction.EndPoll(eventId)
            PendingEventAction.RE_REQUEST_KEY -> EventSharedAction.ReRequestKey(eventId)
            PendingEventAction.IGNORE_USER -> EventSharedAction.IgnoreUser(event.root.senderId)
            PendingEventAction.REVEAL_REDACTED -> EventSharedAction.RevealRedacted(eventId)
            PendingEventAction.HIDE_REDACTED -> EventSharedAction.HideRedacted(eventId)
        }
    }

    // Same shape the actions sheet builds: polls get their own wording, and only someone else's
    // message asks for a reason.
    private fun redactAction(eventId: String, event: TimelineEvent): EventSharedAction.Redact {
        val isPoll = event.root.getClearType() in EventType.POLL_START.values
        return EventSharedAction.Redact(
                eventId,
                askForReason = event.root.senderId != session.myUserId,
                dialogTitleRes = if (isPoll) CommonStrings.redact_poll_dialog_title else CommonStrings.redact_event_dialog_title,
                dialogDescriptionRes = if (isPoll) CommonStrings.redact_poll_dialog_content else CommonStrings.redact_event_dialog_content,
        )
    }

    private fun handleActions(action: EventSharedAction) {
        when (action) {
            is EventSharedAction.OpenUserProfile -> {
                openRoomMemberProfile(action.userId)
            }
            is EventSharedAction.AddReaction -> {
                openEmojiReactionPicker(action.eventId)
            }
            is EventSharedAction.ViewReactions -> {
                ViewReactionsBottomSheet.newInstance(timelineArgs.roomId, action.messageInformationData)
                        .show(requireActivity().supportFragmentManager, "DISPLAY_REACTIONS")
            }
            is EventSharedAction.Copy -> {
                copyToClipboard(requireContext(), action.content, false)
                showSnackWithMessage(getString(CommonStrings.copied_to_clipboard))
            }
            is EventSharedAction.CopyEventId -> {
                copyToClipboard(requireContext(), action.eventId, false)
                showSnackWithMessage(getString(CommonStrings.copied_to_clipboard))
            }
            is EventSharedAction.Redact -> {
                // A failed send never reached the server, so there is nothing to redact — drop the
                // local echo instead, which is what the user means by deleting it.
                val failedEcho = timelineEventController.findEventInSnapshot(action.eventId)?.root?.sendState?.hasFailed() == true
                when {
                    failedEcho -> timelineViewModel.handle(RoomDetailAction.RemoveFailedEcho(action.eventId))
                    vectorPreferences.skipRedactionConfirmation() ->
                        timelineViewModel.handle(RoomDetailAction.RedactAction(action.eventId, reason = null))
                    else -> promptConfirmationToRedactEvent(action)
                }
            }
            is EventSharedAction.RevealRedacted -> {
                redactedContentRevealManager.setRevealedWithEdits(timelineArgs.roomId, action.eventId, true)
                redactedContentRepository.requestContent(timelineArgs.roomId, action.eventId)
            }
            is EventSharedAction.HideRedacted -> {
                redactedContentRevealManager.setRevealedWithEdits(timelineArgs.roomId, action.eventId, false)
            }
            is EventSharedAction.Translate -> {
                messageTranslationStore.translate(action.eventId, action.source, action.text, action.formattedBody)
            }
            is EventSharedAction.Untranslate -> {
                messageTranslationStore.untranslate(action.eventId)
            }
            is EventSharedAction.Forward -> {
                onForwardActionClicked(action)
            }
            is EventSharedAction.Select -> {
                toggleSelection(action.eventId)
            }
            is EventSharedAction.Share -> {
                onShareActionClicked(action)
            }
            is EventSharedAction.Save -> {
                onSaveActionClicked(action)
            }
            is EventSharedAction.SaveAll -> {
                onSaveAllActionClicked(action)
            }
            is EventSharedAction.ViewEditHistory -> {
                onEditedDecorationClicked(action.messageInformationData)
            }
            is EventSharedAction.ViewSource -> {
                JSonViewerDialog.newInstance(
                        action.content,
                        -1,
                        createJSonViewerStyleProvider(colorProvider)
                ).show(childFragmentManager, JSON_VIEWER_TAG)
            }
            is EventSharedAction.ViewDecryptedSource -> {
                JSonViewerDialog.newInstance(
                        action.content,
                        -1,
                        createJSonViewerStyleProvider(colorProvider)
                ).show(childFragmentManager, JSON_VIEWER_TAG)
            }
            is EventSharedAction.QuickReact -> {
                if (timelineViewModel.canSendReaction()) {
                    reactionsSummaryFactory.onReactionToggled(action.eventId, action.clickedOn, action.add)
                }
                timelineViewModel.handle(RoomDetailAction.UpdateQuickReactAction(action.eventId, action.clickedOn, action.add))
            }
            is EventSharedAction.Edit -> {
                if (action.eventType in EventType.POLL_START.values) {
                    navigator.openCreatePoll(requireContext(), timelineArgs.roomId, action.eventId, PollMode.EDIT)
                } else if (withState(messageComposerViewModel) { it.isVoiceMessageIdle }) {
                    messageComposerViewModel.handle(MessageComposerAction.EnterEditMode(action.eventId))
                } else {
                    requireActivity().toast(CommonStrings.error_voice_message_cannot_reply_or_edit)
                }
            }
            is EventSharedAction.Reply -> {
                if (withState(messageComposerViewModel) { it.isVoiceMessageIdle }) {
                    messageComposerViewModel.handle(MessageComposerAction.EnterReplyMode(action.eventId))
                } else {
                    requireActivity().toast(CommonStrings.error_voice_message_cannot_reply_or_edit)
                }
            }
            is EventSharedAction.ReplyInThread -> {
                if (withState(messageComposerViewModel) { it.isVoiceMessageIdle }) {
                    onReplyInThreadClicked(action)
                } else {
                    requireActivity().toast(CommonStrings.error_voice_message_cannot_reply_or_edit)
                }
            }
            is EventSharedAction.ViewInRoom -> {
                if (withState(messageComposerViewModel) { it.isVoiceMessageIdle }) {
                    handleViewInRoomAction()
                } else {
                    requireActivity().toast(CommonStrings.error_voice_message_cannot_reply_or_edit)
                }
            }
            is EventSharedAction.JumpToRelation -> {
                val room = session.getRoom(timelineArgs.roomId)
                val target = room?.getTimelineEvent(action.targetEventId)?.root
                val targetThreadRootId = target?.getRootThreadEventId() ?: target?.getRelationContent()?.eventId?.let { relatedId ->
                    room.getTimelineEvent(relatedId)?.root?.getRootThreadEventId()
                }
                val threadRootId = targetThreadRootId
                        ?: action.sourceThreadRootEventId?.takeIf { it == action.targetEventId }
                        ?: getRootThreadEventId()?.takeIf {
                            timelineEventController.findEventInSnapshot(action.targetEventId) != null ||
                                    timelineEventController.findEventInSnapshot(action.sourceEventId)?.ownedByThreadChunk == true
                        }
                val eventIdToNavigate = if (action.targetEventId == action.sourceThreadRootEventId) action.sourceEventId else action.targetEventId
                if (threadRootId != null) {
                    if (getRootThreadEventId() == threadRootId) {
                        timelineViewModel.handle(RoomDetailAction.NavigateToEvent(eventIdToNavigate, highlight = true))
                    } else {
                        navigateToThreadTimeline(threadRootId, eventIdToNavigate = eventIdToNavigate)
                    }
                } else {
                    onRepliedToEventClicked(action.sourceEventId, action.targetEventId)
                }
            }
            is EventSharedAction.CopyPermalink -> {
                val permalink = permalinkFactory.createPermalink(timelineArgs.roomId, action.eventId)
                copyToClipboard(requireContext(), permalink, false)
                showSnackWithMessage(getString(CommonStrings.copied_to_clipboard))
            }
            is EventSharedAction.Resend -> {
                timelineViewModel.handle(RoomDetailAction.ResendMessage(action.eventId))
            }
            is EventSharedAction.SkipCompression -> {
                timelineViewModel.handle(RoomDetailAction.SkipCompression(action.eventId))
            }
            is EventSharedAction.IgnoreUser -> {
                action.senderId?.let { askConfirmationToIgnoreUser(it) }
            }
            is EventSharedAction.OnUrlClicked -> {
                onUrlClicked(action.url, action.title)
            }
            is EventSharedAction.OnUrlLongClicked -> {
                onUrlLongClicked(action.url)
            }
            is EventSharedAction.ReRequestKey -> {
                timelineViewModel.handle(RoomDetailAction.ReRequestKeys(action.eventId))
            }
            is EventSharedAction.UseKeyBackup -> {
                context?.let {
                    startActivity(KeysBackupRestoreActivity.intent(it))
                }
            }
            is EventSharedAction.EndPoll -> {
                askConfirmationToEndPoll(action.eventId)
            }
            is EventSharedAction.Pin -> {
                timelineViewModel.handle(RoomDetailAction.PinEvent(action.eventId))
            }
            is EventSharedAction.Unpin -> {
                timelineViewModel.handle(RoomDetailAction.UnpinEvent(action.eventId))
            }
            EventSharedAction.Separator -> Unit /* Not clickable */
        }
    }

    private fun openEmojiReactionPicker(eventId: String) {
        if (!timelineViewModel.canSendReaction()) return
        emojiActivityResultLauncher.launch(EmojiReactionPickerActivity.intent(requireContext(), eventId, timelineArgs.roomId))
    }

    private fun askConfirmationToEndPoll(eventId: String) {
        MaterialAlertDialogBuilder(requireContext(), im.vector.lib.ui.styles.R.style.ThemeOverlay_Vector_MaterialAlertDialog)
                .setTitle(CommonStrings.end_poll_confirmation_title)
                .setMessage(CommonStrings.end_poll_confirmation_description)
                .setNegativeButton(CommonStrings.action_cancel, null)
                .setPositiveButton(CommonStrings.end_poll_confirmation_approve_button) { _, _ ->
                    timelineViewModel.handle(RoomDetailAction.EndPoll(eventId))
                }
                .show()
    }

    private fun askConfirmationToIgnoreUser(senderId: String) {
        MaterialAlertDialogBuilder(requireContext(), im.vector.lib.ui.styles.R.style.ThemeOverlay_Vector_MaterialAlertDialog_Destructive)
                .setTitle(CommonStrings.room_participants_action_ignore_title)
                .setMessage(CommonStrings.room_participants_action_ignore_prompt_msg)
                .setNegativeButton(CommonStrings.action_cancel, null)
                .setPositiveButton(CommonStrings.room_participants_action_ignore) { _, _ ->
                    timelineViewModel.handle(RoomDetailAction.IgnoreUser(senderId))
                }
                .show()
    }

    private fun showSnackWithMessage(message: String) {
        view?.showOptimizedSnackbar(message, anchorView = views.composerContainer)
    }

    /**
     * Toggling reveal, and the fetch that follows it, both change which item type an event renders
     * as, so the cached model has to go before the timeline can rebuild.
     */
    private fun observeRedactionRevealChanges() {
        viewLifecycleOwner.lifecycleScope.launch {
            // Batched: one invalidateEventCache per resolution would take the build lock and schedule a
            // full rebuild N times over. The deferral is capped because reveals resolve as a continuous
            // stream, which a purely trailing debounce would postpone for as long as it lasted.
            merge(
                    redactedContentRevealManager.revealChanges.map { it to true },
                    redactedContentRepository.contentResolved.map { it to false },
            )
                    .collectBatched(quietMs = 200, maxDeferMs = INVALIDATE_MAX_DEFER_MS) { batch ->
                        // Only explicit reveal/hide toggles hold their runs open — a background
                        // content resolution regrouping something shouldn't undo compaction.
                        val toggled = batch.mapNotNull { (id, isToggle) -> id.takeIf { isToggle } }
                        if (toggled.isNotEmpty()) timelineEventController.keepRunsExpandedFor(toggled)
                        val ids = batch.map { it.first }
                        timelineEventController.invalidateEventCaches(ids)
                        timelineViewModel.replyPreviewRetriever.onRevealChanged(ids)
                        val selected = timelineViewModel.selection.selected.value
                        if (ids.any(selected::containsKey)) {
                            ids.forEach(selectionAbilities::remove)
                            renderSelection(selected)
                        }
                    }
        }
    }

    /**
     * A reveal that can't be satisfied leaves the message rendered as redacted; the repository
     * remembers the failure so it isn't retried on every rebind.
     */
    private fun observeRedactionRevealFailures() {
        redactedContentRepository.failures
                // The repository is session-wide and fetches for rooms with no timeline open, so a
                // failure elsewhere must not surface here or write a flag against this room.
                .filter { it.roomId == timelineArgs.roomId }
                // One message however many events failed: a room of unrecoverable redactions would
                // otherwise queue a snackbar per event.
                .debounce(300)
                .onEach { failure ->
                    showSnackWithMessage(
                            getString(
                                    when (failure.reason) {
                                        RevealFailure.CONTENT_DELETED -> CommonStrings.message_reveal_failed_deleted
                                        RevealFailure.CONTENT_NOT_RECEIVED -> CommonStrings.message_reveal_failed_not_received
                                        RevealFailure.FORBIDDEN -> CommonStrings.message_reveal_failed_forbidden
                                        RevealFailure.UNSUPPORTED -> CommonStrings.message_reveal_failed_unsupported
                                        RevealFailure.NETWORK -> CommonStrings.message_reveal_failed_network
                                    }
                            )
                    )
                }
                .launchIn(viewLifecycleOwner.lifecycleScope)
    }

    private fun showDialogWithMessage(message: String) {
        MaterialAlertDialogBuilder(requireContext())
                .setMessage(message)
                .setPositiveButton(getString(CommonStrings.ok), null)
                .show()
    }

    private fun onReplyInThreadClicked(action: EventSharedAction.ReplyInThread) {
        if (vectorPreferences.areThreadMessagesEnabled()) {
            navigateToThreadTimeline(
                    rootThreadEventId = action.eventId,
                    startsThread = action.startsThread,
                    showKeyboard = true
            )
        } else {
            displayThreadsBetaOptInDialog()
        }
    }

    /**
     * Navigate to Threads timeline for the specified rootThreadEventId
     * using the ThreadsActivity.
     */
    private fun navigateToThreadTimeline(
            rootThreadEventId: String,
            startsThread: Boolean = false,
            showKeyboard: Boolean = false,
            eventIdToNavigate: String? = null,
    ) = withState(timelineViewModel) { state ->
        context?.let {
            val roomThreadDetailArgs = ThreadTimelineArgs(
                    startsThread = startsThread,
                    roomId = timelineArgs.roomId,
                    displayName = state.asyncRoomSummary()?.displayName,
                    avatarUrl = state.asyncRoomSummary()?.avatarUrl,
                    roomEncryptionTrustLevel = state.asyncRoomSummary()?.roomEncryptionTrustLevel,
                    rootThreadEventId = rootThreadEventId,
                    showKeyboard = showKeyboard
            )
            navigator.openThread(it, roomThreadDetailArgs, eventIdToNavigate)
        }
    }

    private fun displayThreadsBetaOptInDialog() {
        activity?.let {
            MaterialAlertDialogBuilder(it)
                    .setTitle(CommonStrings.threads_beta_enable_notice_title)
                    .setMessage(threadsManager.getBetaEnableThreadsMessage())
                    .setCancelable(true)
                    .setNegativeButton(CommonStrings.action_not_now) { _, _ -> }
                    .setPositiveButton(CommonStrings.action_try_it_out) { _, _ ->
                        threadsManager.enableThreadsAndRestart(it)
                    }
                    .show()
                    ?.findViewById<TextView>(android.R.id.message)
                    ?.apply {
                        linksClickable = true
                        movementMethod = LinkMovementMethod.getInstance()
                    }
        }
    }

    /**
     * Navigate to Threads list for the current room
     * using the ThreadsActivity.
     */
    private fun navigateToThreadList() = withState(timelineViewModel) { state ->
        context?.let {
            val roomThreadDetailArgs = ThreadTimelineArgs(
                    roomId = timelineArgs.roomId,
                    displayName = state.asyncRoomSummary()?.displayName,
                    roomEncryptionTrustLevel = state.asyncRoomSummary()?.roomEncryptionTrustLevel,
                    avatarUrl = state.asyncRoomSummary()?.avatarUrl
            )
            navigator.openThreadList(it, roomThreadDetailArgs)
        }
    }

    // VectorInviteView.Callback
    override fun onAcceptInvite() {
        timelineViewModel.handle(RoomDetailAction.AcceptInvite)
    }

    override fun onRejectInvite() {
        timelineViewModel.handle(RoomDetailAction.RejectInvite)
    }

    override fun onIgnoreSender() = withState(timelineViewModel) { state ->
        // Ignore the inviter (without rejecting the invite) and leave this screen for the room/DM list.
        timelineViewModel.handle(RoomDetailAction.IgnoreUser(state.asyncInviter()?.userId))
        vectorBaseActivity.finish()
    }

    override fun onInviterAvatarClicked(matrixItem: MatrixItem) {
        navigator.openBigImageViewer(requireActivity(), matrixItem)
    }

    override fun onInviterNameClicked(userId: String) {
        openRoomMemberProfile(userId)
    }

    private fun onJumpToReadMarkerClicked() = withState(timelineViewModel) {
        if (it.unreadState is UnreadState.HasUnread) {
            timelineViewModel.handle(RoomDetailAction.NavigateToEvent(it.unreadState.firstUnreadEventId, highlight = false, isFirstUnreadEvent = true))
        }
        if (it.unreadState is UnreadState.ReadMarkerNotLoaded) {
            timelineViewModel.handle(RoomDetailAction.NavigateToEvent(it.unreadState.readMarkerId, highlight = false))
        }
    }

    private fun onViewWidgetsClicked() {
        RoomWidgetsBottomSheet.newInstance()
                .show(childFragmentManager, "ROOM_WIDGETS_BOTTOM_SHEET")
    }

    private fun revokeFilePermission(revokeFilePermission: RoomDetailViewEvents.RevokeFilePermission) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            requireContext().revokeUriPermission(
                    requireContext().applicationContext.packageName,
                    revokeFilePermission.uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } else {
            requireContext().revokeUriPermission(
                    revokeFilePermission.uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
    }

    /**
     * Returns true if the current room is a Thread room, false otherwise.
     */
    private fun isThreadTimeLine(): Boolean = withState(timelineViewModel) { it.isThreadTimeline() }

    /**
     * Returns true if the current room is a local room, false otherwise.
     */
    private fun isLocalRoom(): Boolean = withState(timelineViewModel) { it.isLocalRoom() }

    /**
     * Returns the root thread event if we are in a thread room, otherwise returns null.
     */
    fun getRootThreadEventId(): String? = withState(timelineViewModel) { it.rootThreadEventId }
}
