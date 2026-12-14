package ai.alphacompute.nativeapp.common.ipc

import org.json.JSONObject

/** Restricts requests on an existing binding to one verified session, without retries across rebinds. */
fun BinderBrokerProbe.forSession(session: ResidentSession): BinderBrokerProbe {
    val source = this
    return object : BinderBrokerProbe by source {
        override val isConnected: Boolean
            get() = source.isConnected && source.ownerSession.value === session

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? {
            if (!isConnected) return null
            val headers = runCatching { JSONObject(frame.headersJson) }.getOrNull() ?: return null
            val scoped = frame.copy(
                headersJson = headers
                    .put("X-Alpha-Owner-Scope", session.ownerScope)
                    .put("X-Alpha-Owner-Epoch", session.epoch.toString())
                    .toString(),
            )
            val response = when (source) {
                is AndroidBinderBrokerProbe -> source.requestInSession(session, scoped, timeoutMs)
                else -> source.request(scoped, timeoutMs)
            }
            if (response == null || !isConnected || response.callId != frame.callId) {
                response?.reviewedRead?.complete(null)
                return null
            }
            return response
        }
    }
}
