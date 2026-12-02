/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.edithistory

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import androidx.annotation.ColorInt
import im.vector.app.features.html.EmoteImageSpan
import im.vector.app.features.html.PILL_PLACEHOLDER
import im.vector.app.features.html.PillImageSpan
import name.fraser.neil.plaintext.diff_match_patch

/**
 * A revision's rendered text with the previous version's differences marked on it: what is gone struck
 * out in [removedColor], what arrived in [addedColor]. Built over what the timeline rendered rather than
 * over the raw body, so everything it put there survives being diffed.
 */
object EditDiffMarkup {
    private const val SPAN_FLAGS = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
    private const val TOKEN_KEY_BASE = 0xE000.toChar()

    fun markUpChanges(previous: CharSequence, current: CharSequence, @ColorInt removedColor: Int, @ColorInt addedColor: Int): CharSequence {
        val tokenKeys = mutableMapOf<String, Char>()
        val previousKey = previous.diffKey(tokenKeys)
        val currentKey = current.diffKey(tokenKeys)
        val dmp = diff_match_patch()
        val diff = dmp.diff_main(previousKey.text, currentKey.text)
        dmp.diff_cleanupSemantic(diff)
        val marked = SpannableStringBuilder()
        val runs = mutableListOf<CurrentRun>()
        val removed = mutableListOf<IntRange>()
        val added = mutableListOf<IntRange>()
        var at = 0
        var previousAt = 0
        diff.forEach { change ->
            val length = change.text.length
            when (change.operation) {
                diff_match_patch.Operation.DELETE -> {
                    // Gone from this version: spelled out as plain text, keeping only its pills. Removed emotes
                    // are left out, since an image can't show it was struck out.
                    val from = marked.length
                    for (k in previousAt until previousAt + length) {
                        val token = previousKey.tokens[k]
                        if (token is EmoteImageSpan) continue
                        val pieceFrom = marked.length
                        marked.append(previous.subSequence(previousKey.offsets[k], previousKey.offsets[k + 1]).toString().replace('\n', ' '))
                        token?.let { marked.setSpan(it, pieceFrom, marked.length, SPAN_FLAGS) }
                    }
                    if (marked.length > from) removed += from until marked.length
                    previousAt += length
                }
                else -> {
                    val start = currentKey.offsets[at]
                    val end = currentKey.offsets[at + length]
                    val from = marked.length
                    runs += CurrentRun(start, end, from)
                    marked.append(current.subSequence(start, end).toString())
                    if (change.operation == diff_match_patch.Operation.INSERT) {
                        added += from until marked.length
                    } else {
                        previousAt += length
                    }
                    at += length
                }
            }
        }
        // Copied in one pass: append() skips a span the builder already holds, so a span crossing a change
        // would be cut short at it.
        (current as? Spanned)?.let { spanned ->
            spanned.getSpans(0, spanned.length, Any::class.java).forEach { span ->
                val start = spanned.getSpanStart(span)
                val end = spanned.getSpanEnd(span)
                val markedStart = runs.mapStart(start) ?: return@forEach
                val markedEnd = if (end == start) markedStart else runs.mapEnd(end) ?: return@forEach
                marked.setSpan(span, markedStart, markedEnd, spanned.getSpanFlags(span))
            }
        }
        // Set last so they paint over the carried-over spans, link colors included.
        removed.forEach {
            marked.setSpan(ForegroundColorSpan(removedColor), it.first, it.last + 1, SPAN_FLAGS)
            marked.setSpan(StrikethroughSpan(), it.first, it.last + 1, SPAN_FLAGS)
        }
        added.forEach { marked.setSpan(ForegroundColorSpan(addedColor), it.first, it.last + 1, SPAN_FLAGS) }
        return marked
    }

    /** Where [start] until [end] of the current version landed in the marked-up text. */
    private class CurrentRun(val start: Int, val end: Int, val markedAt: Int)

    // A span edge on a run boundary sticks to its own side, so it never stretches over the removed text there.
    private fun List<CurrentRun>.mapStart(position: Int): Int? =
            firstOrNull { position >= it.start && position < it.end }?.let { it.markedAt + position - it.start }
                    ?: lastOrNull()?.takeIf { position == it.end }?.let { it.markedAt + it.end - it.start }

    private fun List<CurrentRun>.mapEnd(position: Int): Int? =
            firstOrNull { position > it.start && position <= it.end }?.let { it.markedAt + position - it.start }

    /** [offsets] maps each char of [text] (plus its end) back to the source; [tokens] holds the span a char stands for. */
    private class DiffKey(val text: String, val offsets: IntArray, val tokens: Array<Any?>)

    private class Token(val end: Int, val id: String, val span: Any)

    // Pills and emotes each diff as one private-use char per target: every pill is the same placeholder,
    // and an emote's alt text would otherwise be split mid-shortcode, tearing its image span apart.
    private fun CharSequence.diffKey(tokenKeys: MutableMap<String, Char>): DiffKey {
        val tokens = mutableMapOf<Int, Token>()
        (this as? Spanned)?.let { spanned ->
            spanned.getSpans(0, length, PillImageSpan::class.java).forEach { pill ->
                val start = spanned.getSpanStart(pill)
                if (start in 0 until length && this[start] == PILL_PLACEHOLDER[0]) tokens[start] = Token(start + 1, "pill:${pill.matrixItem.id}", pill)
            }
            spanned.getSpans(0, length, EmoteImageSpan::class.java).forEach { emote ->
                val start = spanned.getSpanStart(emote)
                val end = spanned.getSpanEnd(emote)
                if (start in 0 until end && start !in tokens) tokens[start] = Token(end, "emote:${emote.mxcUrl}", emote)
            }
        }
        val key = StringBuilder(length)
        val offsets = ArrayList<Int>(length + 1)
        val keySpans = ArrayList<Any?>(length)
        var i = 0
        while (i < length) {
            offsets.add(i)
            val token = tokens[i]
            if (token != null) {
                key.append(tokenKeys.getOrPut(token.id) { TOKEN_KEY_BASE + tokenKeys.size })
                keySpans.add(token.span)
                i = token.end
            } else {
                key.append(this[i])
                keySpans.add(null)
                i++
            }
        }
        offsets.add(length)
        return DiffKey(key.toString(), offsets.toIntArray(), keySpans.toTypedArray())
    }
}
