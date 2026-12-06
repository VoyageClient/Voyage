/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.factory

import android.os.Build
import im.vector.app.core.epoxy.TimelineEmptyItem
import im.vector.app.core.epoxy.TimelineEmptyItem_
import im.vector.app.core.epoxy.VectorEpoxyModel
import im.vector.app.core.resources.UserPreferencesProvider
import im.vector.app.features.autocomplete.command.MSC4391_COMMAND_DESCRIPTION_EVENT_TYPE
import im.vector.app.features.home.room.detail.timeline.STATE_ROOM_VOICE_BROADCAST_INFO
import im.vector.app.features.home.room.detail.timeline.helper.TimelineEventVisibilityHelper
import im.vector.app.features.home.room.detail.timeline.helper.isDebugOnlyType
import im.vector.app.features.media.SendingMediaGate
import im.vector.app.features.redaction.preservation.RedactedContentRestorer
import org.matrix.android.sdk.api.session.events.model.Event
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.events.model.toModel
import org.matrix.android.sdk.api.session.room.model.RoomBannerContent
import org.matrix.android.sdk.api.session.room.model.RoomPolicyContent
import org.matrix.android.sdk.api.session.room.model.message.MessageContent
import org.matrix.android.sdk.api.session.room.model.message.MessageType
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import timber.log.Timber
import javax.inject.Inject

