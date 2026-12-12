package ai.alphacompute.nativeapp.common.ipc

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

class PublicWebLink private constructor(val url: String, val host: String) {
    companion object {
        fun parse(raw: String?, allowHttp: Boolean = false): PublicWebLink? {
            val value = raw?.trim() ?: return null
            if (value.length !in 1..2048 || value.any { it.isISOControl() || it.isWhitespace() }) return null
            val uri = try {
                URI(value)
            } catch (_: URISyntaxException) {
                return null
            }
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
            if (scheme != "https" && !(allowHttp && scheme == "http")) return null
            if (uri.rawUserInfo != null || uri.rawAuthority?.endsWith(':') == true) return null
            if (uri.port != -1 && uri.port !in 1..65535) return null
            val host = uri.host?.lowercase(Locale.ROOT)?.removeSuffix(".") ?: return null
            if (host.length > 253 || '.' !in host || ':' in host) return null
            val suffix = host.substringAfterLast('.')
            if (suffix == "local" || suffix == "localhost" || suffix.isEmpty() || suffix.first() !in 'a'..'z') return null
            return PublicWebLink(scheme + uri.toASCIIString().substring(scheme.length), host)
        }
    }
}
