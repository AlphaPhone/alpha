package ai.alphacompute.nativeapp.common

fun canonicalPhoneDigits(address: String): String {
    val digits = address.filter { it in '0'..'9' }
    return if (digits.length == 11 && digits.startsWith('1')) digits.drop(1) else digits
}

private val dialable = Regex("[+]?[0-9]{3,15}")

/** Strip phone punctuation only. Never turn a contact name or a list of recipients into a short code. */
fun dialablePhoneNumber(address: String): String? =
    address.filterNot { it.isWhitespace() || it in "().-–‑" }.takeIf(dialable::matches)

/** Preserve international dialing prefixes. A US country code with a full national number is interchangeable. */
fun canonicalPhoneKey(address: String): String? {
    val number = dialablePhoneNumber(address) ?: return null
    val digits = number.removePrefix("+")
    return if (digits.length == 11 && digits.startsWith('1')) digits.drop(1) else number
}
