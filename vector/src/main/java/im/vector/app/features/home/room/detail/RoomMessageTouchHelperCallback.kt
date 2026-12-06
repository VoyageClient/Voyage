/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */
package im.vector.app.features.home.room.detail

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.ItemTouchHelper.ACTION_STATE_SWIPE
import androidx.recyclerview.widget.RecyclerView
import com.airbnb.epoxy.EpoxyModel
import com.airbnb.epoxy.EpoxyTouchHelperCallback
import com.airbnb.epoxy.EpoxyViewHolder
import im.vector.app.features.home.room.detail.timeline.item.ReadReceiptsItem
import im.vector.app.features.settings.MessageSwipeBindings
import im.vector.app.features.settings.MessageSwipeSlot
import im.vector.lib.core.utils.timer.Clock
import timber.log.Timber
import java.util.WeakHashMap
import kotlin.math.abs
import im.vector.app.features.settings.MessageSwipeAction as SwipeAction

class RoomMessageTouchHelperCallback(
        context: Context,
        private val handler: Handler,
        private val clock: Clock,
        private val readBindings: () -> MessageSwipeBindings,
) : EpoxyTouchHelperCallback() {

    interface Handler {
        fun performAction(model: EpoxyModel<*>, action: SwipeAction)
        fun availableActions(model: EpoxyModel<*>, candidates: Set<SwipeAction>): Set<SwipeAction>
        fun onSwipeStarted()
    }

    private class SwipeState(
            val model: EpoxyModel<*>,
            val bindings: MessageSwipeBindings,
            val availableActions: Set<SwipeAction>,
    ) {
        var distance = 0f
        var initialDrag: Float? = null
        var lastTouchX: Float? = null
        var originX: Float? = null
        var action = SwipeAction.NONE
        var feedbackDelivered = false
        var releasedAction = SwipeAction.NONE
        var drawnAction = SwipeAction.NONE
        var iconProgress = 0f
        var lastFrameTime = 0L
        var cancelled = false

        var holdAnchorDp: Float? = null
        var holdStart = 0L
        var secondaryArmed = false

        fun resolve(distanceDp: Float, held: Boolean) = bindings.resolve(distanceDp, held) { it in availableActions }

        fun heldAt(distanceDp: Float) = secondaryArmed && (holdAnchorDp ?: 0f) * distanceDp > 0 &&
                abs(distanceDp) >= MessageSwipeBindings.FARTHER_DISTANCE_DP
    }

    private val swipes = WeakHashMap<View, SwipeState>()
    private var activeHolder: EpoxyViewHolder? = null
    private val icons = SwipeAction.values().associateWith { it.drawable(context) }
    private val density = context.resources.displayMetrics.density
    private val minShowDistance = 20 * density
    private val iconSize = 24 * density
    private val maxTranslationDp = MessageSwipeBindings.FARTHER_DISTANCE_DP + 20
    private val maxTranslation = maxTranslationDp * density

    private var preparedSwipe: SwipeState? = null
    private var downX = 0f
    private var interceptDrag: Float? = null

    @SuppressLint("ClickableViewAccessibility")
    fun attachToRecyclerView(recyclerView: RecyclerView) {
        recyclerView.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        preparedSwipe = null
                        downX = e.x
                        interceptDrag = null
                    }
                    MotionEvent.ACTION_MOVE -> interceptDrag = e.x - downX
                }
                return false
            }
        })
        recyclerView.setOnTouchListener { _, event ->
            val state = activeHolder?.itemView?.let { swipes[it] }
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    state?.lastTouchX = event.x
                    state?.originX?.let { origin ->
                        val distance = (event.x - origin) / density
                        if (abs(distance) < MessageSwipeBindings.FARTHER_DISTANCE_DP ||
                                (!state.heldAt(distance) && !withinHoldSlop(state, distance))) {
                            state.holdAnchorDp = null
                            state.secondaryArmed = false
                        }
                    }
                    if (state?.initialDrag != event.x - downX) state?.initialDrag = null
                }
                MotionEvent.ACTION_POINTER_DOWN -> state?.cancelled = true
                MotionEvent.ACTION_UP -> finishSwipe(event.x)
                MotionEvent.ACTION_CANCEL -> {
                    state?.cancelled = true
                    activeHolder = null
                }
            }
            false
        }
        ItemTouchHelper(this).attachToRecyclerView(recyclerView)
    }

    override fun onSelectedChanged(viewHolder: EpoxyViewHolder?, actionState: Int) {
        super.onSelectedChanged(viewHolder, actionState)
        activeHolder = null
        if (actionState != ACTION_STATE_SWIPE || viewHolder == null) return
        val model = modelOf(viewHolder) ?: return
        swipes[viewHolder.itemView] = prepareSwipe(model).also { state ->
            // ItemTouchHelper reports zero displacement on the MOVE it intercepts.
            state.initialDrag = interceptDrag
            if (interceptDrag != null) state.originX = downX
        }
        preparedSwipe = null
        activeHolder = viewHolder
        handler.onSwipeStarted()
    }

    private fun modelOf(holder: EpoxyViewHolder): EpoxyModel<*>? = try {
        holder.model
    } catch (failure: IllegalStateException) {
        Timber.e(failure)
        null
    }

    private fun prepareSwipe(model: EpoxyModel<*>): SwipeState {
        preparedSwipe?.takeIf { it.model === model }?.let { return it }
        val bindings = readBindings()
        return SwipeState(model, bindings, availableActionsFor(model, bindings)).also { preparedSwipe = it }
    }

    private fun availableActionsFor(model: EpoxyModel<*>, bindings: MessageSwipeBindings): Set<SwipeAction> {
        // Receipt rows carry their message's event ID for placement, not as a swipe-action target.
        if (model is ReadReceiptsItem) return emptySet()
        val candidates = MessageSwipeSlot.values().filter { bindings.isEnabled(it) }.map { bindings[it] }
                .filter { it != SwipeAction.NONE }.toSet()
        return if (candidates.isEmpty()) emptySet() else handler.availableActions(model, candidates)
    }

    override fun onSwiped(viewHolder: EpoxyViewHolder, direction: Int) = Unit

    override fun onMove(recyclerView: RecyclerView, viewHolder: EpoxyViewHolder, target: EpoxyViewHolder) = false

    override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: EpoxyViewHolder): Int {
        val model = modelOf(viewHolder) ?: return 0
        val swipe = prepareSwipe(model)
        val bindings = swipe.bindings
        val availableActions = swipe.availableActions
        var flags = 0
        if (listOf(MessageSwipeSlot.LEFT, MessageSwipeSlot.LEFT_FAR).any { bindings.isEnabled(it) && bindings[it] in availableActions }) {
            flags = flags or ItemTouchHelper.LEFT
        }
        if (listOf(MessageSwipeSlot.RIGHT, MessageSwipeSlot.RIGHT_FAR).any { bindings.isEnabled(it) && bindings[it] in availableActions }) {
            flags = flags or ItemTouchHelper.RIGHT
        }
        return ItemTouchHelper.Callback.makeMovementFlags(0, flags)
    }

    // Items must animate back rather than being dismissed by ItemTouchHelper.
    override fun getSwipeThreshold(viewHolder: RecyclerView.ViewHolder) = Float.MAX_VALUE

    override fun getSwipeEscapeVelocity(defaultValue: Float) = Float.MAX_VALUE

    override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
        super.clearView(recyclerView, viewHolder)
        swipes.remove(viewHolder.itemView)
        if (activeHolder === viewHolder) activeHolder = null
    }

    override fun onChildDraw(
            c: Canvas,
            recyclerView: RecyclerView,
            viewHolder: EpoxyViewHolder,
            dX: Float,
            dY: Float,
            actionState: Int,
            isCurrentlyActive: Boolean,
    ) {
        val view = viewHolder.itemView
        val state = swipes[view]
        if (actionState != ACTION_STATE_SWIPE || state == null) {
            super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
            return
        }
        if (isCurrentlyActive) {
            if (modelOf(viewHolder)?.id() != state.model.id()) state.cancelled = true
            state.distance = if (dX == 0f) state.initialDrag ?: dX else dX
            if (state.originX == null) state.lastTouchX?.let { state.originX = it - dX }
            val distance = state.distance / density
            if (!state.cancelled && activeHolder === viewHolder) updateHold(recyclerView, state, distance)
            arm(view, state, if (state.cancelled) SwipeAction.NONE else state.resolve(distance, state.heldAt(distance)))
        }
        val drawDx = if (isCurrentlyActive) {
            state.distance.coerceIn(-maxTranslation, maxTranslation)
        } else {
            // ItemTouchHelper animates its unclamped distance; preserve the position shown at release.
            val overshoot = abs(state.distance)
            if (overshoot > maxTranslation) dX * (maxTranslation / overshoot) else dX
        }
        super.onChildDraw(c, recyclerView, viewHolder, drawDx, dY, actionState, isCurrentlyActive)
        drawSwipeIcon(c, recyclerView, view, state, isCurrentlyActive)
    }

    private fun arm(view: View, state: SwipeState, action: SwipeAction, releasing: Boolean = false) {
        if (action != SwipeAction.NONE && (action != state.action || releasing && !state.feedbackDelivered)) {
            state.feedbackDelivered = view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
        state.action = action
    }

    // The hold tracks the row, which stops at its clamp while the finger can keep going.
    private fun shownDp(distance: Float) = distance.coerceIn(-maxTranslationDp, maxTranslationDp)

    private fun withinHoldSlop(state: SwipeState, distance: Float): Boolean {
        val anchor = state.holdAnchorDp ?: return false
        return abs(shownDp(distance) - anchor) <= HOLD_SLOP_DP
    }

    private fun updateHold(recyclerView: RecyclerView, state: SwipeState, distance: Float) {
        if (state.heldAt(distance)) return
        state.secondaryArmed = false
        if (abs(distance) < MessageSwipeBindings.FARTHER_DISTANCE_DP || state.resolve(distance, false) == state.resolve(distance, true)) {
            state.holdAnchorDp = null
            return
        }
        val now = SystemClock.uptimeMillis()
        if (!withinHoldSlop(state, distance)) {
            state.holdAnchorDp = shownDp(distance)
            state.holdStart = now
            recyclerView.postInvalidateDelayed(HOLD_DURATION_MS)
        } else if (now - state.holdStart >= HOLD_DURATION_MS) {
            state.secondaryArmed = true
        }
    }

    private fun finishSwipe(releaseX: Float) {
        val holder = activeHolder ?: return
        activeHolder = null
        val state = swipes[holder.itemView] ?: return
        if (state.cancelled || modelOf(holder)?.id() != state.model.id()) return
        // A release event can arrive before the next draw updates the armed action.
        val distanceDp = (releaseX - (state.originX ?: return)) / density
        val available = availableActionsFor(state.model, state.bindings)
        val held = state.heldAt(distanceDp)
        val selected = state.resolve(distanceDp, held)
        val action = when {
            selected in available -> selected
            held -> state.resolve(distanceDp, false).takeIf { it in available } ?: SwipeAction.NONE
            else -> SwipeAction.NONE
        }
        arm(holder.itemView, state, action, releasing = true)
        state.releasedAction = action
        state.drawnAction = action
        if (action != SwipeAction.NONE) handler.performAction(state.model, action)
    }

    private fun drawSwipeIcon(canvas: Canvas, recyclerView: RecyclerView, view: View, state: SwipeState, active: Boolean) {
        // Selection replaces the released swipe icon with its check circles.
        if (!active && state.releasedAction == SwipeAction.SELECT) return
        val action = if (active) {
            if (state.cancelled) SwipeAction.NONE else state.bindings.hint(state.distance / density, state.secondaryArmed) { it in state.availableActions }
        } else state.drawnAction
        if (action == SwipeAction.NONE) {
            state.drawnAction = SwipeAction.NONE
            state.iconProgress = 0f
            return
        }
        val now = clock.epochMillis()
        val dt = (now - state.lastFrameTime).coerceIn(0L, 17L)
        state.lastFrameTime = now
        val distance = abs(view.translationX)
        val showing = distance >= minShowDistance
        if (showing && state.drawnAction != SwipeAction.NONE && state.drawnAction != action) state.iconProgress = 0f
        state.drawnAction = action
        state.iconProgress = if (showing) {
            (state.iconProgress + dt / 180f).coerceAtMost(1f)
        } else {
            (state.iconProgress - dt / 180f).coerceAtLeast(0f)
        }
        // ItemTouchHelper draws the icon in the list's decoration, outside the row.
        if (state.iconProgress != (if (showing) 1f else 0f)) ViewCompat.postInvalidateOnAnimation(recyclerView)
        val progress = state.iconProgress
        val scale = when {
            !showing -> progress
            progress <= .8f -> 1.2f * progress / .8f
            else -> 1.2f - .2f * (progress - .8f) / .2f
        }
        val icon = icons.getValue(action)
        icon.alpha = (255 * if (showing) (progress / .8f).coerceAtMost(1f) else progress).toInt()
        val x = if (view.translationX > 0) distance / 2 else view.width - distance / 2
        val y = view.top + view.measuredHeight / 2f
        val halfSize = iconSize * scale / 2
        icon.setBounds((x - halfSize).toInt(), (y - halfSize).toInt(), (x + halfSize).toInt(), (y + halfSize).toInt())
        icon.draw(canvas)
        icon.alpha = 255
    }

    private companion object {
        const val HOLD_DURATION_MS = 200L
        const val HOLD_SLOP_DP = 2f
    }
}
