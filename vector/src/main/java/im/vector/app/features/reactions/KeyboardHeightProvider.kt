/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.reactions

import android.app.Activity
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.PopupWindow
import im.vector.app.core.utils.KeyboardDebug

/**
 * Measures the on-screen soft-keyboard height across all API levels using the classic invisible-popup
 * trick (a 0-width popup that fills the window height; the difference between the window and its visible
 * frame is the keyboard height). Works pre-Lollipop, unlike WindowInsets-based detection.
 */
class KeyboardHeightProvider(private val activity: Activity) : PopupWindow(activity) {

    var onKeyboardHeightChanged: ((height: Int) -> Unit)? = null

    // The bottom system bar height (soft nav bar / gesture home bar), measured device-agnostically: when
    // the keyboard is closed, (screenHeight - visibleFrame.bottom) is exactly that bar. 0 on hardware-key
    // devices. Used to inset the panel content above the bar without relying on API 23+ WindowInsets.
    var navigationBarHeight = 0
        private set

    private val popupView = View(activity)
    private val parentView: View = activity.findViewById(android.R.id.content)
    private var lastHeight = -1
    private var lastScreenHeight = screenHeight()
    val currentKeyboardHeight: Int get() = lastHeight

    // In dp: a 48dp three-button navigation bar is already ~170px at xxxhdpi.
    val openThreshold = (KEYBOARD_OPEN_THRESHOLD_DP * activity.resources.displayMetrics.density).toInt()

    init {
        contentView = popupView
        // Resize-only: STATE_ALWAYS_VISIBLE would re-raise the IME on every resume targeted at this
        // non-focusable window, so the keyboard returns with nothing focused to type into.
        @Suppress("DEPRECATION")
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        inputMethodMode = INPUT_METHOD_NEEDED
        width = 0
        height = ViewGroup.LayoutParams.MATCH_PARENT
        setBackgroundDrawable(ColorDrawable(0))
        popupView.viewTreeObserver.addOnGlobalLayoutListener { handleOnGlobalLayout() }
    }

    fun start() {
        if (!isShowing && parentView.windowToken != null) {
            showAtLocation(parentView, Gravity.NO_GRAVITY, 0, 0)
        }
    }

    fun close() {
        onKeyboardHeightChanged = null
        dismiss()
    }

    /**
     * The full display height, nav bar included. The 0-width popup's own rootView height is NOT it, and
     * (screenHeight - visibleFrame.bottom) would go negative without the real metrics.
     */
    fun screenHeight(): Int = realMetrics().heightPixels

    fun isLandscape(): Boolean = realMetrics().let { it.widthPixels > it.heightPixels }

    private fun realMetrics(): android.util.DisplayMetrics {
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            activity.windowManager.defaultDisplay.getRealMetrics(metrics)
        } else {
            activity.windowManager.defaultDisplay.getMetrics(metrics)
        }
        return metrics
    }

    private fun handleOnGlobalLayout() {
        val rect = Rect()
        popupView.getWindowVisibleDisplayFrame(rect)
        // Rotating, the real metrics turn before the visible frame does; the pass after agrees again.
        val screenHeight = screenHeight()
        if (screenHeight != lastScreenHeight) {
            lastScreenHeight = screenHeight
            return
        }
        val keyboardHeight = screenHeight - rect.bottom
        // Keyboard closed: what's left below the visible frame is just the bottom system bar.
        if (keyboardHeight in 0 until openThreshold) {
            navigationBarHeight = keyboardHeight
        }
        if (keyboardHeight != lastHeight) {
            KeyboardDebug.log { "HeightProvider $lastHeight->$keyboardHeight frame=$rect screen=$screenHeight popupShowing=$isShowing" }
            lastHeight = keyboardHeight
            onKeyboardHeightChanged?.invoke(keyboardHeight)
        }
    }

    companion object {
        private const val KEYBOARD_OPEN_THRESHOLD_DP = 80
    }
}
