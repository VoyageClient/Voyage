/*
 * Copyright 2022-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.media

interface AttachmentInteractionListener {
    fun onDismiss()
    fun onShare()
    fun onAddSticker()
    fun onDownload()
    fun onForward()
    fun onShowInChat()
    fun onPictureInPicture()
    fun onShowInfo()
    fun onPlayPause(play: Boolean)
    fun videoSeekTo(percent: Int)
    fun onPlaybackSpeedChanged(speed: Float, changePitch: Boolean)
    fun onVolumeChanged(gain: Float, muted: Boolean)

    /** A menu or dialog that was holding the controls open has closed. */
    fun onControlsInteractionEnded()
}
