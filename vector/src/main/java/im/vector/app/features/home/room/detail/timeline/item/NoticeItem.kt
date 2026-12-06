/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.timeline.item

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.airbnb.epoxy.EpoxyAttribute
import com.airbnb.epoxy.EpoxyModelClass
import com.google.android.flexbox.FlexboxLayout
import im.vector.app.R
import im.vector.app.core.epoxy.ClickListener
import im.vector.app.core.epoxy.onClick
import im.vector.app.core.ui.views.ShieldImageView
import im.vector.app.features.home.AvatarRenderer
import im.vector.app.features.home.room.detail.timeline.TimelineEventController
import im.vector.app.features.html.bindEmoteImageSpans
import im.vector.app.features.reactions.widget.ReactionButton
import im.vector.lib.core.utils.epoxy.charsequence.EpoxyCharSequence

@EpoxyModelClass
abstract class NoticeItem : BaseEventItem<NoticeItem.Holder>(R.layout.item_timeline_event_base_noinfo) {

    @EpoxyAttribute
    lateinit var attributes: Attributes

    // Room topics and membership reasons can be arbitrarily long; their notices are capped and ellipsized.
    @EpoxyAttribute
    var maxLines: Int = Int.MAX_VALUE

    private val reactionClickListener = object : ReactionButton.ReactedListener {
        override fun onReacted(reactionButton: ReactionButton) {
            attributes.reactionPillCallback?.onClickOnReactionPill(attributes.informationData, reactionButton.reactionString, true)
        }

        override fun onUnReacted(reactionButton: ReactionButton) {
            attributes.reactionPillCallback?.onClickOnReactionPill(attributes.informationData, reactionButton.reactionString, false)
        }

        override fun onLongClick(reactionButton: ReactionButton) {
            attributes.reactionPillCallback?.onLongClickOnReactionPill(attributes.informationData, reactionButton.reactionString)
        }
    }

    override fun bind(holder: Holder) {
        val eventId = attributes.informationData.eventId
        val sameEvent = holder.boundEventId == eventId
        super.bind(holder)
        val newText = attributes.noticeText.charSequence
        val oldText = holder.noticeTextView.text
        val shouldFade = sameEvent && oldText.isNotEmpty() && oldText.toString() != newText.toString()
        holder.noticeAnimator?.apply {
            removeAllListeners()
            cancel()
        }
        holder.noticeAnimator = null
        holder.noticeOldTextView.visibility = View.GONE
        holder.noticeTextView.alpha = 1f
        holder.noticeTextView.maxLines = maxLines
        holder.noticeTextView.ellipsize = if (maxLines != Int.MAX_VALUE) android.text.TextUtils.TruncateAt.END else null
        holder.noticeTextView.text = newText
        holder.noticeTextView.bindEmoteImageSpans()
        if (shouldFade) {
            holder.noticeOldTextView.maxLines = maxLines
            holder.noticeOldTextView.ellipsize = holder.noticeTextView.ellipsize
            holder.noticeOldTextView.text = oldText
            holder.noticeOldTextView.bindEmoteImageSpans()
            holder.noticeOldTextView.alpha = 1f
            holder.noticeOldTextView.visibility = View.VISIBLE
            holder.noticeTextView.alpha = 0f
            val animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 250L
                addUpdateListener { animator ->
                    val progress = animator.animatedValue as Float
                    holder.noticeOldTextView.alpha = 1f - progress
                    holder.noticeTextView.alpha = progress
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        holder.noticeOldTextView.visibility = View.GONE
                        holder.noticeOldTextView.text = null
                        holder.noticeTextView.alpha = 1f
                        holder.noticeAnimator = null
                    }
                })
            }
            holder.noticeAnimator = animator
            animator.start()
        }
        attributes.avatarRenderer.render(attributes.informationData.matrixItem, holder.avatarImageView)
        holder.view.setOnLongClickListener(attributes.itemLongClickListener)
        bindRelationDoubleTap(holder.view, attributes.itemDoubleTapListener)
        holder.avatarImageView.onClick(attributes.avatarClickListener)

        holder.e2EDecorationView.renderE2EDecoration(attributes.informationData.e2eDecoration)

        // System/state events can carry reactions too.
        ReactionsContainerRenderer.render(
                container = holder.reactionsContainer,
                reactionsSummary = attributes.informationData.reactionsSummary,
                hideMediaReactions = attributes.informationData.hideMediaReactions,
                reactedListener = reactionClickListener,
                reactionsSummaryEvents = attributes.reactionsSummaryEvents,
                longClickListener = attributes.itemLongClickListener,
        )
    }

    override fun getRowTintColor(context: Context): Int? = revealedRedactionTint(context, attributes.informationData)

    override fun unbind(holder: Holder) {
        holder.noticeAnimator?.apply {
            removeAllListeners()
            cancel()
        }
        holder.noticeAnimator = null
        holder.noticeOldTextView.visibility = View.GONE
        holder.noticeOldTextView.text = null
        holder.noticeTextView.alpha = 1f
        holder.noticeTextView.text = null
        attributes.avatarRenderer.clear(holder.avatarImageView)
        ReactionsContainerRenderer.clear(holder.reactionsContainer)
        holder.reactionsContainer.setOnLongClickListener(null)
        super.unbind(holder)
    }

    override fun getEventIds(): List<String> {
        return listOf(attributes.informationData.eventId)
    }

    override fun getViewStubId() = STUB_ID

    class Holder : BaseHolder(STUB_ID) {
        val avatarImageView by bind<ImageView>(R.id.itemNoticeAvatarView)
        val noticeOldTextView by bind<TextView>(R.id.itemNoticeOldTextView)
        val noticeTextView by bind<TextView>(R.id.itemNoticeTextView)
        var noticeAnimator: ValueAnimator? = null
        val e2EDecorationView by bind<ShieldImageView>(R.id.messageE2EDecoration)
        val reactionsContainer by bind<FlexboxLayout>(R.id.reactionsContainer)
    }

    data class Attributes(
            val avatarRenderer: AvatarRenderer,
            val informationData: MessageInformationData,
            val noticeText: EpoxyCharSequence,
            val itemLongClickListener: View.OnLongClickListener? = null,
            val itemDoubleTapListener: (() -> Unit)? = null,
            val readReceiptsCallback: TimelineEventController.ReadReceiptsCallback? = null,
            val avatarClickListener: ClickListener? = null,
            val threadSummaryClickListener: ClickListener? = null,
            val reactionPillCallback: TimelineEventController.ReactionPillCallback? = null,
            val reactionsSummaryEvents: ReactionsSummaryEvents? = null,
    )

    companion object {
        private val STUB_ID = R.id.messageContentNoticeStub
    }
}
