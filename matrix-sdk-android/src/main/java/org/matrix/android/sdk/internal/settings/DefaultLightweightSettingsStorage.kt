/*
 * Copyright (c) 2022 The Matrix.org Foundation C.I.C.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.matrix.android.sdk.internal.settings

import org.matrix.android.sdk.api.MatrixConfiguration
import org.matrix.android.sdk.api.session.content.UploadCompressionMedia
import org.matrix.android.sdk.api.session.sync.RoomSyncScope
import org.matrix.android.sdk.api.settings.LightweightSettingsStorage
import org.matrix.android.sdk.api.settings.LinkPreviewSource
import org.matrix.android.sdk.internal.platform.KeyValueStoreFactory
import org.matrix.android.sdk.internal.session.sync.SyncPresence
import javax.inject.Inject

/**
 * The purpose of this class is to provide an alternative and lightweight way to store settings/data
 * on the sdk without using the database. This should be used just for sdk/user preferences and
 * not for large data sets
 */
internal class DefaultLightweightSettingsStorage @Inject constructor(
        storeFactory: KeyValueStoreFactory,
        private val matrixConfiguration: MatrixConfiguration
) : LightweightSettingsStorage {

    // The default store on purpose: some keys are shared with app-side preferences.
    private val sdkDefaultPrefs = storeFactory.defaultStore()

    override fun setThreadMessagesEnabled(enabled: Boolean) {
        sdkDefaultPrefs.putBoolean(MATRIX_SDK_SETTINGS_THREAD_MESSAGES_ENABLED, enabled)
    }

    override fun areThreadMessagesEnabled(): Boolean {
        return sdkDefaultPrefs.getBoolean(MATRIX_SDK_SETTINGS_THREAD_MESSAGES_ENABLED, matrixConfiguration.threadMessagesEnabledDefault)
    }

    // Backed by the app's "Show reactions" toggle (shared default prefs); defaults to off.
    override fun areReactionsShownInTimeline(roomId: String?): Boolean {
        return roomBoolean(SETTINGS_SHOW_REACTIONS, roomId)
    }

    override fun shouldShowHiddenThreadEvents(roomId: String?): Boolean {
        return sdkDefaultPrefs.getBoolean(SETTINGS_DEVELOPER_MODE, false) &&
                roomBoolean(SETTINGS_SHOW_HIDDEN_EVENTS, roomId) &&
                roomBoolean(SETTINGS_SHOW_HIDDEN_THREAD_EVENTS, roomId)
    }

    private fun roomBoolean(key: String, roomId: String?): Boolean {
        val roomKey = roomId?.let { "${key}_$it" }
        return if (roomKey != null && sdkDefaultPrefs.contains(roomKey)) {
            sdkDefaultPrefs.getBoolean(roomKey, false)
        } else {
            sdkDefaultPrefs.getBoolean(key, false)
        }
    }

    // Backed by the app's "Media and avatars" toggle (shared default prefs); defaults to on.
    override fun shouldStripMediaMetadata(): Boolean {
        return sdkDefaultPrefs.getBoolean(SETTINGS_STRIP_MEDIA_METADATA, true)
    }

    // Backed by the app's labs toggle (shared default prefs); defaults to on.
    override fun isSlidingSyncEnabled(): Boolean {
        return sdkDefaultPrefs.getBoolean(SETTINGS_LABS_SLIDING_SYNC, true)
    }

    // Backed by the app's "Security & privacy" toggle (shared default prefs); defaults to on.
    override fun isShadowBanDetectionEnabled(): Boolean {
        return sdkDefaultPrefs.getBoolean(SETTINGS_SHADOW_BAN_DETECTION, true)
    }

    // Backed by the app's per-account "Link previews" settings (shared default prefs).
    override fun getLinkPreviewSource(userId: String, roomId: String, isEncrypted: Boolean): LinkPreviewSource {
        LinkPreviewSource.fromValue(sdkDefaultPrefs.getString("${SETTINGS_LINK_PREVIEW_SOURCE}_${userId}_$roomId", null))?.let { return it }
        return if (isEncrypted) {
            LinkPreviewSource.fromValue(sdkDefaultPrefs.getString("${SETTINGS_LINK_PREVIEW_ENCRYPTED}_$userId", null)) ?: LinkPreviewSource.DEVICE
        } else {
            LinkPreviewSource.fromValue(sdkDefaultPrefs.getString("${SETTINGS_LINK_PREVIEW_UNENCRYPTED}_$userId", null)) ?: LinkPreviewSource.SERVER
        }
    }

    // Backed by the app's compression settings (shared default prefs).
    override fun compressionMinimumBytes(media: UploadCompressionMedia): Long =
            sdkDefaultPrefs.getLong(media.minimumSizeKey, media.defaultMinimumBytes)

    internal fun getRoomSyncScope(userId: String): RoomSyncScope {
        return RoomSyncScope.fromValue(sdkDefaultPrefs.getString("${SETTINGS_ROOM_SYNC_SCOPE}_$userId", null)) ?: RoomSyncScope.ALL
    }

    internal fun setRoomSyncScope(userId: String, scope: RoomSyncScope) {
        sdkDefaultPrefs.putString("${SETTINGS_ROOM_SYNC_SCOPE}_$userId", scope.value)
    }

    /**
     * Set the presence status sent on syncs when the application is in foreground.
     *
     * @param presence the presence status that should be sent on sync
     */
    internal fun setSyncPresenceStatus(presence: SyncPresence) {
        sdkDefaultPrefs.putString(MATRIX_SDK_SETTINGS_FOREGROUND_PRESENCE_STATUS, presence.value)
    }

    /**
     * Get the presence status that should be sent on syncs when the application is in foreground.
     *
     * @return the presence status that should be sent on sync
     */
    internal fun getSyncPresenceStatus(): SyncPresence {
        val presenceString = sdkDefaultPrefs.getString(MATRIX_SDK_SETTINGS_FOREGROUND_PRESENCE_STATUS, SyncPresence.Online.value)
        return SyncPresence.from(presenceString) ?: SyncPresence.Online
    }

    companion object {
        const val MATRIX_SDK_SETTINGS_THREAD_MESSAGES_ENABLED = "MATRIX_SDK_SETTINGS_THREAD_MESSAGES_ENABLED"
        private const val MATRIX_SDK_SETTINGS_FOREGROUND_PRESENCE_STATUS = "MATRIX_SDK_SETTINGS_FOREGROUND_PRESENCE_STATUS"

        // Must match the app-side preference key (im.vector.app VectorPreferences).
        private const val SETTINGS_SHOW_REACTIONS = "SETTINGS_SHOW_REACTIONS_KEY"
        private const val SETTINGS_DEVELOPER_MODE = "SETTINGS_DEVELOPER_MODE_PREFERENCE_KEY"
        private const val SETTINGS_SHOW_HIDDEN_EVENTS = "SETTINGS_LABS_SHOW_HIDDEN_EVENTS_PREFERENCE_KEY"
        private const val SETTINGS_SHOW_HIDDEN_THREAD_EVENTS = "SETTINGS_LABS_SHOW_HIDDEN_THREAD_EVENTS_PREFERENCE_KEY"
        private const val SETTINGS_STRIP_MEDIA_METADATA = "SETTINGS_STRIP_MEDIA_METADATA_KEY"
        private const val SETTINGS_LABS_SLIDING_SYNC = "SETTINGS_LABS_SLIDING_SYNC_KEY"
        private const val SETTINGS_SHADOW_BAN_DETECTION = "SETTINGS_SHADOW_BAN_DETECTION_KEY"
        private const val SETTINGS_LINK_PREVIEW_ENCRYPTED = "SETTINGS_LINK_PREVIEW_ENCRYPTED_KEY"
        private const val SETTINGS_LINK_PREVIEW_UNENCRYPTED = "SETTINGS_LINK_PREVIEW_UNENCRYPTED_KEY"
        private const val SETTINGS_LINK_PREVIEW_SOURCE = "SETTINGS_LINK_PREVIEW_SOURCE_KEY"
        private const val SETTINGS_ROOM_SYNC_SCOPE = "SETTINGS_ROOM_SYNC_SCOPE_KEY"
    }
}
