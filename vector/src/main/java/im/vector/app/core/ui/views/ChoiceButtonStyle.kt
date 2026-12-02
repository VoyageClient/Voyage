/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.core.ui.views

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import im.vector.app.features.themes.ThemeUtils

/** The look of a picked option in the editor sheets' text-button rows: accent, bold and a dashed outline. */
class ChoiceButtonStyle(private val context: Context) {

    private val accent = ThemeUtils.getColorFromContextTheme(context, com.google.android.material.R.attr.colorAccent)
    private val normal = ThemeUtils.getColorFromContextTheme(context, im.vector.lib.ui.styles.R.attr.vctr_content_secondary)
    private val density = context.resources.displayMetrics.density
    private val rippleResource =
            ThemeUtils.getAttribute(context, androidx.appcompat.R.attr.selectableItemBackground)?.resourceId ?: 0

    fun apply(button: TextView, selected: Boolean) {
        button.setTextColor(if (selected) accent else normal)
        button.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
        val ripple = if (rippleResource == 0) null else ContextCompat.getDrawable(context, rippleResource)
        val background = if (selected) LayerDrawable(listOfNotNull(dashedBorder(), ripple).toTypedArray()) else ripple
        ViewCompat.setBackground(button, background)
    }

    private fun dashedBorder(): Drawable = GradientDrawable().apply {
        setColor(Color.TRANSPARENT)
        setStroke(density.toInt().coerceAtLeast(1), accent, DASH_DP * density, DASH_DP * density)
    }

    companion object {
        private const val DASH_DP = 4f
    }
}
