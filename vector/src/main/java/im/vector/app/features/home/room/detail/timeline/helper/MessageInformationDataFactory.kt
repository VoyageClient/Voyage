/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.helper

import im.vector.app.core.date.DateFormatKind
import im.vector.app.core.date.VectorDateFormatter
import im.vector.app.core.extensions.getVectorLastMessageContent
import im.vector.app.core.extensions.localDateTime
import im.vector.app.core.resources.StringArrayProvider
import im.vector.app.features.home.room.detail.timeline.factory.TimelineItemFactoryParams
import im.vector.app.features.home.room.detail.timeline.item.E2EDecoration
import im.vector.app.features.home.room.detail.timeline.item.ForwardedInfoData
import im.vector.app.features.home.room.detail.timeline.item.MessageInformationData
import im.vector.app.features.home.room.detail.timeline.item.ReferencesInfoData
import im.vector.app.features.home.room.detail.timeline.item.SendStateDecoration
import im.vector.app.features.home.room.detail.timeline.render.mentionsRoom
import im.vector.app.features.home.room.detail.timeline.style.TimelineMessageLayoutFactory
import im.vector.app.features.media.isMediaHiddenInRoom
import im.vector.app.features.media.isMediaSpoiler
import im.vector.app.features.permalink.PermalinkFactory
import im.vector.app.features.pgp.PgpKeyStore
import im.vector.app.features.pgp.PgpUtils
import im.vector.app.features.settings.VectorPreferences
import im.vector.app.features.share.forwardViaServers
import im.vector.app.features.themes.BubbleThemeUtils
import org.matrix.android.sdk.api.MatrixPatterns.getServerName
import org.matrix.android.sdk.api.extensions.orFalse
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.crypto.model.MessageVerificationState
import org.matrix.android.sdk.api.session.crypto.verification.VerificationState
import org.matrix.android.sdk.api.session.events.model.Event
import org.matrix.android.sdk.api.session.events.model.EventType
import org.matrix.android.sdk.api.session.events.model.getMsgType
import org.matrix.android.sdk.api.session.events.model.isAttachmentMessage
import org.matrix.android.sdk.api.session.events.model.isSticker
import org.matrix.android.sdk.api.session.events.model.toModel
import org.matrix.android.sdk.api.session.events.model.toValidDecryptedEvent
import org.matrix.android.sdk.api.session.profile.IdentityPresentation
import org.matrix.android.sdk.api.session.room.members.MembershipService
import org.matrix.android.sdk.api.session.room.members.roomMemberQueryParams
import org.matrix.android.sdk.api.session.room.model.Membership
import org.matrix.android.sdk.api.session.room.model.ReferencesAggregatedContent
import org.matrix.android.sdk.api.session.room.model.RoomSummary
import org.matrix.android.sdk.api.session.room.model.message.MessageTextContent
import org.matrix.android.sdk.api.session.room.model.message.MessageType
import org.matrix.android.sdk.api.session.room.model.message.MessageVerificationRequestContent
import org.matrix.android.sdk.api.session.room.model.message.MessageWithAttachmentContent
import org.matrix.android.sdk.api.session.room.model.message.getCaption
import org.matrix.android.sdk.api.session.room.model.message.getForwardedInfo
import org.matrix.android.sdk.api.session.room.send.SendState
import org.matrix.android.sdk.api.session.room.timeline.TimelineEvent
import org.matrix.android.sdk.api.session.room.timeline.hasBeenEdited
import javax.inject.Inject

/**
 * This class is responsible of building extra information data associated to a given event.
 */
