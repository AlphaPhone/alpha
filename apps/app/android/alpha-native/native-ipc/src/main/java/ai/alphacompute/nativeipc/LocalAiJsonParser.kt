package ai.alphacompute.nativeipc

import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure JSON parser and display formatter for Alpha Core's {@code AlphaLocalLlm} plugin envelopes
 * returned through {@code IAlphaPlatformBroker.corePluginCall} and {@code downloadProgress} events.
 */
object LocalAiJsonParser {
    const val ERROR_METERED_NETWORK = "METERED_NETWORK_REQUIRED"

    sealed class PluginEnvelope {
        data class Ok(val result: JSONObject) : PluginEnvelope()
        data class Failure(val code: String, val message: String) : PluginEnvelope()
    }

    data class DownloadProgressEvent(
        val modelId: String,
        val phase: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val percent: Int,
        val error: String?,
    )

    fun parseEnvelope(rawJson: String?): PluginEnvelope {
        if (rawJson.isNullOrBlank()) {
            return PluginEnvelope.Failure("EMPTY_REPLY", "Empty reply from Alpha Core.")
        }
        val root = runCatching { JSONObject(rawJson) }.getOrNull()
            ?: return PluginEnvelope.Failure("MALFORMED_JSON", "Invalid reply from Alpha Core.")
        if (!root.optBoolean("ok", false)) {
            val code = root.optString("error", "LOCAL_LLM_FAILED").ifBlank { "LOCAL_LLM_FAILED" }
            val message = root.optString("message", "").ifBlank {
                root.optString("error", "Local AI operation failed.")
            }
            return PluginEnvelope.Failure(code, message)
        }
        val result = root.optJSONObject("result")
            ?: return PluginEnvelope.Failure("MISSING_RESULT", "Alpha Core reply omitted status payload.")
        return PluginEnvelope.Ok(result)
    }

    fun parseStatusPayload(
        payload: JSONObject,
        previous: LocalAiState = LocalAiState(),
        statusMessage: String? = null,
    ): LocalAiState? {
        val rawMode = payload.optString("mode", "").trim()
        val parsedMode = LocalAiMode.fromId(rawMode) ?: return null
        val modelsArray = payload.optJSONArray("models") ?: return null
        val models = parseModels(modelsArray)
        val activeModelId = payload.optString("activeModelId", "").trim().takeIf { it.isNotEmpty() }
        val activeStatus = payload.optString("activeStatus", "idle").trim().ifEmpty { "idle" }
        val ramTier = payload.optString("ramTier", "").trim()
        val evictionReason = if (payload.isNull("lastEvictionReason")) {
            null
        } else {
            payload.optString("lastEvictionReason", "").trim().takeIf { it.isNotEmpty() }
        }
        val evictionAtMs = payload.optLong("lastEvictionAtMs", 0L).coerceAtLeast(0L)
        return previous.copy(
            brokerConnected = true,
            loaded = true,
            busy = false,
            busyModelId = null,
            mode = parsedMode,
            activeModelId = activeModelId,
            activeStatus = activeStatus,
            engineAvailable = payload.optBoolean("engineAvailable", false),
            metered = payload.optBoolean("metered", false),
            deviceRamMb = payload.optLong("deviceRamMb", 0L).coerceAtLeast(0L),
            availableRamMb = payload.optLong("availableRamMb", -1L),
            lowMemory = payload.optBoolean("lowMemory", false),
            constrainedRamDevice = payload.optBoolean("constrainedRamDevice", false),
            freeDiskMb = payload.optLong("freeDiskMb", 0L).coerceAtLeast(0L),
            ramTier = ramTier,
            lastEvictionReason = evictionReason,
            lastEvictionAtMs = evictionAtMs,
            models = models,
            statusMessage = statusMessage,
            errorMessage = null,
        )
    }

    fun parseDownloadProgress(rawJson: String?): DownloadProgressEvent? {
        if (rawJson.isNullOrBlank()) return null
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val modelId = obj.optString("modelId", "").trim()
        val phase = obj.optString("phase", "").trim()
        if (modelId.isEmpty() || phase.isEmpty()) return null
        val downloaded = obj.optLong("downloadedBytes", 0L).coerceAtLeast(0L)
        val total = obj.optLong("totalBytes", 0L).coerceAtLeast(0L)
        val percent = obj.optInt("percent", 0).coerceIn(0, 100)
        val error = if (obj.isNull("error")) {
            null
        } else {
            obj.optString("error", "").trim().takeIf { it.isNotEmpty() }
        }
        return DownloadProgressEvent(
            modelId = modelId,
            phase = phase,
            downloadedBytes = downloaded,
            totalBytes = total,
            percent = percent,
            error = error,
        )
    }

