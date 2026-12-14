/*
 * Copyright 2020-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.search

import com.airbnb.mvrx.Fail
import com.airbnb.mvrx.Loading
import com.airbnb.mvrx.MavericksViewModelFactory
import com.airbnb.mvrx.Success
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import im.vector.app.core.di.MavericksAssistedViewModelFactory
import im.vector.app.core.di.hiltMavericksViewModelFactory
import im.vector.app.core.platform.VectorViewModel
import im.vector.app.features.home.room.detail.poll.VoteToPollUseCase
import im.vector.app.features.home.room.detail.timeline.action.EventSharedAction
import im.vector.app.features.home.room.detail.timeline.action.RoomMessageActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.matrix.android.sdk.api.debug.DebugLog
import org.matrix.android.sdk.api.debug.DiagnosticContext
import org.matrix.android.sdk.api.extensions.tryOrNull
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.events.model.Event
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.events.model.isEdition
import org.matrix.android.sdk.api.session.events.model.isPollStart
import org.matrix.android.sdk.api.session.events.model.isRedacted
import org.matrix.android.sdk.api.session.getRoom
import org.matrix.android.sdk.api.session.room.Room
import org.matrix.android.sdk.api.session.room.getTimelineEvent
import org.matrix.android.sdk.api.session.room.model.EventAnnotationsSummary
import org.matrix.android.sdk.api.session.room.model.Membership
import org.matrix.android.sdk.api.session.search.EventAndSender
import org.matrix.android.sdk.api.session.search.SearchResult

class SearchViewModel @AssistedInject constructor(
        @Assisted private val initialState: SearchViewState,
        private val session: Session,
        private val voteToPollUseCase: VoteToPollUseCase,
        private val roomMessageActions: RoomMessageActions,
) : VectorViewModel<SearchViewState, SearchAction, SearchViewEvents>(initialState) {

    private val room = session.getRoom(initialState.roomId)

    private var currentTask: Job? = null
    private var requestId = 0

    private val observedResults = HashSet<String>()
    private var resultObservers = SupervisorJob(viewModelScope.coroutineContext[Job])
    private val reactionFetches = Semaphore(4)

    @AssistedFactory
    interface Factory : MavericksAssistedViewModelFactory<SearchViewModel, SearchViewState> {
        override fun create(initialState: SearchViewState): SearchViewModel
    }

    companion object : MavericksViewModelFactory<SearchViewModel, SearchViewState> by hiltMavericksViewModelFactory()

    init {
        room?.let {
            combine(it.getRoomSummaryFlow(), it.stateService().getRoomPowerLevelsFlow()) { summary, levels ->
                summary.getOrNull()?.membership == Membership.JOIN &&
                        levels.isUserAllowedToSend(session.myUserId, false, EventType.REACTION)
            }.onEach { canReact -> setState { copy(canReact = canReact) } }.launchIn(viewModelScope)
        }
    }

    override fun handle(action: SearchAction) {
        when (action) {
            is SearchAction.SearchWith -> handleSearchWith(action)
            is SearchAction.LoadMore -> handleLoadMore()
            is SearchAction.Retry -> handleRetry()
            is SearchAction.VoteToPoll -> voteToPollUseCase.execute(initialState.roomId, action.pollEventId, action.optionId)
        }
    }

    fun canReact(): Boolean = room?.let(roomMessageActions::canReact) == true

    fun redactMessage(eventId: String, reason: String?) = withState { state ->
        val room = room ?: return@withState
        runMessageOperation {
            val localEvent = room.getTimelineEvent(eventId)
            if (localEvent?.root?.sendState?.hasFailed() == true) {
                roomMessageActions.removeFailedEcho(room, localEvent) { _viewEvents.post(SearchViewEvents.RevokeFilePermission(it)) }
            } else {
                val event = localEvent?.root
                        ?: session.eventService().ensureEventCached(room.roomId, eventId, requireTimelineEvent = true)
                        ?: state.originals[eventId]
                        ?: state.searchResult.firstOrNull { it.event.eventId == eventId }?.event?.takeUnless { it.isEdition() }
                        ?: session.eventService().getEvent(room.roomId, eventId)
                roomMessageActions.redact(room, event, localEvent?.annotations ?: state.annotations[eventId], reason, viewModelScope) {
                    _viewEvents.post(SearchViewEvents.RevokeFilePermission(it))
                }
            }
        }
    }

    fun handleMessageAction(action: EventSharedAction) {
        val room = room ?: return
        runMessageOperation {
            when (action) {
                is EventSharedAction.QuickReact -> {
                    if (!roomMessageActions.canReact(room)) return@runMessageOperation
                    if (action.add) {
                        roomMessageActions.addReaction(room, action.eventId, action.clickedOn)
                    } else {
                        room.relationService().undoReaction(action.eventId, action.clickedOn)
                    }
                }
                is EventSharedAction.Pin -> roomMessageActions.pin(room, action.eventId, true)
                is EventSharedAction.Unpin -> roomMessageActions.pin(room, action.eventId, false)
                is EventSharedAction.EndPoll -> room.sendService().endPoll(action.eventId)
                is EventSharedAction.Resend -> room.getTimelineEvent(action.eventId)?.let { roomMessageActions.resend(room, it) }
                is EventSharedAction.SkipCompression -> room.sendService().skipCompression(action.eventId)
                is EventSharedAction.IgnoreUser -> action.senderId?.let { session.userService().ignoreUserIds(listOf(it)) }
                is EventSharedAction.ReRequestKey -> {
                    val event = room.getTimelineEvent(action.eventId)?.root ?: session.eventService().getEvent(room.roomId, action.eventId)
                    session.cryptoService().reRequestRoomKeyForEvent(event)
                    _viewEvents.post(SearchViewEvents.KeyRequested)
                }
                else -> error("Unsupported search message action ${action::class.simpleName}")
            }
        }
    }

    private fun runMessageOperation(operation: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                operation()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                _viewEvents.post(SearchViewEvents.MessageActionFailed(failure))
            }
        }
    }

    private fun observeResults(results: List<EventAndSender>) {
        val room = room ?: return
        val scope = CoroutineScope(viewModelScope.coroutineContext + resultObservers)
        val newResults = results.filter { result -> result.event.eventId?.let { observedResults.add(it) } == true }
        val eventIds = newResults.mapNotNull { it.event.eventId }.toSet()
        if (eventIds.isEmpty()) return
        room.timelineService().getTimelineEventsFlow(eventIds.toList())
                .flowOn(Dispatchers.IO)
                .onEach { events ->
                    setState { copy(liveEvents = (liveEvents - eventIds) + events.associate { it.eventId to it.root }) }
                }
                .launchIn(scope)
        newResults.forEach { result ->
            val hit = result.event
            val eventId = hit.eventId ?: return@forEach
            room.relationService().getEventAnnotationsSummaryFlow(eventId)
                    .distinctUntilChanged()
                    .onEach { summary -> onAnnotations(eventId, summary.getOrNull()) }
                    .launchIn(scope)
            scope.launch(Dispatchers.IO) {
                val stored = room.relationService().getEventAnnotationsSummary(eventId)
                if (hit.isPollStart() && stored?.pollResponseSummary == null) {
                    tryOrNull { room.relationService().fetchPollResponses(eventId) }
                }
                resolveEdit(room, hit, editIsStored = stored?.editSummary != null)
                if (shouldFetchReactions(room, hit, eventId, stored)) {
                    reactionFetches.withPermit { tryOrNull { room.relationService().fetchAndStoreReactions(eventId) } }
                }
            }
        }
    }

    private fun shouldFetchReactions(room: Room, event: Event, eventId: String, stored: EventAnnotationsSummary?): Boolean {
        if (event.isRedacted() || event.isStateEvent()) return false
        val bundledCount = event.unsignedData?.relations?.annotations?.chunk.orEmpty()
                .filter { it.type == EventType.REACTION }
                .sumOf { it.count }
        return bundledCount > stored?.reactionsSummary.orEmpty().sumOf { it.count } || room.getTimelineEvent(eventId) == null
    }

    private fun onAnnotations(eventId: String, summary: EventAnnotationsSummary?) {
        setState { copy(annotations = if (summary == null) annotations - eventId else annotations + (eventId to summary)) }
    }

    /**
     * Search hits carry no edit aggregation, so an edit the room doesn't hold is fetched: the one the server
     * marks as the latest, else the hit itself when what matched was an edit, whose original is then shown.
     */
    private suspend fun resolveEdit(room: Room, hit: Event, editIsStored: Boolean) {
        val eventId = hit.eventId ?: return
        val hitIsEdit = hit.isEdition()
        val original = when {
            !hitIsEdit -> hit
            else -> room.getTimelineEvent(eventId)?.root ?: tryOrNull { session.eventService().getEvent(room.roomId, eventId) } ?: return
        }
        if (hitIsEdit) setState { copy(originals = originals + (eventId to original)) }
        if (editIsStored) return
        val edit = original.unsignedData?.relations?.replaces?.eventId
                ?.let { tryOrNull { session.eventService().getEvent(room.roomId, it) } }
                ?: hit.takeIf { hitIsEdit }
        edit?.takeIf { it.senderId == original.senderId }?.let { setState { copy(fetchedEdits = fetchedEdits + (eventId to it)) } }
    }

    private fun handleSearchWith(action: SearchAction.SearchWith) {
        if (action.searchTerm.isNotEmpty()) {
            setState {
                copy(
                        searchResult = emptyList(),
                        annotations = emptyMap(),
                        liveEvents = emptyMap(),
                        fetchedEdits = emptyMap(),
                        originals = emptyMap(),
                        nextBatch = null,
                        searchTerm = action.searchTerm
                )
            }
            startSearching(isNextBatch = false, resetObservers = true)
        }
    }

    private fun handleLoadMore() {
        startSearching(true)
    }

    private fun handleRetry() {
        startSearching(false)
    }

    private fun startSearching(isNextBatch: Boolean, resetObservers: Boolean = false): Unit = withState { state ->
        if (room == null) return@withState
        if (state.searchTerm == null) return@withState

        // There is no batch to retrieve
        if (isNextBatch && state.nextBatch == null) return@withState
        if (resetObservers) {
            resultObservers.cancel()
            resultObservers = SupervisorJob(viewModelScope.coroutineContext[Job])
            observedResults.clear()
        }

        // Show full screen loading just for the clean search
        if (!isNextBatch) {
            setState { copy(nextBatch = null, asyncSearchRequest = Loading()) }
        }

        currentTask?.cancel()
        val id = ++requestId

        currentTask = viewModelScope.launch(DiagnosticContext.context("search-ui")) {
            try {
                val result = session.searchService().search(
                        searchTerm = state.searchTerm,
                        roomId = initialState.roomId,
                        nextBatch = state.nextBatch.takeIf { isNextBatch },
                        orderByRecent = true,
                        beforeLimit = 0,
                        afterLimit = 0,
                        includeProfile = true,
                        limit = 20
                )
                DebugLog.i { "SEARCHDBG ui-result queryLength=${state.searchTerm.length} resultCount=${result.results.orEmpty().size} hasNext=${result.nextBatch != null} ${DiagnosticContext.describe()}" }
                onSearchResultSuccess(result, id)
            } catch (failure: Throwable) {
                DebugLog.i { "SEARCHDBG ui-ended reason=${if (failure is CancellationException) "canceled-or-superseded" else "failed"} error=${failure.javaClass.simpleName} ${DiagnosticContext.describe()}" }
                if (failure is CancellationException) return@launch

                withState {
                    if (id == requestId) {
                        _viewEvents.post(SearchViewEvents.Failure(failure))
                        setState { copy(asyncSearchRequest = Fail(failure)) }
                    }
                }
            }
        }
    }

    private fun onSearchResultSuccess(searchResult: SearchResult, id: Int): Unit = withState { state ->
        DebugLog.i { "SEARCHDBG ui-apply stale=${id != requestId} incoming=${searchResult.results.orEmpty().size} existing=${state.searchResult.size}" }
        if (id != requestId) return@withState
        // An edited message can match as both its original and its (remapped) edit event; keep one.
        val accumulatedResult = searchResult.results.orEmpty().plus(state.searchResult)
                .distinctBy { it.event.eventId }

        // Note: We do not care about the highlights for the moment, but it will be the same algorithm

        observeResults(searchResult.results.orEmpty())

        val nextBatch = searchResult.nextBatch?.takeIf { it.isNotEmpty() }
        // Page on under the centered spinner; the list's load-more row would show it top-aligned.
        val keepPaging = accumulatedResult.isEmpty() && nextBatch != null
        setState {
            copy(
                    searchResult = accumulatedResult,
                    highlights = searchResult.highlights.orEmpty(),
                    nextBatch = nextBatch,
                    asyncSearchRequest = if (keepPaging) Loading() else Success(Unit)
            )
        }
        if (keepPaging) startSearching(isNextBatch = true)
    }
}
