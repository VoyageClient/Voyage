/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.attachments.editor.video

import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import im.vector.app.core.ui.views.ChoiceButtonStyle
import im.vector.lib.strings.CommonStrings

/** The row of step sizes the speed and volume sheets both offer, added to an existing label row. */
class StepSelector(
        private val container: LinearLayout,
        private val percentages: List<Int>,
        initial: Int,
        private val onSelected: (Int) -> Unit,
) {

    private val context = container.context
    private val buttons = mutableListOf<TextView>()
    private val style = ChoiceButtonStyle(context)

    var percentage = initial
        private set

    var isEnabled: Boolean = true
        set(value) {
            field = value
            buttons.forEach { it.isEnabled = value }
        }

    init {
        percentages.forEach { value ->
            val button = TextView(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                gravity = Gravity.CENTER
                text = context.getString(CommonStrings.video_editor_step_value, value)
                setOnClickListener {
                    percentage = value
                    render()
                    onSelected(value)
                }
            }
            buttons.add(button)
            container.addView(button)
        }
        render()
    }

    private fun render() = buttons.forEachIndexed { index, button ->
        style.apply(button, percentages[index] == percentage)
    }
}
