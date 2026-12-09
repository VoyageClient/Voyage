/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.core.extensions

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.graphics.drawable.Drawable
import android.os.Build
import android.text.format.DateFormat
import android.view.View
import android.view.ViewGroup
import android.view.ViewPropertyAnimator
import android.widget.ImageView
import android.widget.RelativeLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.MarginLayoutParamsCompat
import androidx.core.view.ViewCompat
import androidx.core.widget.TextViewCompat
import java.util.Locale
import java.util.WeakHashMap

// Layout/View APIs added after API 14 (our floor), wrapped via androidx *Compat shims (or a guarded
// fallback) so the same call sites keep working on ICS. Property forms let call sites be swapped
// mechanically (e.g. `view.background = d` -> `view.backgroundCompat = d`).

// Pre-17 has no logical start/end rules; only physical rules can be cleared with addRule(verb, 0).
fun RelativeLayout.LayoutParams.removeRuleCompat(verb: Int) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
        removeRule(verb)
    } else if (verb in 0..RelativeLayout.CENTER_VERTICAL) {
        @Suppress("DEPRECATION")
        addRule(verb, 0)
    }
}

// START_OF/ALIGN_PARENT_END are API 17 verbs, past the end of the pre-17 rules array; set the
// absolute verb too, as XML layouts here do. On 17+ the relative verb wins.
fun RelativeLayout.LayoutParams.toStartOfCompat(anchor: Int) {
    addRule(RelativeLayout.LEFT_OF, anchor)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
        addRule(RelativeLayout.START_OF, anchor)
    }
}

fun RelativeLayout.LayoutParams.removeToStartOfCompat() {
    removeRuleCompat(RelativeLayout.LEFT_OF)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
        removeRule(RelativeLayout.START_OF)
    }
}

fun RelativeLayout.LayoutParams.alignParentEndCompat(align: Boolean) {
    if (align) addRule(RelativeLayout.ALIGN_PARENT_RIGHT) else removeRuleCompat(RelativeLayout.ALIGN_PARENT_RIGHT)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
        if (align) addRule(RelativeLayout.ALIGN_PARENT_END) else removeRule(RelativeLayout.ALIGN_PARENT_END)
    }
}

// View.setPaddingRelative is API 16+/17+; ViewCompat backports it.
fun View.setPaddingRelativeCompat(start: Int, top: Int, end: Int, bottom: Int) =
        ViewCompat.setPaddingRelative(this, start, top, end, bottom)

// View.setBackground is API 16+.
var View.backgroundCompat: Drawable?
    get() = background
    set(value) {
        ViewCompat.setBackground(this, value)
    }

// AssetFileDescriptor implements Closeable only from API 19, so `use` resolves a close() the
// platform can't dispatch on ICS.
inline fun <R> AssetFileDescriptor.useCompat(block: (AssetFileDescriptor) -> R): R =
        try {
            block(this)
        } finally {
            runCatching { close() }
        }

// Cursor implements Closeable only from API 16, so `use` resolves a close() the platform can't
// dispatch on ICS.
inline fun <R> Cursor.useCompat(block: (Cursor) -> R): R =
        try {
            block(this)
        } finally {
            runCatching { close() }
        }

// ImageView.getAdjustViewBounds is API 16+ (the setter is not); pre-16 nothing sets it, so it is false.
val ImageView.adjustViewBoundsCompat: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN && adjustViewBounds

// AbsSeekBar.getThumb is API 16+; pre-16 the thumb can't be reached, so callers just skip tinting it.
val SeekBar.thumbCompat: Drawable?
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) thumb else null

private val pristinePadding = WeakHashMap<View, IntArray>()

// Setting a background applies that drawable's own padding, and pre-Lollipop selectableItemBackground
// is a 9-patch that reports some. Reading the padding back at call time is too late: androidx's
// PreferenceViewHolder.resetState() has already flattened it on any recycled row.
fun View.setBackgroundKeepingPadding(drawable: Drawable?) {
    val pristine = pristinePadding.getOrPut(this) {
        intArrayOf(paddingLeft, paddingTop, paddingRight, paddingBottom)
    }
    backgroundCompat = drawable
    setPadding(pristine[0], pristine[1], pristine[2], pristine[3])
}

// View.set/getLayoutDirection is API 17+.
var View.layoutDirectionCompat: Int
    get() = ViewCompat.getLayoutDirection(this)
    set(value) {
        ViewCompat.setLayoutDirection(this, value)
    }

// View.isAttachedToWindow is API 19+.
val View.isAttachedToWindowCompat: Boolean
    get() = ViewCompat.isAttachedToWindow(this)

// View.set/getImportantForAccessibility is API 16+.
var View.importantForAccessibilityCompat: Int
    get() = ViewCompat.getImportantForAccessibility(this)
    set(value) {
        ViewCompat.setImportantForAccessibility(this, value)
    }

// MarginLayoutParams.set/getMarginStart/End is API 17+.
var ViewGroup.MarginLayoutParams.marginStartCompat: Int
    get() = MarginLayoutParamsCompat.getMarginStart(this)
    set(value) {
        MarginLayoutParamsCompat.setMarginStart(this, value)
    }

var ViewGroup.MarginLayoutParams.marginEndCompat: Int
    get() = MarginLayoutParamsCompat.getMarginEnd(this)
    set(value) {
        MarginLayoutParamsCompat.setMarginEnd(this, value)
    }

// View.textAlignment is API 17+; pre-17 alignment is gravity-based so set is a no-op and get is INHERIT.
var View.textAlignmentCompat: Int
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) textAlignment else View.TEXT_ALIGNMENT_INHERIT
    set(value) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) textAlignment = value
    }

// TextView.setCompoundDrawablesRelativeWithIntrinsicBounds is API 17+; TextViewCompat backports it.
fun TextView.setCompoundDrawablesRelativeWithIntrinsicBoundsCompat(start: Int, top: Int, end: Int, bottom: Int) =
        TextViewCompat.setCompoundDrawablesRelativeWithIntrinsicBounds(this, start, top, end, bottom)

// Drawable form, for call sites that need to tint the drawable before setting it.
fun TextView.setCompoundDrawablesRelativeWithIntrinsicBoundsCompat(start: Drawable?, top: Drawable?, end: Drawable?, bottom: Drawable?) =
        TextViewCompat.setCompoundDrawablesRelativeWithIntrinsicBounds(this, start, top, end, bottom)

// DateFormat.getBestDateTimePattern is API 18+; pre-18 fall back to the skeleton itself.
fun getBestDateTimePatternCompat(locale: Locale, skeleton: String): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR2) {
            DateFormat.getBestDateTimePattern(locale, skeleton)
        } else {
            skeleton
        }

// ViewPropertyAnimator.withLayer is API 16+ (and so is withEndAction); pre-16 does what it does — hold a
// hardware layer for the duration of the animation — through a listener.
fun ViewPropertyAnimator.withLayerCompat(view: View): ViewPropertyAnimator {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) return withLayer()
    view.setLayerType(View.LAYER_TYPE_HARDWARE, null)
    return setListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
            view.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    })
}
