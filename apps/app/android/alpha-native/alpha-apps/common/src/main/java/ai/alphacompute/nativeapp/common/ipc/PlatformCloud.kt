package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.IAlphaCloudCallback
import ai.alphacompute.ipc.IAlphaPlatformBroker
import ai.alphacompute.ipc.PfdStreams
import android.os.IBinder
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Request over an existing authenticated binding. The caller owns its lifecycle and session checks. */
suspend fun BrokerRequestFrame.requestPlatformCloud(
    binder: IBinder,
    queryJson: String,
    timeoutMs: Long,
    maxBytes: Int,
    isCurrent: () -> Boolean,
): BrokerResponseFrame? = requestPlatformCloud(binder, queryJson, timeoutMs, maxBytes, null, isCurrent)

suspend fun BrokerRequestFrame.requestPlatformCloud(
    binder: IBinder,
    queryJson: String,
    timeoutMs: Long,
    maxBytes: Int,
    residentSession: ResidentSession?,
    isCurrent: () -> Boolean,
): BrokerResponseFrame? = exchangeCloudFrame(timeoutMs, maxBytes, { binder.isBinderAlive && isCurrent() }) { payload, callback ->
    IAlphaPlatformBroker.Stub.asInterface(binder).cloudRequest(
        callId, method, path, queryJson, headersJson,
        payload.inlineBody(), payload.bodyFd(),
        residentSession?.let { "resident:${it.epoch}:${it.ownerScope}" }, null, callback,
    )
}

internal suspend fun BrokerRequestFrame.exchangeCloudFrame(
    timeoutMs: Long,
    maxBytes: Int,
    isCurrent: () -> Boolean,
    dispatch: (PfdStreams.Payload, IAlphaCloudCallback) -> Unit,
): BrokerResponseFrame? {
    if (maxBytes !in 1..AlphaBinderContract.MAX_PFD_BODY_BYTES || !isCurrent()) return null
    val result = CompletableDeferred<BrokerResponseFrame?>()
    return try {
        withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.IO) {
                val callback = object : IAlphaCloudCallback.Stub() {
                    override fun onResponse(
                        callId: String?, status: Int, headersJson: String?, inlineBody: ByteArray?, bodyFd: ParcelFileDescriptor?,
                    ) {
                        if (!result.isActive || !isCurrent()) {
                            PfdStreams.closeQuietly(bodyFd)
                            result.complete(null)
                            return
                        }
                        if (bodyFd != null) result.invokeOnCompletion { PfdStreams.closeQuietly(bodyFd) }
                        result.complete(decodeResponse(callId, status, inlineBody, bodyFd, maxBytes))
                    }

                    override fun onError(callId: String?, failureCode: String?, message: String?) {
                        val error = if (isCurrent() && callId == this@exchangeCloudFrame.callId) {
                            BrokerResponseFrame(callId, 0, "", failureCode.orEmpty(), message.orEmpty())
                        } else null
                        result.complete(error)
                    }
                }
                PfdStreams.pack(bodyJson?.toByteArray(), maxBytes).use { payload ->
                    ensureActive()
                    if (!isCurrent()) return@withContext null
                    dispatch(payload, callback)
                }
                result.await()
            }
        }?.takeIf { isCurrent() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    } finally {
        result.cancel()
    }
}
