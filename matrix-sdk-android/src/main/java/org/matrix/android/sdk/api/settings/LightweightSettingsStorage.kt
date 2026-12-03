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

package org.matrix.android.sdk.api.settings

import org.matrix.android.sdk.api.session.content.UploadCompressionMedia

interface LightweightSettingsStorage {
    fun setThreadMessagesEnabled(enabled: Boolean)
    fun areThreadMessagesEnabled(): Boolean

    /** Whether reactions are rendered in the timeline, and so are something to read. */
    fun areReactionsShownInTimeline(roomId: String? = null): Boolean

    fun shouldShowHiddenThreadEvents(roomId: String? = null): Boolean

    /** Whether EXIF/location metadata should be stripped from images and videos before upload. */
    fun shouldStripMediaMetadata(): Boolean

    /** Whether to sync over MSC4525 / MSC4186 when the homeserver offers them, instead of sync v2. */
    fun isSlidingSyncEnabled(): Boolean

    /** Whether sends are checked for a homeserver faking their success, i.e. a shadow-banned account. */
    fun isShadowBanDetectionEnabled(): Boolean

    /** Who generates link previews for [userId] in the given room; the room's own override wins over the account-wide one. */
    fun getLinkPreviewSource(userId: String, roomId: String, isEncrypted: Boolean): LinkPreviewSource

    /** Uploads of [media] smaller than this go out uncompressed unless the sender chose settings for them; 0 compresses any size. */
    fun compressionMinimumBytes(media: UploadCompressionMedia): Long
}
