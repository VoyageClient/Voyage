/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.lib.animatedimage

// A zero delay has no portable playback speed; anything else is kept as authored.
internal fun frameDelayMs(duration: Int): Int = if (duration > 0) duration else 20
