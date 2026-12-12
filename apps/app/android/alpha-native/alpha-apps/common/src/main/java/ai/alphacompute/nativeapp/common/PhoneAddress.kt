package ai.alphacompute.nativeapp.common

fun canonicalPhoneDigits(address: String): String {
    val digits = address.filter(Char::isDigit)
    return if (digits.length == 11 && digits.startsWith('1')) digits.drop(1) else digits
}
