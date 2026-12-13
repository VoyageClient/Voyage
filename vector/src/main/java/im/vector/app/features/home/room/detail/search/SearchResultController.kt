/*
 * Copyright 2020-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.search

import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableString
import android.text.style.StyleSpan
import android.view.View
import com.airbnb.epoxy.TypedEpoxyController
import com.airbnb.epoxy.VisibilityState
import im.vector.app.core.date.DateFormatKind
import im.vector.app.core.date.VectorDateFormatter
import im.vector.app.core.epoxy.LoadingItem_
import im.vector.app.core.epoxy.VectorEpoxyModel
import im.vector.app.core.epoxy.noResultItem
import im.vector.app.core.resources.StringProvider
import im.vector.app.core.ui.list.genericFooterItem
import im.vector.app.features.audio.AudioGalleryData
import im.vector.app.features.home.room.detail.RoomDetailAction
import im.vector.app.features.home.room.detail.timeline.TimelineEventController
import im.vector.app.features.home.room.detail.timeline.factory.TimelineItemFactory
import im.vector.app.features.home.room.detail.timeline.factory.TimelineItemFactoryParams
import im.vector.app.features.home.room.detail.timeline.helper.ReactionsSummaryFactory
import im.vector.app.features.home.room.detail.timeline.helper.StubTimelineEventCallback
import im.vector.app.features.home.room.detail.timeline.helper.TimelineRetrieversFactory
import im.vector.app.features.home.room.detail.timeline.item.DaySeparatorItem_
import im.vector.app.features.home.room.detail.timeline.item.MessageInformationData
import im.vector.app.features.home.room.detail.timeline.item.MessageTextItem_
import im.vector.app.features.home.room.detail.timeline.item.ReactionsSummaryEvents
import im.vector.app.features.media.AttachmentData
import im.vector.app.features.media.ImageContentRenderer
import im.vector.app.features.media.VideoContentRenderer
import im.vector.app.features.settings.VectorPreferences
import im.vector.lib.core.utils.epoxy.charsequence.toEpoxyCharSequence
import im.vector.lib.core.utils.timer.Clock
import im.vector.lib.strings.CommonStrings
import kotlinx.coroutines.CoroutineScope
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.events.model.Event
import org.matrix.android.sdk.api.session.events.model.isRedacted
import org.matrix.android.sdk.api.session.room.model.EditAggregatedSummary
import org.matrix.android.sdk.api.session.room.model.EventAnnotationsSummary
import org.matrix.android.sdk.api.session.room.model.RoomSummary
import org.matrix.android.sdk.api.session.room.model.message.MessageAudioContent
import org.matrix.android.sdk.api.session.room.model.message.MessageImageInfoContent
import org.matrix.android.sdk.api.session.room.model.message.MessageVideoContent
import org.matrix.android.sdk.api.session.room.send.SendState
import org.matrix.android.sdk.api.session.room.sender.SenderInfo
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import org.matrix.android.sdk.api.session.threads.ThreadDetails
import java.util.Calendar
import javax.inject.Inject

/**
 * Renders search results with the actual timeline item factories so messages look and behave
 * exactly like in the room timeline (media viewer, inline audio playback, HTML, bubbles...).
 * Interactions that only make sense inside a live timeline are no-ops (via
 * [StubTimelineEventCallback]); tapping anywhere outside an interactive part of a result
 * navigates to the event in the timeline.
 */
