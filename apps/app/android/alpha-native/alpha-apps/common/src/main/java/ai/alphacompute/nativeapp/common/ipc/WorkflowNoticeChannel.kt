// spec/app/workflows/approvals.md, "A tap reads the approval it names again from the agent, whatever the phone believed"
package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaPlatformBroker
import ai.alphacompute.ipc.IAlphaWorkflowNoticeVisit
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Looper
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

fun Intent.isWorkflowTap(): Boolean = action == AlphaIpcContract.WORKFLOW_NOTICE_OPEN &&
    flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0 &&
    dataString?.startsWith(AlphaIpcContract.WORKFLOW_NOTICE_PREFIX) == true

class WorkflowNoticeChannel private constructor(
    private val broker: IAlphaPlatformBroker,
    private val epoch: Long,
    private val foreground: () -> Boolean,
) {
    suspend fun request(method: String, input: JSONObject, valid: () -> Boolean = { true }): JSONObject? {
        val scope = currentCoroutineContext()
        fun active() = scope.isActive && foreground() && valid()
        if (!active()) return null
        val main = android.os.Handler(Looper.getMainLooper())
        val visit = object : IAlphaWorkflowNoticeVisit.Stub() {
            override fun current(): Boolean {
                if (Looper.myLooper() == main.looper) return active()
                val task = FutureTask<Boolean> { active() }
                if (!main.post(task)) return false
                return try { task.get(1, TimeUnit.SECONDS) } catch (_: Exception) { false }
                finally { main.removeCallbacks(task) }
            }
        }
        return try {
            val response = withContext(Dispatchers.IO) {
                JSONObject(broker.workflowNoticeCall(method, input.toString(), epoch, visit))
            }
            response.optJSONObject("result")?.takeIf { response.optBoolean("ok") && active() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        suspend fun visit(
            context: Context,
            session: ResidentSession,
            foreground: () -> Boolean,
            block: suspend (WorkflowNoticeChannel) -> Unit,
        ): Boolean {
            if (!foreground() || !AlphaIpcContract.hasSameSignatureAsCore(context)) return false
            val app = context.applicationContext
            val connected = CompletableDeferred<IBinder?>()
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    connected.complete(service.takeIf { name.packageName == AlphaIpcContract.CORE_PACKAGE })
                }
                override fun onServiceDisconnected(name: ComponentName) { connected.complete(null) }
                override fun onBindingDied(name: ComponentName) { connected.complete(null) }
                override fun onNullBinding(name: ComponentName) { connected.complete(null) }
            }
            val intent = Intent(AlphaIpcContract.ACTION_PLATFORM_BROKER).setPackage(AlphaIpcContract.CORE_PACKAGE)
            val bound = runCatching { app.bindService(intent, connection, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
            try {
                if (!bound) return false
                val service = withTimeoutOrNull(5_000L) { connected.await() } ?: return false
                if (!service.isBinderAlive || !foreground()) return false
                block(WorkflowNoticeChannel(IAlphaPlatformBroker.Stub.asInterface(service), session.epoch, foreground))
                return true
            } finally {
                runCatching { app.unbindService(connection) }
            }
        }
    }
}
