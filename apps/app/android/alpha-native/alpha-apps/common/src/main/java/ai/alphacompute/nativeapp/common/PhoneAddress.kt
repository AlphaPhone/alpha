package ai.alphacompute.nativeapp.common

fun canonicalPhoneDigits(address: String): String {
    val digits = address.filter { it in '0'..'9' }
    return if (digits.length == 11 && digits.startsWith('1')) digits.drop(1) else digits
}