class SearchResultController @Inject constructor(
        private val session: Session,
        private val stringProvider: StringProvider,
        private val dateFormatter: VectorDateFormatter,
        private val clock: Clock,
        private val timelineItemFactory: TimelineItemFactory,
        private val timelineRetrieversFactory: TimelineRetrieversFactory,
        private val stubCallback: StubTimelineEventCallback,
        private val vectorPreferences: VectorPreferences,
        private val reactionsSummaryFactory: ReactionsSummaryFactory,
) : TypedEpoxyController<SearchViewState>(), TimelineEventController.Callback by stubCallback {

    var listener: Listener? = null

    // Some cells hand the long press to a child view and let the press-release reach the item's own
    // click listener, which here would navigate away from the actions sheet just opened. The release
    // can land well after the long press fired, so swallow the next click outright rather than
    // guessing at a time window.
    private var swallowNextClick = false
    private var roomSummary: RoomSummary? = null
    private val eventsById = HashMap<String, Event>()

    interface Listener {
        fun onItemClicked(event: Event)
        fun onThreadSummaryClicked(event: Event)
        fun loadMore()
        fun onImageMessageClicked(
                messageImageContent: MessageImageInfoContent,
                mediaData: ImageContentRenderer.Data,
                view: View,
                inMemory: List<AttachmentData>
        )
        fun onVideoMessageClicked(
                messageVideoContent: MessageVideoContent,
                mediaData: VideoContentRenderer.Data,
                view: View,
                inMemory: List<AttachmentData>
        )
        fun onAudioMessageClicked(data: AudioGalleryData)
        fun onVoiceControlButtonClicked(stableId: String, eventId: String, messageAudioContent: MessageAudioContent)
        fun onAudioSeekBarMovedTo(eventId: String, duration: Int, percentage: Float)
        fun onAvatarClicked(userId: String)
        fun onEventLongClicked(informationData: MessageInformationData, galleryItemIndex: Int? = null): Boolean
        fun onUrlLongClicked(url: String): Boolean
        fun onVoteToPoll(pollEventId: String, optionId: String)
        fun onPollOptionLongClicked(pollStartEventId: String, optionId: String, optionAnswer: String): Boolean
        fun onAddReaction(eventId: String)
        fun onToggleReaction(eventId: String, reaction: String, add: Boolean)
        fun onViewReactions(informationData: MessageInformationData)
    }

    /** Must be called once before the first [setData]. */
    fun start(roomId: String, coroutineScope: CoroutineScope) {
        roomSummary = session.roomService().getRoomSummary(roomId)
        stubCallback.retrievers = timelineRetrieversFactory.create(roomId, coroutineScope)
        reactionsSummaryFactory.onRequestBuild = ::refreshResults
    }

    fun refreshResults() {
        currentData?.let(::setData)
    }

    fun stop() {
        reactionsSummaryFactory.onRequestBuild = null
        reactionsSummaryFactory.clearPendingToggles()
        listener = null
    }

    override fun buildModels(data: SearchViewState?) {
        data ?: return
        reactionsSummaryFactory.canAddReaction = data.canReact

        val host = this

        if (data.nextBatch != null) {
            LoadingItem_()
                    .id("loadMore-${data.nextBatch}")
                    .onVisibilityStateChanged { _, _, visibilityState ->
                        if (visibilityState == VisibilityState.VISIBLE) {
                            host.listener?.loadMore()
                        }
                    }
                    .addTo(this)
        } else if (data.searchResult.isEmpty()) {
            genericFooterItem {
                id("noResult")
                text(host.stringProvider.getString(CommonStrings.no_result_placeholder).toEpoxyCharSequence())
            }
        } else {
            noResultItem {
                id("noMoreResult")
                text(host.stringProvider.getString(CommonStrings.no_more_results))
            }
        }

        buildSearchResultItems(data)
    }

    private fun buildSearchResultItems(data: SearchViewState) {
        var lastDate: Calendar? = null
        eventsById.clear()

        data.searchResult.forEach { eventAndSender ->
            val hit = eventAndSender.event
            val eventId = hit.eventId ?: return@forEach
            val liveEvent = data.liveEvents[eventId]
            val content = liveEvent?.takeIf { it.isRedacted() } ?: data.originals[eventId] ?: hit
            val event = content.copyAll(
                    roomId = data.roomId,
                    sendState = liveEvent?.sendState?.takeUnless { it == SendState.UNKNOWN } ?: SendState.SYNCED,
                    threadDetails = liveEvent?.threadDetails?.takeIf { it.isRootThread } ?: content.searchThreadDetails(),
            )
            eventsById[eventId] = event

            val eventDate = Calendar.getInstance().apply {
                timeInMillis = event.originServerTs ?: clock.epochMillis()
            }
            if (lastDate?.isSameDayAs(eventDate) != true) {
                DaySeparatorItem_()
                        .id("day-${eventDate.get(Calendar.YEAR)}-${eventDate.get(Calendar.DAY_OF_YEAR)}")
                        .formattedDay(dateFormatter.format(eventDate.timeInMillis, DateFormatKind.TIMELINE_DAY_DIVIDER))
                        .addTo(this)
            }
            lastDate = eventDate

            val timelineEvent = event.toTimelineEvent(
                    eventAndSender.sender?.displayName,
                    eventAndSender.sender?.avatarUrl,
                    data.annotations[eventId].withEdit(data.fetchedEdits[eventId]),
            )
            // Every row is rebuilt here anyway; this only drains the factory's per-event rebuild request.
            reactionsSummaryFactory.needsRebuild(timelineEvent)
            val params = TimelineItemFactoryParams(
                    event = timelineEvent,
                    partialState = TimelineEventController.PartialState(roomSummary = roomSummary),
                    callback = this,
                    showThreadReplies = true,
                    reactionsSummaryEvents = ReactionsSummaryEvents(
                            onAddMoreClicked = { listener?.onAddReaction(eventId) },
                            onShowMoreClicked = { reactionsSummaryFactory.onShowMoreClicked(eventId) },
                            onShowLessClicked = { reactionsSummaryFactory.onShowLessClicked(eventId) },
                    ),
                    preserveSenderInfo = !vectorPreferences.showLiveSenderInfo(),
            )
            val model = timelineItemFactory.create(params)
            model.boldSearchMatches(data.highlights)
            model.id("search-$eventId")
            model.addTo(this)
        }
    }

    private fun Event.searchThreadDetails(): ThreadDetails? {
        threadDetails?.takeIf { it.isRootThread }?.let { return it }
        val summary = unsignedData?.relations?.latestThread ?: return threadDetails
        val count = summary.count?.takeIf { it > 0 } ?: return threadDetails
        val latest = summary.event?.copyAll(roomId = roomId)
        return ThreadDetails(
                isRootThread = true,
                numberOfThreads = count,
                threadSummaryLatestEvent = latest,
                threadSummarySenderInfo = latest?.senderId?.let { SenderInfo(it, null, true, null) },
                lastMessageTimestamp = latest?.originServerTs,
        )
    }

    private fun EventAnnotationsSummary?.withEdit(edit: Event?): EventAnnotationsSummary? {
        if (edit == null || this?.editSummary != null) return this
        val summary = EditAggregatedSummary(
                latestEdit = edit,
                sourceEvents = listOfNotNull(edit.eventId),
                localEchos = emptyList(),
                lastEditTs = edit.originServerTs ?: 0L,
        )
        return (this ?: EventAnnotationsSummary()).copy(editSummary = summary)
    }

    private fun Calendar.isSameDayAs(other: Calendar) =
            get(Calendar.YEAR) == other.get(Calendar.YEAR) && get(Calendar.DAY_OF_YEAR) == other.get(Calendar.DAY_OF_YEAR)

    private fun Event.toTimelineEvent(
            senderDisplayName: String?,
            senderAvatarUrl: String?,
            annotations: EventAnnotationsSummary?,
    ): TimelineEvent {
        return TimelineEvent(
                root = this,
                localId = eventId.hashCode().toLong(),
                eventId = eventId.orEmpty(),
                senderInfo = SenderInfo(
                        userId = senderId.orEmpty(),
                        displayName = senderDisplayName,
                        isUniqueDisplayName = true,
                        avatarUrl = senderAvatarUrl,
                ),
                annotations = annotations,
        )
    }

    /** Bold the query matches inside plain/HTML text items, like the old search list did. */
    private fun VectorEpoxyModel<*>.boldSearchMatches(highlights: List<String>) {
        if (highlights.isEmpty()) return
        val textItem = this as? MessageTextItem_ ?: return
        val message = textItem.message()?.charSequence ?: return
        val plain = message.toString()
        val spannable: Spannable = SpannableString(message)
        var found = false
        highlights.forEach { highlight ->
            var from = 0
            while (from < plain.length) {
                val index = plain.indexOf(highlight, from, ignoreCase = true)
                if (index == -1) break
                spannable.setSpan(StyleSpan(Typeface.BOLD), index, index + highlight.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                found = true
                from = index + 1
            }
        }
        if (found) textItem.message(spannable.toEpoxyCharSequence())
    }

    // Interactions supported by the search screen; everything else no-ops in StubTimelineEventCallback.

    override fun onEventCellClicked(informationData: MessageInformationData, messageContent: Any?, view: View) {
        navigateTo(informationData)
    }

    override fun onEventLongClicked(informationData: MessageInformationData, messageContent: Any?, view: View): Boolean {
        val handled = listener?.onEventLongClicked(informationData) == true
        swallowNextClick = handled
        return handled
    }

    override fun onGalleryItemLongClicked(informationData: MessageInformationData, itemIndex: Int): Boolean {
        val handled = listener?.onEventLongClicked(informationData, itemIndex) == true
        swallowNextClick = handled
        return handled
    }

    override fun onTimelineItemAction(itemAction: RoomDetailAction) {
        if (itemAction is RoomDetailAction.VoteToPoll) {
            listener?.onVoteToPoll(itemAction.eventId, itemAction.optionKey)
        }
    }

    override fun onPollOptionLongClicked(pollStartEventId: String, optionId: String, optionAnswer: String): Boolean =
            listener?.onPollOptionLongClicked(pollStartEventId, optionId, optionAnswer) == true

    private fun navigateTo(informationData: MessageInformationData) {
        if (swallowNextClick) {
            swallowNextClick = false
            return
        }
        eventsById[informationData.eventId]?.let { listener?.onItemClicked(it) }
    }

    override fun onImageMessageClicked(
            messageImageContent: MessageImageInfoContent,
            mediaData: ImageContentRenderer.Data,
            view: View,
            inMemory: List<AttachmentData>
    ) {
        listener?.onImageMessageClicked(messageImageContent, mediaData, view, inMemory)
    }

    override fun onVideoMessageClicked(
            messageVideoContent: MessageVideoContent,
            mediaData: VideoContentRenderer.Data,
            view: View,
            inMemory: List<AttachmentData>
    ) {
        listener?.onVideoMessageClicked(messageVideoContent, mediaData, view, inMemory)
    }

    override fun onAudioMessageClicked(data: AudioGalleryData) {
        listener?.onAudioMessageClicked(data)
    }

    override fun onVoiceControlButtonClicked(stableId: String, eventId: String, messageAudioContent: MessageAudioContent) {
        listener?.onVoiceControlButtonClicked(stableId, eventId, messageAudioContent)
    }

    override fun onVoiceWaveformTouchedUp(eventId: String, duration: Int, percentage: Float) {
        listener?.onAudioSeekBarMovedTo(eventId, duration, percentage)
    }

    override fun onVoiceWaveformMovedTo(eventId: String, duration: Int, percentage: Float) {
        listener?.onAudioSeekBarMovedTo(eventId, duration, percentage)
    }

    override fun onAudioSeekBarMovedTo(eventId: String, duration: Int, percentage: Float) {
        listener?.onAudioSeekBarMovedTo(eventId, duration, percentage)
    }

    override fun onUrlLongClicked(url: String): Boolean {
        return listener?.onUrlLongClicked(url) == true
    }

    override fun onAvatarClicked(informationData: MessageInformationData) {
        listener?.onAvatarClicked(informationData.senderId)
    }

    override fun onMemberNameClicked(informationData: MessageInformationData) {
        // The sender header isn't part of the message cell; treat taps there as navigation too.
        navigateTo(informationData)
    }

    override fun onThreadSummaryClicked(eventId: String, isRootThreadEvent: Boolean): Boolean {
        val event = eventsById[eventId] ?: return false
        listener?.onThreadSummaryClicked(event)
        return true
    }

    override fun onClickOnReactionPill(informationData: MessageInformationData, reaction: String, on: Boolean) {
        listener?.onToggleReaction(informationData.eventId, reaction, on)
    }

    override fun onLongClickOnReactionPill(informationData: MessageInformationData, reaction: String) {
        listener?.onViewReactions(informationData)
    }

    override fun onRepliedToEventClicked(sourceEventId: String?, targetEventId: String) {
        // Navigate to the replied-to message in the timeline.
        eventsById[sourceEventId]?.roomId?.let {
            listener?.onItemClicked(Event(eventId = targetEventId, roomId = it))
        }
    }
}