    fun applyDownloadProgress(state: LocalAiState, event: DownloadProgressEvent): LocalAiState {
        if (!state.loaded || state.models.isEmpty()) return state
        var matched = false
        val updatedModels = state.models.map { item ->
            if (item.id != event.modelId) {
                item
            } else {
                matched = true
                val installed = event.phase == "installed" || item.installed
                val resolvedPhase = when {
                    event.phase == "cancelled" && event.downloadedBytes > 0L -> "partial"
                    event.phase == "cancelled" -> "absent"
                    else -> event.phase
                }
                item.copy(
                    installPhase = resolvedPhase,
                    installed = installed,
                    downloadedBytes = if (installed && item.sizeBytes > 0L) item.sizeBytes else event.downloadedBytes,
                    percent = if (installed) 100 else event.percent,
                    lastError = event.error,
                )
            }
        }
        if (!matched) return state
        val nextError = if (event.phase == "failed" && !event.error.isNullOrBlank()) {
            "Download failed for ${event.modelId}: ${event.error}"
        } else {
            state.errorMessage
        }
        val nextStatus = when (event.phase) {
            "installed" -> "Model verified and installed."
            "cancelled" -> if (event.downloadedBytes > 0L) "Download paused. Partial file kept for resume." else "Download cancelled."
            else -> state.statusMessage
        }
        return state.copy(
            models = updatedModels,
            statusMessage = nextStatus,
            errorMessage = nextError,
        )
    }

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        val gib = 1024.0 * 1024.0 * 1024.0
        val mib = 1024.0 * 1024.0
        val kib = 1024.0
        return when {
            safe >= gib -> String.format(Locale.US, "%.2f GB", safe / gib)
            safe >= mib -> String.format(Locale.US, "%.0f MB", safe / mib)
            safe >= kib -> String.format(Locale.US, "%.0f KB", safe / kib)
            else -> "$safe B"
        }
    }

    fun formatMegabytes(mb: Long): String {
        val safe = mb.coerceAtLeast(0L)
        return if (safe >= 1024L) {
            String.format(Locale.US, "%.1f GB", safe / 1024.0)
        } else {
            "$safe MB"
        }
    }

    private fun parseModels(array: JSONArray): List<LocalAiModelItem> {
        val result = ArrayList<LocalAiModelItem>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id", "").trim()
            if (id.isEmpty()) continue
            val fitObj = obj.optJSONObject("fit")
            val fit = if (fitObj != null) {
                LocalAiModelFit(
                    fits = fitObj.optBoolean("fits", false),
                    fitsRam = fitObj.optBoolean("fitsRam", false),
                    fitsDisk = fitObj.optBoolean("fitsDisk", false),
                    ramTier = fitObj.optString("ramTier", "").trim(),
                    reason = fitObj.optString("reason", "").trim(),
                    recommendedContextTokens = fitObj.optInt("recommendedContextTokens", 0).coerceAtLeast(0),
                )
            } else {
                LocalAiModelFit()
            }
            val optionalList = mutableListOf<String>()
            val optArr = obj.optJSONArray("installedOptionalArtifacts")
            if (optArr != null) {
                for (j in 0 until optArr.length()) {
                    val label = optArr.optString(j, "").trim()
                    if (label.isNotEmpty()) optionalList.add(label)
                }
            }
            val lastError = if (obj.isNull("lastError")) {
                null
            } else {
                obj.optString("lastError", "").trim().takeIf { it.isNotEmpty() }
            }
            result.add(
                LocalAiModelItem(
                    id = id,
                    displayName = obj.optString("displayName", id).trim().ifEmpty { id },
                    family = obj.optString("family", "").trim(),
                    role = obj.optString("role", "chat").trim().ifEmpty { "chat" },
                    sizeBytes = obj.optLong("sizeBytes", 0L).coerceAtLeast(0L),
                    minRamMb = obj.optLong("minRamMb", 0L).coerceAtLeast(0L),
                    contextLength = obj.optInt("contextLength", 0).coerceAtLeast(0),
                    recommended = obj.optBoolean("recommended", false),
                    description = obj.optString("description", "").trim(),
                    installPhase = obj.optString("installPhase", "absent").trim().ifEmpty { "absent" },
                    installed = obj.optBoolean("installed", false),
                    active = obj.optBoolean("active", false),
                    downloadedBytes = obj.optLong("downloadedBytes", 0L).coerceAtLeast(0L),
                    percent = obj.optInt("percent", 0).coerceIn(0, 100),
                    installedOptionalArtifacts = optionalList,
                    lastError = lastError,
                    fit = fit,
                ),
            )
        }
        return result
    }
}
