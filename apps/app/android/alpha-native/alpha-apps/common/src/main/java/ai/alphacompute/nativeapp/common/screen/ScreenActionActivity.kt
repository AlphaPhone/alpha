package ai.alphacompute.nativeapp.common.screen

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.ForegroundSystemSheet
import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import android.app.DirectAction
import android.app.VoiceInteractor
import android.content.Intent
import android.content.LocusId
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.os.BadParcelableException
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
internal class TopResumedContext(
    private val secureWindow: () -> Boolean = { false },
    private val retireOffers: () -> Unit = {},
) {
    class Visit(val topSinceNanos: Long, val secure: Boolean, val foreground: Any = Any())
    var visit by mutableStateOf<Visit?>(null)
        private set
    private var published: AlphaContextPublisher? = null

    fun setTopResumed(top: Boolean, topSinceNanos: Long = 0L) {
        if (top == (visit != null)) return
        visit = if (top) Visit(topSinceNanos, secureWindow()) else null
        if (!top) release()
    }

    fun windowChanged() {
        val from = visit ?: return
        val secure = secureWindow()
        if (secure == from.secure) return
        visit = Visit(from.topSinceNanos, secure, from.foreground)
        if (secure) published?.protectCurrentVisit(from.topSinceNanos)
        retireOffers()
    }

    fun authorizationForVisit(authorized: () -> Boolean): () -> Boolean {
        val origin = visit
        return { origin != null && !origin.secure && origin === visit && authorized() }
    }

    fun publish(
        from: Visit,
        publisher: AlphaContextPublisher,
        snapshot: ForegroundContextSnapshot?,
        force: Boolean = false,
    ) {
        windowChanged()
        if (from !== visit || (from.secure && snapshot?.sensitive == false)) return
        if (publisher !== published) release()
        if (snapshot == null) {
            published?.clear()
        } else {
            published = publisher
            publisher.publish(snapshot, from.topSinceNanos, force)
        }
    }

    /** Publishes [snapshot] and renews it before its lease ends, for as long as [from] stays in front. */
    suspend fun keepPublished(
        from: Visit,
        publisher: AlphaContextPublisher,
        snapshot: ForegroundContextSnapshot?,
        force: Boolean,
        current: () -> Boolean,
    ) {
        publish(from, publisher, snapshot?.takeIf { current() }, force)
        if (snapshot == null) return
        while (from === visit) {
            delay(AlphaContextContract.clampLeaseMs(snapshot.leaseMs) * 3 / 4)
            publish(from, publisher, snapshot.takeIf { current() }, force = true)
        }
    }

    private fun release() {
        published?.clear(release = true)
        published = null
    }
}

// spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
abstract class ScreenActionActivity<State : Any> : ComponentActivity() {
    private val screenActions = ScreenActions<VoiceInteractor, State>(::describeScreen)
    private val screenContext = TopResumedContext(::secureWindow, ::retireScreenOffer)
    private val foregroundSystemSheet by lazy(LazyThreadSafetyMode.NONE) { ForegroundSystemSheet(this) }
    protected val foregroundVisitToken: Any? get() = screenContext.visit?.foreground
    private val topResumed get() = foregroundVisitToken != null
    private var ownerImeAtBlur: Int? = null
    private var rendered: State? = null

    protected abstract fun currentScreen(): State?
    protected abstract fun describeScreen(state: State): ScreenSurface?
    protected open fun screenDescription(state: State): Bundle? = null
    protected open fun onAppBarForegroundChanged(topResumed: Boolean) = Unit

    protected fun reportScreenContext(
        publisher: AlphaContextPublisher,
        snapshot: ForegroundContextSnapshot,
        force: Boolean = false,
    ) {
        val visit = screenContext.visit ?: return
        screenContext.publish(visit, publisher, snapshot, force)
    }

    @Composable
    protected fun PublishScreenContext(
        publisher: AlphaContextPublisher,
        resumed: Boolean,
        snapshot: ForegroundContextSnapshot?,
        source: Any? = null,
        force: Boolean = false,
        current: () -> Boolean = { true },
    ) {
        val visit = screenContext.visit ?: return
        val latestCurrent by rememberUpdatedState(current)
        LaunchedEffect(visit, publisher, resumed, snapshot, source) {
            screenContext.keepPublished(visit, publisher, snapshot?.takeIf { resumed }, force) { latestCurrent() }
        }
    }

