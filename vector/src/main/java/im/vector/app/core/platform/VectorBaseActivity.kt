/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.core.platform

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.text.Spanned
import android.util.TypedValue
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.annotation.CallSuper
import androidx.annotation.ColorInt
import androidx.annotation.MainThread
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.app.MultiWindowModeChangedInfo
import androidx.core.util.Consumer
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewbinding.ViewBinding
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.airbnb.mvrx.MavericksView
import com.bumptech.glide.util.Util
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.EntryPointAccessors
import im.vector.app.R
import im.vector.app.core.debug.DebugReceiver
import im.vector.app.core.di.ActiveSessionHolder
import im.vector.app.core.di.ActivityEntryPoint
import im.vector.app.core.dialogs.DialogLocker
import im.vector.app.core.error.ErrorFormatter
import im.vector.app.core.error.fatalError
import im.vector.app.core.extensions.backgroundCompat
import im.vector.app.core.extensions.hasShowingDialogFragment
import im.vector.app.core.extensions.observeEvent
import im.vector.app.core.extensions.observeNotNull
import im.vector.app.core.extensions.registerStartForActivityResult
import im.vector.app.core.extensions.restart
import im.vector.app.core.extensions.setLayerInsetNow
import im.vector.app.core.extensions.setTextOrHide
import im.vector.app.core.extensions.singletonEntryPoint
import im.vector.app.core.resources.BuildMeta
import im.vector.app.core.ui.ColorRefreshable
import im.vector.app.core.utils.AndroidSystemSettingsProvider
import im.vector.app.core.utils.KeyboardDebug
import im.vector.app.core.utils.ToolbarConfig
import im.vector.app.core.utils.toast
import im.vector.app.core.vpn.VpnGateExemptActivity
import im.vector.app.core.vpn.VpnGateState
import im.vector.app.features.MainActivity
import im.vector.app.features.MainActivityArgs
import im.vector.app.features.VectorFeatures
import im.vector.app.features.configuration.VectorConfiguration
import im.vector.app.features.consent.ConsentNotGivenHelper
import im.vector.app.features.home.room.detail.timeline.helper.MatrixItemColorProvider
import im.vector.app.features.home.room.detail.timeline.tools.SenderNameSpan
import im.vector.app.features.html.repaintSpan
import im.vector.app.features.mdm.MdmService
import im.vector.app.features.navigation.Navigator
import im.vector.app.features.pin.PinLocker
import im.vector.app.features.pin.PinMode
import im.vector.app.features.pin.UnlockedActivity
import im.vector.app.features.reactions.EmojiPanelHostLayout
import im.vector.app.features.session.SessionListener
import im.vector.app.features.settings.FontScalePreferences
import im.vector.app.features.settings.FontScalePreferencesImpl
import im.vector.app.features.settings.VectorLocaleProvider
import im.vector.app.features.settings.VectorPreferences
import im.vector.app.features.themes.ActivityOtherThemes
import im.vector.app.features.themes.ThemeUtils
import im.vector.app.features.vpn.VpnWarningActivity
import im.vector.lib.strings.CommonStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.matrix.android.sdk.api.debug.DebugLog
import org.matrix.android.sdk.api.extensions.orFalse
import org.matrix.android.sdk.api.extensions.tryOrNull
import org.matrix.android.sdk.api.failure.GlobalError
import org.matrix.android.sdk.api.session.Session
import reactivecircus.flowbinding.android.view.clicks
import timber.log.Timber
import java.util.WeakHashMap
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject

internal object ProfileColorFadeRegistry {
    private data class ColorAnimation(
            val animator: ValueAnimator,
            @ColorInt val target: Int,
            @ColorInt var current: Int,
    )

    private val colorAnimators = WeakHashMap<TextView, ColorAnimation>()

    private data class SharedAnimation(
            val animator: ValueAnimator,
            @ColorInt val target: Int,
            @ColorInt var current: Int,
            val textViews: WeakHashMap<TextView, Unit> = WeakHashMap(),
            val spanViews: WeakHashMap<TextView, Unit> = WeakHashMap(),
    )

    private val sharedAnimations = mutableMapOf<String, SharedAnimation>()
    private val sharedTextOwners = WeakHashMap<TextView, String>()
    private val lastTimelineColors = mutableMapOf<String, Int>()
    private val completedTimelineColors = mutableMapOf<String, Int>()

    fun setTimelineColor(textView: TextView, userId: String, @ColorInt target: Int, fade: Boolean) {
        val previousOwner = sharedTextOwners.put(textView, userId)
        if (previousOwner != null && previousOwner != userId) {
            sharedAnimations[previousOwner]?.textViews?.remove(textView)
        }
        val previous = if (previousOwner == userId) textView.currentTextColor else lastTimelineColors[userId] ?: target
        lastTimelineColors[userId] = target
        val current = joinShared(userId, target, previous, fade, textView, span = false)
        textView.setTextColor(current)
    }

    fun bindTimelineSpan(textView: TextView, userId: String, @ColorInt target: Int, @ColorInt previous: Int?, fade: Boolean) {
        joinShared(userId, target, previous ?: target, fade && previous != null, textView, span = true)
        repaintNameSpans(textView, userId)
    }

    // A selectable TextView draws its text from cached render nodes that invalidate() leaves as they were.
    private fun repaintNameSpans(view: TextView, userId: String) {
        val spanned = view.text as? Spanned
        if (!view.isTextSelectable || spanned == null) return view.invalidate()
        spanned.getSpans(0, spanned.length, SenderNameSpan::class.java)
                .filter { it.userId == userId }
                .forEach { view.repaintSpan(it) }
    }

    @ColorInt
    fun timelineColor(userId: String, @ColorInt target: Int): Int? =
            sharedAnimations[userId]?.takeIf { it.target == target }?.current

    @ColorInt
    private fun joinShared(userId: String, @ColorInt target: Int, @ColorInt previous: Int, fade: Boolean, textView: TextView, span: Boolean): Int {
        var from = previous
        sharedAnimations[userId]?.let { active ->
            if (active.target == target) {
                if (span) active.spanViews[textView] = Unit else active.textViews[textView] = Unit
                return active.current
            }
            from = active.current
            sharedAnimations.remove(userId)
            active.animator.cancel()
        }
        if (completedTimelineColors[userId] != target) completedTimelineColors.remove(userId)
        if (!fade || from == target || completedTimelineColors[userId] == target) return target
        lateinit var animation: SharedAnimation
        val animator = ValueAnimator.ofObject(ArgbEvaluator(), from, target).apply {
            duration = 220L
            addUpdateListener {
                animation.current = it.animatedValue as Int
                animation.textViews.keys.forEach { view -> view.setTextColor(animation.current) }
                animation.spanViews.keys.forEach { view -> repaintNameSpans(view, userId) }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animator: android.animation.Animator) {
                    if (sharedAnimations[userId] !== animation) return
                    sharedAnimations.remove(userId)
                    completedTimelineColors[userId] = target
                    animation.textViews.keys.forEach { view -> view.setTextColor(target) }
                    animation.spanViews.keys.forEach { view -> repaintNameSpans(view, userId) }
                }
            })
        }
        animation = SharedAnimation(animator, target, from)
        if (span) animation.spanViews[textView] = Unit else animation.textViews[textView] = Unit
        sharedAnimations[userId] = animation
        animator.start()
        return animation.current
    }

    fun setColor(textView: TextView, @ColorInt target: Int, fade: Boolean, @ColorInt from: Int = textView.currentTextColor) {
        val active = colorAnimators[textView]
        if (active != null && active.target == target) {
            textView.setTextColor(active.current)
            return
        }
        if (active != null) {
            colorAnimators.remove(textView)
            active.animator.cancel()
        }
        if (!fade || from == target) {
            textView.setTextColor(target)
            return
        }
        lateinit var animation: ColorAnimation
        ValueAnimator.ofObject(ArgbEvaluator(), from, target).apply {
            duration = 220L
            addUpdateListener {
                animation.current = it.animatedValue as Int
                textView.setTextColor(animation.current)
            }
            animation = ColorAnimation(this, target, from)
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animator: android.animation.Animator) {
                    if (colorAnimators[textView] === animation) colorAnimators.remove(textView)
                }
            })
            colorAnimators[textView] = animation
            start()
        }
    }
}

