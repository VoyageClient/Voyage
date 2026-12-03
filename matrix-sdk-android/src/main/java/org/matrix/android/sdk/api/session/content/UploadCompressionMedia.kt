/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.api.session.content

/** The kinds of upload with compression settings of their own. The app's settings screen writes the key. */
enum class UploadCompressionMedia(val defaultMinimumBytes: Long) {
    PHOTO(512 * 1024L),
    ANIMATION(2 * 1024 * 1024L),
    VIDEO(2 * 1024 * 1024L);

    val minimumSizeKey: String get() = "upload_compression_${name}_min_size"
}
