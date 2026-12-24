package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import org.json.JSONObject

object WalletApiPaths {
    const val WALLET = "/api/wallet"
    const val SWITCH = "/api/wallet/switch"
    const val HOLDINGS = "/api/wallet/holdings"
    const val REQUESTS = "/api/wallet/requests"
    const val ACTIVITY = "/api/wallet/activity"
    const val APPROVALS_PENDING = "/api/approvals?state=pending&limit=50"

    fun reviewRequest(id: Long): String = "/api/wallet/requests/$id/review"
    fun decideRequest(id: Long): String = "/api/wallet/requests/$id/decide"
    fun resolveApproval(id: String): String {
        val encoded = URLEncoder.encode(id, StandardCharsets.UTF_8.name()).replace("+", "%20")
        return "/api/approvals/$encoded/resolve"
    }
}

enum class WalletCustody {
    UNLINKED,
    NONE,
    READY,
    OFF,
    UNAVAILABLE,
}

enum class TransferFate(val label: String) {
    NOT_SENT("Not sent"),
    PENDING("Pending"),
    CONFIRMED("Confirmed"),
    FAILED("Failed"),
    ;

    companion object {
        fun fromWire(raw: String?): TransferFate = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "confirmed" -> CONFIRMED
            "pending" -> PENDING
            "failed" -> FAILED
            else -> NOT_SENT
        }
    }
}

data class WalletAccount(
    val family: WalletFamily,
    val address: String,
    val network: String,
    val nativeSymbol: String,
    val nativeDecimals: Int,
    val connected: Boolean,
    val canSend: Boolean,
    val chainId: String = "",
)

data class WalletHolding(
    val family: WalletFamily,
    val asset: String,
    val symbol: String,
    val decimals: Int,
    val atomicUnits: String,
    val chainId: String = "",
) {
    val formattedAmount: String
        get() = WalletUnits.formatAtomicUnits(atomicUnits, decimals)
}

data class WalletPendingRequest(
    val id: Long,
    val family: WalletFamily,
    val asset: String,
    val symbol: String,
    val recipient: String,
    val amount: String,
    val isAgentAsked: Boolean,
    val account: String? = null,
)

data class WalletReviewTerms(
    val requestId: Long,
    val family: WalletFamily,
    val network: String,
    val account: String,
    val recipient: String,
    val symbol: String,
    val decimals: Int,
    val atomicUnits: String,
    val maximumFee: String,
    val feeSymbol: String,
    val feeDecimals: Int,
    val intentId: String,
    val commitment: String,
    val expiresAtMs: Long,
    val chainId: String,
    val asset: String,
) {
    val formattedAmount: String
        get() = WalletUnits.formatAtomicUnits(atomicUnits, decimals, decimals)

    val formattedMaxFee: String
        get() = WalletUnits.formatAtomicUnits(maximumFee, feeDecimals, feeDecimals)
}

data class WalletOperation(
    val intentId: String,
    val family: WalletFamily,
    val symbol: String,
    val decimals: Int,
    val atomicUnits: String,
    val recipient: String,
    val reservedAtMs: Long,
    val fate: TransferFate,
    val operationRef: String = "",
) {
    val formattedAmount: String
        get() = WalletUnits.formatAtomicUnits(atomicUnits, decimals)
}

data class AgentApprovalItem(
    val id: String,
    val action: String,
    val revision: String,
    val summary: String,
    val expiresAtIso: String,
)

data class WalletStatusPayload(
    val custody: WalletCustody,
    val canHold: Boolean,
    val accounts: List<WalletAccount>,
)

data class WalletHoldingsPayload(
    val holdings: List<WalletHolding>,
    val unreadFamilies: List<WalletFamily>,
)

sealed interface WalletApiResult<out T> {
    data class Ok<T>(val data: T) : WalletApiResult<T>
    data class Refused(val message: String, val status: Int) : WalletApiResult<Nothing>
    data class Unavailable(val message: String) : WalletApiResult<Nothing>
}

