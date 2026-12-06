/*
 * Copyright 2020-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail.search

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import androidx.appcompat.widget.SearchView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import com.airbnb.mvrx.Mavericks
import dagger.hilt.android.AndroidEntryPoint
import im.vector.app.core.extensions.addFragment
import im.vector.app.core.glide.GlideApp
import im.vector.app.core.platform.VectorBaseActivity
import im.vector.app.core.utils.KeyboardStateUtils
import im.vector.app.databinding.ActivitySearchBinding
import im.vector.app.features.home.AvatarRenderer
import im.vector.app.features.home.room.detail.timeline.tools.setupUserTextInput
import im.vector.app.features.html.PillImageSpan
import im.vector.app.features.themes.ThemeUtils
import im.vector.app.features.timelineexport.TimelineArchiveSearchFragment
import im.vector.app.features.timelineexport.TimelineArchiveStore
import im.vector.lib.core.utils.compat.getParcelableCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.matrix.android.sdk.api.extensions.tryOrNull
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.getRoom
import org.matrix.android.sdk.api.session.room.members.roomMemberQueryParams
import org.matrix.android.sdk.api.session.room.model.Membership
import org.matrix.android.sdk.api.session.room.model.RoomMemberSummary
import javax.inject.Inject

@AndroidEntryPoint
class SearchActivity : VectorBaseActivity<ActivitySearchBinding>() {

    @Inject lateinit var session: Session
    @Inject lateinit var avatarRenderer: AvatarRenderer
    @Inject lateinit var archives: TimelineArchiveStore

    private val searchFragment: SearchFragment?
        get() {
            return supportFragmentManager.findFragmentByTag(FRAGMENT_TAG) as? SearchFragment
        }

    private lateinit var suggestionAdapter: SearchSuggestionAdapter
    private var members: List<RoomMemberSummary> = emptyList()
    private var suggestionsRoomId: String? = null
    private var heightAnimator: ValueAnimator? = null
    private var suggestionsActive = false
    private lateinit var keyboardStateUtils: KeyboardStateUtils

    private val searchEditText: EditText?
        get() = views.searchView.findViewById(androidx.appcompat.R.id.search_src_text)

    override fun getBinding() = ActivitySearchBinding.inflate(layoutInflater)

    override fun getCoordinatorLayout() = views.coordinatorLayout

    override val rootView: View
        get() = views.coordinatorLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keyboardStateUtils = KeyboardStateUtils(this)
        views.coordinatorLayout.isFocusableInTouchMode = true
        setupToolbar(views.searchToolbar)
                .allowBack()
    }

    override fun onPause() {
        keyboardStateUtils.onGlobalLayout()
        if (!keyboardStateUtils.isKeyboardShowing) {
            dismissSearchKeyboard()
        } else {
            setKeyboardRestoreState(WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED)
        }
        super.onPause()
    }

    private fun dismissSearchKeyboard() {
        views.searchView.clearFocus()
        views.coordinatorLayout.requestFocus()
        setKeyboardRestoreState(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    }

    fun onResultsDragged() {
        if (suggestionsActive) dismissSearchKeyboard()
    }

    private fun setKeyboardRestoreState(state: Int) {
        val mode = window.attributes.softInputMode
        window.setSoftInputMode((mode and WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE.inv()) or state)
    }

    override fun initUiAndData() {
        val fragmentArgs: SearchArgs = intent?.extras?.getParcelableCompat(Mavericks.KEY_ARG) ?: return
        if (isFirstCreation()) {
            if (fragmentArgs.archiveId == null) addFragment(views.searchFragmentContainer, SearchFragment::class.java, fragmentArgs, FRAGMENT_TAG)
            else addFragment(views.searchFragmentContainer, TimelineArchiveSearchFragment::class.java, fragmentArgs, "ArchiveSearchFragment")
        }
        setupSuggestions(fragmentArgs.roomId)
        views.searchView.setupUserTextInput()
        views.searchView.setOnQueryTextFocusChangeListener { _, hasFocus ->
            suggestionsActive = hasFocus
            renderSuggestions()
        }
        views.searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
                suggestionsActive = false
                renderSuggestions()
                searchFragment?.search(SearchFilterSuggestions.resolveIds(query, members))
                (supportFragmentManager.findFragmentByTag("ArchiveSearchFragment") as? TimelineArchiveSearchFragment)?.search(query)
                dismissSearchKeyboard()
                return true
            }

            override fun onQueryTextChange(newText: String): Boolean {
                renderSuggestions()
                return true
            }
        })
        // Open the keyboard immediately
        views.searchView.requestFocus()
    }

    private fun setupSuggestions(roomId: String) {
        suggestionsRoomId = roomId
        suggestionAdapter = SearchSuggestionAdapter(avatarRenderer, ::applySuggestion)
        views.searchSuggestions.layoutManager = LinearLayoutManager(this)
        // The list animates its height; item animations can leave detached holders during rapid query changes.
        views.searchSuggestions.itemAnimator = null
        views.searchSuggestions.adapter = suggestionAdapter
        views.searchSuggestions.addItemDecoration(
                DividerItemDecoration(this, DividerItemDecoration.VERTICAL).apply {
                    // Theme attrs in a drawable XML don't resolve pre-21, so build the separator here.
                    setDrawable(GradientDrawable().apply {
                        setColor(ThemeUtils.getColor(this@SearchActivity, im.vector.lib.ui.styles.R.attr.vctr_list_separator))
                        setSize(0, resources.displayMetrics.density.toInt().coerceAtLeast(1))
                    })
                }
        )
        lifecycleScope.launch {
            val archiveId = intent?.extras?.getParcelableCompat<SearchArgs>(Mavericks.KEY_ARG)?.archiveId
            if (archiveId != null) {
                // The search fragment reports an unreadable archive; suggestions just stay empty.
                val snapshot = withContext(Dispatchers.IO) { runCatching { archives.read(session.myUserId, archiveId) }.getOrNull() } ?: return@launch
                members = (snapshot.mentionedPeople + snapshot.events.map { it.person }).distinctBy { it.id }.map {
                    RoomMemberSummary(Membership.JOIN, it.id, displayName = it.name,
                            avatarUrl = it.avatar?.let { path -> Uri.fromFile(java.io.File(archives.directory(session.myUserId, archiveId), path)).toString() })
                }
                renderSuggestions()
                return@launch
            }
            val membershipService = session.getRoom(roomId)?.membershipService()

            // Lazy loading omits most members. Show cached suggestions while loading the full membership.
            suspend fun readMembers() = withContext(Dispatchers.Default) {
                membershipService
                        ?.getRoomMembers(roomMemberQueryParams { memberships = listOf(Membership.JOIN) })
                        .orEmpty()
                        .distinctBy { it.userId }
                        .sortedBy { (it.displayName ?: it.userId).lowercase() }
            }
            members = readMembers()
            renderSuggestions()
            tryOrNull { membershipService?.loadRoomMembersIfNeeded() }
            members = readMembers()
            renderSuggestions()
        }
    }

    // A completed user filter reads as a mention pill: the span only draws over the id, so the term
    // submitted to the search backend is still the plain `from:@user:server`.
    private fun applySuggestion(suggestion: SearchSuggestion) {
        val currentQuery = searchEditText?.text
        val tokenStart = currentQuery?.indexOfLast { it.isWhitespace() }?.plus(1) ?: 0
        val prefix = currentQuery?.subSequence(0, tokenStart)
        val query = if (prefix != null && suggestion.query.startsWith(prefix.toString())) {
            SpannableStringBuilder(prefix).append(suggestion.query.substring(tokenStart))
        } else {
            SpannableStringBuilder(suggestion.query)
        }
        val avatar = suggestion.avatar
        val range = suggestion.pillRange
        if (avatar != null && range != null) {
            val span = PillImageSpan(GlideApp.with(this@SearchActivity), avatarRenderer, this@SearchActivity, avatar)
                    .also { span -> searchEditText?.let { span.bind(it) } }
            query.setSpan(span, range.first, range.last + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        views.searchView.setQuery(query, false)
    }

    private fun renderSuggestions() {
        val suggestions = views.searchView.query.takeIf { suggestionsActive }?.toString()
                ?.let { SearchFilterSuggestions.suggestionsFor(it, members) }.orEmpty()
                .map { suggestion -> suggestion.copy(avatar = suggestion.avatar?.let { avatarRenderer.displayedItem(it, suggestionsRoomId) }) }
        suggestionAdapter.submitList(suggestions) { animateToContentHeight() }
    }

    // The list is revealed by growing its own height, never by moving what is inside it: a layout
    // transition on the parent repositions the rows mid-animation, which reads as them flying in.
    private fun animateToContentHeight() {
        val list = views.searchSuggestions
        if (!suggestionsActive || suggestionAdapter.currentList.isEmpty()) {
            animateHeight(list, 0)
            return
        }
        if (list.visibility != View.VISIBLE) {
            list.layoutParams.height = 0
            list.visibility = View.VISIBLE
        }
        if (list.width == 0) {
            list.post(::animateToContentHeight)
            return
        }
        val maxHeight = (MAX_HEIGHT_DP * resources.displayMetrics.density).toInt()
        list.measure(
                View.MeasureSpec.makeMeasureSpec(list.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST),
        )
        animateHeight(list, list.measuredHeight)
    }

    private fun animateHeight(list: View, target: Int) {
        heightAnimator?.cancel()
        val from = if (list.visibility == View.VISIBLE) list.height else 0
        if (target > 0) list.visibility = View.VISIBLE
        if (from == target) {
            if (target == 0) list.visibility = View.GONE
            return
        }
        heightAnimator = ValueAnimator.ofInt(from, target).apply {
            duration = ANIMATION_DURATION_MS
            addUpdateListener {
                list.layoutParams.height = it.animatedValue as Int
                list.requestLayout()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (target == 0) list.visibility = View.GONE
                }
            })
            start()
        }
    }

    companion object {
        private const val FRAGMENT_TAG = "SearchFragment"
        private const val ANIMATION_DURATION_MS = 180L
        private const val MAX_HEIGHT_DP = 280

        fun newIntent(context: Context, args: SearchArgs): Intent {
            return Intent(context, SearchActivity::class.java).apply {
                // If we do that we will have the same room two times on the stack. Let's allow infinite stack for the moment.
                // flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                putExtra(Mavericks.KEY_ARG, args)
            }
        }
    }
}
