/*
 * Copyright 2022-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.style

import android.os.Parcelable
import androidx.annotation.DrawableRes
import im.vector.app.R
import im.vector.app.features.home.room.detail.timeline.view.infoInBubbles
import im.vector.app.features.themes.ScBubbleAppearance
import kotlinx.parcelize.Parcelize

sealed interface TimelineMessageLayout : Parcelable {

    val layoutRes: Int
    val showAvatar: Boolean
    val showDisplayName: Boolean
    val showTimestamp: Boolean

    // A grouped message with no sender row shows its time at the end of the content's first line.
    val timestampBesideContent: Boolean

    fun showsE2eDecorationInFooter(): Boolean = false

    @Parcelize
    data class Default(
            override val showAvatar: Boolean,
            override val showDisplayName: Boolean,
            override val showTimestamp: Boolean,
            override val timestampBesideContent: Boolean = false,
            // Keep defaultLayout generated on epoxy items
            override val layoutRes: Int = 0,
    ) : TimelineMessageLayout

    @Parcelize
    data class ScBubble(
            override val showAvatar: Boolean,
            override val showDisplayName: Boolean,
            override val showTimestamp: Boolean = true,
            val bubbleAppearance: ScBubbleAppearance,
            val isIncoming: Boolean,
            val reverseBubble: Boolean,
            val singleSidedLayout: Boolean,
            val isRealBubble: Boolean,
            val isPseudoBubble: Boolean,
            val isNotice: Boolean,
            val timestampAsOverlay: Boolean,
            val tintOutgoing: Boolean = true,
            override val timestampBesideContent: Boolean = false,
            override val layoutRes: Int = if (isIncoming) {
                R.layout.item_timeline_event_sc_bubble_incoming_base
            } else {
                R.layout.item_timeline_event_sc_bubble_outgoing_base
            },
            @DrawableRes
            val bubbleDrawable: Int = if (isPseudoBubble) {
                0
            } else if (showAvatar) { // tail
                if (reverseBubble) { // outgoing
                    bubbleAppearance.textBubbleOutgoing
                } else { // incoming
                    bubbleAppearance.textBubbleIncoming
                }
            } else { // notail
                if (reverseBubble) { // outgoing
                    bubbleAppearance.textBubbleOutgoingNoTail
                } else { // incoming
                    bubbleAppearance.textBubbleIncomingNoTail
                }
            }
    ) : TimelineMessageLayout {
        override fun showsE2eDecorationInFooter(): Boolean = infoInBubbles(this)
    }
}

/** True when the row already draws a bubble behind its content, so a media pill would double up. */
val TimelineMessageLayout.drawsBubbleBackground: Boolean
    get() = this is TimelineMessageLayout.ScBubble && isRealBubble
