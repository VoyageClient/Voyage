/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline

import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListUpdateCallback
import androidx.recyclerview.widget.RecyclerView
import com.airbnb.epoxy.EpoxyController
import com.airbnb.epoxy.EpoxyModel
import com.airbnb.epoxy.EpoxyViewHolder
import com.airbnb.epoxy.VisibilityState
import im.vector.app.core.date.DateFormatKind
import im.vector.app.core.date.VectorDateFormatter
import im.vector.app.core.epoxy.LoadingItem_
import im.vector.app.core.epoxy.TimelineEmptyItem_
import im.vector.app.core.extensions.localDateTime
import im.vector.app.core.extensions.nextOrNull
import im.vector.app.core.extensions.prevOrNull
import im.vector.app.core.ui.PerformanceMode
import im.vector.app.core.utils.PerfTrace
import im.vector.app.features.audio.AudioGalleryData
import im.vector.app.features.home.AvatarRenderer
import im.vector.app.features.home.room.detail.RoomDetailAction
import im.vector.app.features.home.room.detail.RoomDetailViewState
import im.vector.app.features.home.room.detail.UnreadState
import im.vector.app.features.home.room.detail.timeline.factory.MergedHeaderItemFactory
import im.vector.app.features.home.room.detail.timeline.factory.ReadReceiptsItemFactory
import im.vector.app.features.home.room.detail.timeline.factory.TimelineItemFactory
import im.vector.app.features.home.room.detail.timeline.factory.TimelineItemFactoryParams
import im.vector.app.features.home.room.detail.timeline.helper.ContentDownloadStateTrackerBinder
import im.vector.app.features.home.room.detail.timeline.helper.ContentUploadStateTrackerBinder
import im.vector.app.features.home.room.detail.timeline.helper.MatrixItemColorProvider
import im.vector.app.features.home.room.detail.timeline.helper.ReactionsSummaryFactory
import im.vector.app.features.home.room.detail.timeline.helper.TimelineControllerInterceptorHelper
import im.vector.app.features.home.room.detail.timeline.helper.TimelineEventDiffUtilCallback
import im.vector.app.features.home.room.detail.timeline.helper.TimelineEventVisibilityHelper
import im.vector.app.features.home.room.detail.timeline.helper.TimelineEventVisibilityStateChangedListener
import im.vector.app.features.home.room.detail.timeline.helper.TimelineEventsGroups
import im.vector.app.features.home.room.detail.timeline.helper.TimelineMediaSizeProvider
import im.vector.app.features.home.room.detail.timeline.helper.timelineStableId
import im.vector.app.features.home.room.detail.timeline.item.BaseEventItem
import im.vector.app.features.home.room.detail.timeline.item.BasedMergedItem
import im.vector.app.features.home.room.detail.timeline.item.DaySeparatorItem
import im.vector.app.features.home.room.detail.timeline.item.DaySeparatorItem_
import im.vector.app.features.home.room.detail.timeline.item.ItemWithEvents
import im.vector.app.features.home.room.detail.timeline.item.MergedRoomCreationItem_
import im.vector.app.features.home.room.detail.timeline.item.MessageInformationData
import im.vector.app.features.home.room.detail.timeline.item.ReactionsSummaryEvents
import im.vector.app.features.home.room.detail.timeline.item.ReadReceiptData
import im.vector.app.features.home.room.detail.timeline.item.ReadReceiptsItem
import im.vector.app.features.home.room.detail.timeline.item.TimelineHistoryStartItem_
import im.vector.app.features.home.room.detail.timeline.item.TimelineReadMarkerItem
import im.vector.app.features.home.room.detail.timeline.item.TypingItem_
import im.vector.app.features.home.room.detail.timeline.pgp.PgpDecryptionRetriever
import im.vector.app.features.home.room.detail.timeline.readreceipts.ReadReceiptsCache
import im.vector.app.features.home.room.detail.timeline.render.PermalinkEventResolver
import im.vector.app.features.home.room.detail.timeline.reply.ReplyPreviewRetriever
import im.vector.app.features.home.room.detail.timeline.url.PreviewUrlRetriever
import im.vector.app.features.media.AttachmentData
import im.vector.app.features.media.ImageContentRenderer
import im.vector.app.features.media.SendingMediaGate
import im.vector.app.features.media.VideoContentRenderer
import im.vector.app.features.settings.VectorPreferences
import im.vector.lib.strings.CommonStrings
import org.matrix.android.sdk.api.debug.DebugLog
import org.matrix.android.sdk.api.extensions.orFalse
import org.matrix.android.sdk.api.extensions.tryOrNull
import org.matrix.android.sdk.api.query.QueryStringValue
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.events.model.RelationType
import org.matrix.android.sdk.api.session.events.model.getRelationContent
import org.matrix.android.sdk.api.session.events.model.isAttachmentMessage
import org.matrix.android.sdk.api.session.events.model.toModel
import org.matrix.android.sdk.api.session.getRoom
import org.matrix.android.sdk.api.session.room.model.Membership
import org.matrix.android.sdk.api.session.room.model.ReadReceipt
import org.matrix.android.sdk.api.session.room.model.RoomHistoryVisibility
import org.matrix.android.sdk.api.session.room.model.RoomHistoryVisibilityContent
import org.matrix.android.sdk.api.session.room.model.RoomMemberContent
import org.matrix.android.sdk.api.session.room.model.RoomSummary
import org.matrix.android.sdk.api.session.room.model.message.MessageAudioContent
import org.matrix.android.sdk.api.session.room.model.message.MessageContentWithFormattedBody
import org.matrix.android.sdk.api.session.room.model.message.MessageImageInfoContent
import org.matrix.android.sdk.api.session.room.model.message.MessageVideoContent
import org.matrix.android.sdk.api.session.room.model.message.getForwardedInfo
import org.matrix.android.sdk.api.session.room.model.message.isForward
import org.matrix.android.sdk.api.session.room.timeline.Timeline
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import org.matrix.android.sdk.api.session.room.timeline.getLastMessageContent
import org.matrix.android.sdk.api.util.RoomOpenTrace
import timber.log.Timber
import javax.inject.Inject

