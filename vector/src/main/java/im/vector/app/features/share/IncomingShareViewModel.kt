/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.share

import com.airbnb.mvrx.MavericksViewModelFactory
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import im.vector.app.core.di.MavericksAssistedViewModelFactory
import im.vector.app.core.di.hiltMavericksViewModelFactory
import im.vector.app.core.extensions.toggle
import im.vector.app.core.platform.VectorViewModel
import im.vector.app.features.attachments.SendMediaMaterializer
import im.vector.app.features.attachments.UploadPrivacyPolicy
import im.vector.app.features.attachments.toGroupedContentAttachmentData
import im.vector.app.features.bulk.BulkActionQueue
import im.vector.app.features.home.room.list.BreadcrumbsRoomComparator
import im.vector.app.features.media.MSC4193_SPOILER_KEY
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import org.matrix.android.sdk.api.query.QueryStringValue
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.content.ContentAttachmentData
import org.matrix.android.sdk.api.session.getRoom
import org.matrix.android.sdk.api.session.getRoomSummary
import org.matrix.android.sdk.api.session.room.Room
import org.matrix.android.sdk.api.session.room.model.Membership
import org.matrix.android.sdk.api.session.room.roomSummaryQueryParams
import org.matrix.android.sdk.flow.flow
import timber.log.Timber

