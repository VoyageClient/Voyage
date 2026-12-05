/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.core.utils

import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import im.vector.app.core.error.ErrorFormatter
import im.vector.app.features.media.MxcMediaOpener
import im.vector.app.features.navigation.Navigator
import im.vector.app.features.permalink.PermalinkHandler
import im.vector.lib.strings.CommonStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.billcarsonfr.jsonviewer.JSonViewerValueKind
import org.matrix.android.sdk.api.session.Session
import javax.inject.Inject

class JsonViewerActions @Inject constructor(
        private val session: Session,
        private val navigator: Navigator,
        private val permalinkHandler: PermalinkHandler,
        private val mediaOpener: MxcMediaOpener,
        private val errorFormatter: ErrorFormatter,
) {
    fun open(fragment: Fragment, roomId: String?, kind: JSonViewerValueKind, value: String) {
        open(fragment.requireActivity(), fragment.viewLifecycleOwner, roomId, kind, value)
    }

    fun open(activity: FragmentActivity, owner: LifecycleOwner, roomId: String?, kind: JSonViewerValueKind, value: String) {
        owner.lifecycleScope.launch {
            try {
                when (kind) {
                    JSonViewerValueKind.USER_ID -> navigator.openRoomMemberProfile(value, roomId, activity)
                    JSonViewerValueKind.ROOM_ID -> session.permalinkService().createRoomPermalink(value, forceMatrixTo = true)
                            ?.let { permalinkHandler.launch(activity, it) }
                    JSonViewerValueKind.EVENT_ID -> {
                        val targetRoom = roomId ?: withContext(Dispatchers.IO) { session.eventService().getCachedRoomIdForEvent(value) }
                        if (targetRoom == null) {
                            MaterialAlertDialogBuilder(activity)
                                    .setMessage(CommonStrings.json_viewer_event_room_unknown)
                                    .setPositiveButton(CommonStrings.ok, null)
                                    .show()
                        } else {
                            val link = session.permalinkService().createPermalink(targetRoom, value, forceMatrixTo = true)
                            permalinkHandler.launch(activity, link)
                        }
                    }
                    JSonViewerValueKind.MXC_URL -> mediaOpener.open(activity, roomId, mediaOpener.download(value), activity.window.decorView)
                    JSonViewerValueKind.TIMESTAMP -> Unit
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                MaterialAlertDialogBuilder(activity)
                        .setMessage(errorFormatter.toHumanReadable(failure))
                        .setPositiveButton(CommonStrings.ok, null)
                        .show()
            }
        }
    }
}
