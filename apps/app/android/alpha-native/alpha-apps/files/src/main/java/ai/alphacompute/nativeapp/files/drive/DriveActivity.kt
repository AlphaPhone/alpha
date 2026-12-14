package ai.alphacompute.nativeapp.files.drive

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.requestPlatformCloud
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

private const val SETTINGS = "ai.alphacompute.os.settings"
private const val PLATFORM = "ai.alphacompute.ipc.ACTION_PLATFORM_BROKER"
private val noncePattern = Regex("[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}")

internal val driveContext = ForegroundContextSnapshot(
    view = "Drive", route = "/", screen = "protected", sensitive = true,
)

internal fun validDriveOpen(uri: String, payload: String?, nonce: String?): Boolean =
    uri == "alpha://drive/" && payload == """{"view":"Drive"}""" && nonce != null && noncePattern.matches(nonce)

// spec/app/drive/index.md, "Story: Browse my Google Drive"
internal class DriveContextLease(private val publish: (Long) -> Unit, private val clear: (Boolean) -> Unit) {
    private var topSinceNanos: Long? = null
    private var current: (() -> Boolean)? = null

    fun setTopResumed(active: Boolean, since: Long = 0L) {
        if ((topSinceNanos != null) == active) return
        topSinceNanos = if (active) since else null
        renew()
    }

    fun bind(check: (() -> Boolean)?) {
        current = check
        renew()
    }

    fun renew() {
        val visit = topSinceNanos
        clear(visit == null)
        if (visit != null && current?.invoke() == true) publish(visit)
    }
}