    private fun keyboardInset() = ViewCompat.getRootWindowInsets(window.decorView)
        ?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0

    private fun secureWindow() = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0

    final override fun onWindowAttributesChanged(params: WindowManager.LayoutParams) {
        super.onWindowAttributesChanged(params)
        screenContext.windowChanged()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        ownerImeAtBlur = if (hasFocus || !topResumed) null else ownerImeAtBlur ?: keyboardInset()
    }

    protected fun keyboardViewportBottom() = window.decorView.height - (ownerImeAtBlur ?: keyboardInset())

    protected fun rowViewportBottom(): Float {
        val root = window.decorView
        val bars = WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
        val nav = ViewCompat.getRootWindowInsets(root)?.getInsetsIgnoringVisibility(bars)?.bottom ?: 0
        return rowViewportBottomPx(root.height, nav, keyboardViewportBottom(), resources.displayMetrics.density)
    }

    private fun retireScreenOffer() {
        val caller = screenActions.invalidate() ?: return
        if (!caller.isDestroyed) runCatching { caller.notifyDirectActionsChanged() }
    }

    protected fun screenRendered(state: State?) {
        if (rendered !== state) retireScreenOffer()
        rendered = state
    }

    override fun startActivity(intent: Intent, options: Bundle?) {
        val systemChooser = ForegroundSystemSheet.isSystemChooserIntent(intent) && !isFinishing && !isDestroyed
        if (systemChooser) foregroundSystemSheet.onChooserLaunching()
        try {
            super.startActivity(intent, options)
        } catch (failed: Throwable) {
            if (systemChooser) foregroundSystemSheet.release()
            throw failed
        }
    }

    override fun onResume() {
        super.onResume()
        foregroundSystemSheet.onActivityResumed()
    }

    override fun onPause() {
        foregroundSystemSheet.onActivityPaused()
        super.onPause()
    }

