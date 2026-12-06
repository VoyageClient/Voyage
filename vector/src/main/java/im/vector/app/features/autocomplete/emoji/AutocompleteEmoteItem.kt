/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.autocomplete.emoji

import android.annotation.SuppressLint
import android.widget.ImageView
import android.widget.TextView
import com.airbnb.epoxy.EpoxyAttribute
import com.airbnb.epoxy.EpoxyModelClass
import im.vector.app.R
import im.vector.app.core.epoxy.ClickListener
import im.vector.app.core.epoxy.VectorEpoxyHolder
import im.vector.app.core.epoxy.VectorEpoxyModel
import im.vector.app.core.epoxy.onClick
import im.vector.app.core.extensions.setTextOrHide
import im.vector.app.core.glide.GlideApp
import im.vector.app.features.html.intoEmote
import im.vector.app.features.imagepack.EmoteFrameCache
import im.vector.app.features.imagepack.ResolvedImage

@EpoxyModelClass
abstract class AutocompleteEmoteItem : VectorEpoxyModel<AutocompleteEmoteItem.Holder>(R.layout.item_autocomplete_emote) {

    @EpoxyAttribute
    lateinit var image: ResolvedImage

    @EpoxyAttribute
    var resolvedUrl: String? = null

    @EpoxyAttribute(EpoxyAttribute.Option.DoNotHash)
    var onClickListener: ClickListener? = null

    override fun bind(holder: Holder) {
        super.bind(holder)
        // An emote shortcode, which is an identifier rather than prose.
        @SuppressLint("SetTextI18n")
        holder.name.text = ":${image.shortcode}:"
        // Personal-pack emotes have no pack name; label them like the image-pack settings UI for consistency.
        holder.pack.setTextOrHide(
                if (image.personal) holder.view.context.getString(im.vector.lib.strings.CommonStrings.image_pack_your_personal_pack)
                else image.packDisplayName
        )
        GlideApp.with(holder.image).load(resolvedUrl).intoEmote(holder.image, 28, image.mxcUrl)
        holder.view.onClick { view ->
            // What this row drew is what an emote span in the message will show at once.
            EmoteFrameCache.captureFrom(holder.image, image.mxcUrl)
            onClickListener?.invoke(view)
        }
    }

    override fun unbind(holder: Holder) {
        GlideApp.with(holder.image.context.applicationContext).clear(holder.image)
        super.unbind(holder)
    }

    class Holder : VectorEpoxyHolder() {
        val image by bind<ImageView>(R.id.itemAutocompleteEmoteImage)
        val name by bind<TextView>(R.id.itemAutocompleteEmoteName)
        val pack by bind<TextView>(R.id.itemAutocompleteEmotePack)
    }
}