class TimelineEventController @Inject constructor(
        private val dateFormatter: VectorDateFormatter,
        private val vectorPreferences: VectorPreferences,
        private val contentUploadStateTrackerBinder: ContentUploadStateTrackerBinder,
        private val contentDownloadStateTrackerBinder: ContentDownloadStateTrackerBinder,
        private val timelineItemFactory: TimelineItemFactory,
        private val timelineMediaSizeProvider: TimelineMediaSizeProvider,
        private val mergedHeaderItemFactory: MergedHeaderItemFactory,
        private val session: Session,
        @TimelineEventControllerHandler
        private val backgroundHandler: Handler,
        private val timelineEventVisibilityHelper: TimelineEventVisibilityHelper,
        private val readReceiptsItemFactory: ReadReceiptsItemFactory,
        private val reactionListFactory: ReactionsSummaryFactory,
        private val sendingMediaGate: SendingMediaGate,
        private val avatarRenderer: AvatarRenderer,
        private val permalinkEventResolver: PermalinkEventResolver,
        private val matrixItemColorProvider: MatrixItemColorProvider,
) : EpoxyController(backgroundHandler, backgroundHandler), Timeline.Listener, EpoxyController.Interceptor {

    private companion object {
        // Rows from the live edge whose day separators DATEDBG reports.
        private const val DATE_LOG_DEPTH = 15

        // Keeps a pass under ~0.5s (~13ms/model build + ~150ms fixed epoxy overhead), so a message sent
        // while a bulk reveal is trickling in waits at most one short pass to render.
        private const val MAX_MODEL_BUILDS_PER_PASS = 20

        // The count budget assumes cheap models, but on slow hardware a formatted message costs
        // 40-80ms to build — 20 of those is well over a second of blank timeline on room open. Cap
        // measured build time per pass too, tighter in performance mode, so the first models
        // (newest-first = the visible screen) are delivered quickly and the rest trickle in.
        private val maxBuildNanosPerPass: Long
            get() = if (PerformanceMode.enabled) 250_000_000L else 500_000_000L

        // Budget for the pass that paints a room's first frame: about a screenful, not the whole window.
        private const val FIRST_PAINT_BUILD_NANOS = 150_000_000L

        // Built before FIRST_PAINT_BUILD_NANOS applies: the first (cold) build alone can exceed it, which
        // painted a single message under the backward spinner.
        private const val FIRST_PAINT_MIN_BUILDS = 10

        // Builds faster than this are "cheap" (hidden/redacted/notice items) and don't count against the
        // per-pass count cap — the time budget bounds them instead.
        private const val EXPENSIVE_BUILD_NANOS = 4_000_000L

        // Fields a caption edit is allowed to touch; anything else differing means the media changed.
        private val CAPTION_MUTABLE_KEYS = setOf("body", "filename", "formatted_body", "format", "m.mentions", "m.relates_to", "m.new_content")
    }

    /**
     * This is a partial state of the RoomDetailViewState.
     */
    data class PartialState(
            val unreadState: UnreadState = UnreadState.Unknown,
            val highlightedEventId: String? = null,
            val highlightNonce: Long = 0,
            val roomSummary: RoomSummary? = null,
            val rootThreadEventId: String? = null,
            val canSendReaction: Boolean = false,
    ) {

        constructor(state: RoomDetailViewState) : this(
                unreadState = state.unreadState,
                highlightedEventId = state.highlightedEventId,
                highlightNonce = state.highlightNonce,
                roomSummary = state.asyncRoomSummary(),
                canSendReaction = state.actionPermissions.canReact,
                rootThreadEventId = state.rootThreadEventId,
        )

        fun isFromThreadTimeline(): Boolean = rootThreadEventId != null
    }

    interface Callback :
            BaseCallback,
            ReactionPillCallback,
            AvatarCallback,
            ThreadCallback,
            UrlClickCallback,
            ReadReceiptsCallback,
            InReplyToClickCallback,
            PreviewUrlCallback {
        fun onLoadMore(direction: Timeline.Direction)
        fun onEventInvisible(event: TimelineEvent)
        fun onEventVisible(event: TimelineEvent)
        fun onRoomCreateLinkClicked(url: String)
        fun onEncryptedMessageClicked(informationData: MessageInformationData, view: View)
        fun onImageMessageClicked(
                messageImageContent: MessageImageInfoContent,
                mediaData: ImageContentRenderer.Data,
                view: View,
                inMemory: List<AttachmentData>
        )

        fun onVideoMessageClicked(messageVideoContent: MessageVideoContent, mediaData: VideoContentRenderer.Data, view: View, inMemory: List<AttachmentData>)

        /** Long-press on one tile of an MSC4274 gallery: open item-scoped actions. */
        fun onGalleryItemLongClicked(informationData: MessageInformationData, itemIndex: Int): Boolean

        fun onPollOptionLongClicked(pollStartEventId: String, optionId: String, optionAnswer: String): Boolean

        //        fun onFileMessageClicked(eventId: String, messageFileContent: MessageFileContent)
//        fun onAudioMessageClicked(messageAudioContent: MessageAudioContent)
        fun onEditedDecorationClicked(informationData: MessageInformationData)

        // TODO move all callbacks to this?
        fun onTimelineItemAction(itemAction: RoomDetailAction)

        // Introduce ViewModel scoped component (or Hilt?)
        fun getPreviewUrlRetriever(): PreviewUrlRetriever

        fun getPgpDecryptionRetriever(): PgpDecryptionRetriever

        fun getReplyPreviewRetriever(): ReplyPreviewRetriever

        fun onAudioMessageClicked(data: AudioGalleryData) = Unit

        fun onVoiceControlButtonClicked(stableId: String, eventId: String, messageAudioContent: MessageAudioContent)
        fun onVoiceWaveformTouchedUp(eventId: String, duration: Int, percentage: Float)
        fun onVoiceWaveformMovedTo(eventId: String, duration: Int, percentage: Float)

        fun onAudioSeekBarMovedTo(eventId: String, duration: Int, percentage: Float)

        fun onAddMoreReaction(event: TimelineEvent)
    }

    interface ReactionPillCallback {
        fun onClickOnReactionPill(informationData: MessageInformationData, reaction: String, on: Boolean)
        fun onLongClickOnReactionPill(informationData: MessageInformationData, reaction: String)
    }

    interface BaseCallback {
        fun onEventCellClicked(informationData: MessageInformationData, messageContent: Any?, view: View)
        fun onEventLongClicked(informationData: MessageInformationData, messageContent: Any?, view: View): Boolean
        fun onEventDoubleTapped(informationData: MessageInformationData) {}
    }

    interface AvatarCallback {
        fun onAvatarClicked(informationData: MessageInformationData)
        fun onMemberNameClicked(informationData: MessageInformationData)
    }

    interface ThreadCallback {
        fun onThreadSummaryClicked(eventId: String, isRootThreadEvent: Boolean): Boolean
    }

    interface ReadReceiptsCallback {
        fun onReadReceiptsClicked(readReceipts: List<ReadReceiptData>)
        fun onReadMarkerVisible()
    }

    interface UrlClickCallback {
        fun onUrlClicked(url: String, title: String): Boolean
        fun onUrlLongClicked(url: String): Boolean
    }

    interface InReplyToClickCallback {
        fun onRepliedToEventClicked(sourceEventId: String?, targetEventId: String)
    }

    interface PreviewUrlCallback {
        fun onPreviewUrlClicked(url: String)
        fun onPreviewUrlCloseClicked(eventId: String, url: String)
        fun onPreviewUrlImageClicked(sharedView: View?, mxcUrl: String?, title: String?)
    }

    // Map eventId to adapter position.
    // Guarded by positionsLock, NOT the modelCache lock: a build pass holds modelCache for up to
    // seconds on slow hardware, and these positions are read from the main thread while scrolling
    // (pinned banner, jump-to-reply) — blocking there froze the UI for the whole pass.
    private val adapterPositionMapping = HashMap<String, Int>()

    @Volatile
    private var buildFocusEventId: String? = null

    /** Hint from the UI: the event the viewport currently sits at (null when at the live edge). */
    fun setBuildFocusEventId(eventId: String?) {
        buildFocusEventId = eventId
    }

    // A drag-select looks up every row it passes on every frame. The snapshot is only ever replaced
    // whole, never mutated, so its identity keys the index.
    @Volatile private var snapshotIndex: Pair<List<TimelineEvent>, Map<String, TimelineEvent>>? = null

    fun selectionSnapshot(): List<TimelineEvent> = currentSnapshot

    fun findEventInSnapshot(eventId: String?): TimelineEvent? {
        eventId ?: return null
        val snapshot = currentSnapshot
        val index = snapshotIndex?.takeIf { it.first === snapshot }?.second
                ?: snapshot.associateBy { it.eventId }.also { snapshotIndex = snapshot to it }
        return index[eventId]
    }
    private val positionsLock = Any()
    private val timelineEventsGroups = TimelineEventsGroups()
    private val readReceiptsCache = ReadReceiptsCache()
    private val modelCache = arrayListOf<CacheItemData?>()

    // A pass hit its budget with events left to build; see addWhenLoading.
    @Volatile private var hasUnbuiltEvents = false
    @Volatile private var builtEventIds: Set<String> = emptySet()

    private data class AppliedPositions(
            val events: Map<String, Int>,
            val models: Map<Long, Int>,
            val readMarker: Int?,
    )

    private var appliedPositions: AppliedPositions? = null

    private fun appliedPositions(): AppliedPositions {
        appliedPositions?.let { return it }
        val events = HashMap<String, Int>()
        val models = HashMap<Long, Int>()
        var readMarker: Int? = null
        for (position in 0 until adapter.itemCount) {
            val model = adapter.getModelAtPosition(position)
            models[model.id()] = position
            if (model is TimelineReadMarkerItem) readMarker = position
            if (model is ItemWithEvents && model.isVisible()) {
                model.getEventIds().forEach { events[it] = position }
            }
        }
        return AppliedPositions(events, models, readMarker).also { appliedPositions = it }
    }

    fun findEventPositionInAdapter(eventId: String): Int? = appliedPositions().events[eventId]

    fun highlightVisibleEvent(recyclerView: RecyclerView, eventId: String, nonce: Long) {
        val position = findEventPositionInAdapter(eventId) ?: return
        val holder = recyclerView.findViewHolderForAdapterPosition(position) as? EpoxyViewHolder ?: return
        val layout = recyclerView.layoutManager ?: return
        val view = holder.itemView
        if (layout.getDecoratedTop(view) >= recyclerView.height - recyclerView.paddingBottom ||
                layout.getDecoratedBottom(view) <= recyclerView.paddingTop) return
        val model = holder.model as? BaseEventItem<*> ?: return
        if (eventId !in model.getEventIds()) return
        val eventHolder = holder.holder as? BaseEventItem.BaseHolder ?: return
        model.showHighlight(eventHolder, nonce)
    }

    fun findModelPositionInAdapter(modelId: Long): Int? = appliedPositions().models[modelId]

    fun findReadMarkerPositionInAdapter(eventId: String): Int? = appliedPositions().readMarker?.takeIf { position ->
        (adapter.getModelAtPosition(position) as? TimelineReadMarkerItem)?.fadeKey == eventId
    }

    // Per-snapshot O(n) work (reverse preprocess, displayable-neighbour arrays, receipts) is identical across
    // the multiple budget-limited build passes over one snapshot; recomputing it each pass was the bulk of the
    // per-pass cost on a big (e.g. redaction-heavy) window. Cache it, keyed on the snapshot + partial-state
    // identity — any structural change replaces currentSnapshot wholesale (see submitSnapshot), so identity is
    // a sound key.
    private var processedSnapshot: List<TimelineEvent>? = null
    private var processedPartialState: PartialState? = null

    // A collapse toggle mutates run visibility without changing the snapshot; bumping the factory's
    // generation invalidates this cache so the runs/collapsed-set/neighbours recompute.
    private var processedCollapseGeneration: Int = -1
    private var cachedPrevDisplayable: Array<TimelineEvent?> = emptyArray()
    private var cachedNextDisplayable: Array<TimelineEvent?> = emptyArray()
    private var cachedReceiptsByEvent: Map<String, List<ReadReceipt>> = emptyMap()
    private var cachedLastSentWithoutRr: String? = null

    // Volatile: replaced wholesale on the background thread, read (never mutated) from main-thread
    // position lookups under positionsLock only.
    @Volatile private var currentSnapshot: List<TimelineEvent> = emptyList()
    private var inSubmitList: Boolean = false
    private var hasReachedInvite: Boolean = false
    private var hasUTD: Boolean = false
    @Volatile private var positionOfReadMarker: Int? = null
    private var partialState: PartialState = PartialState()
    private var forcedVisibleEditIds: Set<String> = emptySet()

    var callback: Callback? = null
    var timeline: Timeline? = null

    private val permalinkSenderListener = PermalinkEventResolver.Listener {
        invalidateEventCachesLinkingTo(it)
        callback?.getReplyPreviewRetriever()?.onPermalinkSenderResolved(it)
    }

    private val listUpdateCallback = object : ListUpdateCallback {

        override fun onChanged(position: Int, count: Int, payload: Any?) {
            synchronized(modelCache) {
                assertUpdateCallbacksAllowed()
                Timber.v(
                        "listUpdateCallback.onChanged(position: $position, count: $count). " +
                                "\ncurrentSnapshot has size of ${currentSnapshot.size} items"
                )
                (position until position + count).forEach {
                    // Invalidate cache
                    invalidateAt(it)
                }
                // Neighbours whose grouping depends on a changed event rebuild via the content-aware
                // neighbour check in buildCacheItemsIfNeeded. Positions here are intermediate diff-dispatch
                // coordinates, so any lookup into currentSnapshot from this callback would be off by the
                // batch's pending inserts/removes.
                requestModelBuild()
            }
        }

        override fun onMoved(fromPosition: Int, toPosition: Int) {
            synchronized(modelCache) {
                assertUpdateCallbacksAllowed()
                Timber.v(
                        "listUpdateCallback.onMoved(fromPosition: $fromPosition, toPosition: $toPosition). " +
                                "\ncurrentSnapshot has size of ${currentSnapshot.size} items"
                )
                val model = modelCache.removeAt(fromPosition)
                modelCache.add(toPosition, model)
                requestModelBuild()
            }
        }

        override fun onInserted(position: Int, count: Int) {
            synchronized(modelCache) {
                assertUpdateCallbacksAllowed()
                Timber.v(
                        "listUpdateCallback.onInserted(position: $position, count: $count). " +
                                "\ncurrentSnapshot has size of ${currentSnapshot.size} items"
                )
                repeat(count) {
                    modelCache.add(position, null)
                }
                requestModelBuild()
            }
        }

        override fun onRemoved(position: Int, count: Int) {
            synchronized(modelCache) {
                assertUpdateCallbacksAllowed()
                Timber.v(
                        "listUpdateCallback.onRemoved(position: $position, count: $count). " +
                                "\ncurrentSnapshot has size of ${currentSnapshot.size} items"
                )
                repeat(count) {
                    modelCache.removeAt(position)
                }
                requestModelBuild()
            }
        }
    }

    private val interceptorHelper = TimelineControllerInterceptorHelper(
            ::positionOfReadMarker,
            adapterPositionMapping,
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    // A loader keeps its id across builds that add nothing beside it, so its visibility callback doesn't
    // re-fire then: a build that leaves a loader on screen asks for the next page here instead.
    private val loaderVisible = BooleanArray(Timeline.Direction.values().size)
    private val loaderRequestsMore = BooleanArray(Timeline.Direction.values().size)

    init {
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() { appliedPositions = null }
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) { appliedPositions = null }
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) { appliedPositions = null }
            override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) { appliedPositions = null }
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) { appliedPositions = null }
        })
        addInterceptor(this)
        addModelBuildListener { requestMoreFromVisibleLoaders() }
        requestModelBuild()
    }

    override fun intercept(models: MutableList<EpoxyModel<*>>) = synchronized(modelCache) {
        // positionsLock only around the (fast) mapping rebuild, so main-thread position lookups
        // wait at most this long — never a whole model-build pass.
        synchronized(positionsLock) {
            interceptorHelper.intercept(models, partialState.unreadState, timeline, callback, hasUnbuiltEvents)
        }
    }

    /**
     * Drop any cached model that references [eventId], either as the event itself or as a
     * reply target. Used to force a fresh build (e.g. after on-demand fetching the target of
     * an unresolved reply). Cheap to call — touches at most a handful of cache slots and only
     * triggers a model rebuild when something actually changed.
     */
    fun invalidateEventCache(eventId: String) = backgroundHandler.post {
        // On the build thread: the modelCache lock can be held for a whole build pass, so callers
        // (often the main thread, e.g. decrypt listeners) must never take it directly.
        synchronized(modelCache) {
            // The invalidated event may have changed CATEGORY (revealed/hidden, decrypted), which can
            // grow/split/collapse a merged run — the per-snapshot run structure must recompute too.
            processedSnapshot = null
            currentSnapshot.forEachIndexed { index, event ->
                if (index >= modelCache.size) return@forEachIndexed
                if (modelCache[index] == null) return@forEachIndexed
                if (event.eventId == eventId || event.root.getRelationContent()?.inReplyTo?.eventId == eventId) {
                    invalidateAt(index)
                }
            }
        }
        requestModelBuild()
    }

    /**
     * Batched [invalidateEventCache]: drop every cached model referencing any of [eventIds] in a
     * single locked pass + a single rebuild. A burst of PGP decrypts would otherwise call
     * invalidateEventCache once per event — each grabbing the model-build lock (contended with the
     * background build thread) and each scheduling another full rebuild, which convoys the main
     * thread into an ANR.
     */
    /** Runs regrouped by a reveal/hide start expanded; see [MergedHeaderItemFactory.expandRunsContaining]. */
    fun keepRunsExpandedFor(eventIds: Collection<String>) {
        mergedHeaderItemFactory.expandRunsContaining(eventIds)
    }

    fun invalidateEventCaches(eventIds: Collection<String>) {
        if (eventIds.isEmpty()) return
        val ids = eventIds.toHashSet()
        backgroundHandler.post {
            synchronized(modelCache) {
                // See invalidateEventCache: category changes must also regroup merged runs.
                processedSnapshot = null
                currentSnapshot.forEachIndexed { index, event ->
                    if (index >= modelCache.size) return@forEachIndexed
                    if (modelCache[index] == null) return@forEachIndexed
                    if (event.eventId in ids || event.timelineStableId() in ids || event.root.getRelationContent()?.inReplyTo?.eventId in ids) {
                        invalidateAt(index)
                    }
                }
            }
            requestModelBuild()
        }
    }

    fun invalidateProfileEventCaches(userIds: Collection<String>, refreshReplies: Boolean) {
        if (userIds.isEmpty()) return
        val ids = userIds.toHashSet()
        invalidateCachedWhere { event ->
            event.senderInfo.userId in ids ||
                    (refreshReplies && event.root.getRelationContent()?.inReplyTo?.eventId != null) ||
                    event.forwardedSenderId() in ids
        }
    }

    /** Rebuild forwards whose original sender is one of [userIds], once something about them is known. */
    fun invalidateForwardsFrom(userIds: Set<String>) {
        if (userIds.isEmpty()) return
        invalidateCachedWhere { event -> event.forwardedSenderId() in userIds }
    }

    private fun invalidateCachedWhere(predicate: (TimelineEvent) -> Boolean) = backgroundHandler.post {
        var dirty = false
        synchronized(modelCache) {
            currentSnapshot.forEachIndexed { index, event ->
                if (index >= modelCache.size) return@forEachIndexed
                if (modelCache[index] == null) return@forEachIndexed
                if (predicate(event)) {
                    invalidateAt(index)
                    dirty = true
                }
            }
        }
        if (dirty) requestModelBuild()
    }

    /**
     * Drop only the cached models of events that are replies, then rebuild. A reply's preview header
     * renders the replied-to message's plaintext via the shared PgpDecryptor (peeked at bind time),
     * so when an off-timeline decrypt finishes only reply items need re-binding — invalidating the
     * whole cache here would rebuild + rebind every visible item and jank the main thread.
     */
    fun invalidateReplyEventCaches() = backgroundHandler.post {
        var dirty = false
        synchronized(modelCache) {
            currentSnapshot.forEachIndexed { index, event ->
                if (index >= modelCache.size) return@forEachIndexed
                if (modelCache[index] == null) return@forEachIndexed
                if (event.root.getRelationContent()?.inReplyTo?.eventId != null) {
                    invalidateAt(index)
                    dirty = true
                }
            }
        }
        if (dirty) requestModelBuild()
    }

    /**
     * Drop the cached models of messages whose text links to [targetEventId], then rebuild, so a
     * message-link pill re-renders once [PermalinkEventResolver] has resolved its sender.
     */
    private fun invalidateEventCachesLinkingTo(targetEventId: String) = backgroundHandler.post {
        // Both the bare id and its percent-encoded form start after the sigil.
        val needle = targetEventId.removePrefix("$")
        var dirty = false
        synchronized(modelCache) {
            currentSnapshot.forEachIndexed { index, event ->
                if (index >= modelCache.size) return@forEachIndexed
                if (modelCache[index] == null) return@forEachIndexed
                if (event.linksTo(needle)) {
                    invalidateAt(index)
                    dirty = true
                }
            }
        }
        if (dirty) requestModelBuild()
    }

    private fun TimelineEvent.linksTo(needle: String): Boolean {
        val content = getLastMessageContent() ?: return false
        return content.body.contains(needle) ||
                (content as? MessageContentWithFormattedBody)?.formattedBody?.contains(needle).orFalse()
    }

    /** Rebuild every cached model, keeping the built ones on screen meanwhile. Used after a PGP OpenKeychain
     * interaction so all visible PGP items re-request decryption. Heavy, so reserved for rare one-shot events. */
    fun invalidateAllCache() = backgroundHandler.post {
        synchronized(modelCache) {
            processedSnapshot = null
            // Stale rather than null: an emptied cache renders like a fresh room open, a few rows under the
            // backward spinner, until the budgeted passes catch up.
            for (i in modelCache.indices) {
                invalidateAt(i)
            }
        }
        requestModelBuild()
    }

    fun update(viewState: RoomDetailViewState) = PerfTrace.time("timeline.controller.update") {
        val newPartialState = PartialState(viewState)
        val canAddReaction = newPartialState.canSendReaction && newPartialState.roomSummary?.membership == Membership.JOIN
        if (reactionListFactory.canAddReaction != canAddReaction) {
            reactionListFactory.canAddReaction = canAddReaction
            if (!canAddReaction) reactionListFactory.clearPendingToggles()
            invalidateAllCache()
        }
        if (newPartialState != partialState) {
            partialState = newPartialState
            requestModelBuild()
        }
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        timeline?.addListener(this)
        timelineMediaSizeProvider.recyclerView = recyclerView
        timelineMediaSizeProvider.onMaxSizeChanged = { invalidateAllCache() }
        reactionListFactory.onRequestBuild = { requestModelBuild() }
        sendingMediaGate.onRequestBuild = { requestModelBuild() }
        permalinkEventResolver.addListener(permalinkSenderListener)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        timelineMediaSizeProvider.recyclerView = null
        timelineMediaSizeProvider.onMaxSizeChanged = null
        contentUploadStateTrackerBinder.clear()
        contentDownloadStateTrackerBinder.clear()
        timeline?.removeListener(this)
        reactionListFactory.onRequestBuild = null
        sendingMediaGate.onRequestBuild = null
        permalinkEventResolver.removeListener(permalinkSenderListener)
        super.onDetachedFromRecyclerView(recyclerView)
    }

    override fun buildModels() {
        PerfTrace.time("timeline.buildModels") { buildModelsInner() }
        synchronized(modelCache) {
            builtEventIds = modelCache.mapNotNullTo(HashSet()) { it?.eventId }
        }
    }

    private fun buildModelsInner() {
        // NONE is a world-readable preview (PeekedRoom); LEAVE/BAN is a kicked/banned room kept
        // browsable up to the removal; INVITE renders whatever preview history is available
        // (empty for a plain invite, whose full-screen invite view covers the timeline anyway).
        val membership = partialState.roomSummary?.membership
        if (membership != Membership.JOIN && membership != Membership.NONE &&
                membership != Membership.LEAVE && membership != Membership.BAN &&
                membership != Membership.INVITE) {
            return
        }
        val timelineModels = getModels()
        if (!firstNonEmptyModelsTraced && timelineModels.isNotEmpty()) {
            firstNonEmptyModelsTraced = true
            RoomOpenTrace.stage("models.firstNonEmpty", "n=${timelineModels.size} snapshot=${currentSnapshot.size} unbuilt=$hasUnbuiltEvents")
        }
        // Each loader's id follows the row next to it. RecyclerView anchors layout on the child nearest the
        // bottom, so a loader that outlives rows being inserted beside it drags the viewport along with it;
        // a fresh id hands the anchor to a message instead. Builds that add nothing there keep the loader
        // bound, so its spinner isn't restarted on every pass.
        val showingForwardLoader = LoadingItem_()
                .id("forward_loading_item_${timelineModels.firstOrNull()?.id()}")
                .setVisibilityStateChangedListener(Timeline.Direction.FORWARDS)
                .addWhenLoading(Timeline.Direction.FORWARDS)
        if (!showingForwardLoader) {
            val typingUsers = partialState.roomSummary?.typingUsers.orEmpty()
            val typingItem = TypingItem_().id("typing_view").avatarRenderer(avatarRenderer).users(typingUsers)
                    .roomId(partialState.roomSummary?.roomId)
            add(typingItem)
        }
        add(timelineModels)
        if (hasReachedInvite && hasUTD) {
            return
        }
        // Avoid displaying two loaders if there is no elements between them
        val showBackwardsLoader = !showingForwardLoader || timelineModels.isNotEmpty()
        // With events still unbuilt the list is shorter than what is loaded, so this loader must not request
        // history the timeline hasn't rendered yet — but it still has to be ADDED, or the list just ends at
        // the oldest built message and a scroll to the top stops there with no spinner and nothing above it.
        val showingBackwardLoader = LoadingItem_()
                .id("backward_loading_item_${timelineModels.lastOrNull()?.id()}")
                .setVisibilityStateChangedListener(Timeline.Direction.BACKWARDS, requestsMore = !hasUnbuiltEvents)
                .showLoader(showBackwardsLoader)
                .addWhenLoading(Timeline.Direction.BACKWARDS)
        if (!showingBackwardLoader && !hasUnbuiltEvents) addHistoryStartItem()
    }

    // Reaching the room start without its create event means the server withheld what came before.
    private fun addHistoryStartItem() {
        if (partialState.isFromThreadTimeline()) return
        val snapshot = currentSnapshot
        val oldest = snapshot.lastOrNull() ?: return
        if (snapshot.any { it.root.type == EventType.STATE_ROOM_CREATE }) return
        val visibility = session.getRoom(oldest.roomId)
                ?.stateService()
                ?.getStateEvent(EventType.STATE_ROOM_HISTORY_VISIBILITY, QueryStringValue.IsEmpty)
                ?.content.toModel<RoomHistoryVisibilityContent>()
                ?.historyVisibility
        TimelineHistoryStartItem_()
                .id("history_start")
                .reasonRes(
                        when (visibility) {
                            RoomHistoryVisibility.JOINED -> CommonStrings.timeline_history_unavailable_before_join
                            RoomHistoryVisibility.INVITED -> CommonStrings.timeline_history_unavailable_before_invite
                            else -> 0
                        }
                )
                .addTo(this)
    }

