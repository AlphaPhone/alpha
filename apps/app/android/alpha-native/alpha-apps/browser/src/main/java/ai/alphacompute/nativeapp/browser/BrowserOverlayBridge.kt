package ai.alphacompute.nativeapp.browser

import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object BrowserPlatformBrokerContract {
    const val ACTION_PLATFORM_BROKER = "ai.alphacompute.ipc.ACTION_PLATFORM_BROKER"
    const val PLATFORM_BROKER_DESCRIPTOR = "ai.alphacompute.ipc.IAlphaPlatformBroker"
    const val TRANSACTION_OPEN_ALPHA_OVERLAY = IBinder.FIRST_CALL_TRANSACTION + 9
    const val CONNECT_AWAIT_TIMEOUT_MS = 1_500L
}

interface BrowserAskAlphaDispatcher {
    fun connect() = Unit
    fun disconnect() = Unit
    suspend fun openOverlay(entrySource: String, initialPrompt: String, startVoice: Boolean = false): Boolean
}

class AndroidBrowserOverlayBridge(
    private val context: Context,
) : BrowserAskAlphaDispatcher {
    private val appContext = context.applicationContext
    private val lock = Any()
    private var connection: ServiceConnection? = null
    private var bindSignal: CompletableDeferred<Boolean>? = null
    @Volatile
    private var remoteBinder: IBinder? = null
    @Volatile
    private var bound: Boolean = false

    private val isConnected: Boolean
        get() = bound && remoteBinder?.isBinderAlive == true

    override fun connect() {
        val signal: CompletableDeferred<Boolean>
        val conn: ServiceConnection
        val previous: ServiceConnection?
        synchronized(lock) {
            if (isConnected) return
            if (bound && bindSignal?.isActive == true) return
            signal = CompletableDeferred()
            bindSignal = signal
            conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    synchronized(lock) {
                        remoteBinder = service
                        bound = service != null
                        signal.complete(service != null)
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    synchronized(lock) {
                        remoteBinder = null
                        bound = false
                        signal.complete(false)
                    }
                }

                override fun onBindingDied(name: ComponentName?) {
                    synchronized(lock) {
                        remoteBinder = null
                        bound = false
                        signal.complete(false)
                    }
                }

                override fun onNullBinding(name: ComponentName?) {
                    synchronized(lock) {
                        remoteBinder = null
                        bound = false
                        signal.complete(false)
                    }
                }
            }
            previous = connection
            connection = conn
        }
        if (previous != null) {
            runCatching { appContext.unbindService(previous) }
        }
        val intent = Intent(BrowserPlatformBrokerContract.ACTION_PLATFORM_BROKER).apply {
            setPackage(AlphaBinderContract.CORE_PACKAGE)
        }
        val ok = runCatching {
            appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        synchronized(lock) {
            if (ok) {
                bound = true
            } else {
                bound = false
                if (connection === conn) {
                    connection = null
                }
                signal.complete(false)
                runCatching { appContext.unbindService(conn) }
            }
        }
    }

    override fun disconnect() {
        val connToUnbind: ServiceConnection?
        synchronized(lock) {
            connToUnbind = connection
            connection = null
            remoteBinder = null
            bound = false
            bindSignal?.complete(false)
            bindSignal = null
        }
        if (connToUnbind != null) {
            runCatching { appContext.unbindService(connToUnbind) }
        }
    }

    override suspend fun openOverlay(
        entrySource: String,
        initialPrompt: String,
        startVoice: Boolean,
    ): Boolean {
        val openedViaBroker = openViaPlatformBroker(entrySource, initialPrompt, startVoice)
        if (openedViaBroker) return true
        return AlphaCrossAppIntents.launchAskAlpha(
            context = appContext,
            initialPrompt = initialPrompt,
            startVoice = startVoice,
        )
    }

    private suspend fun openViaPlatformBroker(
        entrySource: String,
        initialPrompt: String,
        startVoice: Boolean,
    ): Boolean {
        if (!awaitConnected(BrowserPlatformBrokerContract.CONNECT_AWAIT_TIMEOUT_MS)) return false
        val binder = remoteBinder ?: return false
        if (!binder.isBinderAlive) return false
        return withContext(Dispatchers.IO) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(BrowserPlatformBrokerContract.PLATFORM_BROKER_DESCRIPTOR)
                data.writeString(entrySource)
                data.writeString(initialPrompt)
                data.writeInt(if (startVoice) 1 else 0)
                val ok = binder.transact(
                    BrowserPlatformBrokerContract.TRANSACTION_OPEN_ALPHA_OVERLAY,
                    data,
                    reply,
                    0,
                )
                if (!ok) return@withContext false
                reply.readException()
                reply.readInt() != 0
            } catch (_: RemoteException) {
                false
            } catch (_: SecurityException) {
                false
            } catch (_: RuntimeException) {
                false
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }

    private suspend fun awaitConnected(timeoutMs: Long): Boolean {
        if (isConnected) return true
        if (!bound) {
            connect()
        }
        if (isConnected) return true
        val signal = synchronized(lock) { bindSignal } ?: return isConnected
        val connected = withTimeoutOrNull(timeoutMs.coerceAtLeast(0L)) { signal.await() } == true
        return connected && isConnected
    }
}
