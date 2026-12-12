package ai.alphacompute.nativeapp.browser

import ai.alphacompute.ipc.AlphaCameraCaptureHandoff
import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaBrowserDraftSource
import ai.alphacompute.ipc.IAlphaPlatformBroker
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.RemoteException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

fun interface BrowserAskAlphaDispatcher {
    suspend fun begin(owner: ResidentSession): BrowserDraftTicket?
}

fun interface BrowserDraftTicket {
    suspend fun add(currentPrompt: () -> String?): Boolean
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

    override suspend fun begin(owner: ResidentSession): BrowserDraftTicket? {
        connect()
        val binding = connection ?: return null
        val binder = withTimeoutOrNull(1_500L) { binding.ready.await() }
        if (binder == null || !binder.isBinderAlive) {
            if (connection === binding) disconnect()
            return null
        }
        fun current() = connection === binding && binder.isBinderAlive && AlphaCrossAppIntents.isUnlocked(appContext)
        val broker = IAlphaPlatformBroker.Stub.asInterface(binder) ?: return null
        val ticket = withContext(Dispatchers.IO) {
            try {
                if (current()) broker.beginBrowserDraft(owner.ownerScope, owner.epoch) else null
            } catch (_: RemoteException) {
                null
            } catch (_: RuntimeException) {
                null
            }
        }?.takeIf { it.length == 36 } ?: return null
        return BrowserDraftTicket { prompt ->
            withContext(Dispatchers.IO) {
                try {
                    current() && broker.commitBrowserDraft(ticket, object : IAlphaBrowserDraftSource.Stub() {
                        override fun takeDraft(claim: String?): String? {
                            if (claim != ticket || !current() || !AlphaCameraCaptureHandoff.signedOnlyPackage(
                                    appContext, Binder.getCallingUid(), AlphaIpcContract.CORE_PACKAGE,
                                )
                            ) return null
                            return prompt()
                        }
                    })
                } catch (_: RemoteException) {
                    false
                } catch (_: RuntimeException) {
                    false
                }
            }
        }
    }
}
