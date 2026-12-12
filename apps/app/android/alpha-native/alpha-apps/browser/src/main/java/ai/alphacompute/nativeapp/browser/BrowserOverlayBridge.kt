package ai.alphacompute.nativeapp.browser

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaPlatformBroker
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

fun interface BrowserAskAlphaDispatcher {
    suspend fun openPageDraft(currentPrompt: () -> String?): Boolean
}

class AndroidBrowserOverlayBridge(context: Context) : BrowserAskAlphaDispatcher {
    private val appContext = context.applicationContext

    @Volatile
    private var connection: Binding? = null

    private inner class Binding : ServiceConnection {
        val ready = CompletableDeferred<IBinder?>()

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (connection !== this) return
            if (service != null && name?.packageName == AlphaBinderContract.CORE_PACKAGE) ready.complete(service)
            else disconnect()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            if (connection === this) disconnect()
        }

        override fun onBindingDied(name: ComponentName?) = onServiceDisconnected(name)
        override fun onNullBinding(name: ComponentName?) = onServiceDisconnected(name)
    }

    fun connect() {
        if (connection != null || !AlphaCrossAppIntents.hasTrustedCore(appContext)) return
        val binding = Binding()
        connection = binding
        val intent = Intent(AlphaIpcContract.ACTION_PLATFORM_BROKER).setPackage(AlphaBinderContract.CORE_PACKAGE)
        if (!runCatching { appContext.bindService(intent, binding, Context.BIND_AUTO_CREATE) }.getOrDefault(false)) {
            disconnect()
        }
    }

    fun disconnect() {
        val binding = connection ?: return
        connection = null
        binding.ready.complete(null)
        runCatching { appContext.unbindService(binding) }
    }

    override suspend fun openPageDraft(currentPrompt: () -> String?): Boolean {
        connect()
        val binding = connection ?: return false
        val binder = withTimeoutOrNull(1_500L) { binding.ready.await() } ?: return false
        return withContext(Dispatchers.IO) {
            try {
                if (connection !== binding || !binder.isBinderAlive || !AlphaCrossAppIntents.isUnlocked(appContext)) {
                    return@withContext false
                }
                val broker = IAlphaPlatformBroker.Stub.asInterface(binder) ?: return@withContext false
                val draft = currentPrompt() ?: return@withContext false
                broker.openAlphaOverlay("browser", draft, false)
            } catch (_: RemoteException) {
                false
            } catch (_: RuntimeException) {
                false
            }
        }
    }
}