    final override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (isTopResumedActivity) foregroundSystemSheet.onActivityResumed()
        else foregroundSystemSheet.onActivityPaused()
        screenContext.setTopResumed(isTopResumedActivity, SystemClock.elapsedRealtimeNanos())
        if (!isTopResumedActivity) {
            ownerImeAtBlur = null
            retireScreenOffer()
        }
        onAppBarForegroundChanged(topResumed)
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        onAppBarForegroundChanged(topResumed)
    }

    override fun onStop() {
        foregroundSystemSheet.release()
        screenContext.setTopResumed(false)
        ownerImeAtBlur = null
        retireScreenOffer()
        onAppBarForegroundChanged(false)
        super.onStop()
    }

    override fun onDestroy() {
        foregroundSystemSheet.release()
        screenContext.setTopResumed(false)
        onAppBarForegroundChanged(false)
        super.onDestroy()
    }

    final override fun onGetDirectActions(cancellationSignal: CancellationSignal, callback: Consumer<List<DirectAction>>) {
        val caller = screenActionCaller(cancellationSignal)
        val state = if (caller == null) null else currentScreen()?.takeIf { it === rendered }
        val offer = if (caller == null || cancellationSignal.isCanceled) null else screenActions.offer(caller, state)
        val description = if (offer == null) null else state?.let(::screenDescription)
        callback.accept(offer?.targets?.map { target -> screenDirectAction(offer, target, description) }.orEmpty())
    }

    final override fun onPerformDirectAction(
        actionId: String,
        arguments: Bundle,
        cancellationSignal: CancellationSignal,
        resultListener: Consumer<Bundle>,
    ) {
        val delivered = AtomicBoolean(false)
        fun reply(status: String) {
            if (delivered.compareAndSet(false, true)) {
                resultListener.accept(Bundle().apply { putString("status", status) })
            }
        }
        val job = lifecycleScope.launch {
            val caller = screenActionCaller(cancellationSignal)
            val state = if (caller == null) null else currentScreen()?.takeIf { it === rendered }
            val input = if (state == null) null else readScreenInput(arguments)
            val status = resolveDirectActionStatus(
                canExecute = caller != null && state != null && input != null && !cancellationSignal.isCanceled,
                stillAuthorized = screenContext.authorizationForVisit { screenActionCaller(cancellationSignal) === caller },
                execute = { screenActions.perform(caller!!, state!!, actionId, input!!) },
            )
            reply(status)
        }
        cancellationSignal.setOnCancelListener {
            job.cancel()
            reply("unconfirmed")
        }
        job.invokeOnCompletion { cause ->
            if (cause != null) {
                reply(if (cause is CancellationException) "unconfirmed" else "refused")
            }
        }
    }

    private fun screenActionCaller(cancellationSignal: CancellationSignal): VoiceInteractor? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !topResumed ||
            isFinishing || isDestroyed || cancellationSignal.isCanceled || secureWindow()
        ) return null
        if (!AlphaIpcContract.isInteractiveAndUnlocked(this)) return null
        val caller = voiceInteractor ?: return null
        val callerPackage = if (caller.isDestroyed) null else runCatching { caller.packageName }.getOrNull()
        if (callerPackage != ALPHA_ASSISTANT_PACKAGE ||
            packageManager.checkSignatures(packageName, ALPHA_ASSISTANT_PACKAGE) != PackageManager.SIGNATURE_MATCH
        ) return null
        return caller
    }

    private fun screenDirectAction(offer: ScreenActions.Offer, target: ScreenActions.Target, description: Bundle?): DirectAction =
        DirectAction.Builder(target.id).setLocusId(LocusId(offer.layer)).setExtras(Bundle().apply {
            if (description != null) putAll(description)
            putString("protocol", "ai.alphacompute.screen.v1")
            putString("view", offer.view)
            putString("layer", offer.layer)
            putLong("revision", offer.revision)
            putString("role", target.role)
            putString("label", target.label)
        }).build()

    private fun readScreenInput(arguments: Bundle): ScreenInput? = try {
        when {
            arguments.isEmpty -> ScreenInput.Press
            arguments.size() == 1 -> arguments.getString("value")?.let { ScreenInput.Fill(it) }
            else -> null
        }
    } catch (_: BadParcelableException) {
        null
    }

    private companion object {
        const val ALPHA_ASSISTANT_PACKAGE = "ai.alphacompute.alphaphone"
    }
}

internal fun dockInsetPx(nav: Int, density: Float, aboveAppBar: Boolean): Int {
    fun dp(value: Int) = (value * density).roundToInt()
    val base = maxOf(nav, dp(AlphaIpcContract.DOCK_NAV_MIN_DP)) + dp(AlphaIpcContract.DOCK_SHADOW_BOTTOM_DP)
    val bar = dp(AlphaIpcContract.DOCK_BOTTOM_MARGIN_DP) + dp(AlphaIpcContract.DOCK_BAR_HEIGHT_DP) +
        2 * dp(AlphaIpcContract.DOCK_RING_DP)
    if (!aboveAppBar) return base + bar
    val stowed = dp(AlphaIpcContract.DOCK_APP_BAR_CLEARANCE_DP) + dp(AlphaIpcContract.DOCK_STOWED_TOUCH_HEIGHT_DP)
    return base + maxOf(stowed, bar) + dp(AlphaIpcContract.DOCK_SHADOW_TOP_DP)
}

internal fun rowViewportBottomPx(height: Int, nav: Int, keyboardBottom: Int, density: Float): Float =
    minOf(height - dockInsetPx(nav, density, aboveAppBar = false), keyboardBottom).toFloat()

internal suspend fun resolveDirectActionStatus(
    canExecute: Boolean,
    stillAuthorized: () -> Boolean,
    timeoutMs: Long = 3_000L,
    execute: suspend () -> Boolean?,
): String {
    if (!canExecute) return "refused"
    val applied = try {
        withTimeoutOrNull(timeoutMs) { execute() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        return "refused"
    }
    return when {
        applied == false -> "refused"
        applied == true && stillAuthorized() -> "applied"
        else -> "unconfirmed"
    }
}