class IncomingShareViewModel @AssistedInject constructor(
        @Assisted initialState: IncomingShareViewState,
        private val session: Session,
        private val breadcrumbsRoomComparator: BreadcrumbsRoomComparator,
        private val sendMediaMaterializer: SendMediaMaterializer,
        private val uploadPrivacyPolicy: UploadPrivacyPolicy,
        private val bulkActionQueue: BulkActionQueue,
) :
        VectorViewModel<IncomingShareViewState, IncomingShareAction, IncomingShareViewEvents>(initialState) {

    @AssistedFactory
    interface Factory : MavericksAssistedViewModelFactory<IncomingShareViewModel, IncomingShareViewState> {
        override fun create(initialState: IncomingShareViewState): IncomingShareViewModel
    }

    companion object : MavericksViewModelFactory<IncomingShareViewModel, IncomingShareViewState> by hiltMavericksViewModelFactory()

    private val filterStream = MutableStateFlow("")

    init {
        observeRoomSummaries()
    }

    private fun observeRoomSummaries() {
        val queryParams = roomSummaryQueryParams {
            memberships = listOf(Membership.JOIN)
        }
        session
                .flow().liveRoomSummaries(queryParams)
                .execute {
                    copy(roomSummaries = it)
                }

        filterStream
                .flatMapLatest { filter ->
                    val displayNameQuery = if (filter.isEmpty()) {
                        QueryStringValue.NoCondition
                    } else {
                        QueryStringValue.Contains(filter, QueryStringValue.Case.INSENSITIVE)
                    }
                    val filterQueryParams = roomSummaryQueryParams {
                        displayName = displayNameQuery
                        memberships = listOf(Membership.JOIN)
                    }
                    session.flow().liveRoomSummaries(filterQueryParams)
                }
                .sample(300)
                .map { it.sortedWith(breadcrumbsRoomComparator) }
                .execute {
                    copy(filteredRoomSummaries = it)
                }
    }

    override fun handle(action: IncomingShareAction) {
        when (action) {
            is IncomingShareAction.SelectRoom -> handleSelectRoom(action)
            is IncomingShareAction.ShareToSelectedRooms -> handleShareToSelectedRooms(action.silent)
            is IncomingShareAction.ShareToRoom -> handleShareToRoom(action)
            is IncomingShareAction.ShareMedia -> handleShareMediaToSelectedRooms(action)
            is IncomingShareAction.FilterWith -> handleFilter(action)
            is IncomingShareAction.UpdateSharedData -> handleUpdateSharedData(action)
        }
    }

    private fun handleUpdateSharedData(action: IncomingShareAction.UpdateSharedData) {
        setState { copy(sharedData = action.sharedData) }
    }

    private fun handleFilter(action: IncomingShareAction.FilterWith) {
        filterStream.tryEmit(action.filter)
    }

    private fun handleShareToSelectedRooms(silent: Boolean = false) = withState { state ->
        val sharedData = state.sharedData ?: return@withState
        if (state.selectedRoomIds.isEmpty()) return@withState
        // A forward is sent straight away, so it never goes through the room screen.
        if (state.selectedRoomIds.size == 1 && sharedData !is SharedData.Forward) {
            // In this case the edition of the media will be handled by the RoomDetailFragment
            val selectedRoomId = state.selectedRoomIds.first()
            val selectedRoom = state.roomSummaries()?.find { it.roomId == selectedRoomId } ?: return@withState
            _viewEvents.post(IncomingShareViewEvents.ShareToRoom(selectedRoom, sharedData))
        } else {
            when (sharedData) {
                is SharedData.Text -> {
                    state.selectedRoomIds.forEach { roomId ->
                        val room = session.getRoom(roomId)
                        room?.sendService()?.sendTextMessage(sharedData.text)
                    }
                    _viewEvents.post(IncomingShareViewEvents.MultipleRoomsShareDone(state.selectedRoomIds.singleOrNull()))
                }
                is SharedData.Attachments -> {
                    shareAttachments(
                            attachmentData = sharedData.attachmentData,
                            captions = sharedData.captions,
                            spoilers = sharedData.spoilers,
                            selectedRoomIds = state.selectedRoomIds,
                            proposeMediaEdition = true,
                            compressMediaBeforeSending = false,
                    )
                }
                is SharedData.Forward -> {
                    forwardToRooms(sharedData, state.selectedRoomIds, silent)
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun forwardToRooms(forward: SharedData.Forward, roomIds: Set<String>, silent: Boolean) {
        val payloads = forward.items.map { it to ForwardPayloadHolder.take(it.payloadId) as? Map<String, Any> }
        if (payloads.isEmpty() || payloads.any { it.second == null }) {
            _viewEvents.post(IncomingShareViewEvents.ForwardFailed)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val batch = ForwardContentBatch(session)
                val contents = payloads.map { (item, payload) -> item.eventType to batch.build(item.eventType, payload!!, silent) }
                if (contents.size == 1) {
                    val (eventType, content) = contents.single()
                    roomIds.forEach { roomId -> requireNotNull(session.getRoom(roomId)).sendService().sendEvent(eventType, content) }
                } else {
                    val replyIndexes = inBatchReplyIndexes(forward.items)
                    val forwards = contents.mapIndexed { index, (eventType, content) -> Triple(eventType, content, replyIndexes[index]) }
                    bulkActionQueue.enqueueForward(roomIds.toList(), forwards)
                }
                // Opening a room only makes sense when there is exactly one to open.
                _viewEvents.post(IncomingShareViewEvents.ForwardDone(roomIds.singleOrNull()))
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                Timber.w(failure, "Cannot forward event")
                _viewEvents.post(IncomingShareViewEvents.ForwardFailed)
            }
        }
    }

    private fun handleShareToRoom(action: IncomingShareAction.ShareToRoom) = withState { state ->
        val sharedData = state.sharedData ?: return@withState
        val roomId = action.roomId.removePrefix("${session.sessionId}|")
        val roomSummary = session.getRoomSummary(roomId) ?: return@withState
        _viewEvents.post(IncomingShareViewEvents.ShareToRoom(roomSummary, sharedData))
    }

    private fun handleShareMediaToSelectedRooms(action: IncomingShareAction.ShareMedia) = withState { state ->
        (state.sharedData as? SharedData.Attachments)?.let {
            shareAttachments(
                    attachmentData = it.attachmentData,
                    captions = it.captions,
                    spoilers = it.spoilers,
                    selectedRoomIds = state.selectedRoomIds,
                    proposeMediaEdition = false,
                    compressMediaBeforeSending = !action.keepOriginalSize,
            )
        }
    }

    private fun shareAttachments(
            attachmentData: List<ContentAttachmentData>,
            captions: List<String> = emptyList(),
            spoilers: List<Boolean> = emptyList(),
            selectedRoomIds: Set<String>,
            proposeMediaEdition: Boolean,
            compressMediaBeforeSending: Boolean
    ) {
        if (proposeMediaEdition) {
            val grouped = attachmentData.toGroupedContentAttachmentData()
            if (grouped.notPreviewables.isNotEmpty()) {
                viewModelScope.launch(Dispatchers.IO) {
                    val materialized = sendMediaMaterializer.materialize(grouped.notPreviewables)
                    forEachSelectedRoom(selectedRoomIds) { room ->
                        room.sendService().sendMedias(uploadPrivacyPolicy.applyTo(room, materialized), compressMediaBeforeSending, emptySet())
                    }
                }

                // Ensure they will not be sent twice
                setState {
                    copy(
                            sharedData = SharedData.Attachments(grouped.previewables)
                    )
                }
            }
            if (grouped.previewables.isNotEmpty()) {
                // In case of multiple share of media, edit them first
                _viewEvents.post(IncomingShareViewEvents.EditMediaBeforeSending(grouped.previewables))
            } else {
                _viewEvents.post(IncomingShareViewEvents.MultipleRoomsShareDone(selectedRoomIds.singleOrNull()))
            }
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                val materialized = sendMediaMaterializer.materialize(attachmentData)
                forEachSelectedRoom(selectedRoomIds) { room ->
                    val sendService = room.sendService()
                    val attachments = uploadPrivacyPolicy.applyTo(room, materialized)
                    if (captions.any { it.isNotBlank() } || spoilers.any { it }) {
                        // Each was captioned for itself in the previewer, so each goes out on its own.
                        attachments.forEachIndexed { index, attachment ->
                            sendService.sendMedia(
                                    attachment = attachment,
                                    compressBeforeSending = compressMediaBeforeSending,
                                    roomIds = emptySet(),
                                    captionText = captions.getOrNull(index)?.takeIf { it.isNotBlank() },
                                    additionalContent = spoilers.getOrNull(index)
                                            ?.takeIf { it }
                                            ?.let { mapOf(MSC4193_SPOILER_KEY to true) },
                            )
                        }
                    } else {
                        sendService.sendMedias(attachments, compressMediaBeforeSending, emptySet())
                    }
                }
            }
            _viewEvents.post(IncomingShareViewEvents.MultipleRoomsShareDone(selectedRoomIds.singleOrNull()))
        }
    }

    // Each room gets its own upload so its own filename and metadata rules apply.
    private inline fun forEachSelectedRoom(roomIds: Set<String>, send: (Room) -> Unit) {
        roomIds.forEach { roomId -> session.getRoom(roomId)?.let(send) }
    }

    private fun handleSelectRoom(action: IncomingShareAction.SelectRoom) = setState {
        copy(selectedRoomIds = selectedRoomIds.toggle(action.roomSummary.roomId))
    }
}

/**
 * For each item, the index of an earlier item of the same batch it replied to in its source room, or null.
 * The forwarded copy then replies to that item's copy.
 */
internal fun inBatchReplyIndexes(items: List<ForwardItem>): List<Int?> = items.mapIndexed { index, item ->
    item.sourceInReplyToEventId
            ?.let { target -> items.subList(0, index).indexOfLast { it.sourceEventId == target } }
            ?.takeIf { it >= 0 }
}
