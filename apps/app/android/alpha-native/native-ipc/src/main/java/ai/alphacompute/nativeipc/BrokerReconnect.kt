package ai.alphacompute.nativeipc

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class BrokerReconnect(private val scope: CoroutineScope) {
    private var pending: Job? = null

    fun disconnected(rebind: () -> Unit) {
        if (pending?.isActive == true) return
        pending = scope.launch {
            for (wait in listOf(1_000L, 5_000L, 10_000L)) {
                delay(wait)
                rebind()
            }
        }
    }

    fun cancel() {
        pending?.cancel()
        pending = null
    }
}