// Timeline.LISTENER ***************************************************************************

    // A backstacked room keeps its RecyclerView attached, so its controller keeps receiving snapshots
    // and re-running full model passes for a screen nobody sees — doubling (or worse) the shared epoxy
    // thread's load. The fragment pauses us while stopped; the latest snapshot is replayed on restart.
    private val isPaused = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var pendingPausedSnapshot: List<TimelineEvent>? = null

    @Volatile private var firstSnapshotTraced = false
    @Volatile private var firstNonEmptySnapshotTraced = false
    @Volatile private var firstNonEmptyModelsTraced = false

    /** True once a build pass has emitted real timeline items, so the fragment can time the first paint. */
    val hasBuiltTimelineModels: Boolean get() = firstNonEmptyModelsTraced

    fun setPaused(paused: Boolean) {
        isPaused.set(paused)
        if (!paused) {
            pendingPausedSnapshot?.let {
                pendingPausedSnapshot = null
                submitSnapshot(it)
            }
        }
    }

    override fun onTimelineUpdated(snapshot: List<TimelineEvent>) {
        val head = snapshot.take(3).joinToString { "${it.eventId}(${it.root.sendState})" }
        if ("${snapshot.size} $head" != loggedSnapshotHead) {
            loggedSnapshotHead = "${snapshot.size} $head"
            Timber.i("DATEDBG ${partialState.roomSummary?.roomId} snapshot size=${snapshot.size} newest=$head paused=${isPaused.get()}")
        }
        if (isPaused.get()) {
            pendingPausedSnapshot = snapshot
        } else {
            submitSnapshot(snapshot)
        }
    }

    private fun submitSnapshot(newSnapshot: List<TimelineEvent>) {
        if (!firstSnapshotTraced) {
            firstSnapshotTraced = true
            RoomOpenTrace.stage("snapshot.first", "n=${newSnapshot.size}")
        }
        if (!firstNonEmptySnapshotTraced && newSnapshot.isNotEmpty()) {
            firstNonEmptySnapshotTraced = true
            RoomOpenTrace.stage("snapshot.firstNonEmpty", "n=${newSnapshot.size}")
        }
        // Update is triggered on any DB change
        backgroundHandler.post {
            inSubmitList = true
            val diffCallback = TimelineEventDiffUtilCallback(currentSnapshot, newSnapshot)
            currentSnapshot = newSnapshot
            Timber.v("Submit a new snapshot of ${currentSnapshot.size} items.")
            val diffResult = PerfTrace.time("timeline.snapshotDiff") { DiffUtil.calculateDiff(diffCallback) }
            diffResult.dispatchUpdatesTo(listUpdateCallback)
            requestDelayedModelBuild(0)
            inSubmitList = false
        }
    }

    /** Invalidate the model at [index], keeping the built one on screen until the rebuild replaces it. */
    private fun invalidateAt(index: Int) {
        modelCache[index] = modelCache[index]?.copy(isStale = true)
    }

    private fun assertUpdateCallbacksAllowed() {
        require(inSubmitList || Looper.myLooper() == backgroundHandler.looper)
    }

    private fun getModels(): List<EpoxyModel<*>> {
        buildCacheItemsIfNeeded()
        val models = ArrayList<EpoxyModel<*>>(modelCache.size)
        val renderCount = renderCount()
        // Receipts on a collapsed run's members move onto its header as a single row rather than vanishing
        // with the events.
        val collapsedReceipts = CollapsedReceipts()
        // The run header (with its collapse toggle) sits at the oldest member = top of the group. For a
        // group taller than the screen, drop a matching "collapse" footer at the newest member = bottom
        // edge, so it stays reachable. Iteration is newest-first, so the newest member is seen first.
        var footerRunAnchor: Long? = null
        var topRenderedPosition = -1
        var topRenderedHasDay = false
        for (position in 0 until renderCount) {
            val cacheItemData = modelCache[position]
            val collapsed = cacheItemData != null && mergedHeaderItemFactory.isCollapsed(cacheItemData.localId)
            val eventModel = cacheItemData?.eventModel?.takeUnless { collapsed }
            if (collapsed) {
                val roomId = currentSnapshot.getOrNull(position)?.roomId
                cacheItemData?.readReceiptsItem?.let { item ->
                    if (roomId != null) collapsedReceipts.add(item, roomId, cacheItemData.enrichedReceipts.orEmpty())
                }
            } else {
                // A visible event past a run with no header to hoist onto takes its receipts, so they aren't
                // carried into the next run. Hidden events (empty placeholders) sit inside runs and don't end them.
                if (eventModel != null && (eventModel as? ItemWithEvents)?.isVisible() != false) {
                    collapsedReceipts.flushInto(models)
                }
                cacheItemData?.readReceiptsItem?.let { models.add(it) }
            }
            val runAnchor = if (eventModel != null) mergedHeaderItemFactory.expandedRunAnchorOf(cacheItemData.localId) else null
            if (runAnchor != footerRunAnchor) {
                runAnchor?.let { anchor ->
                    mergedHeaderItemFactory.createCollapseFooter(anchor) { requestModelBuild() }?.let { models.add(it) }
                }
                footerRunAnchor = runAnchor
            }
            eventModel?.let { models.add(it) }
            cacheItemData?.mergedHeaderModel?.let { header ->
                collapsedReceipts.flushInto(models)
                models.add(header)
            }
            val hasContent = eventModel != null || cacheItemData?.mergedHeaderModel != null
            val dayModel = cacheItemData?.formattedDayModel?.takeIf { hasContent }
            dayModel?.let { models.add(it) }
            if (hasContent) {
                topRenderedPosition = position
                topRenderedHasDay = dayModel != null
            }
        }
        // A day separator belongs to the oldest event of its day, so a list cut short (build budget, or
        // history still loading above) ends mid-day with no date at the top. Date the topmost item too.
        if (topRenderedPosition >= 0 && !topRenderedHasDay) {
            currentSnapshot.getOrNull(topRenderedPosition)?.let {
                models.add(buildDaySeparatorItem(it.root.originServerTs, idPrefix = "top_"))
            }
        }
        logDaySeparators(renderCount, topRenderedPosition, topRenderedHasDay)
        return models
    }

    private var loggedDaySeparators: String? = null
    @Volatile private var loggedSnapshotHead: String? = null

    /** Change-only: which of the newest rows carry a day separator, and why. */
    private fun logDaySeparators(renderCount: Int, topRenderedPosition: Int, topRenderedHasDay: Boolean) {
        val separators = (0 until minOf(renderCount, DATE_LOG_DEPTH)).mapNotNull { position ->
            modelCache[position]?.formattedDayModel ?: return@mapNotNull null
            val event = currentSnapshot.getOrNull(position) ?: return@mapNotNull null
            val older = currentSnapshot.nextOrNull(position)
            "p$position ${event.eventId}(${event.root.getClearType()},${event.root.sendState},ts=${event.root.originServerTs}) " +
                    "older=${older?.eventId}(${older?.root?.getClearType()},ts=${older?.root?.originServerTs})"
        }
        val top = if (topRenderedPosition in 0 until DATE_LOG_DEPTH && !topRenderedHasDay) "p$topRenderedPosition" else null
        val signature = "$separators top=$top cut=${renderCount < modelCache.size} inviteCutoff=${hasReachedInvite && hasUTD}"
        if (signature == loggedDaySeparators) return
        loggedDaySeparators = signature
        Timber.i(
                "DATEDBG ${partialState.roomSummary?.roomId} snapshot=${currentSnapshot.size} rendered=$renderCount/${modelCache.size} " +
                        "unbuilt=$hasUnbuiltEvents invite=$hasReachedInvite utd=$hasUTD newest=" +
                        currentSnapshot.take(3).joinToString { "${it.eventId}(${it.root.sendState})" } +
                        " separators=$separators topSeparator=$top"
        )
    }

    private inner class CollapsedReceipts {
        private var first: ReadReceiptsItem? = null
        private var roomId: String? = null
        private val receipts = ArrayList<ReadReceipt>()
        private var count = 0

        fun add(item: ReadReceiptsItem, roomId: String, itemReceipts: List<ReadReceipt>) {
            if (first == null) {
                first = item
                this.roomId = roomId
            }
            receipts.addAll(itemReceipts)
            count++
        }

        fun flushInto(models: MutableList<EpoxyModel<*>>) {
            val item = first ?: return
            val merged = if (count == 1) {
                item
            } else {
                readReceiptsItemFactory.create(item.eventId, roomId!!, receipts, callback, partialState.isFromThreadTimeline())
            }
            merged?.let { models.add(it) }
            first = null
            roomId = null
            receipts.clear()
            count = 0
        }
    }

    private fun renderCount(): Int {
        if (!hasUnbuiltEvents || partialState.highlightedEventId != null || buildFocusEventId != null) return modelCache.size
        // Merged-run anchors may be built beyond the budget; they must not appear across an unbuilt live-edge gap.
        return modelCache.indexOfFirst { it == null }.takeIf { it >= 0 } ?: modelCache.size
    }

    // True when [event] is the oldest event of ANY merged run (redacted, hidden, membership/ACL/image-pack,
    // room-creation). Its build is what collapses the run, so it must bypass the per-pass build budget —
    // otherwise the run shows expanded until a later pass catches up (the compact<->expand flicker).
    private fun isMergedRunStart(event: TimelineEvent): Boolean {
        return mergedHeaderItemFactory.isMergedAnchor(event.localId)
    }

    private fun buildCacheItemsIfNeeded() = synchronized(modelCache) {
        hasUTD = false
        hasReachedInvite = false
        if (modelCache.isEmpty()) {
            return
        }
        var numberOfEventsToBuild = 0
        val animateReactionChanges = vectorPreferences.animateReactionChanges()
        val perfEnabled = PerfTrace.isEnabled
        // Reuse the per-snapshot O(n) work across budget passes over the same (unchanged) snapshot. A collapse
        // toggle bumps the factory's generation, invalidating this so runs + collapsed-set + neighbours redo.
        val processStable = processedSnapshot === currentSnapshot && processedPartialState === partialState &&
                processedCollapseGeneration == mergedHeaderItemFactory.collapseGeneration
        if (perfEnabled && !processStable) {
            PerfTrace.report(
                    "timeline.process.miss snapshot=${processedSnapshot !== currentSnapshot} " +
                            "partialState=${processedPartialState !== partialState} " +
                            "collapseGen=${processedCollapseGeneration != mergedHeaderItemFactory.collapseGeneration}",
                    0,
            )
        }
        val processStart = if (perfEnabled && !processStable) System.nanoTime() else 0L
        if (!processStable) {
            var p = if (perfEnabled) System.nanoTime() else 0L
            fun lap(): Long = if (!perfEnabled) 0L else (System.nanoTime() - p).also { p = System.nanoTime() } / 1_000_000
            preprocessReverseEvents()
            val reverseMs = lap()
            forcedVisibleEditIds = computeRejectedMediaEdits()
            val mediaEditMs = lap()
            // Derive all merged runs + the collapsed-id set from scratch before neighbours (which exclude
            // collapsed members) and the build loop (which reads isCollapsed / isMergedAnchor). Reuse the
            // per-position "shown" flags it computes so neighbours don't re-run shouldShowEvent.
            val shown = mergedHeaderItemFactory.updateRuns(currentSnapshot, partialState, forcedVisibleEditIds)
            val runsMs = lap()
            cachedReceiptsByEvent = readReceiptsCache.receiptsByEvent()
            val receiptsMs = lap()
            cachedLastSentWithoutRr = searchLastSentEventWithoutReadReceipts(cachedReceiptsByEvent)
            val lastSentMs = lap()
            // Nearest displayable neighbours, precomputed in O(n) — was a per-event subList scan (O(n²)).
            val (prev, next) = computeDisplayableNeighbours(shown)
            val neighboursMs = lap()
            cachedPrevDisplayable = prev
            cachedNextDisplayable = next
            processedSnapshot = currentSnapshot
            processedPartialState = partialState
            processedCollapseGeneration = mergedHeaderItemFactory.collapseGeneration
            if (perfEnabled) {
                PerfTrace.report(
                        "timeline.process.phases n=${currentSnapshot.size} reverse=${reverseMs}ms mediaEdit=${mediaEditMs}ms " +
                                "runs=${runsMs}ms receipts=${receiptsMs}ms lastSent=${lastSentMs}ms neighbours=${neighboursMs}ms",
                        0,
                )
            }
        }
        val processNanos = if (perfEnabled && !processStable) System.nanoTime() - processStart else 0L
        val receiptsByEvent = cachedReceiptsByEvent
        val lastSentEventWithoutReadReceipts = cachedLastSentWithoutRr
        val prevDisplayableEvents = cachedPrevDisplayable
        val nextDisplayableEvents = cachedNextDisplayable
        var checkNanos = 0L
        var buildNanos = 0L
        var enrichNanos = 0L
        var enrichSkips = 0
        var buildBudgetExhausted = false
        // Build order is normally newest-first (position 0 = live edge, where a just-sent message sits).
        // After a jump-to-event, though, the snapshot spans live edge → target and the viewport is at the
        // target — deep in the list — so newest-first leaves everything around the target unbuilt (invisible)
        // for dozens of budgeted passes. Build outward from the highlight target, or failing that from the
        // viewport (fed by the fragment's scroll listener), so the user's area materializes first.
        // A jump lands the viewport deep in a freshly-loaded span, so build a big batch to fill it fast.
        val jumpIdx = partialState.highlightedEventId
                ?.let { id -> currentSnapshot.indexOfFirst { it.eventId == id } }
                ?.takeIf { it > 0 }
        val focusIdx = jumpIdx ?: buildFocusEventId
                ?.let { id -> currentSnapshot.indexOfFirst { it.eventId == id } }
                ?.takeIf { it > 0 }
        val buildOrder = if (focusIdx == null) (0 until modelCache.size).asSequence() else {
            (0 until modelCache.size).sortedBy { kotlin.math.abs(it - focusIdx) }.asSequence()
        }
        // The small per-pass budget exists so a just-sent message renders fast — a live-edge concern.
        // The 6× batch is ONLY for a jump (huge post-jump snapshot to fill). A mere scroll position must
        // keep the normal budget: expanding a large merged run at the viewport would otherwise build
        // thousands of members in one multi-second pass instead of a screenful at a time.
        // Nothing painted yet (room open): building the whole window first costs ~35ms a message of blank
        // screen, and everything past the first screenful is invisible anyway.
        val nothingOnScreenYet = modelCache.none { it?.eventModel != null }
        val maxBuildsThisPass = when {
            jumpIdx != null -> MAX_MODEL_BUILDS_PER_PASS * 6
            nothingOnScreenYet -> FIRST_PAINT_MIN_BUILDS
            else -> MAX_MODEL_BUILDS_PER_PASS
        }
        val minBuildsThisPass = if (jumpIdx == null && nothingOnScreenYet) FIRST_PAINT_MIN_BUILDS else 0
        var buildsThisPass = 0
        val maxNanosThisPass = when {
            jumpIdx != null -> maxBuildNanosPerPass * 6
            nothingOnScreenYet -> FIRST_PAINT_BUILD_NANOS
            else -> maxBuildNanosPerPass
        }
        buildOrder.forEach { position ->
            val event = currentSnapshot[position]
            val nextEvent = currentSnapshot.nextOrNull(position)
            var t0 = if (perfEnabled) System.nanoTime() else 0L
            val cached = modelCache[position]
            // Known-collapsed (from a prior pass's merged-header build) — an O(1) lookup, not a rescan. Its
            // model is never displayed (the run's header replaces it), so skip the expensive build.
            val isCollapsed = mergedHeaderItemFactory.isCollapsed(event.localId)
            // Should build if not cached or if model should be refreshed. A placeholder that is no longer
            // collapsed (run expanded) needs a real build; a real model that is now collapsed can stay
            // (getModels hides it anyway) so we don't waste a rebuild switching it to a placeholder.
            val neighboursChanged = cached != null && !cached.isCollapsedPlaceholder &&
                    (cached.builtPrevDisplayable != prevDisplayableEvents[position] ||
                            cached.builtNextDisplayable != nextDisplayableEvents[position])
            val needsBuild = cached == null || cached.isStale || cached.isCacheable(partialState) == false ||
                    reactionListFactory.needsRebuild(event) ||
                    neighboursChanged ||
                    (cached.isCollapsedPlaceholder && !isCollapsed)
            if (perfEnabled) checkNanos += System.nanoTime() - t0
            if (needsBuild && isCollapsed) {
                modelCache[position] = buildCollapsedPlaceholder(event, nextEvent)
                val itemCachedData = modelCache[position] ?: return@forEach
                modelCache[position] = itemCachedData.enrichWithModels(
                        event, nextEvent, currentSnapshot.prevOrNull(position), receiptsByEvent
                )
                return@forEach
            }
            // A model build is ~10-25ms (Markwon etc.), so a bulk reveal (room open, scroll-up) built for
            // seconds in one pass — and a message sent meanwhile couldn't render until the whole pass
            // finished. Build newest-first (position 0 = live edge, where a just-sent message sits) up to
            // a budget and finish the (older, off-screen) rest in follow-up passes.
            // Exception: an event that starts a merged run (oldest redacted/hidden event, whose older
            // neighbour is a normal event) must never be deferred — its build is what collapses the whole run
            // into one item. Deferring it leaves the run's events showing individually until a later pass,
            // which is the compacted<->expanded flicker when more redactions load in.
            if (needsBuild && !isMergedRunStart(event) && buildsThisPass >= minBuildsThisPass &&
                    (numberOfEventsToBuild >= maxBuildsThisPass || buildNanos >= maxNanosThisPass)) {
                buildBudgetExhausted = true
                return@forEach
            }
            if (needsBuild) {
                val prevEvent = currentSnapshot.prevOrNull(position)
                val prevDisplayableEvent = prevDisplayableEvents[position]
                val nextDisplayableEvent = nextDisplayableEvents[position]
                val timelineEventsGroup = timelineEventsGroups.getOrNull(event)
                val params = TimelineItemFactoryParams(
                        event = event,
                        lastEdit = event.annotations?.editSummary?.latestEdit,
                        prevEvent = prevEvent,
                        prevDisplayableEvent = prevDisplayableEvent,
                        nextEvent = nextEvent,
                        nextDisplayableEvent = nextDisplayableEvent,
                        partialState = partialState,
                        lastSentEventIdWithoutReadReceipts = lastSentEventWithoutReadReceipts,
                        callback = callback,
                        eventsGroup = timelineEventsGroup,
                        reactionsSummaryEvents = ReactionsSummaryEvents(
                                onAddMoreClicked = { reactionListFactory.onAddMoreClicked(callback, event) },
                                onShowLessClicked = { reactionListFactory.onShowLessClicked(event.eventId) },
                                onShowMoreClicked = { reactionListFactory.onShowMoreClicked(event.eventId) },
                                animateChanges = animateReactionChanges,
                        ),
                        forcedVisibleEventIds = forcedVisibleEditIds
                )
                t0 = System.nanoTime()
                modelCache[position] = buildCacheItem(params)
                val buildDelta = System.nanoTime() - t0
                buildNanos += buildDelta
                buildsThisPass++
                // Only expensive (formatted-message) builds count toward the per-pass count cap; cheap ones
                // (hidden, redacted, notices) are bounded by the time budget alone. Otherwise a big run of
                // cheap events (e.g. thousands of redactions) forces hundreds of passes before the real
                // content above them ever builds.
                if (buildDelta >= EXPENSIVE_BUILD_NANOS) numberOfEventsToBuild++
            }
            val itemCachedData = modelCache[position] ?: return@forEach
            // Then update with additional models if needed
            t0 = if (perfEnabled) System.nanoTime() else 0L
            val enriched = itemCachedData.enrichWithModels(
                    event, nextEvent, currentSnapshot.prevOrNull(position), receiptsByEvent
            )
            if (perfEnabled) {
                enrichNanos += System.nanoTime() - t0
                if (enriched === itemCachedData) enrichSkips++
            }
            modelCache[position] = enriched
        }
        hasUnbuiltEvents = buildBudgetExhausted
        if (buildBudgetExhausted) {
            // Cannot request from inside buildModels; queue it behind this pass on the same handler.
            backgroundHandler.post { requestDelayedModelBuild(0) }
        }
        if (perfEnabled) {
            PerfTrace.report(
                    "timeline.buildCache rebuilt=$numberOfEventsToBuild/${modelCache.size} " +
                            "check=${checkNanos / 1_000_000}ms enrich=${enrichNanos / 1_000_000}ms(skips=$enrichSkips) " +
                            "process=${processNanos / 1_000_000}ms(stable=$processStable) more=$buildBudgetExhausted",
                    buildNanos / 1_000_000,
            )
        }
    }

    // A media "edit" that swaps the file/thumbnail/metadata (anything but the caption) is refused as an
    // edit by the SDK, so it must not be hidden like a real edit — that would let a sender smuggle or
    // hide media through the edit mechanism. Surface those as standalone messages. The check mirrors the
    // SDK's EventEditValidator and is done directly against the loaded original, so it is immune to the
    // async aggregation timing (a normal caption edit never flashes as a duplicate).
    private fun computeRejectedMediaEdits(): Set<String> {
        val byId = currentSnapshot.associateBy { it.eventId }
        val rejected = HashSet<String>()
        for (event in currentSnapshot) {
            if (!event.root.isAttachmentMessage()) continue
            val relation = event.root.getRelationContent()?.takeIf { it.type == RelationType.REPLACE } ?: continue
            val original = relation.eventId?.let { byId[it] }?.root?.getClearContent() ?: continue
            @Suppress("UNCHECKED_CAST")
            val newContent = event.root.getClearContent()?.get("m.new_content") as? Map<String, Any?> ?: continue
            if (original.withoutCaptionFields() != newContent.withoutCaptionFields()) {
                rejected.add(event.eventId)
            }
        }
        return rejected
    }

    private fun Map<String, Any?>.withoutCaptionFields(): Map<String, Any?> = this - CAPTION_MUTABLE_KEYS

    // Nearest displayable event before / after each position, via one forward + one backward pass.
    private fun computeDisplayableNeighbours(shown: BooleanArray): Pair<Array<TimelineEvent?>, Array<TimelineEvent?>> {
        val size = currentSnapshot.size
        // A member collapsed into a merged run (its anchor included — that slot shows the header, not a
        // bubble) is no one's grouping neighbour, but the run's header still sits between its neighbours
        // on screen, so it breaks the chain: messages on either side each start a fresh group.
        val collapsed = BooleanArray(size) { mergedHeaderItemFactory.isCollapsed(currentSnapshot[it].localId) }
        val displayable = BooleanArray(size) { shown[it] && !collapsed[it] }
        val prev = arrayOfNulls<TimelineEvent>(size)
        var lastDisplayable: TimelineEvent? = null
        for (position in 0 until size) {
            if (collapsed[position]) lastDisplayable = null
            prev[position] = lastDisplayable
            if (displayable[position]) lastDisplayable = currentSnapshot[position]
        }
        val next = arrayOfNulls<TimelineEvent>(size)
        var nextDisplayable: TimelineEvent? = null
        for (position in size - 1 downTo 0) {
            if (collapsed[position]) nextDisplayable = null
            next[position] = nextDisplayable
            if (displayable[position]) nextDisplayable = currentSnapshot[position]
        }
        return prev to next
    }

    private fun buildCollapsedPlaceholder(event: TimelineEvent, nextEvent: TimelineEvent?): CacheItemData {
        // Still track invite/UTD boundaries — a redacted membership in the run can flip hasReachedInvite.
        updateUTDStates(event, nextEvent)
        return CacheItemData(
                localId = event.localId,
                eventId = event.root.eventId,
                eventModel = TimelineEmptyItem_()
                        .id(event.localId)
                        .eventId(event.eventId)
                        .notBlank(false),
                isCollapsedPlaceholder = true,
        )
    }

    private fun buildCacheItem(params: TimelineItemFactoryParams): CacheItemData {
        val event = params.event
        if (hasReachedInvite && hasUTD) {
            return CacheItemData(event.localId, event.root.eventId)
        }
        updateUTDStates(event, params.nextEvent)
        val eventModel = PerfTrace.time("timeline.item.create.${event.root.getClearType()}") {
            timelineItemFactory.create(params)
        }.also {
            // Stable across the local-echo → synced-event swap so Epoxy rebinds in place (see
            // areItemsTheSame in TimelineEventDiffUtilCallback) instead of flashing the bubble out.
            it.id(event.timelineStableId())
            it.setOnVisibilityStateChanged(TimelineEventVisibilityStateChangedListener(callback, event))
            // Central spot every event model passes through — spares each factory from threading it.
            (it as? BaseEventItem<*>)?.let { item ->
                if (params.isHighlighted) item.highlightNonce = params.highlightNonce
                item.profileColorGeneration = matrixItemColorProvider.changes.value
            }
        }
        if (DebugLog.enabled && event.root.isEncrypted()) {
            DebugLog.i {
                "UTDDBG stage=timeline-model room=${event.roomId} event=${event.eventId} clearType=${event.root.getClearType()} " +
                        "result=${event.root.mxDecryptionResult != null} error=${event.root.mCryptoError} model=${eventModel.javaClass.simpleName}"
            }
        }
        // Do not cache blank gated rows; settling must rebuild them into media items.
        val heldByGate = sendingMediaGate.isHolding(event.root.eventId)
        val isCacheable = (eventModel !is ItemWithEvents || eventModel.isCacheable()) &&
                !params.isHighlighted && !heldByGate
        return CacheItemData(
                localId = event.localId,
                eventId = event.root.eventId,
                eventModel = eventModel,
                isCacheable = isCacheable,
                builtPrevDisplayable = params.prevDisplayableEvent,
                builtNextDisplayable = params.nextDisplayableEvent
        )
    }

    private fun CacheItemData.enrichWithModels(
            event: TimelineEvent,
            nextEvent: TimelineEvent?,
            prevEvent: TimelineEvent?,
            receiptsByEvents: Map<String, List<ReadReceipt>>,
    ): CacheItemData {
        val readReceipts = receiptsByEvents[event.eventId].orEmpty()
        // Enrichment inputs unchanged → keep the cached models. Day-separator and receipt decisions read only
        // the event and its immediate neighbours; the merged-header depends on the whole run (membership +
        // collapse state), which the factory's per-anchor signature captures — so a nearby redaction that
        // grows/splits/collapses the run changes the signature even when this event's own neighbours don't.
        val mergeSignature = mergedHeaderItemFactory.mergeSignatureAt(event.localId)
        if (enrichedNextEventId == nextEvent?.eventId && enrichedPrevEventId == prevEvent?.eventId &&
                enrichedReceipts == readReceipts && enrichedMergeSignature == mergeSignature) {
            // The creation header renders the room summary (name/topic/avatar); without this a just-created
            // room keeps showing "Empty room" in the "beginning of" tile until the room is reopened.
            val summaryStable = mergedHeaderModel !is MergedRoomCreationItem_ ||
                    enrichedCreationSummaryStamp == partialState.roomSummary.creationTileRenderState()
            if (summaryStable) return this
        }
        val wantsDateSeparator = wantsDateSeparator(event, nextEvent)
        val mergedHeaderModel = mergedHeaderItemFactory.create(
                event,
                partialState = partialState,
                eventIdToHighlight = partialState.highlightedEventId,
                callback = callback
        ) {
            requestModelBuild()
        }
        val formattedDayModel = if (wantsDateSeparator) {
            buildDaySeparatorItem(event.root.originServerTs)
        } else {
            null
        }
        return copy(
                readReceiptsItem = readReceiptsItemFactory.create(
                        event.eventId,
                        event.roomId,
                        readReceipts,
                        callback,
                        partialState.isFromThreadTimeline(),
                ),
                formattedDayModel = formattedDayModel,
                mergedHeaderModel = mergedHeaderModel,
                enrichedNextEventId = nextEvent?.eventId,
                enrichedPrevEventId = prevEvent?.eventId,
                enrichedReceipts = readReceipts,
                enrichedMergeSignature = mergeSignature,
                enrichedCreationSummaryStamp = if (mergedHeaderModel is MergedRoomCreationItem_) {
                    partialState.roomSummary.creationTileRenderState()
                } else {
                    null
                },
        )
    }

    // Only the summary fields the creation tile actually renders, so unrelated summary churn
    // (typing, unread counts, last message) doesn't rebuild it.
    private fun RoomSummary?.creationTileRenderState(): List<Any?>? = this?.run {
        listOf(displayName, name, topic, avatarUrl, isDirect, directUserId, isEncrypted, joinedMembersCount, invitedMembersCount, otherMemberIds)
    }

    private fun searchLastSentEventWithoutReadReceipts(receiptsByEvent: Map<String, List<ReadReceipt>>): String? {
        if (timeline?.isLive == false) {
            // If timeline is not live we don't want to show SentStatus
            return null
        }
        for (event in currentSnapshot) {
            // If there is any RR on the event, we stop searching for Sent event
            if (receiptsByEvent[event.eventId]?.isNotEmpty() == true) {
                return null
            }
            // If the event is not shown, we go to the next one
            if (!timelineEventVisibilityHelper.shouldShowEvent(
                            timelineEvent = event,
                            highlightedEventId = partialState.highlightedEventId,
                            isFromThreadTimeline = partialState.isFromThreadTimeline(),
                            rootThreadEventId = partialState.rootThreadEventId
                    )) {
                continue
            }
            // If the event is sent by us, we update the holder with the eventId and stop the search
            if (event.root.senderId == session.myUserId && event.root.sendState.isSent()) {
                return event.eventId
            }
        }
        return null
    }

    private fun preprocessReverseEvents() {
        readReceiptsCache.clear()
        timelineEventsGroups.clear()
        val itr = currentSnapshot.listIterator(currentSnapshot.size)
        var lastShownEventId: String? = null
        while (itr.hasPrevious()) {
            val event = itr.previous()
            timelineEventsGroups.addOrIgnore(event)
            val currentReadReceipts = event.readReceipts.filter {
                it.roomMember.userId != session.myUserId
            }
            if (timelineEventVisibilityHelper.shouldShowEvent(
                            timelineEvent = event,
                            highlightedEventId = partialState.highlightedEventId,
                            isFromThreadTimeline = partialState.isFromThreadTimeline(),
                            rootThreadEventId = partialState.rootThreadEventId
                    )) {
                lastShownEventId = event.eventId
            }
            if (lastShownEventId == null) {
                continue
            }
            readReceiptsCache.addReceiptsOnEvent(currentReadReceipts, lastShownEventId)
        }
    }

    private fun buildDaySeparatorItem(originServerTs: Long?, idPrefix: String = ""): DaySeparatorItem {
        val formattedDay = dateFormatter.format(originServerTs, DateFormatKind.TIMELINE_DAY_DIVIDER)
        return DaySeparatorItem_().formattedDay(formattedDay).id("$idPrefix$formattedDay")
    }

    private fun LoadingItem_.setVisibilityStateChangedListener(direction: Timeline.Direction, requestsMore: Boolean = true): LoadingItem_ {
        val host = this@TimelineEventController
        host.loaderRequestsMore[direction.ordinal] = requestsMore
        return onVisibilityStateChanged { _, _, visibilityState ->
            when (visibilityState) {
                VisibilityState.VISIBLE -> {
                    host.loaderVisible[direction.ordinal] = true
                    if (host.loaderRequestsMore[direction.ordinal]) host.callback?.onLoadMore(direction)
                }
                VisibilityState.INVISIBLE -> host.loaderVisible[direction.ordinal] = false
            }
        }
    }

    private fun requestMoreFromVisibleLoaders() {
        Timeline.Direction.values().forEach { direction ->
            if (loaderVisible[direction.ordinal] && loaderRequestsMore[direction.ordinal]) {
                mainHandler.post {
                    if (loaderVisible[direction.ordinal] && loaderRequestsMore[direction.ordinal]) callback?.onLoadMore(direction)
                }
            }
        }
    }

    private fun updateUTDStates(event: TimelineEvent, nextEvent: TimelineEvent?) {
        if (vectorPreferences.labShowCompleteHistoryInEncryptedRoom()) {
            return
        }
        if (event.root.type == EventType.STATE_ROOM_MEMBER &&
                event.root.stateKey == session.myUserId) {
            val content = event.root.content.toModel<RoomMemberContent>()
            if (content?.membership == Membership.INVITE) {
                hasReachedInvite = true
            } else if (content?.membership == Membership.JOIN) {
                val prevContent = event.root.resolvedPrevContent().toModel<RoomMemberContent>()
                if (prevContent?.membership?.isActive() == false) {
                    hasReachedInvite = true
                }
            }
        }
        if (nextEvent?.root?.getClearType() == EventType.ENCRYPTED) {
            hasUTD = true
        }
    }

    private fun wantsDateSeparator(event: TimelineEvent, nextEvent: TimelineEvent?): Boolean {
        return when {
            hasReachedInvite && hasUTD -> true
            else -> {
                val date = event.root.localDateTime()
                val nextDate = nextEvent?.root?.localDateTime()
                date.toLocalDate() != nextDate?.toLocalDate()
            }
        }
    }

    /**
     * Return true if added.
     */
    private fun LoadingItem_.addWhenLoading(direction: Timeline.Direction): Boolean {
        val host = this@TimelineEventController
        val shouldAdd = host.timeline?.hasMoreToLoad(direction) ?: false
        addIf(shouldAdd, host)
        // A removed loader's view detaches without reporting INVISIBLE.
        if (!shouldAdd) host.loaderVisible[direction.ordinal] = false
        return shouldAdd
    }

    fun searchPositionOfEvent(eventId: String?): Int? = synchronized(positionsLock) {
        return adapterPositionMapping[eventId]
    }

    fun isNeighborhoodBuilt(eventId: String, radius: Int): Boolean {
        val snapshot = currentSnapshot
        val built = builtEventIds
        val index = snapshot.indexOfFirst { it.eventId == eventId }.takeIf { it >= 0 } ?: return false
        val from = (index - radius).coerceAtLeast(0)
        val to = (index + radius).coerceAtMost(snapshot.lastIndex)
        return (from..to).all { snapshot[it].eventId in built }
    }

    fun searchPositionOfEventOrNearest(eventId: String): Int? {
        val positions = appliedPositions().events
        positions[eventId]?.let { return it }
        val snapshot = currentSnapshot
        val targetIndex = snapshot.indexOfFirst { it.eventId == eventId }.takeIf { it >= 0 } ?: return null
        for (distance in 1 until snapshot.size) {
            snapshot.getOrNull(targetIndex - distance)?.eventId?.let { positions[it] }?.let { return it }
            snapshot.getOrNull(targetIndex + distance)?.eventId?.let { positions[it] }?.let { return it }
        }
        return null
    }

    /**
     * Whether the adapter currently shows [eventId] at [position]. The position mapping is rebuilt with each
     * model build, before the adapter has applied that build's diff, so for a moment it can name a row of
     * the next list that the adapter still holds something else at.
     */
    fun isAdapterPositionOf(eventId: String, position: Int): Boolean =
            tryOrNull { (adapter.getModelAtPosition(position) as? ItemWithEvents)?.getEventIds()?.contains(eventId) } == true

    /**
     * Return the newest timeline event still visible at or below the given adapter position.
     * The timeline is reverse-laid-out, so the smallest adapter position is the newest event.
     */
    fun getNewestVisibleEvent(firstVisibleAdapterPosition: Int): TimelineEvent? = synchronized(positionsLock) {
        val eventId = adapterPositionMapping.entries
                .filter { it.value >= firstVisibleAdapterPosition }
                .minByOrNull { it.value }
                ?.key
                ?: return null
        return currentSnapshot.firstOrNull { it.eventId == eventId }
    }

    fun getPositionOfReadMarker(): Int? = synchronized(positionsLock) {
        return positionOfReadMarker
    }

    private data class CacheItemData(
            val localId: Long,
            val eventId: String?,
            val readReceiptsItem: ReadReceiptsItem? = null,
            val eventModel: EpoxyModel<*>? = null,
            val mergedHeaderModel: BasedMergedItem<*>? = null,
            val formattedDayModel: DaySeparatorItem? = null,
            // A cheap stand-in built for an event collapsed into a merged run: its real (expensive) model
            // would be discarded by the collapse, so it's deferred until the run is expanded.
            val isCollapsedPlaceholder: Boolean = false,
            private val isCacheable: Boolean = true,
            // Displayable neighbours the event model's grouping (isFirst/LastFromThisSender, avatar/name
            // header, bubble shape) was computed from. Full references, not just ids: a neighbour whose
            // CONTENT changed (e.g. a redaction turning the message above into a placeholder) must also
            // trigger a rebuild. The SDK memoizes mapped events, so the comparison is an identity check
            // for unchanged rows.
            val builtPrevDisplayable: TimelineEvent? = null,
            val builtNextDisplayable: TimelineEvent? = null,
            // Inputs the enrichment step (receipts/day-separator/merged-header models) was computed
            // from, so unchanged events can skip it on subsequent passes.
            val enrichedNextEventId: String? = null,
            val enrichedPrevEventId: String? = null,
            val enrichedReceipts: List<ReadReceipt>? = null,
            val enrichedMergeSignature: Int = 0,
            val enrichedCreationSummaryStamp: List<Any?>? = null,
            // Invalidated, kept on screen until its rebuild lands: dropping the model instead takes the
            // row out of the timeline for every pass the build budget defers the rebuild by.
            val isStale: Boolean = false,
    ) {
        fun isCacheable(partialState: PartialState): Boolean {
            return isCacheable && partialState.highlightedEventId != eventId
        }
    }
}

private fun TimelineEvent.forwardedSenderId(): String? =
        root.getClearContent().takeIf { it.isForward() }?.getForwardedInfo()?.sender
