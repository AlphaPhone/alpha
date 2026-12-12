package ai.alphacompute.nativeapp.wallet

import java.math.BigInteger
import java.util.Locale

enum class WalletFamily(
    val wireName: String,
    val displayName: String,
    val defaultSymbol: String,
) {
    EVM("evm", "Ethereum", "ETH"),
    SOLANA("solana", "Solana", "SOL"),
    ;

    companion object {
        fun fromWire(raw: String?): WalletFamily? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "evm", "ethereum", "eth" -> EVM
            "solana", "sol" -> SOLANA
            else -> null
        }
    }
}

object WalletUnits {
    private val DIGITS_ONLY = Regex("^[0-9]+$")
    private val DECIMAL_INPUT = Regex("^[0-9]+(?:\\.[0-9]+)?$")
    private val EVM_ADDRESS = Regex("^0x[0-9a-fA-F]{40}$")
    private val SOLANA_ADDRESS = Regex("^[1-9A-HJ-NP-Za-km-z]{32,44}$")

    fun formatAtomicUnits(
        atomicUnits: String,
        decimals: Int,
        maxFractionDigits: Int = 6,
    ): String {
        val clean = atomicUnits.trim()
        if (clean.isEmpty() || !DIGITS_ONLY.matches(clean)) return "0"
        val safeDecimals = decimals.coerceIn(0, 36)
        val raw = runCatching { BigInteger(clean) }.getOrNull() ?: return "0"
        if (raw == BigInteger.ZERO) return "0"
        if (safeDecimals == 0) return raw.toString()

        val divisor = BigInteger.TEN.pow(safeDecimals)
        val whole = raw.divide(divisor)
        val remainder = raw.remainder(divisor)
        if (remainder == BigInteger.ZERO) {
            return whole.toString()
        }
        val paddedFraction = remainder.toString().padStart(safeDecimals, '0')
        val cappedFraction = paddedFraction
            .take(maxFractionDigits.coerceAtLeast(1).coerceAtMost(safeDecimals))
            .trimEnd('0')
        if (cappedFraction.isEmpty()) {
            return if (whole == BigInteger.ZERO) "<0.${"0".repeat((maxFractionDigits - 1).coerceAtLeast(0))}1" else whole.toString()
        }
        return "$whole.$cappedFraction"
    }

    fun parseHumanAmountToAtomic(amount: String, decimals: Int): String? {
        val trimmed = amount.trim()
        if (trimmed.length !in 1..116 || decimals !in 0..36 || !DECIMAL_INPUT.matches(trimmed)) return null
        val safeDecimals = decimals
        val parts = trimmed.split('.')
        val wholePart = parts[0]
        val fracPart = parts.getOrElse(1) { "" }
        if (fracPart.length > safeDecimals) return null
        val combined = (wholePart + fracPart.padEnd(safeDecimals, '0')).trimStart('0')
        if (combined.length !in 1..78) return null
        val value = runCatching { BigInteger(combined) }.getOrNull() ?: return null
        if (value <= BigInteger.ZERO) return null
        return value.toString()
    }

    fun abbreviateAddress(address: String): String {
        val clean = address.trim()
        if (clean.length <= 14) return clean
        return "${clean.take(6)}...${clean.takeLast(4)}"
    }

    fun isValidRecipient(family: WalletFamily, recipient: String): Boolean {
        val clean = recipient.trim()
        return when (family) {
            WalletFamily.EVM -> EVM_ADDRESS.matches(clean)
            WalletFamily.SOLANA -> SOLANA_ADDRESS.matches(clean)
        }
    }
}
