package ai.alphacompute.nativeapp.common.screen

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.ForegroundSystemSheet
import ai.alphacompute.ipc.NativeSelection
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
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val SELECTION_VISIT = "selectionVisit"

private fun ForegroundContextSnapshot.selectionLayer(): String? {
    val selected = selectedObject ?: return null
    if (sensitive || !NativeSelection.accepts(
            view, screen, selected.kind, selected.id, selected.revision, selected.accountId,
            selected.sourceRevision, selected.occurrenceId,
        )
    ) return null
    return when (screen) {
        "editor" -> "notes-editor"
        "event_detail" -> "calendar-event-detail"
        "place-detail" -> "maps-place-detail"
        "directions" -> "maps-directions"
        else -> null
    }
}

// spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
internal class TopResumedContext(
    private val secureWindow: () -> Boolean = { false },
    private val retireOffers: () -> Unit = {},
) {
    enum class Exposure { OPEN, SECURE, COVERED }
    class Visit(val topSinceNanos: Long, val exposure: Exposure, val foreground: Any = Any())
    private val covers = mutableSetOf<Any>()
    private val exposure get() = when {
        covers.isNotEmpty() -> Exposure.COVERED
        secureWindow() -> Exposure.SECURE
        else -> Exposure.OPEN
    }
    var visit by mutableStateOf<Visit?>(null)
        private set
    val actionsAllowed get() = visit?.exposure == Exposure.OPEN && exposure == Exposure.OPEN
    private var published: AlphaContextPublisher? = null

    private class Selection(
        val snapshot: ForegroundContextSnapshot,
        val layer: String,
        val matches: () -> Boolean,
        var witness: String?,
    ) {
        fun registered(): ForegroundContextSnapshot {
            val id = witness ?: return snapshot
            return snapshot.copy(metadata = snapshot.metadata + (SELECTION_VISIT to id))
        }
    }

    private var selection: Selection? = null

    fun setTopResumed(top: Boolean, topSinceNanos: Long = 0L) {
        if (top == (visit != null)) return
        visit = if (top) Visit(topSinceNanos, exposure) else null
        if (!top) release()
    }

    fun withhold(): () -> Unit {
        val token = Any()
        covers.add(token)
        windowChanged()
        return { if (covers.remove(token)) windowChanged() }
    }

    fun windowChanged() {
        val from = visit ?: return
        val next = exposure
        if (next == from.exposure) return
        visit = Visit(from.topSinceNanos, next, from.foreground)
        selection = null
        if (next != Exposure.OPEN) published?.protectCurrentVisit(from.topSinceNanos)
        retireOffers()
    }

    fun authorizationForVisit(authorized: () -> Boolean): () -> Boolean {
        val origin = visit
        return { origin != null && origin === visit && actionsAllowed && authorized() }
    }

    fun publish(
        from: Visit,
        publisher: AlphaContextPublisher,
        snapshot: ForegroundContextSnapshot?,
        force: Boolean = false,
        selectionMatches: (() -> Boolean)? = null,
    ) {
        windowChanged()
        if (from !== visit || from.exposure == Exposure.COVERED ||
            (from.exposure == Exposure.SECURE && snapshot?.sensitive == false)
        ) return
        if (publisher !== published) release()
        if (snapshot == null) {
            published?.let(::clear)
            return
        }
        published = publisher
        val previous = selection
        selection = if (selectionMatches == null) null else snapshot.selectionLayer()?.let { layer ->
            val same = previous?.takeIf { it.snapshot == snapshot && it.matches() }
            val token = if (selectionMatches()) same?.witness ?: UUID.randomUUID().toString() else null
            Selection(snapshot, layer, selectionMatches, token)
        }
        if (previous?.witness != selection?.witness) retireOffers()
        publisher.publish(selection?.registered() ?: snapshot, from.topSinceNanos, force)
    }

    fun frameChanged() {
        val bound = selection ?: return
        val current = visit ?: return
        if (!bound.matches()) {
            if (bound.witness == null) return
            bound.witness = null
            published?.clear()
        } else if (bound.witness == null) {
            bound.witness = UUID.randomUUID().toString()
            published?.publish(bound.registered(), current.topSinceNanos)
        }
    }

    fun selectionVisit(offer: ScreenActions.Offer): String? = selection?.takeIf {
        it.snapshot.view == offer.view && it.layer == offer.layer && it.matches()
    }?.witness

    fun clear(publisher: AlphaContextPublisher) {
        if (published === publisher && selection != null) {
            selection = null
            retireOffers()
        }
        publisher.clear()
    }

    private fun release() {
        selection = null
        published?.clear(release = true)
        published = null
    }
}

// spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
@Composable
fun WithholdScreen() {
    val activity = LocalActivity.current as? ScreenActionActivity<*> ?: return
    DisposableEffect(activity) {
        onDispose(activity.withholdScreen())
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

    internal fun withholdScreen() = screenContext.withhold()

    protected fun actionVisitCurrent(current: () -> Boolean) = screenContext.authorizationForVisit(current)

    protected fun clearScreenContext(publisher: AlphaContextPublisher) = screenContext.clear(publisher)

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
        selectionMatches: ((State) -> Boolean)? = null,
        current: () -> Boolean = { true },
    ) {
        val visit = screenContext.visit ?: return
        LaunchedEffect(visit, publisher, resumed, snapshot, source) {
            screenContext.publish(
                visit, publisher, snapshot?.takeIf { resumed && current() }, force,
                selectionMatches?.let { matches -> { current() && rendered?.let(matches) == true } },
            )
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

    protected open val screenDock: ScreenDock = ScreenDock.WIDE

    protected fun rowViewportBottom(): Float {
        val root = window.decorView
        val bars = WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
        val nav = ViewCompat.getRootWindowInsets(root)?.getInsetsIgnoringVisibility(bars)?.bottom ?: 0
        return rowViewportBottomPx(root.height, nav, keyboardViewportBottom(), resources.displayMetrics.density, screenDock)
    }

    private fun retireScreenOffer() {
        val caller = screenActions.invalidate() ?: return
        if (!caller.isDestroyed) runCatching { caller.notifyDirectActionsChanged() }
    }

    protected fun screenRendered(state: State?) {
        if (rendered === state) return
        retireScreenOffer()
        rendered = state
        screenContext.frameChanged()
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
        val selectionVisit = offer?.let(screenContext::selectionVisit)
        callback.accept(offer?.targets?.map { target -> screenDirectAction(offer, target, description, selectionVisit) }.orEmpty())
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
                stillAuthorized = actionVisitCurrent { screenActionCaller(cancellationSignal) === caller },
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
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !screenContext.actionsAllowed ||
            isFinishing || isDestroyed || cancellationSignal.isCanceled
        ) return null
        if (!AlphaIpcContract.isInteractiveAndUnlocked(this)) return null
        val caller = voiceInteractor ?: return null
        val callerPackage = if (caller.isDestroyed) null else runCatching { caller.packageName }.getOrNull()
        if (callerPackage != ALPHA_ASSISTANT_PACKAGE ||
            packageManager.checkSignatures(packageName, ALPHA_ASSISTANT_PACKAGE) != PackageManager.SIGNATURE_MATCH
        ) return null
        return caller
    }

    private fun screenDirectAction(
        offer: ScreenActions.Offer,
        target: ScreenActions.Target,
        description: Bundle?,
        selectionVisit: String?,
    ): DirectAction =
        DirectAction.Builder(target.id).setLocusId(LocusId(offer.layer)).setExtras(Bundle().apply {
            if (description != null) putAll(description)
            if (selectionVisit != null) putString(SELECTION_VISIT, selectionVisit)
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

enum class ScreenDock { WIDE, STOWED_ABOVE_BAR, WIDE_ABOVE_BAR }

internal fun dockInsetPx(nav: Int, density: Float, dock: ScreenDock): Int {
    fun dp(value: Int) = (value * density).roundToInt()
    val base = maxOf(nav, dp(AlphaIpcContract.DOCK_NAV_MIN_DP)) + dp(AlphaIpcContract.DOCK_SHADOW_BOTTOM_DP)
    val wide = dp(AlphaIpcContract.DOCK_BAR_HEIGHT_DP) + 2 * dp(AlphaIpcContract.DOCK_RING_DP)
    val bar = dp(AlphaIpcContract.DOCK_BOTTOM_MARGIN_DP) + wide
    val raised = dp(AlphaIpcContract.DOCK_APP_BAR_CLEARANCE_DP)
    val shadow = dp(AlphaIpcContract.DOCK_SHADOW_TOP_DP)
    return base + when (dock) {
        ScreenDock.WIDE -> bar
        ScreenDock.STOWED_ABOVE_BAR -> maxOf(raised + dp(AlphaIpcContract.DOCK_STOWED_TOUCH_HEIGHT_DP), bar) + shadow
        ScreenDock.WIDE_ABOVE_BAR -> raised + wide + shadow
    }
}

internal fun rowViewportBottomPx(height: Int, nav: Int, keyboardBottom: Int, density: Float, dock: ScreenDock = ScreenDock.WIDE): Float =
    minOf(height - dockInsetPx(nav, density, dock), keyboardBottom).toFloat()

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
