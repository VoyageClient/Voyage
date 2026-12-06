/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.action

import androidx.core.net.toUri
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import im.vector.app.core.intent.getMimeTypeFromUri
import im.vector.app.core.utils.openLocation
import im.vector.app.core.utils.saveMedia
import im.vector.app.core.utils.shareMedia
import im.vector.app.core.utils.shareText
import im.vector.app.features.location.toLocationData
import im.vector.app.features.notifications.NotificationUtils
import im.vector.app.features.session.coroutineScope
import im.vector.app.features.share.ForwardPayloadHolder
import im.vector.app.features.share.IncomingShareActivity
import im.vector.lib.core.utils.timer.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.room.model.message.MessageContent
import org.matrix.android.sdk.api.session.room.model.message.MessageEmoteContent
import org.matrix.android.sdk.api.session.room.model.message.MessageLocationContent
import org.matrix.android.sdk.api.session.room.model.message.MessageNoticeContent
import org.matrix.android.sdk.api.session.room.model.message.MessageTextContent
import org.matrix.android.sdk.api.session.room.model.message.MessageWithAttachmentContent
import org.matrix.android.sdk.api.session.room.model.message.getFileName
import javax.inject.Inject

class MessageMediaActions @Inject constructor(
        private val session: Session,
        private val notificationUtils: NotificationUtils,
        private val clock: Clock,
) {
    fun forward(fragment: Fragment, action: EventSharedAction.Forward) {
        val payloadId = ForwardPayloadHolder.put(action.content)
        fragment.startActivity(IncomingShareActivity.forwardIntent(fragment.requireContext(), action.eventType, payloadId))
    }

    fun share(fragment: Fragment, content: MessageContent, onError: (Throwable) -> Unit) {
        when (content) {
            is MessageTextContent, is MessageEmoteContent, is MessageNoticeContent -> shareText(fragment.requireContext(), content.body)
            is MessageLocationContent -> content.toLocationData()?.let { openLocation(fragment.requireActivity(), it.latitude, it.longitude) }
            is MessageWithAttachmentContent -> fragment.viewLifecycleOwner.lifecycleScope.launch {
                runCatching { session.fileService().downloadFile(messageContent = content) }
                        .mapCatching { file ->
                            val context = fragment.requireContext()
                            shareMedia(context, file, getMimeTypeFromUri(context, file.toUri()))
                        }
                        .onFailure { if (it !is CancellationException) onError(it) }
            }
        }
    }

    fun save(fragment: Fragment, items: List<MessageWithAttachmentContent>, onError: (Throwable) -> Unit) {
        val context = fragment.requireContext().applicationContext
        session.coroutineScope.launch {
            items.forEach { content ->
                runCatching {
                    val file = session.fileService().downloadFile(messageContent = content)
                    saveMedia(
                            context = context,
                            file = file,
                            title = content.getFileName(),
                            mediaMimeType = content.mimeType ?: getMimeTypeFromUri(context, file.toUri()),
                            notificationUtils = notificationUtils,
                            currentTimeMillis = clock.epochMillis(),
                    )
                }.onFailure {
                    if (it is CancellationException) throw it
                    if (fragment.view != null) onError(it)
                }
            }
        }
    }
}
