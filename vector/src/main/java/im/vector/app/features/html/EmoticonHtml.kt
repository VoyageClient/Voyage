/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.html

import android.text.SpannableStringBuilder
import android.text.Spanned
import im.vector.lib.core.utils.text.neutralizeDirectionOverrides
import org.matrix.android.sdk.api.session.room.send.MatrixEmoteSpan

/** The same `<img data-mx-emoticon>` the SDK writes for an emote span on a normal send. */
fun MatrixEmoteSpan.toEmoticonHtml(): String = emoteHtml(mxcUrl, ":$shortcode:")

internal fun EmoteImageSpan.toPreviewEmoticonHtml(): String = emoteHtml(mxcUrl, displayLabel())

private fun emoteHtml(url: String, alt: String): String {
    val label = escapeHtmlAttribute(alt)
    return "<img data-mx-emoticon src=\"${escapeHtmlAttribute(url)}\" alt=\"$label\" title=\"$label\" height=\"32\" />"
}

private fun escapeHtmlAttribute(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

internal fun CharSequence.emotesToPlainText(): CharSequence {
    val spanned = this as? Spanned ?: return this
    val emotes = spanned.getSpans(0, length, EmoteImageSpan::class.java)
    if (emotes.isEmpty()) return this
    return SpannableStringBuilder(this).apply {
        emotes.sortedByDescending { getSpanStart(it) }.forEach { span ->
            val start = getSpanStart(span)
            val end = getSpanEnd(span)
            removeSpan(span)
            replace(start, end, span.displayLabel())
        }
    }
}

private fun EmoteImageSpan.displayLabel(): String {
    val label = body?.takeIf { it.isNotBlank() } ?: if (shortcode.isEmpty()) EMOTE_PLACEHOLDER else ":$shortcode:"
    return label.neutralizeDirectionOverrides()
}
