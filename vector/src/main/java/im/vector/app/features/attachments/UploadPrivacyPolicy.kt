/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.attachments

import im.vector.app.features.settings.PrivacyMode
import im.vector.app.features.settings.VectorPreferences
import org.matrix.android.sdk.api.session.content.ContentAttachmentData
import org.matrix.android.sdk.api.session.room.Room
import org.matrix.android.sdk.api.session.room.model.RoomJoinRules
import javax.inject.Inject

/** Filename randomization and metadata stripping for an upload, as the room (or else the account) wants them. */
class UploadPrivacyPolicy @Inject constructor(
        private val vectorPreferences: VectorPreferences,
) {
    fun shouldRandomizeFilenames(room: Room): Boolean =
            vectorPreferences.getRoomRandomizeFilenamesOverride(room.roomId)
                    ?: vectorPreferences.uploadFilenameMode().appliesTo(room)

    fun shouldStripMetadata(room: Room): Boolean =
            vectorPreferences.getRoomStripMetadataOverride(room.roomId)
                    ?: vectorPreferences.stripMediaMetadataMode().appliesTo(room)

    fun applyTo(room: Room, attachments: List<ContentAttachmentData>): List<ContentAttachmentData> {
        val randomize = shouldRandomizeFilenames(room)
        val stripMetadata = shouldStripMetadata(room)
        return attachments.map {
            (if (randomize) it.withRandomizedFilename() else it).copy(stripMetadata = stripMetadata)
        }
    }

    private fun PrivacyMode.appliesTo(room: Room): Boolean = when (this) {
        PrivacyMode.ALWAYS -> true
        PrivacyMode.NEVER -> false
        // Only worth doing where strangers can read the room back.
        PrivacyMode.PUBLIC_ROOMS -> room.roomSummary()?.joinRules == RoomJoinRules.PUBLIC
    }
}