class DriveActivity : ComponentActivity() {
    private val probe by lazy { AndroidBinderBrokerProbe(applicationContext) }
    private val publisher by lazy { AlphaContextPublisher.create(applicationContext, driveContext.view) }
    private val lease = DriveContextLease({ publisher.publish(driveContext, it) }, { publisher.clear(release = it) })
    private var renewal: Job? = null
    private val platform = MutableStateFlow<IBinder?>(null)
    private var connection: ServiceConnection? = null
    private var screen: AutoCloseable? = null
    private var collector: Job? = null
    private var pending: Intent? = null
    private var deadline: Job? = null
    private var store by mutableStateOf<DriveStore?>(null)
    private var connecting by mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableAlphaEdgeToEdge()
        if (savedInstanceState == null) receive(intent)
        setIntent(Intent(this, DriveActivity::class.java))
        setContent {
            val theme = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = theme) {
                val required by probe.signInRequired.collectAsStateWithLifecycle()
                val binder by platform.collectAsStateWithLifecycle()
                val signIn = required && probe.isConnected && binder?.isBinderAlive == true &&
                    AlphaCrossAppIntents.isUnlocked(this@DriveActivity)
                key(store) { DriveScreen(store, connecting, ::reconnect, ::openSettings, signIn) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
        if (store != null) acknowledge(probe.ownerSession.value)
    }

    private fun receive(source: Intent) {
        if (source.action != AlphaAgentOpenContract.ACTION_AGENT_OPEN || source.data != null ||
            source.clipData != null || source.selector != null
        ) return
        val key = AlphaAgentOpenContract.EXTRA_INTERNAL_HANDOFF
        val token = runCatching { source.getStringExtra(key) }.getOrNull() ?: return
        if (!noncePattern.matches(token)) return
        rejectPending()
        pending = Intent(AlphaAgentOpenContract.ACTION_AGENT_OPEN).putExtra(key, token)
    }

    private fun rejectPending() {
        AlphaNativeAgentOpenActivity.consumeHandoff(pending)?.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
        pending = null
    }

    private fun acknowledge(session: ResidentSession?) {
        val target = pending ?: return
        pending = null
        val request = AlphaNativeAgentOpenActivity.consumeHandoff(target, session) ?: return
        if (!validDriveOpen(request.uri, request.payload, request.nonce)) {
            request.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return
        }
        if (session !== probe.ownerSession.value || platform.value?.isBinderAlive != true ||
            store?.active() != true || !AlphaCrossAppIntents.isUnlocked(this)
        ) {
            request.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return
        }
        request.reply(true, """{"view":"Drive"}""")
    }

    override fun onResume() {
        super.onResume()
        publisher.connect()
        screen = AlphaCrossAppIntents.onScreenOff(applicationContext) { disconnect() }
        connect()
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        lease.setTopResumed(isTopResumedActivity, SystemClock.elapsedRealtimeNanos())
    }

    override fun onPause() {
        lease.setTopResumed(false)
        screen?.close()
        screen = null
        disconnect()
        publisher.disconnect()
        super.onPause()
    }

    override fun onDestroy() {
        publisher.close()
        rejectPending()
        super.onDestroy()
    }

    private fun clearContext() {
        renewal?.cancel()
        lease.bind(null)
    }

    private fun reconnect() {
        disconnect()
        connect()
    }

    private fun connect() {
        if (screen == null || !AlphaCrossAppIntents.isUnlocked(this) ||
            !runCatching { probe.tryBind({}, {}) }.getOrDefault(false)
        ) {
            disconnect()
            return
        }
        val channel = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                if (connection === this && name.packageName == AlphaBinderContract.CORE_PACKAGE) platform.value = service
            }

            override fun onServiceDisconnected(name: ComponentName) {
                if (connection === this) platform.value = null
            }

            override fun onBindingDied(name: ComponentName) {
                if (connection === this) disconnect()
            }

            override fun onNullBinding(name: ComponentName) {
                if (connection === this) disconnect()
            }
        }
        val request = Intent(PLATFORM).setPackage(AlphaBinderContract.CORE_PACKAGE)
        if (!runCatching { bindService(request, channel, Context.BIND_AUTO_CREATE) }.getOrDefault(false)) {
            disconnect()
            return
        }
        connection = channel
        connecting = true
        deadline = lifecycleScope.launch {
            delay(5_000)
            connecting = false
            rejectPending()
        }
        val sessions = probe.ownerSession
        collector = lifecycleScope.launch {
            combine(sessions, platform) { session, binder -> session to binder }.collect { (session, binder) ->
                clearContext()
                store?.close()
                store = null
                if (session == null || binder == null) return@collect
                val current = {
                    sessions.value === session && platform.value === binder && binder.isBinderAlive &&
                        AlphaCrossAppIntents.isUnlocked(applicationContext)
                }
                if (!current()) return@collect
                val api = DriveApi { frame, query, limit ->
                    frame.requestPlatformCloud(binder, query, 15_000L, limit, residentSession = session, isCurrent = current)
                }
                deadline?.cancel()
                connecting = false
                store = DriveStore(lifecycleScope, api, current).also { it.connect() }
                lease.bind(current)
                renewal = lifecycleScope.launch {
                    while (current()) {
                        delay(driveContext.leaseMs * 3 / 4)
                        lease.renew()
                    }
                }
                acknowledge(session)
            }
        }
    }

    private fun disconnect() {
        clearContext()
        collector?.cancel()
        deadline?.cancel()
        store?.close()
        store = null
        platform.value = null
        connection?.let { runCatching { unbindService(it) } }
        connection = null
        probe.unbind()
        connecting = false
        rejectPending()
    }

    private fun openSettings() {
        if (screen == null || !AlphaCrossAppIntents.isUnlocked(this)) return
        val launched = runCatching {
            check(packageManager.checkSignatures(packageName, SETTINGS) == PackageManager.SIGNATURE_MATCH)
            startActivity(Intent("$SETTINGS.OPEN").setPackage(SETTINGS)
                .putExtra("$SETTINGS.EXTRA_ROUTE", "account")
                .putExtra("$SETTINGS.FOCUS_GOOGLE_DRIVE", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        if (launched.isFailure) Toast.makeText(this, "Account settings unavailable", Toast.LENGTH_SHORT).show()
    }
}