interface WalletApiClient {
    val isAgentLinked: Boolean
    suspend fun getStatus(): WalletApiResult<WalletStatusPayload>
    suspend fun createWallet(): WalletApiResult<WalletStatusPayload>
    suspend fun switchWallet(on: Boolean): WalletApiResult<WalletStatusPayload>
    suspend fun getHoldings(): WalletApiResult<WalletHoldingsPayload>
    suspend fun getPendingRequests(): WalletApiResult<List<WalletPendingRequest>>
    suspend fun getActivity(): WalletApiResult<List<WalletOperation>>
    suspend fun submitSendRequest(
        family: WalletFamily,
        asset: String,
        recipient: String,
        amount: String,
    ): WalletApiResult<WalletPendingRequest>
    suspend fun openReview(requestId: Long): WalletApiResult<WalletReviewTerms>
    suspend fun decideTransfer(
        requestId: Long,
        approve: Boolean,
        intentId: String? = null,
        commitment: String? = null,
    ): WalletApiResult<String>
    suspend fun getPendingAgentApprovals(): WalletApiResult<List<AgentApprovalItem>>
    suspend fun resolveAgentApproval(
        approvalId: String,
        revision: String,
        approve: Boolean,
    ): WalletApiResult<String>
}

/** How long an answer may take where the agent first calls the chain, several times over and up to 20 seconds each. */
private const val CHAIN_REQUEST_TIMEOUT_MS = 90_000L

