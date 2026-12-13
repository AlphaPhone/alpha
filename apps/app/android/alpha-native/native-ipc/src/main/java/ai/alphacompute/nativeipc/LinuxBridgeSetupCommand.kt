package ai.alphacompute.nativeipc

import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * Validates AVF Linux loopback bridge coordinates/tokens and builds a safe one-shot Debian POSIX
 * setup command that writes a 0600 bridge.env file and installs the bundled alpha CLI script.
 */
object LinuxBridgeSetupCommand {
    private val LOOPBACK_URL_REGEX = Regex("^http://(127\\.0\\.0\\.1|localhost):([1-9][0-9]{0,4})$")
    private val TOKEN_REGEX = Regex("^[A-Za-z0-9._-]+$")
    private const val MAX_PORT = 65535

    fun isValidLoopbackUrl(raw: String?): Boolean {
        val trimmed = raw?.trim() ?: return false
        val match = LOOPBACK_URL_REGEX.matchEntire(trimmed) ?: return false
        val port = match.groupValues[2].toIntOrNull() ?: return false
        return port in 1..MAX_PORT
    }

    internal fun matchesEndpoint(url: String?, port: Int): Boolean =
        url != null && isValidLoopbackUrl(url) && url.endsWith(":$port")

    fun isValidBearerToken(raw: String?): Boolean {
        if (raw.isNullOrEmpty()) return false
        return TOKEN_REGEX.matches(raw)
    }

    fun build(baseUrl: String?, bearerToken: String?, cliScript: String?): LinuxCliSetupResult {
        val cleanUrl = baseUrl?.trim()
        if (!isValidLoopbackUrl(cleanUrl)) {
            return LinuxCliSetupResult(
                ok = false,
                errorMessage = "Bridge loopback URL is invalid.",
            )
        }
        if (!isValidBearerToken(bearerToken)) {
            return LinuxCliSetupResult(
                ok = false,
                errorMessage = "Session token is unavailable or invalid. Rotate the token and try again.",
            )
        }
        if (cliScript.isNullOrBlank() || !cliScript.startsWith("#!/bin/sh")) {
            return LinuxCliSetupResult(
                ok = false,
                errorMessage = "Bundled alpha CLI script is unavailable.",
            )
        }
        val encodedScript = Base64.getEncoder().encodeToString(cliScript.toByteArray(StandardCharsets.UTF_8))
        val command = "umask 077" +
            " && cfg_dir=\"\${XDG_CONFIG_HOME:-\$HOME/.config}/alpha\"" +
            " && mkdir -p \"\$cfg_dir\" \"\$HOME/.local/bin\"" +
            " && chmod 700 \"\$cfg_dir\"" +
            " && rm -f \"\$cfg_dir/bridge.env\" \"\$HOME/.local/bin/alpha\"" +
            " && printf 'ALPHA_BRIDGE_URL=%s\\nALPHA_BRIDGE_TOKEN=%s\\n' '$cleanUrl' '$bearerToken' > \"\$cfg_dir/bridge.env\"" +
            " && chmod 600 \"\$cfg_dir/bridge.env\"" +
            " && printf '%s' '$encodedScript' | base64 -d > \"\$HOME/.local/bin/alpha\"" +
            " && chmod 700 \"\$HOME/.local/bin/alpha\"" +
            " && \"\$HOME/.local/bin/alpha\" version"
        return LinuxCliSetupResult(ok = true, command = command)
    }
}
