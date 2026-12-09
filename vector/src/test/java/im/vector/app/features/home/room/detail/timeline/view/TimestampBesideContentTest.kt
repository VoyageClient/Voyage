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
import org.amshove.kluent.shouldBeEqualTo
import org.amshove.kluent.shouldBeGreaterOrEqualTo
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TimestampBesideContentTest {

    private val context = RuntimeEnvironment.getApplication()
    private val name = TextView(context).apply { id = NAME_ID }
    private val time = TextView(context).apply { id = TIME_ID; textSize = 12f }
    private val content = View(context).apply { id = CONTENT_ID }
    private val sendState = View(context).apply { id = SEND_STATE_ID }

    init {
        RelativeLayout(context).apply {
            addView(name, RelativeLayout.LayoutParams(0, 0))
            addView(time, RelativeLayout.LayoutParams(0, 0).apply {
                addRule(RelativeLayout.ALIGN_BASELINE, NAME_ID)
                addRule(RelativeLayout.ALIGN_PARENT_END)
                addRule(RelativeLayout.ALIGN_PARENT_RIGHT)
            })
            addView(content, RelativeLayout.LayoutParams(0, 0).apply {
                addRule(RelativeLayout.START_OF, SEND_STATE_ID)
                addRule(RelativeLayout.LEFT_OF, SEND_STATE_ID)
            })
            addView(sendState, RelativeLayout.LayoutParams(0, 0).apply {
                addRule(RelativeLayout.ALIGN_PARENT_END)
                addRule(RelativeLayout.ALIGN_PARENT_RIGHT)
            })
        }
    }

    @Test
    fun `beside the content the time stays at the edge with the send state in front of it`() {
        place(beside = true)

        val timeRules = time.rules(View.LAYOUT_DIRECTION_LTR)
        timeRules[RelativeLayout.ALIGN_BASELINE] shouldBeEqualTo 0
        timeRules[RelativeLayout.ALIGN_TOP] shouldBeEqualTo CONTENT_ID
        timeRules[RelativeLayout.ALIGN_PARENT_RIGHT] shouldBeEqualTo RelativeLayout.TRUE
        timeRules[RelativeLayout.LEFT_OF] shouldBeEqualTo 0
        val sendStateRules = sendState.rules(View.LAYOUT_DIRECTION_LTR)
        sendStateRules[RelativeLayout.ALIGN_PARENT_RIGHT] shouldBeEqualTo 0
        sendStateRules[RelativeLayout.LEFT_OF] shouldBeEqualTo TIME_ID
        content.rules(View.LAYOUT_DIRECTION_LTR)[RelativeLayout.LEFT_OF] shouldBeEqualTo SEND_STATE_ID
        (time.layoutParams as RelativeLayout.LayoutParams).topMargin shouldBeGreaterOrEqualTo 4
        (time.layoutParams as RelativeLayout.LayoutParams).marginStart shouldBeEqualTo 0
    }

    @Test
    fun `an idle send state only stops taking space beside the content`() {
        sendState.visibility = View.INVISIBLE
        collapseIdleSendState(sendState, beside = false)
        sendState.visibility shouldBeEqualTo View.INVISIBLE

        collapseIdleSendState(sendState, beside = true)
        sendState.visibility shouldBeEqualTo View.GONE

        sendState.visibility = View.VISIBLE
        collapseIdleSendState(sendState, beside = true)
        sendState.visibility shouldBeEqualTo View.VISIBLE
    }

    @Test
    fun `beside the content mirrors in right-to-left layouts`() {
        place(beside = true)

        time.rules(View.LAYOUT_DIRECTION_RTL)[RelativeLayout.ALIGN_PARENT_LEFT] shouldBeEqualTo RelativeLayout.TRUE
        val sendStateRules = sendState.rules(View.LAYOUT_DIRECTION_RTL)
        sendStateRules[RelativeLayout.RIGHT_OF] shouldBeEqualTo TIME_ID
        sendStateRules[RelativeLayout.LEFT_OF] shouldBeEqualTo 0
        sendStateRules[RelativeLayout.ALIGN_PARENT_LEFT] shouldBeEqualTo 0
    }

    @Test
    fun `a recycled row gets the sender-row rules back`() {
        place(beside = true)
        place(beside = false)

        val timeRules = time.rules(View.LAYOUT_DIRECTION_LTR)
        timeRules[RelativeLayout.ALIGN_BASELINE] shouldBeEqualTo NAME_ID
        timeRules[RelativeLayout.ALIGN_TOP] shouldBeEqualTo 0
        timeRules[RelativeLayout.ALIGN_PARENT_RIGHT] shouldBeEqualTo RelativeLayout.TRUE
        val sendStateRules = sendState.rules(View.LAYOUT_DIRECTION_LTR)
        sendStateRules[RelativeLayout.LEFT_OF] shouldBeEqualTo 0
        sendStateRules[RelativeLayout.ALIGN_PARENT_RIGHT] shouldBeEqualTo RelativeLayout.TRUE
        (time.layoutParams as RelativeLayout.LayoutParams).topMargin shouldBeEqualTo 0
        (time.layoutParams as RelativeLayout.LayoutParams).marginStart shouldBeGreaterOrEqualTo 1
    }

    private fun place(beside: Boolean) = placeTimestampBesideContent(
            timeView = time,
            contentView = content,
            senderNameId = NAME_ID,
            sendStateViews = listOf(sendState),
            beside = beside,
            contentTopInset = 4,
    )

    private fun View.rules(direction: Int) = (layoutParams as RelativeLayout.LayoutParams).getRules(direction)

    private companion object {
        const val NAME_ID = 101
        const val TIME_ID = 102
        const val CONTENT_ID = 103
        const val SEND_STATE_ID = 104
    }
}