class MessageInformationDataFactory @Inject constructor(
        private val session: Session,
        private val dateFormatter: VectorDateFormatter,
        private val messageLayoutFactory: TimelineMessageLayoutFactory,
        private val reactionsSummaryFactory: ReactionsSummaryFactory,
        private val pollResponseDataFactory: PollResponseDataFactory,
        private val vectorPreferences: VectorPreferences,
        private val pgpKeyStore: PgpKeyStore,
        private val permalinkFactory: PermalinkFactory,
        private val stringArrayProvider: StringArrayProvider,
        private val forwardedMessages: ForwardedMessagePresenter,
) {

    fun create(params: TimelineItemFactoryParams): MessageInformationData {
        params.presentation?.let { return it.informationData }
        val event = params.event
        val nextDisplayableEvent = params.nextDisplayableEvent
        val prevDisplayableEvent = params.prevDisplayableEvent
        val eventId = event.eventId
        val isSentByMe = event.root.senderId == session.myUserId
        val roomSummary = params.partialState.roomSummary

        val date = event.root.localDateTime()
        val nextDate = nextDisplayableEvent?.root?.localDateTime()
        val addDaySeparator = date.toLocalDate() != nextDate?.toLocalDate()

        val isFirstFromThisSender = nextDisplayableEvent.senderIdentity() != event.senderIdentity() || addDaySeparator
        val isLastFromThisSender = prevDisplayableEvent.senderIdentity() != event.senderIdentity() ||
                prevDisplayableEvent?.root?.localDateTime()?.toLocalDate() != date.toLocalDate()

        // Blank rather than absent: the footer measures the string, and a host which shows the time
        // itself (the edit history) would otherwise have it twice.
        val time = if (params.hideTimestamp) "" else dateFormatter.format(event.root.originServerTs, DateFormatKind.MESSAGE_SIMPLE)
        val e2eDecoration = getE2EDecorationV2(roomSummary, params.lastEdit ?: event.root, params.isRevealedRedaction).applyShieldPreferences()
        // PGP-over-plaintext lock indicator (not tied to e2eDecoration). Parse content only when PGP is
        // enabled — otherwise this deserialization runs for every event for nothing.
        val isPgp = pgpKeyStore.isEnabled &&
                !event.isEncrypted() &&
                run {
                    val pgpContent = event.getVectorLastMessageContent()
                    val pgpText = (pgpContent as? MessageTextContent)?.body
                    // Captioned media: only the caption is PGP, never the media itself.
                    val pgpCaption = (pgpContent as? MessageWithAttachmentContent)?.getCaption()
                    PgpUtils.bodyContainsPgp(pgpText) || PgpUtils.bodyContainsPgp(pgpCaption)
                }
        // this is claimed data or not depending on the e2e decoration
        val senderId = event.senderInfo.userId

        // Sender name/avatar are denormalized at sync time: null = member state unknown when stored,
        // so fall back to the current member state; "" = member known but field genuinely empty at
        // that time, no fallback. With "show latest user info" on, always prefer the live member.
        val useLiveSenderInfo = vectorPreferences.showLiveSenderInfo() && !params.preserveSenderInfo
        val storedName = event.senderInfo.displayName
        val storedAvatar = event.senderInfo.avatarUrl
        // A redaction strips a membership event's own name and avatar: null there means the content is
        // gone, not unknown, so it falls back to the user id rather than the sender's profile today.
        val membershipService = if (!params.preserveSenderInfo &&
                (useLiveSenderInfo || ((storedName == null || storedAvatar == null) && !event.root.isRedacted()))) {
            event.root.roomId?.let(::membershipServiceFor)
        } else {
            null
        }
        val liveMember = membershipService?.getRoomMember(senderId)
        val liveName = liveMember?.displayName?.takeUnless { it.isBlank() }?.let { membershipService.disambiguateDisplayName(senderId, it) }
        // Taken here too, not only from the SDK's remapped sender: a settings change rebuilds these rows
        // before the timeline has re-mapped its events.
        val senderName = IdentityPresentation.name(senderId, event.roomId) ?: when {
            useLiveSenderInfo && liveMember != null -> liveName ?: senderId
            storedName == null -> liveName ?: event.senderInfo.disambiguatedDisplayName
            else -> event.senderInfo.disambiguatedDisplayName
        }
        val senderAvatarDecryption = when {
            useLiveSenderInfo && liveMember != null -> liveMember.avatarDecryption
            storedAvatar == null -> liveMember?.avatarDecryption
            else -> event.senderInfo.avatarDecryption
        }
        val senderAvatar = when {
            useLiveSenderInfo && liveMember != null -> liveMember.avatarUrl
            storedAvatar == null -> liveMember?.avatarUrl
            else -> storedAvatar.takeUnless { it.isEmpty() }
        }
        val renderedProfile = event.renderPerMessageProfile(
                senderName,
                vectorPreferences.arePerMessageProfilesEnabled(),
                senderAvatar,
                senderAvatarDecryption,
        )
        val renderedSenderName = renderedProfile.senderName
        val renderedSenderAvatar = renderedProfile.avatarUrl
        val renderedAvatarDecryption = renderedProfile.avatarDecryption

        // Determine DM partner so dual-side bubbles can hide both avatars in direct chats.
        val isEffectivelyDirect = roomSummary?.isDirect ?: false
        val dmOtherMemberId = if (roomSummary?.isDirect == true && event.root.roomId != null) {
            directMessagePartner(event.root.roomId!!)
        } else {
            null
        }

        // SendState Decoration
        val sendStateDecoration = if (isSentByMe) {
            getSendStateDecoration(
                    event = event,
                    lastSentEventWithoutReadReceipts = params.lastSentEventIdWithoutReadReceipts,
                    isMedia = event.root.isAttachmentMessage()
            )
        } else {
            SendStateDecoration.NONE
        }

        val forwardedInfo = forwardedMessages.describe(event)?.let { description ->
            val info = event.root.getClearContent().getForwardedInfo()
            val originalRoomId = info?.roomId
            val originalEventId = info?.eventId
            ForwardedInfoData(
                    senderId = description.origin.user?.id,
                    senderDisplayName = description.origin.user?.displayName,
                    roomName = description.roomName,
                    formattedDate = description.formattedDate,
                    permalink = if (originalRoomId != null && originalEventId != null) {
                        permalinkFactory.createPermalink(originalRoomId, originalEventId, forwardViaServers(event, originalRoomId, info.sender))
                    } else {
                        null
                    }
            )
        }

        val messageLayout = messageLayoutFactory.create(params)

        val mediaHiddenInRoom = isMediaHiddenInRoom(roomSummary, vectorPreferences)
        val hideMediaReactions = mediaHiddenInRoom
        val hideAvatars = mediaHiddenInRoom && vectorPreferences.hideAvatarsInHiddenMediaRooms() && !isSentByMe

        return MessageInformationData(
                presentationRoomId = event.roomId,
                isRevealedRedaction = params.isRevealedRedaction,
                eventId = eventId,
                senderColorOnLight = event.senderInfo.colorPreference?.onLight,
                senderColorOnDark = event.senderInfo.colorPreference?.onDark,
                stableId = event.timelineStableId(),
                senderId = senderId,
                sendState = event.root.sendState,
                time = time,
                ageLocalTS = event.root.ageLocalTs,
                originServerTs = event.root.originServerTs,
                avatarUrl = renderedSenderAvatar,
                avatarDecryption = renderedAvatarDecryption,
                perMessageProfileFallback = renderedProfile.fallbackDisplayName,
                mentionsRoom = event.mentionsRoom(),
                memberName = renderedSenderName,
                messageLayout = messageLayout,
                reactionsSummary = reactionsSummaryFactory.create(event),
                pollResponseAggregatedSummary = pollResponseDataFactory.create(event),
                hasBeenEdited = event.hasBeenEdited(),
                hasPendingEdits = event.annotations?.editSummary?.localEchos?.any() ?: false,
                referencesInfoData = event.annotations?.referencesAggregatedSummary?.let { referencesAggregatedSummary ->
                    val verificationState = referencesAggregatedSummary.content.toModel<ReferencesAggregatedContent>()?.verificationState
                            ?: VerificationState.REQUEST
                    ReferencesInfoData(verificationState)
                },
                sentByMe = isSentByMe,
                readReceiptAnonymous = BubbleThemeUtils.anonymousReadReceiptForEvent(event),
                isDirect = isEffectivelyDirect,
                dmChatPartnerId = dmOtherMemberId,
                hideMediaReactions = hideMediaReactions,
                isMediaSpoiler = event.isMediaSpoiler(),
                hideAvatars = hideAvatars,
                isFirstFromThisSender = isFirstFromThisSender,
                isLastFromThisSender = isLastFromThisSender,
                e2eDecoration = e2eDecoration,
                isPgp = isPgp,
                sendStateDecoration = sendStateDecoration,
                messageType = if (event.root.isSticker()) {
                    MessageType.MSGTYPE_STICKER_LOCAL
                } else {
                    // What the message holds now: an edit may have replaced e.g. an image with a video.
                    event.getVectorLastMessageContent()?.msgType ?: event.root.getMsgType()
                },
                sharedByUserId = event.root.mxDecryptionResult?.sharedByUserId,
                forwardedInfo = forwardedInfo
        )
    }

    private fun TimelineEvent?.senderIdentity(): List<Any?>? =
            perMessageSenderIdentity(vectorPreferences.arePerMessageProfilesEnabled())

    // A forward carries no via servers. Whoever sent us this copy could see the room it came from, so their
    // server goes in alongside the original sender's.
    private fun forwardViaServers(event: TimelineEvent, originalRoomId: String, originalSender: String?): List<String> {
        return (session.forwardViaServers(originalRoomId, originalSender) +
                listOfNotNull(event.root.senderId?.getServerName()?.takeIf { it.isNotEmpty() }))
                .distinct()
                .ifEmpty { fallbackViaServers }
    }

    private val fallbackViaServers: List<String> by lazy {
        stringArrayProvider.getStringArray(im.vector.app.config.R.array.room_directory_servers).toList()
    }

    // getRoom() reads the room row and builds a whole Room object graph; the service only queries live state.
    @Volatile private var cachedMembershipService: Pair<String, MembershipService>? = null

    private fun membershipServiceFor(roomId: String): MembershipService? {
        cachedMembershipService?.takeIf { it.first == roomId }?.let { return it.second }
        return session.roomService().getRoom(roomId)?.membershipService()
                ?.also { cachedMembershipService = roomId to it }
    }

    // Memoize per room: resolving the DM partner hits Realm, and it's identical for every event in the room.
    private var cachedDmRoomId: String? = null
    private var cachedDmPartnerId: String? = null

    private fun directMessagePartner(roomId: String): String? {
        if (roomId == cachedDmRoomId) return cachedDmPartnerId
        val members = session.roomService().getRoom(roomId)
                ?.membershipService()
                ?.getRoomMembers(roomMemberQueryParams { memberships = listOf(Membership.JOIN) })
                ?.map { it.userId }
                .orEmpty()
                .toSet()
        val partner = if (members.size == 2) members.firstOrNull { it != session.myUserId } else null
        cachedDmRoomId = roomId
        cachedDmPartnerId = partner
        return partner
    }

    private suspend fun getSenderId(event: TimelineEvent) = if (event.isEncrypted()) {
        event.root.toValidDecryptedEvent()?.let {
            session.cryptoService().deviceWithIdentityKey(event.senderInfo.userId, it.cryptoSenderKey, it.algorithm)?.userId
        } ?: event.root.senderId.orEmpty()
    } else {
        event.root.senderId.orEmpty()
    }

    private fun getSendStateDecoration(
            event: TimelineEvent,
            lastSentEventWithoutReadReceipts: String?,
            isMedia: Boolean
    ): SendStateDecoration {
        val eventSendState = event.root.sendState
        return if (eventSendState.isSending()) {
            if (isMedia) SendStateDecoration.SENDING_MEDIA else SendStateDecoration.SENDING_NON_MEDIA
        } else if (eventSendState.hasFailed()) {
            SendStateDecoration.FAILED
        } else if (lastSentEventWithoutReadReceipts == event.eventId) {
            SendStateDecoration.SENT
        } else {
            SendStateDecoration.NONE
        }
    }

    private fun getE2EDecorationV2(roomSummary: RoomSummary?, event: Event, isRevealedRedaction: Boolean): E2EDecoration {
        if (roomSummary?.isEncrypted != true) {
            // No decoration for clear room
            // Questionable? what if the event is E2E?
            return E2EDecoration.NONE
        }
        if (event.sendState != SendState.SYNCED) {
            // we don't display e2e decoration if event not synced back
            return E2EDecoration.NONE
        }
        // Redaction wiped the ciphertext, so the (stale) decryption result can't be re-attested and a
        // "Message redacted" placeholder would permanently carry an authenticity warning.
        // Restoring preserved content drops that marker and the m.room.encrypted wrapper with it, so
        // the event would otherwise read as one sent in the clear.
        if (event.isRedacted() || isRevealedRedaction) {
            return E2EDecoration.NONE
        }

        return when (event.mxDecryptionResult?.verificationState) {
            MessageVerificationState.VERIFIED -> E2EDecoration.NONE
            MessageVerificationState.SIGNED_DEVICE_OF_UNVERIFIED_USER -> E2EDecoration.NONE
            MessageVerificationState.UN_SIGNED_DEVICE_OF_VERIFIED_USER -> E2EDecoration.WARN_SENT_BY_UNVERIFIED
            // We neither verified this user so not interesting in that warning?
            MessageVerificationState.UN_SIGNED_DEVICE ->  E2EDecoration.NONE
            MessageVerificationState.UNKNOWN_DEVICE -> E2EDecoration.WARN_SENT_BY_DELETED_SESSION
            MessageVerificationState.UNSAFE_SOURCE -> E2EDecoration.WARN_UNSAFE_KEY
            null -> {
                // No verification state.
                // So could be a clear event, or a legacy decryption, or an UTD event
                if (!event.isEncrypted()) {
                    e2EDecorationForClearEventInE2ERoom(event, roomSummary)
                } else if (event.mxDecryptionResult != null) {
                    // No verification state, so could be a migrated old decryption?
                    if (event.mxDecryptionResult?.isSafe == true) {
                        // for past legacy decryption let's not decorate
                        E2EDecoration.NONE
                    } else {
                        E2EDecoration.WARN_UNSAFE_KEY
                    }
                } else {
                    // Undecrypted event
                    E2EDecoration.NONE
                }
            }
        }
    }

    private suspend fun getE2EDecoration(roomSummary: RoomSummary?, event: Event): E2EDecoration {
        if (roomSummary?.isEncrypted != true) {
            // No decoration for clear room
            // Questionable? what if the event is E2E?
            return E2EDecoration.NONE
        }
        if (event.sendState != SendState.SYNCED) {
            // we don't display e2e decoration if event not synced back
            return E2EDecoration.NONE
        }
        val userCrossSigningInfo = session.cryptoService()
                .crossSigningService()
                .getUserCrossSigningKeys(event.senderId.orEmpty())

        if (userCrossSigningInfo?.isTrusted() == true) {
            return if (event.isEncrypted()) {
                // Do not decorate failed to decrypt, or redaction (we lost sender device info)
                if (event.getClearType() == EventType.ENCRYPTED || event.isRedacted()) {
                    E2EDecoration.NONE
                } else {
                    val sendingDevice = event.getSenderKey()
                            ?.let {
                                session.cryptoService().deviceWithIdentityKey(
                                        event.senderId.orEmpty(),
                                        it,
                                        event.content?.get("algorithm") as? String ?: ""
                                )
                            }
                    if (event.mxDecryptionResult?.isSafe == false) {
                        E2EDecoration.WARN_UNSAFE_KEY
                    } else {
                        when {
                            sendingDevice == null -> {
                                // For now do not decorate this with warning
                                // maybe it's a deleted session
                                E2EDecoration.WARN_SENT_BY_DELETED_SESSION
                            }
                            sendingDevice.trustLevel == null -> {
                                E2EDecoration.WARN_SENT_BY_UNKNOWN
                            }
                            sendingDevice.trustLevel?.isVerified().orFalse() -> {
                                E2EDecoration.NONE
                            }
                            else -> {
                                E2EDecoration.WARN_SENT_BY_UNVERIFIED
                            }
                        }
                    }
                }
            } else {
                e2EDecorationForClearEventInE2ERoom(event, roomSummary)
            }
        } else {
            return if (!event.isEncrypted()) {
                e2EDecorationForClearEventInE2ERoom(event, roomSummary)
            } else if (event.mxDecryptionResult != null) {
                if (event.mxDecryptionResult?.isSafe == true) {
                    E2EDecoration.NONE
                } else {
                    E2EDecoration.WARN_UNSAFE_KEY
                }
            } else {
                E2EDecoration.NONE
            }
        }
    }

    private fun e2EDecorationForClearEventInE2ERoom(event: Event, roomSummary: RoomSummary) =
            when {
                // Do not warn for state event, they are always in clear
                event.isStateEvent() -> E2EDecoration.NONE
                // Types the client itself always sends in clear, even in encrypted rooms
                event.type in alwaysClearEventTypes -> E2EDecoration.NONE
                else -> {
                    val ts = roomSummary.encryptionEventTs ?: 0
                    val eventTs = event.originServerTs ?: 0
                    // If event is in clear after the room enabled encryption we should warn
                    if (eventTs > ts) E2EDecoration.WARN_IN_CLEAR else E2EDecoration.NONE
                }
            }

    private val alwaysClearEventTypes = setOf(EventType.REACTION, EventType.REDACTION)

    private fun E2EDecoration.applyShieldPreferences(): E2EDecoration = when (this) {
        E2EDecoration.WARN_UNSAFE_KEY ->
            if (vectorPreferences.hideKeyBackupShield()) E2EDecoration.NONE else this
        E2EDecoration.WARN_IN_CLEAR,
        E2EDecoration.WARN_SENT_BY_UNVERIFIED,
        E2EDecoration.WARN_SENT_BY_UNKNOWN,
        E2EDecoration.WARN_SENT_BY_DELETED_SESSION ->
            if (vectorPreferences.hideEncryptionWarningShield()) E2EDecoration.NONE else this
        E2EDecoration.NONE -> this
    }

    /**
     * Tiles type message never show the sender information (like verification request), so we should repeat it for next message
     * even if same sender.
     */
    private fun isTileTypeMessage(event: TimelineEvent?): Boolean {
        return when (event?.root?.getClearType()) {
            EventType.KEY_VERIFICATION_DONE,
            EventType.KEY_VERIFICATION_CANCEL -> true
            EventType.MESSAGE -> {
                event.getVectorLastMessageContent() is MessageVerificationRequestContent
            }
            else -> false
        }
    }
}