class TimelineItemFactory @Inject constructor(
        private val messageItemFactory: MessageItemFactory,
        private val encryptedItemFactory: EncryptedItemFactory,
        private val noticeItemFactory: NoticeItemFactory,
        private val defaultItemFactory: DefaultItemFactory,
        private val encryptionItemFactory: EncryptionItemFactory,
        private val roomCreateItemFactory: RoomCreateItemFactory,
        private val widgetItemFactory: WidgetItemFactory,
        private val verificationConclusionItemFactory: VerificationItemFactory,
        private val timelineEventVisibilityHelper: TimelineEventVisibilityHelper,
        private val userPreferencesProvider: UserPreferencesProvider,
        private val redactedContentRestorer: RedactedContentRestorer,
        private val sendingMediaGate: SendingMediaGate,
) {

    /**
     * Reminder: nextEvent is older and prevEvent is newer.
     */
    fun create(rawParams: TimelineItemFactoryParams): VectorEpoxyModel<*> {
        val params = if (rawParams.presentation != null) rawParams else redactedContentRestorer.restore(rawParams)
        val event = params.event
        val computedModel = try {
            if (params.presentation == null && !timelineEventVisibilityHelper.shouldShowEvent(
                            timelineEvent = event,
                            highlightedEventId = params.highlightedEventId,
                            isFromThreadTimeline = params.isFromThreadTimeline(),
                            rootThreadEventId = params.rootThreadEventId,
                            forcedVisibleEventIds = params.forcedVisibleEventIds,
                            showThreadReplies = params.showThreadReplies,
                    )) {
                return buildEmptyItem(
                        event,
                        params.prevEvent,
                        params.highlightedEventId,
                        params.rootThreadEventId,
                        params.isFromThreadTimeline()
                )
            }

            // Only the stable twin of a doubled-up state change renders; the unstable one must vanish
            // rather than reaching the hidden-event debug fallback below.
            if (params.presentation == null && params.isDuplicateUnstableStateEvent() && !params.isHighlighted) {
                return buildEmptyItem(
                        event,
                        params.prevEvent,
                        params.highlightedEventId,
                        params.rootThreadEventId,
                        params.isFromThreadTimeline()
                )
            }

            if (event.root.isRedacted() && event.root.isDebugOnlyType()) {
                defaultItemFactory.create(params)
            } else if (event.root.isRedacted()) {
                if (event.root.isStateEvent()) {
                    noticeItemFactory.create(params)
                } else {
                    messageItemFactory.create(params)
                }
            } else if (event.root.isStateEvent()) {
                // state event are not e2e
                when (event.root.type) {
                    EventType.STATE_ROOM_TOMBSTONE,
                    EventType.STATE_ROOM_NAME,
                    EventType.STATE_ROOM_TOPIC,
                    EventType.STATE_ROOM_AVATAR,
                    EventType.STATE_ROOM_MEMBER,
                    EventType.STATE_ROOM_THIRD_PARTY_INVITE,
                    EventType.STATE_ROOM_CANONICAL_ALIAS,
                    EventType.STATE_ROOM_JOIN_RULES,
                    EventType.STATE_ROOM_HISTORY_VISIBILITY,
                    EventType.STATE_ROOM_SERVER_ACL,
                    EventType.STATE_ROOM_GUEST_ACCESS,
                    EventType.STATE_ROOM_ALIASES,
                    EventType.STATE_SPACE_CHILD,
                    EventType.STATE_SPACE_PARENT,
                    EventType.STATE_ROOM_PINNED_EVENT,
                    EventType.STATE_ROOM_IMAGE_PACK,
                    EventType.STATE_ROOM_IMAGE_PACK_UNSTABLE,
                    EventType.STATE_ROOM_POWER_LEVELS,
                    MSC4391_COMMAND_DESCRIPTION_EVENT_TYPE -> {
                        noticeItemFactory.create(params)
                    }
                    in EventType.STATE_ROOM_BANNER.values,
                    in EventType.STATE_ROOM_POLICY.values -> noticeItemFactory.create(params)
                    EventType.STATE_ROOM_WIDGET_LEGACY,
                    EventType.STATE_ROOM_WIDGET -> widgetItemFactory.create(params)
                    EventType.STATE_ROOM_ENCRYPTION -> encryptionItemFactory.create(params)
                    // State room create
                    EventType.STATE_ROOM_CREATE -> roomCreateItemFactory.create(params)
                    in EventType.STATE_ROOM_PREDECESSOR.values -> roomCreateItemFactory.create(params)
                    in EventType.STATE_ROOM_BEACON_INFO.values -> locationItemFactory(params)
                    // Voice broadcast playback is removed; surface the state event as a plain notice.
                    STATE_ROOM_VOICE_BROADCAST_INFO -> noticeItemFactory.create(params)
                    // Unhandled state event types
                    else -> {
                        // Should only happen when shouldShowHiddenEvents() settings is ON
                        Timber.v("State event type ${event.root.type} not handled")
                        defaultItemFactory.create(params)
                    }
                }
            } else {
                when (event.root.getClearType()) {
                    // Message itemsX
                    EventType.STICKER,
                    in EventType.POLL_START.values,
                    in EventType.POLL_END.values -> messageItemFactory.create(params)
                    EventType.MESSAGE -> {
                        // KitKat has no maps (maplibre is API 21+); show location as a text notice.
                        if (isLocationMessage(event)) locationItemFactory(params) else messageItemFactory.create(params)
                    }
                    EventType.REDACTION,
                    EventType.KEY_VERIFICATION_ACCEPT,
                    EventType.KEY_VERIFICATION_START,
                    EventType.KEY_VERIFICATION_KEY,
                    EventType.KEY_VERIFICATION_READY,
                    EventType.KEY_VERIFICATION_MAC,
                    EventType.REACTION,
                    EventType.CALL_INVITE,
                    EventType.CALL_CANDIDATES,
                    EventType.CALL_ANSWER,
                    EventType.CALL_HANGUP,
                    EventType.CALL_REJECT,
                    EventType.CALL_NEGOTIATE,
                    EventType.CALL_SELECT_ANSWER,
                    EventType.CALL_REPLACES,
                    in EventType.POLL_RESPONSE.values -> noticeItemFactory.create(params)
                    in EventType.BEACON_LOCATION_DATA.values -> noticeItemFactory.create(params)
                    // Crypto
                    EventType.ENCRYPTED -> encryptedItemFactory.create(params)
                    EventType.KEY_VERIFICATION_CANCEL,
                    EventType.KEY_VERIFICATION_DONE -> {
                        verificationConclusionItemFactory.create(params)
                    }
                    // Unhandled event types
                    else -> {
                        // Should only happen when shouldShowHiddenEvents() settings is ON
                        Timber.v("Type ${event.root.getClearType()} not handled")
                        defaultItemFactory.create(params)
                    }
                }
            }
        } catch (throwable: Throwable) {
            if (params.presentation != null) throw throwable
            Timber.e(throwable, "failed to create message item")
            defaultItemFactory.create(params, throwable)
        }
        if (computedModel != null) {
            return computedModel
        }
        // Held back until its thumbnail has decoded — a blank row, not a debug item.
        if (sendingMediaGate.isHolding(event.eventId)) {
            return buildEmptyItem(
                    event,
                    params.prevEvent,
                    params.highlightedEventId,
                    params.rootThreadEventId,
                    params.isFromThreadTimeline()
            )
        }
        // No factory produced a model. When the event is the navigation target (e.g. tapping
        // "In reply to" on a reaction / membership / otherwise unrendered event) it must still
        // appear and carry the selection highlight, so fall back to a default item showing the
        // event type instead of a zero-height empty item that would swallow the highlight. The
        // same fallback surfaces these events as debug items when "show hidden events" is on.
        val showHidden = userPreferencesProvider.shouldShowHiddenEvents(event.roomId) &&
                (!params.isFromThreadTimeline() || event.ownedByThreadChunk)
        return if (params.presentation != null || params.isHighlighted || showHidden) {
            defaultItemFactory.create(params)
        } else {
            buildEmptyItem(
                    event,
                    params.prevEvent,
                    params.highlightedEventId,
                    params.rootThreadEventId,
                    params.isFromThreadTimeline()
            )
        }
    }

    // A banner (MSC4221) or policy server (MSC4284) change is sent under both the stable and unstable
    // type, which would otherwise read as two identical notices. Hide the unstable one when its stable
    // twin sits next to it.
    private fun TimelineItemFactoryParams.isDuplicateUnstableStateEvent(): Boolean {
        val root = event.root
        val (stableType, identity) = when (root.getClearType()) {
            EventType.STATE_ROOM_BANNER.unstable -> EventType.STATE_ROOM_BANNER.stable to ::bannerIdentity
            EventType.STATE_ROOM_POLICY.unstable -> EventType.STATE_ROOM_POLICY.stable to ::policyIdentity
            else -> return false
        }
        return listOfNotNull(prevEvent, nextEvent).any {
            it.root.getClearType() == stableType &&
                    it.root.senderId == root.senderId &&
                    identity(it.root) == identity(root)
        }
    }

    private fun bannerIdentity(event: Event): String = event.getClearContent().toModel<RoomBannerContent>()?.url.orEmpty()

    private fun policyIdentity(event: Event): String = event.getClearContent().toModel<RoomPolicyContent>()?.via.orEmpty()

    private fun isLocationMessage(event: TimelineEvent): Boolean {
        return event.root.getClearContent().toModel<MessageContent>()?.msgType == MessageType.MSGTYPE_LOCATION
    }

    // On KitKat there is no map renderer (maplibre needs API 21), so render location/live-location
    // as a plain text notice instead. On API 21+ keep the interactive/static map item.
    private fun locationItemFactory(params: TimelineItemFactoryParams): VectorEpoxyModel<*>? {
        return if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            noticeItemFactory.create(params)
        } else {
            messageItemFactory.create(params)
        }
    }

    private fun buildEmptyItem(
            timelineEvent: TimelineEvent,
            prevEvent: TimelineEvent?,
            highlightedEventId: String?,
            rootThreadEventId: String?,
            isFromThreadTimeline: Boolean
    ): TimelineEmptyItem {
        val isNotBlank = prevEvent == null || timelineEventVisibilityHelper.shouldShowEvent(
                timelineEvent = prevEvent,
                highlightedEventId = highlightedEventId,
                isFromThreadTimeline = isFromThreadTimeline,
                rootThreadEventId = rootThreadEventId
        )
        return TimelineEmptyItem_()
                .id(timelineEvent.localId)
                .eventId(timelineEvent.eventId)
                .notBlank(isNotBlank)
    }
}