class BinderWalletApiClient(
    private val probe: BinderBrokerProbe,
) : WalletApiClient {

    override val isAgentLinked: Boolean
        get() = probe.isConnected

    override suspend fun getStatus(): WalletApiResult<WalletStatusPayload> {
        val resp = send("GET", WalletApiPaths.WALLET) ?: return unlinked()
        return parseResult(resp) { WalletJsonCodec.parseStatus(it) }
    }

    override suspend fun createWallet(): WalletApiResult<WalletStatusPayload> {
        val resp = send("POST", WalletApiPaths.WALLET, "{}") ?: return unlinked()
        return parseResult(resp) { WalletJsonCodec.parseStatus(it) }
    }

    override suspend fun switchWallet(on: Boolean): WalletApiResult<WalletStatusPayload> {
        val resp = send("POST", WalletApiPaths.SWITCH, """{"on":$on}""") ?: return unlinked()
        return parseResult(resp) { WalletJsonCodec.parseStatus(it) }
    }

    override suspend fun getHoldings(): WalletApiResult<WalletHoldingsPayload> {
        val resp = send("GET", WalletApiPaths.HOLDINGS) ?: return unlinked()
        return parseResult(resp) { WalletJsonCodec.parseHoldings(it) }
    }

    override suspend fun getPendingRequests(): WalletApiResult<List<WalletPendingRequest>> {
        val resp = send("GET", WalletApiPaths.REQUESTS) ?: return unlinked()
        return parseResult(resp) { WalletJsonCodec.parsePendingRequests(it) }
    }

    override suspend fun getActivity(): WalletApiResult<List<WalletOperation>> {
        val resp = send("GET", WalletApiPaths.ACTIVITY) ?: return unlinked()
        return parseResult(resp) { WalletJsonCodec.parseActivity(it) }
    }

    override suspend fun submitSendRequest(
        family: WalletFamily,
        asset: String,
        recipient: String,
        amount: String,
    ): WalletApiResult<WalletPendingRequest> {
        val body = WalletJsonCodec.buildAskBody(family, asset, recipient, amount)
        val resp = send("POST", WalletApiPaths.REQUESTS, body, CHAIN_REQUEST_TIMEOUT_MS) ?: return unlinked()
        return parseResult(resp) { WalletJsonCodec.parseSingleRequest(it) }
    }

    override suspend fun openReview(requestId: Long): WalletApiResult<WalletReviewTerms> {
        val resp = send("POST", WalletApiPaths.reviewRequest(requestId), "{}", CHAIN_REQUEST_TIMEOUT_MS) ?: return unlinked()
        return parseResult(resp) { WalletJsonCodec.parseReviewTerms(it) }
    }

    override suspend fun decideTransfer(
        requestId: Long,
        approve: Boolean,
        intentId: String?,
        commitment: String?,
    ): WalletApiResult<String> {
        val body = if (approve) {
            """{"decision":"approve","intentId":"${BinderJsonCodec.escape(intentId.orEmpty())}","commitment":"${BinderJsonCodec.escape(commitment.orEmpty())}"}"""
        } else {
            """{"decision":"decline"}"""
        }
        val resp = send("POST", WalletApiPaths.decideRequest(requestId), body, CHAIN_REQUEST_TIMEOUT_MS) ?: return unlinked()
        return parseResult(resp) { json ->
            val reply = runCatching { JSONObject(json) }.getOrNull() ?: return@parseResult null
            val status = reply.opt("status") as? String
            val reference = reply.opt("operationRef") as? String
            status?.takeIf {
                if (approve) it in setOf("submitted", "unresolved") && !reference.isNullOrBlank()
                else it == "declined"
            }
        }
    }

    override suspend fun getPendingAgentApprovals(): WalletApiResult<List<AgentApprovalItem>> {
        val resp = send("GET", WalletApiPaths.APPROVALS_PENDING) ?: return unlinked()
        return parseResult(resp) { WalletJsonCodec.parseApprovals(it) }
    }

    override suspend fun resolveAgentApproval(
        approvalId: String,
        revision: String,
        approve: Boolean,
    ): WalletApiResult<String> {
        val decision = if (approve) "approve" else "reject"
        val body = WalletJsonCodec.buildAgentApprovalResolveBody(revision, approve)
        val resp = send("POST", WalletApiPaths.resolveApproval(approvalId), body, CHAIN_REQUEST_TIMEOUT_MS) ?: return unlinked()
        return parseResult(resp) { json ->
            val reply = runCatching { JSONObject(json) }.getOrNull() ?: return@parseResult null
            val expected = if (approve) "succeeded" else "rejected"
            expected.takeIf {
                reply.opt("decision") == decision && reply.opt("kind") == expected &&
                    (!reply.has("requestId") || reply.opt("requestId") == approvalId)
            }
        }
    }

    private suspend fun send(
        method: String,
        path: String,
        bodyJson: String? = null,
        timeoutMs: Long = AlphaBinderContract.DEFAULT_REQUEST_TIMEOUT_MS,
    ): BrokerResponseFrame? {
        if (!isAgentLinked) return null
        val frame = BrokerRequestFrame(
            callId = "wallet-${UUID.randomUUID().toString().take(8)}",
            method = method,
            path = path,
            bodyJson = bodyJson,
        )
        return try {
            probe.request(frame, timeoutMs)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun <T> parseResult(
        response: BrokerResponseFrame,
        parser: (String) -> T?,
    ): WalletApiResult<T> {
        if (response.errorCode != null) {
            val raw = response.errorMessage?.takeIf { it.isNotBlank() } ?: response.errorCode!!
            val friendly = when (raw.trim().uppercase(Locale.ROOT)) {
                "NOT_READY", "DISCONNECTED", "UNAVAILABLE", "BINDER_UNAVAILABLE" -> "Wallet is not ready yet."
                else -> raw
            }
            return WalletApiResult.Unavailable(friendly)
        }
        if (!response.isSuccess) {
            val reason = BinderJsonCodec.extractStringField(response.bodyJson, "error", "message")
                ?: "Request rejected (HTTP ${response.status})."
            return if (response.status in 400..499) {
                WalletApiResult.Refused(reason, response.status)
            } else {
                WalletApiResult.Unavailable(reason)
            }
        }
        val parsed = parser(response.bodyJson)
            ?: return WalletApiResult.Unavailable("Couldn't read wallet response.")
        return WalletApiResult.Ok(parsed)
    }

    private fun unlinked(): WalletApiResult.Unavailable =
        WalletApiResult.Unavailable("Wallet is not connected.")
}

object WalletJsonCodec {
    fun buildAskBody(
        family: WalletFamily,
        asset: String,
        recipient: String,
        amount: String,
    ): String = buildString {
        append("""{"family":"""").append(family.wireName)
        append("""","recipient":"""").append(BinderJsonCodec.escape(recipient.trim()))
        append("""","amount":"""").append(BinderJsonCodec.escape(amount.trim())).append('"')
        if (asset.isNotBlank() && asset != "native") {
            append(""","token":"""").append(BinderJsonCodec.escape(asset.trim())).append('"')
        }
        append('}')
    }

    fun parseStatus(json: String): WalletStatusPayload? {
        val rawCustody = BinderJsonCodec.extractStringField(json, "custody") ?: return null
        val custody = when (rawCustody.lowercase(Locale.ROOT)) {
            "none" -> WalletCustody.NONE
            "ready" -> WalletCustody.READY
            "off" -> WalletCustody.OFF
            "unavailable" -> WalletCustody.UNAVAILABLE
            else -> return null
        }
        val canHold = extractBooleanField(json, "canHold") ?: false
        val accountsBlock = extractArrayBlock(json, "accounts").orEmpty()
        val accounts = splitTopLevelObjects(accountsBlock).mapNotNull { obj ->
            val family = WalletFamily.fromWire(BinderJsonCodec.extractStringField(obj, "family"))
                ?: return@mapNotNull null
            val address = BinderJsonCodec.extractStringField(obj, "address") ?: return@mapNotNull null
            val network = BinderJsonCodec.extractStringField(obj, "network") ?: family.displayName
            val symbol = BinderJsonCodec.extractStringField(obj, "nativeSymbol") ?: family.defaultSymbol
            val decimals = extractLongField(obj, "nativeDecimals")?.toInt() ?: return@mapNotNull null
            val connected = extractBooleanField(obj, "connected") ?: false
            val canSend = extractBooleanField(obj, "canSend") ?: false
            WalletAccount(
                family = family,
                address = address,
                network = network,
                nativeSymbol = symbol,
                nativeDecimals = decimals,
                connected = connected,
                canSend = canSend,
                chainId = BinderJsonCodec.extractStringField(obj, "chainId").orEmpty(),
            )
        }
        return WalletStatusPayload(custody = custody, canHold = canHold, accounts = accounts)
    }

    fun parseHoldings(json: String): WalletHoldingsPayload? {
        val holdingsBlock = extractArrayBlock(json, "holdings") ?: return null
        val holdings = splitTopLevelObjects(holdingsBlock).mapNotNull { obj ->
            val family = WalletFamily.fromWire(BinderJsonCodec.extractStringField(obj, "family"))
                ?: return@mapNotNull null
            val asset = BinderJsonCodec.extractStringField(obj, "asset") ?: return@mapNotNull null
            val symbol = BinderJsonCodec.extractStringField(obj, "symbol") ?: family.defaultSymbol
            val decimals = extractLongField(obj, "decimals")?.toInt() ?: return@mapNotNull null
            val atomicUnits = BinderJsonCodec.extractStringField(obj, "atomicUnits") ?: return@mapNotNull null
            val chainId = BinderJsonCodec.extractStringField(obj, "chainId").orEmpty()
            WalletHolding(
                family = family,
                asset = asset,
                symbol = symbol,
                decimals = decimals,
                atomicUnits = atomicUnits,
                chainId = chainId,
            )
        }
        val unread = BinderJsonCodec.extractStringArrayField(json, "unread")
            .mapNotNull { WalletFamily.fromWire(it) }
        return WalletHoldingsPayload(holdings = holdings, unreadFamilies = unread)
    }

    fun parsePendingRequests(json: String): List<WalletPendingRequest>? {
        val block = extractArrayBlock(json, "requests") ?: return null
        return splitTopLevelObjects(block).mapNotNull(::parseSingleRequest)
    }

    fun parseSingleRequest(obj: String): WalletPendingRequest? {
        val id = extractLongField(obj, "id") ?: return null
        val family = WalletFamily.fromWire(BinderJsonCodec.extractStringField(obj, "family")) ?: return null
        val asset = BinderJsonCodec.extractStringField(obj, "asset") ?: "native"
        val symbol = BinderJsonCodec.extractStringField(obj, "symbol") ?: family.defaultSymbol
        val recipient = BinderJsonCodec.extractStringField(obj, "recipient") ?: return null
        val amount = BinderJsonCodec.extractStringField(obj, "amount") ?: return null
        val asker = BinderJsonCodec.extractStringField(obj, "asker") ?: "owner"
        return WalletPendingRequest(
            id = id,
            family = family,
            asset = asset,
            symbol = symbol,
            recipient = recipient,
            amount = amount,
            isAgentAsked = asker.equals("agent", ignoreCase = true),
            account = BinderJsonCodec.extractStringField(obj, "account"),
        )
    }

    fun parseReviewTerms(json: String): WalletReviewTerms? = runCatching {
        val terms = JSONObject(json)
        fun text(key: String) = (terms.get(key) as String).also { require(it.isNotBlank() && it.length <= 256) }
        fun number(key: String): Long {
            val value = terms.get(key)
            require(value is Int || value is Long)
            return (value as Number).toLong()
        }
        fun precision(key: String) = number(key).also { require(it in 0L..36L) }.toInt()
        fun units(key: String) = text(key).also { require(it.matches(Regex("[0-9]{1,78}"))) }
        val family = requireNotNull(WalletFamily.fromWire(text("family")))
        fun address(key: String) = text(key).also { require(WalletUnits.isValidRecipient(family, it)) }
        WalletReviewTerms(
            requestId = number("requestId").also { require(it > 0) },
            family = family,
            network = text("network"),
            account = address("account"),
            recipient = address("recipient"),
            symbol = text("symbol"),
            decimals = precision("decimals"),
            atomicUnits = units("atomicUnits").also { require(it.any { digit -> digit != '0' }) },
            maximumFee = units("maximumFee"),
            feeSymbol = text("feeSymbol"),
            feeDecimals = precision("feeDecimals"),
            intentId = text("intentId"),
            commitment = text("commitment"),
            expiresAtMs = number("expiresAt"),
            chainId = text("chainId"),
            asset = text("asset"),
        )
    }.getOrNull()

    fun parseActivity(json: String): List<WalletOperation>? {
        val block = extractArrayBlock(json, "operations") ?: return null
        return splitTopLevelObjects(block).mapNotNull { obj ->
            val intentId = BinderJsonCodec.extractStringField(obj, "intentId") ?: return@mapNotNull null
            val family = WalletFamily.fromWire(BinderJsonCodec.extractStringField(obj, "family")) ?: return@mapNotNull null
            val symbol = BinderJsonCodec.extractStringField(obj, "symbol") ?: family.defaultSymbol
            val decimals = extractLongField(obj, "decimals")?.toInt() ?: return@mapNotNull null
            val atomicUnits = BinderJsonCodec.extractStringField(obj, "atomicUnits") ?: return@mapNotNull null
            val recipient = BinderJsonCodec.extractStringField(obj, "recipient") ?: return@mapNotNull null
            val reservedAt = extractLongField(obj, "reservedAt") ?: 0L
            val status = BinderJsonCodec.extractStringField(obj, "status")
            val ref = BinderJsonCodec.extractStringField(obj, "operationRef").orEmpty()
            WalletOperation(
                intentId = intentId,
                family = family,
                symbol = symbol,
                decimals = decimals,
                atomicUnits = atomicUnits,
                recipient = recipient,
                reservedAtMs = reservedAt,
                fate = TransferFate.fromWire(status),
                operationRef = ref,
            )
        }
    }

    fun buildAgentApprovalResolveBody(revision: String, approve: Boolean): String {
        val decision = if (approve) "approve" else "reject"
        val safeRevision = revision.trim().ifEmpty { "1" }
        return """{"decision":"$decision","revision":"${BinderJsonCodec.escape(safeRevision)}"}"""
    }

    fun parseApprovals(json: String): List<AgentApprovalItem> {
        val block = extractArrayBlock(json, "approvals")
            ?: extractArrayBlock(json, "proposals")
            ?: return emptyList()
        return splitTopLevelObjects(block).mapNotNull { obj ->
            val id = BinderJsonCodec.extractStringField(obj, "id", "proposalId") ?: return@mapNotNull null
            val state = BinderJsonCodec.extractStringField(obj, "state") ?: "pending"
            if (!state.equals("pending", ignoreCase = true)) return@mapNotNull null
            val action = BinderJsonCodec.extractStringField(obj, "action", "operation", "kind").orEmpty()
            val target = BinderJsonCodec.extractStringField(obj, "target", "app").orEmpty()
            val lower = "$action $target".lowercase(Locale.ROOT)
            val isWalletScoped = lower.contains("wallet") ||
                lower.contains("transfer") ||
                lower.contains("send") ||
                lower.contains("pay") ||
                lower.contains("swap") ||
                lower.contains("spend")
            if (!isWalletScoped) return@mapNotNull null
            val revision = BinderJsonCodec.extractStringField(obj, "revision") ?: "1"
            val expiresAt = BinderJsonCodec.extractStringField(obj, "expiresAt").orEmpty()
            val summary = BinderJsonCodec.extractStringField(obj, "summary", "title", "description", "reason")
                ?: action.replace('_', ' ').replaceFirstChar { it.uppercase() }
            AgentApprovalItem(
                id = id,
                action = action,
                revision = revision,
                summary = summary,
                expiresAtIso = expiresAt,
            )
        }
    }

    private fun extractLongField(json: String, key: String): Long? {
        val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*(-?\d+)""")
        val match = pattern.find(json) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    private fun extractBooleanField(json: String, key: String): Boolean? {
        val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*(true|false)""")
        val match = pattern.find(json) ?: return null
        return match.groupValues[1] == "true"
    }

    private fun extractArrayBlock(json: String, key: String): String? {
        val keyRegex = Regex(""""${Regex.escape(key)}"\s*:\s*""")
        val match = keyRegex.find(json) ?: return null
        val start = match.range.last + 1
        if (start >= json.length || json[start] != '[') return null
        var inString = false
        var escaped = false
        var depth = 0
        for (i in start until json.length) {
            val ch = json[i]
            if (inString) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '"') inString = false
                continue
            }
            when (ch) {
                '"' -> inString = true
                '[' -> depth += 1
                ']' -> {
                    depth -= 1
                    if (depth == 0) return json.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private fun splitTopLevelObjects(json: String): List<String> {
        val objects = mutableListOf<String>()
        var inString = false
        var escaped = false
        var depth = 0
        var start = -1
        for (i in json.indices) {
            val ch = json[i]
            if (inString) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '"') inString = false
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> {
                    if (depth == 0) start = i
                    depth += 1
                }
                '}' -> {
                    if (depth > 0) {
                        depth -= 1
                        if (depth == 0 && start >= 0) {
                            objects += json.substring(start, i + 1)
                            start = -1
                        }
                    }
                }
            }
        }
        return objects
    }
}
