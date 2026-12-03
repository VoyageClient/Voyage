/*
 * Copyright 2020-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.url

import im.vector.app.core.resources.BuildMeta
import im.vector.app.features.home.room.detail.timeline.helper.timelineStableId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.matrix.android.sdk.api.cache.CacheStrategy
import org.matrix.android.sdk.api.debug.DebugLog
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.events.model.isEdition
import org.matrix.android.sdk.api.session.permalinks.MatrixToConverter
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import org.matrix.android.sdk.api.session.room.timeline.getLatestEventId

class PreviewUrlRetriever(
        session: Session,
        private val coroutineScope: CoroutineScope,
        private val buildMeta: BuildMeta,
) {
    private val mediaService = session.mediaService()

    private data class EventIdPreviewUrlUiState(
            // Id of the latest event in the case of an edited event, or the eventId for an event which has not been edited
            val latestEventId: String,
            val previewUrlUiState: PreviewUrlUiState
    )

    // Keyed by the event's timelineStableId, so state survives the local-echo → remote-id swap.
    private val data = mutableMapOf<String, EventIdPreviewUrlUiState>()
    private val listeners = mutableMapOf<String, MutableSet<PreviewUrlRetrieverListener>>()

    // In memory list
    private val blockedUrl = mutableSetOf<String>()

    // False never hands a URL over to the homeserver, which is what the user asks for by keeping URL
    // previews off in encrypted rooms. Null until the room's setting is known. Guarded by [data].
    private var allowServerFetch: Boolean? = null

    // Events whose preview needs the homeserver, parked until [allowServerFetch] is known. Guarded by [data].
    private val awaitingFetchSetting = mutableMapOf<String, TimelineEvent>()

    fun setAllowServerFetch(allow: Boolean) {
        // Under the lock, so a newer build of the same event can't run before its parked older copy.
        synchronized(data) {
            allowServerFetch = allow
            val parked = awaitingFetchSetting.values.toList()
            awaitingFetchSetting.clear()
            // Their items are already bound, so these updates go through the listeners.
            parked.forEach { compute(it, notify = true) }
        }
    }

    /**
     * Called while [event]'s item is being built, and only from there: a second caller working from another
     * timeline snapshot would flip the card between the pre- and post-edit states. Previews bundled in the
     * event itself (MSC4095) are displayed whatever the server setting: they leak nothing.
     *
     * @return the state to build the item with. Listeners aren't told: the bound item still shows the
     * previous text, and the new item binds with this state.
     */
    fun getPreviewUrl(event: TimelineEvent): PreviewUrlUiState? {
        // Never displayed on its own: its message picks the edit up through the aggregation.
        if (event.root.isEdition()) return null
        compute(event, notify = false)
        return synchronized(data) { data[event.timelineStableId()]?.previewUrlUiState }
    }

    private fun compute(event: TimelineEvent, notify: Boolean) {
        val eventId = event.timelineStableId()
        val latestEventId = event.getLatestEventId()

        synchronized(data) {
            val current = data[eventId]
            val allowServerFetch = allowServerFetch
            awaitingFetchSetting.remove(eventId)
            if (current?.latestEventId != latestEventId) {
                // The event is not known or it has been edited
                // Keep only the first URL for the moment
                val bundled = mediaService.extractBundledUrlPreviews(event)
                        ?.filter { canShowUrlPreview(it.matchedUrl) && it.matchedUrl !in blockedUrl && it.previewUrlData?.url !in blockedUrl }
                val bundledData = bundled?.firstNotNullOfOrNull { it.previewUrlData }
                val url = if (bundled == null) {
                    mediaService.extractUrls(event)
                            .firstOrNull { canShowUrlPreview(it) }
                            ?.takeIf { it !in blockedUrl }
                } else {
                    // The sender listed the URLs to preview: anything else stays unpreviewed.
                    bundled.firstOrNull()?.matchedUrl
                }
                DebugLog.i {
                    "PREVIEWDBG compute key=$eventId evt=${event.eventId} latest=$latestEventId was=${current?.latestEventId} " +
                            "wasState=${current?.previewUrlUiState?.javaClass?.simpleName} bundled=${bundled?.map { it.matchedUrl }} " +
                            "url=$url allowFetch=$allowServerFetch rootSend=${event.root.sendState} editSending=${event.latestEditIsSending()}"
                }
                if (bundledData != null) {
                    updateState(eventId, latestEventId, PreviewUrlUiState.Data(eventId, bundledData.url, bundledData), notify)
                    null
                } else if (url == null || allowServerFetch == false) {
                    updateState(eventId, latestEventId, PreviewUrlUiState.NoUrl, notify)
                    null
                } else if (event.root.sendState.isSending() || event.latestEditIsSending()) {
                    // Our own message, still on its way: it carries its own preview (MSC4095), which lands
                    // with the remote echo in a moment. Asking the homeserver now would both waste the
                    // request and hand it the link the user may have chosen to keep from it.
                    // An edit replacing the link drops the old card now. Left unrecorded, as the echo gets
                    // its previews bundled in place without changing id.
                    val shown = current?.previewUrlUiState
                    if (event.latestEditIsSending() && url != (shown as? PreviewUrlUiState.Data)?.url && shown != PreviewUrlUiState.Loading(url)) {
                        updateState(eventId, PENDING_EDIT, PreviewUrlUiState.Loading(url), notify)
                    }
                    null
                } else if (allowServerFetch == null) {
                    awaitingFetchSetting[eventId] = event
                    null
                } else if (url != (current?.previewUrlUiState as? PreviewUrlUiState.Data)?.url) {
                    // There is a not known URL, or the Event has been edited and the URL has changed
                    updateState(eventId, latestEventId, PreviewUrlUiState.Loading(url), notify)
                    url
                } else {
                    // Already handled
                    null
                }
            } else {
                // Already handled
                null
            }
        }?.let { urlToRetrieve ->
            coroutineScope.launch {
                runCatching {
                    mediaService.getPreviewUrl(
                            url = urlToRetrieve,
                            timestamp = null,
                            cacheStrategy = if (buildMeta.isDebug) CacheStrategy.NoCache else CacheStrategy.TtlCache(CACHE_VALIDITY, false)
                    )
                }.fold(
                        {
                            synchronized(data) {
                                // Blocked after the request has been sent?
                                if (urlToRetrieve in blockedUrl) {
                                    updateStateIfCurrent(eventId, latestEventId, PreviewUrlUiState.NoUrl)
                                } else {
                                    updateStateIfCurrent(eventId, latestEventId, PreviewUrlUiState.Data(eventId, urlToRetrieve, it))
                                }
                            }
                        },
                        {
                            synchronized(data) {
                                updateStateIfCurrent(eventId, latestEventId, PreviewUrlUiState.Error(it))
                            }
                        }
                )
            }
        }
    }

    private fun TimelineEvent.latestEditIsSending(): Boolean {
        val latestEdit = annotations?.editSummary?.latestEdit ?: return false
        return latestEdit.eventId == getLatestEventId() && latestEdit.sendState.isSending()
    }

    private fun canShowUrlPreview(url: String): Boolean {
        return blockedDomains.all { !url.startsWith(it) } && !MatrixToConverter.isWebPermalink(url)
    }

    fun doNotShowPreviewUrlFor(eventId: String, url: String) {
        blockedUrl.add(url)

        // Notify the listener
        synchronized(data) {
            data[eventId]
                    ?.takeIf { it.previewUrlUiState is PreviewUrlUiState.Data && it.previewUrlUiState.url == url }
                    ?.let {
                        updateState(eventId, it.latestEventId, PreviewUrlUiState.NoUrl)
                    }
        }
    }

    /**
     * A request answers for the event as it was when the request went out. By the time it lands the event
     * may have moved on — most often our own message, whose local echo asked the homeserver and whose
     * remote echo then arrived carrying its own bundled preview (MSC4095). The late answer, success or
     * failure, must not overwrite that.
     */
    private fun updateStateIfCurrent(eventId: String, latestEventId: String, state: PreviewUrlUiState) {
        if (data[eventId]?.latestEventId != latestEventId) return
        updateState(eventId, latestEventId, state)
    }

    private fun updateState(eventId: String, latestEventId: String, state: PreviewUrlUiState, notify: Boolean = true) {
        DebugLog.i {
            "PREVIEWDBG state key=$eventId latest=$latestEventId state=${state.javaClass.simpleName} notify=$notify " +
                    "url=${(state as? PreviewUrlUiState.Data)?.url ?: (state as? PreviewUrlUiState.Loading)?.url} listeners=${listeners[eventId]?.size ?: 0}"
        }
        data[eventId] = EventIdPreviewUrlUiState(latestEventId, state)
        if (!notify) return
        coroutineScope.launch(Dispatchers.Main) {
            // Copy: a listener may deregister itself while being notified.
            listeners[eventId].orEmpty().toList().forEach {
                it.onStateUpdated(state)
            }
        }
    }

    // Called by the Epoxy item during binding
    fun addListener(key: String, listener: PreviewUrlRetrieverListener) {
        listeners.getOrPut(key) { mutableSetOf() }.add(listener)

        // Give the current state if any
        synchronized(data) {
            DebugLog.i {
                "PREVIEWDBG addListener key=$key listener=${System.identityHashCode(listener)} count=${listeners[key]?.size} " +
                        "latest=${data[key]?.latestEventId} state=${data[key]?.previewUrlUiState?.javaClass?.simpleName}"
            }
            listener.onStateUpdated(data[key]?.previewUrlUiState ?: PreviewUrlUiState.Unknown)
        }
    }

    // Called by the Epoxy item during unbinding
    fun removeListener(key: String, listener: PreviewUrlRetrieverListener) {
        listeners[key]?.remove(listener)
    }

    interface PreviewUrlRetrieverListener {
        fun onStateUpdated(state: PreviewUrlUiState)
    }

    companion object {
        // Never an event id, so the next pass recomputes.
        private const val PENDING_EDIT = ""

        // One week in millis
        private const val CACHE_VALIDITY = 604_800_000L // 7 * 24 * 3_600 * 1_000

        private val blockedDomains = listOf(
                "https://matrix.to",
                "https://app.element.io",
                "https://staging.element.io",
                "https://develop.element.io"
        )
    }
}