abstract class VectorBaseActivity<VB : ViewBinding> : AppCompatActivity(), MavericksView {
    private val colorRefreshExclusions = WeakHashMap<View, Unit>()

    private data class CapturedTextColors(
            @ColorInt val text: Int,
            val senderNames: List<Int>,
    )

    private val touchObservers = CopyOnWriteArrayList<(MotionEvent) -> Unit>()

    /** Observe, never consume, every touch dispatched to this activity until [owner] is destroyed. */
    fun observeTouchEvents(owner: LifecycleOwner, observer: (MotionEvent) -> Unit) {
        touchObservers.add(observer)
        owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                touchObservers.remove(observer)
            }
        })
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        touchObservers.forEach { it(ev) }
        return super.dispatchTouchEvent(ev)
    }

    /* ==========================================================================================
     * View
     * ========================================================================================== */

    protected lateinit var views: VB

    /* ==========================================================================================
     * View model
     * ========================================================================================== */

    private lateinit var viewModelFactory: ViewModelProvider.Factory

    protected val viewModelProvider
        get() = ViewModelProvider(this, viewModelFactory)

    fun <T : VectorViewEvents> VectorViewModel<*, *, T>.observeViewEvents(
            observer: (T) -> Unit,
    ) {
        val tag = this@VectorBaseActivity::class.simpleName.toString()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                viewEvents
                        .stream(tag)
                        .collect {
                            hideWaitingView()
                            observer(it)
                        }
            }
        }
    }

    var toolbar: ToolbarConfig? = null

    /* ==========================================================================================
     * Views
     * ========================================================================================== */

    protected fun View.debouncedClicks(onClicked: () -> Unit) {
        clicks()
                .onEach { onClicked() }
                .launchIn(lifecycleScope)
    }

    /* ==========================================================================================
     * DATA
     * ========================================================================================== */

    private lateinit var configurationViewModel: ConfigurationViewModel

    @Inject lateinit var sessionListener: SessionListener
    private var syncCertificateDialog: AlertDialog? = null
    private var trustSyncCertificateJob: Job? = null
    @Inject lateinit var pinLocker: PinLocker
    @Inject lateinit var vpnGateState: VpnGateState
    @Inject lateinit var buildMeta: BuildMeta
    @Inject lateinit var fontScalePreferences: FontScalePreferences
    @Inject lateinit var matrixItemColorProvider: MatrixItemColorProvider
    @Inject lateinit var vectorLocale: VectorLocaleProvider
    @Inject lateinit var vectorFeatures: VectorFeatures
    @Inject lateinit var navigator: Navigator
    @Inject lateinit var activeSessionHolder: ActiveSessionHolder
    @Inject lateinit var vectorPreferences: VectorPreferences
    @Inject lateinit var errorFormatter: ErrorFormatter
    @Inject lateinit var mdmService: MdmService

    // For debug only
    @Inject lateinit var debugReceiver: DebugReceiver

    // Filter for multiple invalid token error
    private var mainActivityStarted = false

    private var savedInstanceState: Bundle? = null

    private val restorables = ArrayList<Restorable>()

    override fun attachBaseContext(base: Context) {
        val preferences = PreferenceManager.getDefaultSharedPreferences(base)
        val fontScalePreferences = FontScalePreferencesImpl(preferences, AndroidSystemSettingsProvider(base))
        val vectorLocaleProvider = VectorLocaleProvider(preferences)
        val vectorConfiguration = VectorConfiguration(this, fontScalePreferences, vectorLocaleProvider)
        super.attachBaseContext(vectorConfiguration.getLocalisedContext(base))
    }

    private var themeAwareResources: android.content.res.Resources? = null

    // On KitKat, wrap resources so theme attributes inside drawables (?colorAccent, ?vctr_*) resolve
    // against the live theme — pre-21 the framework can't do this and the drawable fails to inflate.
    override fun getResources(): android.content.res.Resources {
        val base = super.getResources()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) return base
        return themeAwareResources ?: im.vector.app.core.resources.ThemeAwareResources(base) { theme }
                .also { themeAwareResources = it }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        restorables.forEach { it.onSaveInstanceState(outState) }
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        restorables.forEach { it.onRestoreInstanceState(savedInstanceState) }
        super.onRestoreInstanceState(savedInstanceState)
    }

    @MainThread
    protected fun <T : Restorable> T.register(): T {
        Util.assertMainThread()
        restorables.add(this)
        return this
    }

    @CallSuper
    override fun onCreate(savedInstanceState: Bundle?) {
        Timber.i("onCreate Activity ${javaClass.simpleName}")
        val activityEntryPoint = EntryPointAccessors.fromActivity(this, ActivityEntryPoint::class.java)
        ThemeUtils.setActivityTheme(this, getOtherThemes())
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP && forceOpaqueWindowBackgroundPreLollipop) {
            // Pre-21 the themed window background can end up transparent (no edge-to-edge backing),
            // leaving content-less screens see-through. Force a concrete themed background. Resolve the
            // colour against THIS activity's freshly-applied theme (not ThemeUtils.getColor, whose
            // app-wide themeReference + attribute-only cache can return a stale light value).
            val bgValue = TypedValue()
            theme.resolveAttribute(android.R.attr.colorBackground, bgValue, true)
            window.setBackgroundDrawable(ColorDrawable(bgValue.data))
        }
        viewModelFactory = activityEntryPoint.viewModelFactory()
        enableEdgeToEdge()
        if (ThemeUtils.isLightTheme(this)) {
            // On Android 15 (targetSdk 35) the status bar is forced transparent and statusBarColor is
            // ignored, so it shows the light content behind it. Use dark system-bar icons so the time and
            // battery indicators stay legible on that light background.
            WindowInsetsControllerCompat(window, window.decorView).apply {
                isAppearanceLightStatusBars = true
                isAppearanceLightNavigationBars = true
            }
        }
        super.onCreate(savedInstanceState)
        configScreenWidthDp = resources.configuration.screenWidthDp
        addOnMultiWindowModeChangedListener(onMultiWindowModeChangedListener)
        setupMenu()
        observeColorChanges()
        configurationViewModel = viewModelProvider.get(ConfigurationViewModel::class.java)
        configurationViewModel.activityRestarter.observe(this) {
            if (!it.hasBeenHandled) {
                // Recreate the Activity because configuration has changed
                restart()
            }
        }
        pinLocker.getLiveState().observeNotNull(this) {
            if (it == PinLocker.State.LOCKED) {
                syncCertificateDialog?.dismiss()
                if (this@VectorBaseActivity !is UnlockedActivity) {
                    navigator.openPinCode(this, pinStartForActivityResult, PinMode.AUTH)
                }
            } else {
                maybeShowSyncCertificateError()
            }
        }
        vpnGateState.liveClosed.observe(this) { closed ->
            if (closed) maybeShowVpnWarning()
        }
        sessionListener.globalErrorLiveData.observeEvent(this) {
            handleGlobalError(it)
        }
        sessionListener.syncCertificateError.observe(this) {
            maybeShowSyncCertificateError()
        }

        // Set flag FLAG_SECURE
        if (vectorPreferences.useFlagSecure()) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }

        doBeforeSetContentView()

        // Hack for font size
        applyFontSize()

        views = getBinding()
        setContentView(views.root)

        this.savedInstanceState = savedInstanceState

        initUiAndData()

        if (vectorPreferences.isNewAppLayoutEnabled() && !ThemeUtils.isLightTheme(this)) {
            // Blend the system bars into the toolbar for dark/black themes only. In the light theme the
            // toolbar background is near-white, which washes out the status bar and hides its icons, so we
            // keep the theme's default dark status bar there (and avoid a dark→white flip on restart).
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                tryOrNull { // Add to XML theme when feature flag is removed
                    val toolbarBackground = MaterialColors.getColor(views.root, im.vector.lib.ui.styles.R.attr.vctr_toolbar_background)
                    @Suppress("DEPRECATION")
                    window.statusBarColor = toolbarBackground
                    @Suppress("DEPRECATION")
                    window.navigationBarColor = toolbarBackground
                }
            }
        }

        val titleRes = getTitleRes()
        if (titleRes != -1) {
            supportActionBar?.let {
                it.setTitle(titleRes)
            } ?: run {
                setTitle(titleRes)
            }
        }
    }

    private fun setupMenu() {
        val vectorMenuProvider = this as? VectorMenuProvider
        // Removing the back-only provider on pause rebuilds the visible fragment's menu.
        val menuState = vectorMenuProvider?.menuLifecycleState() ?: Lifecycle.State.STARTED
        addMenuProvider(
                object : MenuProvider {
                    override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                        vectorMenuProvider?.let {
                            menuInflater.inflate(it.getMenuRes(), menu)
                            it.handlePostCreateMenu(menu)
                        }
                    }

                    override fun onPrepareMenu(menu: Menu) {
                        vectorMenuProvider?.handlePrepareMenu(menu)
                    }

                    override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                        return vectorMenuProvider?.handleMenuItemSelected(menuItem).orFalse() ||
                                handleMenuItemHome(menuItem)
                    }
                },
                this,
                menuState
        )
    }

    /**
     * This method has to be called for the font size setting be supported correctly.
     */
    private fun applyFontSize() {
        resources.configuration.fontScale = fontScalePreferences.getResolvedFontScaleValue().scale

        @Suppress("DEPRECATION")
        resources.updateConfiguration(resources.configuration, resources.displayMetrics)
    }

    private fun handleGlobalError(globalError: GlobalError) {
        when (globalError) {
            is GlobalError.InvalidToken -> handleInvalidToken(globalError)
            is GlobalError.ConsentNotGivenError -> displayConsentNotGivenDialog(globalError)
            is GlobalError.CertificateError -> Unit
            GlobalError.ExpiredAccount -> Unit // TODO Handle account expiration
        }
    }

    private fun displayConsentNotGivenDialog(globalError: GlobalError.ConsentNotGivenError) {
        consentNotGivenHelper.displayDialog(globalError.consentUri, activeSessionHolder.getActiveSession().sessionParams.homeServerHost ?: "")
    }

    private fun maybeShowSyncCertificateError() {
        if (this is MainActivity || !hasWindowFocus() || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (pinLocker.getLiveState().value != PinLocker.State.UNLOCKED ||
                syncCertificateDialog?.isShowing == true || trustSyncCertificateJob?.isActive == true) return

        val session = activeSessionHolder.getCurrentSession() ?: return
        val error = sessionListener.pendingSyncCertificateError(session) ?: return
        syncCertificateDialog = singletonEntryPoint().unrecognizedCertificateDialog().showForSync(
                activity = this,
                session = session,
                error = error,
                onRefuse = { sessionListener.refuseSyncCertificate(session, error.fingerprint) },
                onAccept = { trustSyncCertificate(session, error) },
        )
    }

    private fun trustSyncCertificate(session: Session, error: GlobalError.CertificateError) {
        if (activeSessionHolder.getCurrentSession() !== session) return
        trustSyncCertificateJob = lifecycleScope.launch {
            try {
                singletonEntryPoint().authenticationService().trustHomeServerCertificate(session.sessionId, error.fingerprint)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                Timber.e(failure, "Unable to save homeserver certificate")
                MaterialAlertDialogBuilder(this@VectorBaseActivity)
                        .setTitle(CommonStrings.dialog_title_error)
                        .setMessage(errorFormatter.toHumanReadable(failure))
                        .setPositiveButton(CommonStrings.ok, null)
                        .show()
                return@launch
            }
            sessionListener.dismissSyncCertificateError(session, error.fingerprint)
            if (activeSessionHolder.getCurrentSession() === session) {
                activeSessionHolder.softClearForSwitch()
                MainActivity.restartApp(this@VectorBaseActivity, MainActivityArgs())
            }
        }
    }

    protected open fun handleInvalidToken(globalError: GlobalError.InvalidToken) {
        Timber.w("Invalid token event received")
        if (mainActivityStarted) {
            return
        }

        mainActivityStarted = true

        MainActivity.restartApp(
                this,
                MainActivityArgs(
                        clearCredentials = !globalError.softLogout,
                        isUserLoggedOut = true,
                        isSoftLogout = globalError.softLogout
                )
        )
    }

    override fun onStop() {
        syncCertificateDialog?.dismiss()
        syncCertificateDialog = null
        super.onStop()
    }

    override fun onDestroy() {
        removeOnMultiWindowModeChangedListener(onMultiWindowModeChangedListener)
        super.onDestroy()
        Timber.i("onDestroy Activity ${javaClass.simpleName}")
    }

    private val pinStartForActivityResult = registerStartForActivityResult { activityResult ->
        when (activityResult.resultCode) {
            Activity.RESULT_OK -> {
                Timber.v("Pin ok, unlock app")
                pinLocker.unlock()

                // Cancel any new started PinActivity, after a screen rotation for instance
                // FIXME I cannot use this anymore :/
                // finishActivity(PinActivity.PIN_REQUEST_CODE)
            }
            else -> {
                if (pinLocker.getLiveState().value != PinLocker.State.UNLOCKED) {
                    // Remove the task, to be sure that PIN code will be requested when resumed
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) finishAndRemoveTask() else finish()
                }
            }
        }
    }

    // Name/avatar colors are resolved when an item is bound, so a palette or override change only
    // needs the lists on screen rebound, not an activity restart.
    private fun observeColorChanges() {
        var seenGeneration = matrixItemColorProvider.changes.value
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                matrixItemColorProvider.changes.collect { generation ->
                    if (generation == seenGeneration) return@collect
                    seenGeneration = generation
                    val fade = generation == matrixItemColorProvider.profileFadeGeneration
                    // Account-data reconciliation can follow the optimistic update immediately. It
                    // resolves to the same color, but a second bind would replace its active fade.
                    if (!fade && matrixItemColorProvider.isProfileColorFadeRunning()) return@collect
                    rebindColoredViews(window.decorView, fade)
                }
            }
        }
    }

    internal fun rebindColorViews(view: View, fade: Boolean) {
        rebindColoredViews(view, fade, skipExcluded = false)
    }

    internal fun excludeFromGlobalColorRefresh(view: View) {
        colorRefreshExclusions[view] = Unit
    }

    private fun rebindColoredViews(view: View, fade: Boolean, skipExcluded: Boolean = true) {
        if (skipExcluded && colorRefreshExclusions.containsKey(view)) return
        if (view is ColorRefreshable) view.refreshColors()
        // ViewPager2's FragmentStateAdapter throws "Design assumption violated" on a manual re-bind;
        // its pages are ordinary fragments, so walk into them instead of rebinding.
        if (view is RecyclerView && view.adapter !is FragmentStateAdapter) {
            // Epoxy forbids notify*() calls, so re-bind the attached holders in place instead. Drive
            // the outer adapter with the absolute position so ConcatAdapter routes to the right child
            // and keeps its holder bookkeeping intact.
            if (view.isComputingLayout) {
                // A resumed timeline can still be laying out when profile data arrives.
                view.post { rebindColoredViews(view, fade, skipExcluded) }
                return
            }
            @Suppress("UNCHECKED_CAST")
            val adapter = view.adapter as? RecyclerView.Adapter<RecyclerView.ViewHolder> ?: return
            for (i in 0 until view.childCount) {
                val holder = view.getChildViewHolder(view.getChildAt(i)) ?: continue
                val position = holder.absoluteAdapterPosition
                if (position == RecyclerView.NO_POSITION || position >= adapter.itemCount) continue
                // A still-visible holder may belong to the previous list; rebinding it as a different type would crash.
                if (adapter.getItemViewType(position) != holder.itemViewType) continue
                val oldColors = if (fade) captureColors(holder.itemView) else emptyMap()
                adapter.bindViewHolder(holder, position)
                if (fade) fadeChangedColors(holder.itemView, oldColors)
            }
        } else if (view is ViewGroup) {
            for (i in 0 until view.childCount) rebindColoredViews(view.getChildAt(i), fade, skipExcluded)
        }
    }

    private fun captureColors(view: View): Map<TextView, CapturedTextColors> {
        val colors = mutableMapOf<TextView, CapturedTextColors>()
        fun visit(child: View) {
            when (child) {
                is TextView -> colors[child] = CapturedTextColors(
                        text = child.currentTextColor,
                        senderNames = (child.text as? Spanned)
                                ?.getSpans(0, child.length(), SenderNameSpan::class.java)
                                ?.map { it.currentColor() }
                                .orEmpty(),
                )
            }
            if (child is ViewGroup) for (i in 0 until child.childCount) visit(child.getChildAt(i))
        }
        visit(view)
        return colors
    }

    private fun fadeChangedColors(view: View, oldColors: Map<TextView, CapturedTextColors>) {
        fun visit(child: View) {
            when (child) {
                is TextView -> {
                    val captured = oldColors[child]
                    val old = captured?.text
                    val next = child.currentTextColor
                    if (old != null) ProfileColorFadeRegistry.setColor(child, next, fade = old != next, from = old)
                    val previousSenderNames = captured?.senderNames.orEmpty()
                    val currentSenderNames = (child.text as? Spanned)
                            ?.getSpans(0, child.length(), SenderNameSpan::class.java)
                            .orEmpty()
                    currentSenderNames.forEachIndexed { index, span ->
                        previousSenderNames.getOrNull(index)?.let { span.fadeFrom(it, child) }
                    }
                }
            }
            if (child is ViewGroup) for (i in 0 until child.childCount) visit(child.getChildAt(i))
        }
        visit(view)
    }

    /**
     * Call after applying a theme/accent change via [recreate], so the configuration watcher treats the new
     * configuration as the baseline and doesn't additionally force a full restart (which would drop the user
     * out of any settings sub-screen).
     */
    fun acknowledgeConfigurationChange() {
        configurationViewModel.acknowledgeConfiguration()
    }

    // A pending warning start can be dropped when the app is backgrounded mid-launch, and the
    // sticky LiveData won't re-fire for the unchanged value — so every resume re-checks the gate.
    // Duplicate starts are absorbed by SINGLE_TOP + REORDER_TO_FRONT on the intent.
    private fun maybeShowVpnWarning() {
        if (vpnGateState.isClosed && this !is VpnGateExemptActivity) {
            startActivity(VpnWarningActivity.newIntent(this))
        }
    }

    override fun onResume() {
        super.onResume()
        Timber.i("onResume Activity ${javaClass.simpleName}")
        maybeShowVpnWarning()
        configurationViewModel.onActivityResumed()
        debugReceiver.register(this)
        mdmService.registerListener(this) {
            // Just log that a change occurred.
            Timber.w("MDM data has been updated")
        }

        applyDrawUnderSystemBars()
        if (!insetsListenerInstalled) installRootInsetsListener()
    }

    private val minimumComposerImeHeight = 150

    private val imeAnimations = mutableSetOf<WindowInsetsAnimationCompat>()
    private val imeStateListeners = mutableSetOf<(Int, Boolean) -> Unit>()
    private var lastAnimationInsets: WindowInsetsCompat? = null
    private var lastImeBottom = 0
    private var imeAnimationStartBottom = 0
    private var imeAnimationBaseBottom = 0
    private var imeAnimationTargetBottom = 0
    private var imeAnimationStartWidth = 0
    private var lastImePaddingWidth = 0
    private var measuredComposerImeBottom = 0
    private var measuredComposerImeWidth = 0
    private var configScreenWidthDp = 0
    private var rotationPendingWidth = -1
    var isRestoringComposerKeyboard = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) ViewCompat.requestApplyInsets(rootView)
        }

    fun updateMeasuredComposerImeHeight(height: Int) {
        if (measuredComposerImeBottom == height) return
        measuredComposerImeBottom = height
        measuredComposerImeWidth = rootView.width
        ViewCompat.requestApplyInsets(rootView)
    }

    private var imeAnimationRooms = emptyList<EmojiPanelHostLayout>()
    private var translateImeRooms = false
    private var imeAnimationLayoutPrepared = false

    private fun findImeRooms(view: View): List<EmojiPanelHostLayout> = when {
        view is EmojiPanelHostLayout -> listOf(view)
        view is ViewGroup -> (0 until view.childCount).flatMap { findImeRooms(view.getChildAt(it)) }
        else -> emptyList()
    }

    val isImeAnimating: Boolean get() = imeAnimations.isNotEmpty()

    fun addImeStateListener(listener: (Int, Boolean) -> Unit) {
        imeStateListeners.add(listener)
        if (insetsListenerInstalled) listener(lastImeBottom, isImeAnimating)
    }

    fun removeImeStateListener(listener: (Int, Boolean) -> Unit) {
        imeStateListeners.remove(listener)
    }

    private fun dispatchImeState(insets: WindowInsetsCompat) {
        lastImeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
        if (KeyboardDebug.enabled && !isImeAnimating) {
            val imeState = "${insets.isVisible(WindowInsetsCompat.Type.ime())}/$lastImeBottom"
            if (imeState != lastLoggedImeState) {
                KeyboardDebug.log { "${javaClass.simpleName} ime $lastLoggedImeState->$imeState ${KeyboardDebug.state(currentFocus ?: rootView)}" }
                lastLoggedImeState = imeState
            }
        }
        imeStateListeners.toList().forEach { it(lastImeBottom, isImeAnimating) }
    }

    private var lastLoggedImeState: String? = null

    private fun installRootInsetsListener() {
        insetsListenerInstalled = true
        installStatusBarStrip()
        if (KeyboardDebug.enabled) {
            rootView.viewTreeObserver.addOnGlobalFocusChangeListener { oldFocus, newFocus ->
                KeyboardDebug.log { "${javaClass.simpleName} focus ${KeyboardDebug.name(oldFocus)}->${KeyboardDebug.name(newFocus)} ${KeyboardDebug.state(newFocus ?: rootView)}" }
            }
        }
        // Older devices use the window's adjustResize path; only API 30+ supplies native IME animation frames.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Consumed insets must not also make the composer's bottom-sheet callback resize every frame.
            val dispatchMode = if (drawUnderSystemBars) WindowInsetsAnimationCompat.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE
            else WindowInsetsAnimationCompat.Callback.DISPATCH_MODE_STOP
            ViewCompat.setWindowInsetsAnimationCallback(rootView, object : WindowInsetsAnimationCompat.Callback(dispatchMode) {
                override fun onPrepare(animation: WindowInsetsAnimationCompat) {
                    if (animation.typeMask and WindowInsetsCompat.Type.ime() == 0) return
                    KeyboardDebug.log { "${this@VectorBaseActivity.javaClass.simpleName} imeAnim prepare duration=${animation.durationMillis} running=${imeAnimations.size} ${KeyboardDebug.state(currentFocus ?: rootView)}" }
                    if (imeAnimations.isEmpty()) {
                        lastAnimationInsets = null
                        imeAnimationLayoutPrepared = false
                        imeAnimationStartBottom = rootView.paddingBottom
                        imeAnimationBaseBottom = imeAnimationStartBottom
                        imeAnimationTargetBottom = imeAnimationStartBottom
                        imeAnimationStartWidth = rootView.width
                        imeAnimationRooms = findImeRooms(rootView).filter { it.isShown }
                        imeAnimationRooms.forEach { it.releaseSettledHeightHold() }
                        translateImeRooms = hasWindowFocus() && !isRestoringComposerKeyboard &&
                                imeAnimationRooms.isNotEmpty() && imeAnimationRooms.all { it.canTranslateKeyboard }
                    }
                    imeAnimations.add(animation)
                    imeStateListeners.toList().forEach { it(lastImeBottom, true) }
                }

                override fun onProgress(insets: WindowInsetsCompat, runningAnimations: MutableList<WindowInsetsAnimationCompat>): WindowInsetsCompat {
                    if (isImeAnimating) {
                        lastAnimationInsets = insets
                        // Rotated mid-animation: offsets measured against the old height would misplace the room.
                        if (translateImeRooms && rootView.width != imeAnimationStartWidth) {
                            translateImeRooms = false
                            imeAnimationRooms.forEach {
                                it.setKeyboardTranslation(0f)
                                it.finishKeyboardAnimation()
                            }
                        }
                        val predictiveBack = imeAnimations.any { it.durationMillis < 0 }
                        if (translateImeRooms) {
                            val nativeBottom = insets.getInsets(WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.navigationBars()).bottom
                            val bottom = if (predictiveBack) nativeBottom else {
                                // Some IMEs animate a provisional inset, then publish their full height without another animation.
                                val target = if (imeAnimationTargetBottom > navigationBarBottomInset && measuredComposerImeBottom > navigationBarBottomInset) {
                                    measuredComposerImeBottom
                                } else imeAnimationTargetBottom
                                val fraction = runningAnimations.lastOrNull { it.typeMask and WindowInsetsCompat.Type.ime() != 0 }?.interpolatedFraction ?: 1f
                                (imeAnimationStartBottom + (target - imeAnimationStartBottom) * fraction).toInt()
                            }
                            imeAnimationRooms.forEach { it.setKeyboardTranslation((imeAnimationBaseBottom - bottom).toFloat()) }
                        } else {
                            applyRootInsets(rootView, insets, holdImeSpace = imeAnimationRooms.any { it.isHeightFrozen })
                        }
                        dispatchImeState(insets)
                    }
                    return insets
                }

                override fun onEnd(animation: WindowInsetsAnimationCompat) {
                    if (!imeAnimations.remove(animation)) return
                    KeyboardDebug.log { "${this@VectorBaseActivity.javaClass.simpleName} imeAnim end duration=${animation.durationMillis} remaining=${imeAnimations.size} ${KeyboardDebug.state(currentFocus ?: rootView)}" }
                    if (!isImeAnimating) {
                        translateImeRooms = false
                        imeAnimationRooms.forEach { it.finishKeyboardAnimation() }
                        imeAnimationRooms = emptyList()
                        lastAnimationInsets?.let {
                            applyRootInsets(rootView, it)
                            dispatchImeState(it)
                        }
                        ViewCompat.requestApplyInsets(rootView)
                    }
                }
            })
        }
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { v, insets ->
            val result = applyRootInsets(v, insets, holdImeSpace = isImeAnimating)
            if (!isImeAnimating) dispatchImeState(insets)
            result
        }
    }

    private fun applyRootInsets(v: View, insets: WindowInsetsCompat, holdImeSpace: Boolean = false): WindowInsetsCompat {
        val heldInsets = if (drawUnderSystemBars) insets else WindowInsetsCompat.CONSUMED
        // Mid-rotation the system already reports the next orientation's insets while the view still
        // has this one's size; hold the current padding until the view is laid out at the new width.
        if (rotationPendingWidth >= 0) {
            if (v.width == rotationPendingWidth) {
                logSystemBarsOnChange("insets") { "held for rotation at width=${v.width} pad=${v.paddingTop}/${v.paddingBottom} ${SystemBarDebug.insets(insets)}" }
                return heldInsets
            }
            logSystemBars { "rotation hold released at width=${v.width} (was $rotationPendingWidth)" }
            rotationPendingWidth = -1
        }
        val holdForSystemWindow = !hasWindowFocus() && shouldHoldImeSpaceOnFocusLoss
        val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
        // Selecting message text transfers focus without dismissing the IME.
        val reserveImeSpace = (hasWindowFocus() || holdForSystemWindow) && imeVisible
        val systemBars = insets.getInsets(WindowInsetTypes.rootPaddingTypes(reserveImeSpace))
        // The same mismatch can land before onConfigurationChanged, as a keyboard taller than most of the
        // window. A small multi-window pane can legitimately be mostly covered, so it is exempt.
        val inMultiWindow = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInMultiWindowMode
        if (!inMultiWindow && v.height > 0 && systemBars.bottom > v.height * 3 / 4) {
            logSystemBarsOnChange("insets") { "held: bottom ${systemBars.bottom} over 3/4 of height ${v.height} ${SystemBarDebug.insets(insets)}" }
            return heldInsets
        }
        val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
        // The measured height is from one orientation, and only applies while the system agrees a keyboard is up.
        val desiredBottom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && reserveImeSpace &&
                measuredComposerImeBottom > minimumComposerImeHeight && v.width == measuredComposerImeWidth &&
                systemBars.bottom > navBottom + minimumComposerImeHeight) {
            maxOf(navBottom, measuredComposerImeBottom)
        } else systemBars.bottom
        val bottom = when {
            isImeAnimating && translateImeRooms && v.width == imeAnimationStartWidth -> {
                imeAnimationTargetBottom = desiredBottom
                val previousBase = imeAnimationBaseBottom
                imeAnimationBaseBottom = minOf(imeAnimationBaseBottom, desiredBottom)
                if (!imeAnimationLayoutPrepared || previousBase != imeAnimationBaseBottom) {
                    imeAnimationRooms.forEach { it.setKeyboardTranslation((imeAnimationBaseBottom - imeAnimationStartBottom).toFloat()) }
                    imeAnimationLayoutPrepared = true
                }
                imeAnimationBaseBottom
            }
            isImeAnimating && imeAnimationRooms.any { it.awaitingKeyboard } -> v.paddingBottom
            // A held keyboard padding is only right at the width it was taken at.
            (isRestoringComposerKeyboard || holdImeSpace || (holdForSystemWindow && v.paddingBottom > desiredBottom)) &&
                    v.width == lastImePaddingWidth -> v.paddingBottom
            else -> desiredBottom
        }
        if (bottom > navBottom) lastImePaddingWidth = v.width
        systemBarsTopInset = systemBars.top
        navigationBarBottomInset = navBottom
        logSystemBarsOnChange("insets") {
            "applied size=${v.width}x${v.height} top=${if (drawUnderSystemBars || drawUnderStatusBar) 0 else systemBars.top} bottom=$bottom " +
                    "desiredBottom=$desiredBottom drawUnderSystemBars=$drawUnderSystemBars drawUnderStatus=$drawUnderStatusBar " +
                    "reserveIme=$reserveImeSpace holdIme=$holdImeSpace imeAnimating=$isImeAnimating ${SystemBarDebug.insets(insets)}"
        }
        return if (drawUnderSystemBars) {
            v.updatePadding(0, 0, 0, 0)
            insets
        } else {
            v.updatePadding(systemBars.left, if (drawUnderStatusBar) 0 else systemBars.top, systemBars.right, bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    private var insetsListenerInstalled = false

    /** Last dispatched status-bar inset (View.getRootWindowInsets is API 23+, this works on all). */
    var systemBarsTopInset: Int = 0
        private set

    private var drawUnderStatusBar = false

    /**
     * Let content extend behind the (transparent) status bar instead of being inset below it.
     * Used by profile screens to draw the banner up to the top screen edge; callers are responsible
     * for keeping their toolbars below [systemBarsTopInset] while enabled.
     */
    fun setDrawUnderStatusBar(enabled: Boolean) {
        if (drawUnderStatusBar == enabled) return
        drawUnderStatusBar = enabled
        logSystemBars { "drawUnderStatusBar=$enabled" }
        ViewCompat.requestApplyInsets(rootView)
    }

    /**
     * Last dispatched navigation-bar inset. Kept apart from the root's bottom padding, which is the
     * larger of this and the keyboard, so callers painting the navigation-bar strip don't follow the
     * keyboard up over the content.
     */
    var navigationBarBottomInset: Int = 0
        private set

    private var systemBarStripLayers: LayerDrawable? = null

    private companion object {
        const val ROOT_BACKGROUND = 0
        const val STATUS_STRIP = 1
        const val NAVIGATION_STRIP = 2
        const val SCRIM = 3
    }

    /**
     * Paint the strip under the navigation bar in [color].
     *
     * The root is padded by the system-bar insets and consumes them, so a screen whose own bottom edge is
     * a lighter surface than the window (the classic composer, the room list's tab bar) otherwise stops
     * short of the screen edge with the window background showing beneath it. The status-bar strip at the
     * top is painted separately, after whichever toolbar is at the top (see [installStatusBarStrip]).
     *
     * The strip's height comes from the navigation-bar inset rather than the root's bottom padding, which
     * is the larger of that and the keyboard: sized from the padding, an open keyboard pushes the strip's
     * top edge up over the content.
     *
     * Its width follows the root's horizontal padding, so it lines up under the surface it continues rather
     * than running the full display width: in landscape the content stops short of the display cutout, and
     * a full-width strip carried the colour out past it into a region the screen above leaves bare.
     */
    fun tintNavigationBarStrip(@ColorInt color: Int) {
        val strip = systemBarStrips().getDrawable(NAVIGATION_STRIP) as ColorDrawable
        if (strip.color == color) return
        strip.color = color
        logSystemBarsOnChange("navTint") { SystemBarDebug.color(color) }
        updateSystemBarStrips()
    }

    /** Window background, the status-bar strip, the navigation-bar strip, then the overlay scrim; built on first use. */
    private fun systemBarStrips(): LayerDrawable {
        systemBarStripLayers?.let { return it }
        val base = rootView.background ?: ColorDrawable(ThemeUtils.getColor(this, android.R.attr.colorBackground))
        val layers = LayerDrawable(
                arrayOf(base, ColorDrawable(Color.TRANSPARENT), ColorDrawable(Color.TRANSPARENT), SystemBarScrimDrawable())
        )
        systemBarStripLayers = layers
        logSystemBars { "strips installed on ${SystemBarDebug.view(rootView)} base=${SystemBarDebug.drawable(base)}" }
        rootView.backgroundCompat = layers
        rootView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateSystemBarStrips() }
        return layers
    }

    private fun updateSystemBarStrips() {
        val layers = systemBarStripLayers ?: return
        val height = rootView.height
        val strip = navigationBarBottomInset.coerceIn(0, height)
        val width = rootView.width
        layers.setLayerInsetNow(NAVIGATION_STRIP, rootView.paddingLeft, height - strip, rootView.paddingRight, 0, width, height)
        layers.setLayerInsetNow(STATUS_STRIP, rootView.paddingLeft, 0, rootView.paddingRight, (height - rootView.paddingTop).coerceAtLeast(0), width, height)
        logSystemBarsOnChange("strips") {
            "size=${width}x$height padTop=${rootView.paddingTop} navInset=$navigationBarBottomInset " +
                    "status=${SystemBarDebug.drawable(layers.getDrawable(STATUS_STRIP))} nav=${SystemBarDebug.drawable(layers.getDrawable(NAVIGATION_STRIP))}"
        }
        rootView.invalidate()
    }

    private var statusBarStripSource: View? = null

    // The toolbar search walks the whole hierarchy, so it runs once per layout rather than per frame
    private var statusBarStripSearched = false

    private val windowBackgroundColor by lazy { ThemeUtils.getColor(this, android.R.attr.colorBackground) }

    /**
     * Paints the strip behind the status bar in the color of the toolbar at the top of the screen, as the
     * navigation-bar strip continues the bottom bar, so the bar reaches the screen edge. Followed every frame:
     * a toolbar's color can change without a layout (a profile's toolbar fading in as its header collapses).
     */
    private fun installStatusBarStrip() {
        if (drawUnderSystemBars) return
        rootView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            statusBarStripSearched = false
            waitingOverlays = null
        }
        rootView.viewTreeObserver.addOnPreDrawListener {
            val color = topToolbarColor()
            val overlay = shownWaitingOverlay()
            // The layers replace the root's background, which on a screen without a toolbar (the splash)
            // is what lets the window background, logo and all, show through; leave those alone.
            if (color == null && overlay == null && systemBarStripLayers == null) return@addOnPreDrawListener true
            val layers = systemBarStrips()
            val strip = layers.getDrawable(STATUS_STRIP) as ColorDrawable
            val target = color ?: Color.TRANSPARENT
            if (strip.color != target) {
                strip.color = target
                updateSystemBarStrips()
            }
            updateSystemBarScrim(layers.getDrawable(SCRIM) as SystemBarScrimDrawable, overlay)
            logSystemBarsOnChange("frame") {
                "root=${SystemBarDebug.view(rootView)} padTop=${rootView.paddingTop} sysTop=$systemBarsTopInset drawUnder=$drawUnderStatusBar " +
                        "toolbarColor=${SystemBarDebug.color(color)} source=${SystemBarDebug.view(statusBarStripSource)} " +
                        "bgIsLayers=${rootView.background === layers} layers=${layers.bounds.toShortString()} " +
                        "statusStrip=${SystemBarDebug.drawable(layers.getDrawable(STATUS_STRIP))} " +
                        SystemBarDebug.windowBars(window)
            }
            true
        }
    }

    private val lastSystemBarLogs = HashMap<String, String>()

    /** Logs under SYSBARDBG only when [state] differs from the last one logged for [key], so per-frame callers stay quiet. */
    private inline fun logSystemBarsOnChange(key: String, state: () -> String) {
        if (!DebugLog.enabled) return
        val text = state()
        if (lastSystemBarLogs.put(key, text) == text) return
        DebugLog.i { "SYSBARDBG ${javaClass.simpleName}@${SystemBarDebug.id(this)} $key: $text" }
    }

    private inline fun logSystemBars(message: () -> String) {
        DebugLog.i { "SYSBARDBG ${javaClass.simpleName}@${SystemBarDebug.id(this)} ${message()}" }
    }

    @ColorInt
    private fun topToolbarColor(): Int? {
        if (rootView.paddingTop == 0) return null
        if (!statusBarStripSearched) {
            statusBarStripSearched = true
            statusBarStripSource = TopBarColor.findTopToolbar(rootView, rootView.paddingTop)
        }
        val source = statusBarStripSource?.takeIf { it.isShown } ?: return null
        val rootBackground = systemBarStripLayers?.getDrawable(ROOT_BACKGROUND) ?: rootView.background
        return TopBarColor.resolve(source, rootView, windowBackgroundColor, rootBackground)
    }

    // Searched once per layout; hidden ones included, so a cover appearing needs no new search
    private var waitingOverlays: List<View>? = null

    private val waitingOverlayColor by lazy { ThemeUtils.getColor(this, im.vector.lib.ui.styles.R.attr.vctr_waiting_background_color) }

    private val scrimLocation = IntArray(2)
    private val scrimRootLocation = IntArray(2)
    private val scrimOverlayRect = Rect()
    private val scrimContentRect = Rect()
    private val scrimRegion = Rect()

    private fun shownWaitingOverlay(): View? {
        val overlays = waitingOverlays ?: SystemBarScrim.findOverlays(rootView, waitingOverlayColor).also { waitingOverlays = it }
        return overlays.firstOrNull { it.isShown && it.width > 0 && it.height > 0 }
    }

    private fun updateSystemBarScrim(scrim: SystemBarScrimDrawable, overlay: View?) {
        val width = rootView.width
        val height = rootView.height
        scrimContentRect.set(rootView.paddingLeft, rootView.paddingTop, width - rootView.paddingRight, height - rootView.paddingBottom)
        scrimRegion.setEmpty()
        var color = Color.TRANSPARENT
        if (overlay != null) {
            overlay.getLocationInWindow(scrimLocation)
            rootView.getLocationInWindow(scrimRootLocation)
            val left = scrimLocation[0] - scrimRootLocation[0]
            val top = scrimLocation[1] - scrimRootLocation[1]
            scrimOverlayRect.set(left, top, left + overlay.width, top + overlay.height)
            if (SystemBarScrim.region(scrimOverlayRect, scrimContentRect, width, height, scrimRegion)) color = SystemBarScrim.color(overlay)
        }
        if (scrim.color == color && scrim.region == scrimRegion && scrim.content == scrimContentRect) return
        scrim.region.set(scrimRegion)
        scrim.content.set(scrimContentRect)
        scrim.color = color
        logSystemBarsOnChange("scrim") {
            "overlay=${SystemBarDebug.view(overlay)} color=${SystemBarDebug.color(color)} region=${scrimRegion.toShortString()} content=${scrimContentRect.toShortString()}"
        }
        rootView.invalidate()
    }

    private val postResumeScheduledActions = mutableListOf<() -> Unit>()

    /**
     * Schedule action to be done in the next call of onPostResume().
     * It fixes bug observed on Android 6 (API 23).
     */
    protected fun doOnPostResume(action: () -> Unit) {
        synchronized(postResumeScheduledActions) {
            postResumeScheduledActions.add(action)
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        maybeShowSyncCertificateError()
        synchronized(postResumeScheduledActions) {
            postResumeScheduledActions.forEach {
                tryOrNull { it.invoke() }
            }
            postResumeScheduledActions.clear()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::sessionListener.isInitialized) maybeShowSyncCertificateError()
        KeyboardDebug.log { "${javaClass.simpleName} windowFocus=$hasFocus ${KeyboardDebug.state(currentFocus ?: rootView)}" }
        if (!insetsListenerInstalled) return
        val imeInset = ViewCompat.getRootWindowInsets(rootView)?.isVisible(WindowInsetsCompat.Type.ime()) ?: false
        // A system overlay can leave the held padding behind after the IME has disappeared.
        if (imeInset || rootView.paddingBottom > navigationBarBottomInset) ViewCompat.requestApplyInsets(rootView)
    }

    // System overlays can take window focus without changing the top-resumed activity.
    val shouldHoldImeSpaceOnFocusLoss: Boolean
        get() = !supportFragmentManager.hasShowingDialogFragment()

    override fun onPause() {
        super.onPause()
        Timber.i("onPause Activity ${javaClass.simpleName}")

        debugReceiver.unregister(this)
        mdmService.unregisterListener(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.screenWidthDp == configScreenWidthDp) return
        configScreenWidthDp = newConfig.screenWidthDp
        logSystemBars {
            "configuration width=${newConfig.screenWidthDp}dp, holding insets from width=${rootView.width} " +
                    "pad=${rootView.paddingLeft},${rootView.paddingTop},${rootView.paddingRight},${rootView.paddingBottom}"
        }
        // The window is resized in place (configChanges), and the first layout at the new size would
        // otherwise keep the old orientation's padding: the keyboard's leaves a sliver of room, and a
        // landscape cutout's narrows the portrait timeline, which resizes all its media twice.
        rotationPendingWidth = rootView.width
        isRestoringComposerKeyboard = false
        rootView.updatePadding(left = 0, right = 0, bottom = minOf(rootView.paddingBottom, navigationBarBottomInset))
        // Insets dispatched before that layout are skipped; a resize that keeps the pixel width
        // (multi-window) would otherwise skip them for good.
        rootView.doOnNextLayout {
            if (rotationPendingWidth >= 0) {
                rotationPendingWidth = -1
                ViewCompat.requestApplyInsets(rootView)
            }
        }
    }

    private val onMultiWindowModeChangedListener = Consumer<MultiWindowModeChangedInfo> {
        Timber.w("onMultiWindowModeChanged. isInMultiWindowMode: ${it.isInMultiWindowMode}")
    }

    /* ==========================================================================================
     * PRIVATE METHODS
     * ========================================================================================== */

    private fun handleMenuItemHome(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                onBackPressed(true)
                true
            }
            else -> false
        }
    }

    @SuppressLint("MissingSuperCall")
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        onBackPressed(false)
    }

    private fun onBackPressed(fromToolbar: Boolean) {
        val handled = recursivelyDispatchOnBackPressed(supportFragmentManager, fromToolbar)
        if (!handled) {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun recursivelyDispatchOnBackPressed(fm: FragmentManager, fromToolbar: Boolean): Boolean {
        val reverseOrder = fm.fragments.filterIsInstance<VectorBaseFragment<*>>().reversed()
        for (f in reverseOrder) {
            val handledByChildFragments = recursivelyDispatchOnBackPressed(f.childFragmentManager, fromToolbar)
            if (handledByChildFragments) {
                return true
            }
            if (f is OnBackPressed && f.onBackPressed(fromToolbar)) {
                return true
            }
        }
        return false
    }

    /* ==========================================================================================
     * PROTECTED METHODS
     * ========================================================================================== */

    /**
     * Get the saved instance state.
     * Ensure {@link isFirstCreation()} returns false before calling this
     *
     * @return
     */
    protected fun getSavedInstanceState(): Bundle {
        return savedInstanceState!!
    }

    /**
     * Is first creation.
     *
     * @return true if Activity is created for the first time (and not restored by the system)
     */
    protected fun isFirstCreation() = savedInstanceState == null

    // ==============================================================================================
    // Handle loading view (also called waiting view or spinner view)
    // ==============================================================================================

    var waitingView: View? = null
        set(value) {
            field = value

            // Ensure this view is clickable to catch UI events
            value?.isClickable = true
        }

    /**
     * Tells if the waiting view is currently displayed.
     *
     * @return true if the waiting view is displayed
     */
    fun isWaitingViewVisible() = waitingView?.isVisible == true

    /**
     * Show the waiting view, and set text if not null.
     */
    open fun showWaitingView(text: String? = null) {
        waitingView?.isVisible = true
        if (text != null) {
            waitingView?.findViewById<TextView>(R.id.waitingStatusText)?.setTextOrHide(text)
        }
    }

    /**
     * Hide the waiting view.
     */
    open fun hideWaitingView() {
        waitingView?.isVisible = false
    }

    /* ==========================================================================================
     * OPEN METHODS
     * ========================================================================================== */

    abstract fun getBinding(): VB

    open fun doBeforeSetContentView() = Unit

    open fun initUiAndData() = Unit

    // Note: does not seem to be called
    final override fun invalidate() = Unit

    @StringRes
    open fun getTitleRes() = -1

    /**
     * Return a object containing other themes for this activity.
     */
    open fun getOtherThemes(): ActivityOtherThemes = ActivityOtherThemes.Default

    @Suppress("DEPRECATION")
    protected fun makeSystemBarsTransparent() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        }
    }

    /**
     * Screens that paint their own background to the very edges of the screen — the media editors
     * and previews, which run artwork behind the system bars. The root is left unpadded and the
     * insets are handed on to whichever views have to stay clear of the bars themselves.
     */
    protected open val drawUnderSystemBars: Boolean = false

    private fun applyDrawUnderSystemBars() {
        if (!drawUnderSystemBars) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            @Suppress("DEPRECATION")
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    // Activities with an intentionally translucent window (e.g. the attachment viewer) opt out.
    protected open val forceOpaqueWindowBackgroundPreLollipop: Boolean = true

    /* ==========================================================================================
     * PUBLIC METHODS
     * ========================================================================================== */

    fun showSnackbar(message: String) {
        getCoordinatorLayout()?.showOptimizedSnackbar(message)
    }

    fun showSnackbar(message: String, @StringRes withActionTitle: Int?, action: (() -> Unit)?) {
        val coordinatorLayout = getCoordinatorLayout()
        if (coordinatorLayout != null) {
            Snackbar.make(coordinatorLayout, message, Snackbar.LENGTH_LONG).apply {
                withActionTitle?.let {
                    setAction(withActionTitle) { action?.invoke() }
                }
            }.show()
        } else {
            fatalError("No CoordinatorLayout to display this snackbar!", vectorPreferences.failFast())
        }
    }

    open fun getCoordinatorLayout(): CoordinatorLayout? = null

    abstract val rootView: View

    /* ==========================================================================================
     * User Consent
     * ========================================================================================== */

    private val consentNotGivenHelper by lazy {
        ConsentNotGivenHelper(this, DialogLocker(savedInstanceState))
                .apply { restorables.add(this) }
    }

    /* ==========================================================================================
     * Temporary method
     * ========================================================================================== */

    fun notImplemented(message: String = "") {
        if (message.isNotBlank()) {
            toast(getString(CommonStrings.not_implemented) + ": $message")
        } else {
            toast(getString(CommonStrings.not_implemented))
        }
    }

    /**
     * Sets toolbar as actionBar.
     *
     * @return Instance of [ToolbarConfig] with set of helper methods to configure toolbar
     * */
    fun setupToolbar(toolbar: MaterialToolbar) = ToolbarConfig(this, toolbar).also {
        this.toolbar = it.setup()
    }
}
