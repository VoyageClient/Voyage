/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.view

import android.view.View
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.annotation.IdRes
import androidx.core.view.isGone
import androidx.core.view.isInvisible
import im.vector.app.core.extensions.alignParentEndCompat
import im.vector.app.core.extensions.marginStartCompat
import im.vector.app.core.extensions.removeRuleCompat
import im.vector.app.core.extensions.removeToStartOfCompat
import im.vector.app.core.extensions.toStartOfCompat
import kotlin.math.roundToInt

// messageTimeView's layout_marginStart in the timeline row layouts.
private const val SENDER_ROW_TIME_MARGIN_DP = 8f

/**
 * Moves [timeView] between the sender row and the end of [contentView]'s first line. Beside the content
 * the send-state views sit in front of the time; the content already ends at them, so it wraps before
 * the time. All views must be RelativeLayout siblings; the other branch restores the layout XML's rules.
 */
fun placeTimestampBesideContent(
        timeView: TextView,
        contentView: View,
        @IdRes senderNameId: Int,
        sendStateViews: List<View>,
        beside: Boolean,
        contentTopInset: Int,
) {
    val timeParams = timeView.layoutParams as? RelativeLayout.LayoutParams ?: return
    if (beside) {
        timeParams.removeRuleCompat(RelativeLayout.ALIGN_BASELINE)
        timeParams.addRule(RelativeLayout.ALIGN_TOP, contentView.id)
        timeParams.topMargin = contentTopInset + firstLineBaselineShift(timeView)
        timeParams.marginStartCompat = 0
    } else {
        timeParams.addRule(RelativeLayout.ALIGN_BASELINE, senderNameId)
        timeParams.removeRuleCompat(RelativeLayout.ALIGN_TOP)
        timeParams.topMargin = 0
        timeParams.marginStartCompat = (SENDER_ROW_TIME_MARGIN_DP * timeView.resources.displayMetrics.density).roundToInt()
    }
    timeView.layoutParams = timeParams
    sendStateViews.forEach { view ->
        val params = view.layoutParams as? RelativeLayout.LayoutParams ?: return@forEach
        if (beside) {
            params.alignParentEndCompat(false)
            params.toStartOfCompat(timeView.id)
        } else {
            params.removeToStartOfCompat()
            params.alignParentEndCompat(true)
        }
        view.layoutParams = params
    }
}

// An idle slot would still push the wrap point away from the time; render() resets it on the next bind.
fun collapseIdleSendState(sendStateView: View, beside: Boolean) {
    if (beside && sendStateView.isInvisible) {
        sendStateView.isGone = true
    }
}

// Shifts the smaller time text down so its baseline meets that of a body-text first line.
private fun firstLineBaselineShift(timeView: TextView): Int {
    val bodySize = timeView.resources.getDimension(im.vector.lib.ui.styles.R.dimen.text_size_body)
    val ascentRatio = -timeView.paint.fontMetrics.top / timeView.textSize
    return ((bodySize - timeView.textSize) * ascentRatio).roundToInt().coerceAtLeast(0)
}
