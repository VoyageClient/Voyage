/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */
package im.vector.app.features.home.room.detail.timeline.edithistory

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.URLSpan
import im.vector.app.features.html.EmoteImageSpan
import org.amshove.kluent.shouldBeEqualTo
import org.amshove.kluent.shouldBeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class EditDiffMarkupTest {

    private fun withEmote(before: String, shortcode: String, after: String): Spanned {
        val text = SpannableStringBuilder(before).append(":$shortcode:")
        text.setSpan(EmoteImageSpan(shortcode, "mxc://example.org/$shortcode", ":$shortcode:", null), before.length, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return text.append(after)
    }

    private fun mark(previous: CharSequence, current: CharSequence) = EditDiffMarkup.markUpChanges(previous, current, REMOVED, ADDED) as Spanned

    private fun Spanned.range(span: Any) = getSpanStart(span) until getSpanEnd(span)

    private inline fun <reified T> Spanned.spans(): List<T> = getSpans(0, length, T::class.java).toList()

    @Test
    fun `swapping an emote for one whose shortcode extends it shows only the whole new emote`() {
        val marked = mark(withEmote("hi ", "blob_a", "!"), withEmote("hi ", "blob_abc", "!"))

        marked.toString() shouldBeEqualTo "hi :blob_abc:!"
        val emote = marked.spans<EmoteImageSpan>().single()
        emote.mxcUrl shouldBeEqualTo "mxc://example.org/blob_abc"
        marked.range(emote) shouldBeEqualTo (3 until 13)
        marked.spans<StrikethroughSpan>().isEmpty().shouldBeTrue()
        marked.range(marked.spans<ForegroundColorSpan>().single { it.foregroundColor == ADDED }) shouldBeEqualTo (3 until 13)
    }

    @Test
    fun `removed text keeps its words but drops its emotes`() {
        val marked = mark(withEmote("hi ", "blob_a", " there"), SpannableStringBuilder("hi"))

        marked.toString() shouldBeEqualTo "hi  there"
        marked.spans<EmoteImageSpan>().isEmpty().shouldBeTrue()
        marked.range(marked.spans<StrikethroughSpan>().single()) shouldBeEqualTo (2 until 9)
    }

    @Test
    fun `formatting crossing an insertion covers all of it`() {
        val current = SpannableStringBuilder("say hello there")
        val bold = StyleSpan(Typeface.BOLD)
        current.setSpan(bold, 4, 15, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

        val marked = mark("say hello", current)

        marked.toString() shouldBeEqualTo "say hello there"
        marked.range(marked.spans<StyleSpan>().single()) shouldBeEqualTo (4 until 15)
        marked.range(marked.spans<ForegroundColorSpan>().single()) shouldBeEqualTo (9 until 15)
    }

    @Test
    fun `formatting ending where text was removed does not stretch over it`() {
        val current = SpannableStringBuilder("go")
        current.setSpan(URLSpan("https://example.org"), 0, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

        val marked = mark("go now", current)

        marked.toString() shouldBeEqualTo "go now"
        marked.range(marked.spans<URLSpan>().single()) shouldBeEqualTo (0 until 2)
        marked.range(marked.spans<StrikethroughSpan>().single()) shouldBeEqualTo (2 until 6)
    }

    @Test
    fun `an unchanged emote stays whole and unmarked`() {
        val marked = mark(withEmote("", "blob_a", " old"), withEmote("", "blob_a", " new"))

        marked.toString() shouldBeEqualTo ":blob_a: oldnew"
        marked.range(marked.spans<EmoteImageSpan>().single()) shouldBeEqualTo (0 until 8)
        marked.spans<ForegroundColorSpan>().all { marked.getSpanStart(it) >= 9 }.shouldBeTrue()
    }

    private companion object {
        const val REMOVED = 0xFFFF0000.toInt()
        const val ADDED = 0xFF00FF00.toInt()
    }
}
