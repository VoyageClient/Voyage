/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.core.utils

import android.app.Activity
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.amshove.kluent.shouldBe
import org.amshove.kluent.shouldBeEqualTo
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class StaleFocusTest {

    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val editor = EditText(activity)
    private val root = LinearLayout(activity).apply {
        addView(FrameLayout(activity).apply { addView(TextView(activity)) })
        addView(editor)
        activity.setContentView(this)
    }

    @Test
    fun `a cleared focus chain leaves the editor flagged but untracked`() {
        strandEditorFocus()

        editor.isFocused shouldBe true
        root.findFocus() shouldBe null
    }

    @Test
    fun `clearing the stale flag lets the editor take focus again`() {
        strandEditorFocus()

        editor.clearStaleFocus() shouldBeEqualTo true
        editor.requestFocus()

        root.findFocus() shouldBe editor
    }

    @Test
    fun `leaves real focus alone`() {
        editor.requestFocus()

        editor.clearStaleFocus() shouldBeEqualTo false
        root.findFocus() shouldBe editor
    }

    // The state seen after selecting message text: the root's focus chain cleared, the editor's flag kept.
    private fun strandEditorFocus() {
        editor.requestFocus()
        root.clearChildFocus(editor)
    }
}
