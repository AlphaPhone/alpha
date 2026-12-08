package ai.alphacompute.nativeapp.wallet

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

enum class BiometricGateOutcome {
    AUTHENTICATED,
    UNAVAILABLE_FALLBACK_ALLOWED,
    CANCELLED,
    FAILED,
}

interface WalletBiometricAuthenticator {
    fun isDeviceBiometricAvailable(): Boolean
    suspend fun authenticate(title: String, subtitle: String): BiometricGateOutcome
}

class AndroidWalletBiometricAuthenticator(
    private val context: Context,
) : WalletBiometricAuthenticator {

    override fun isDeviceBiometricAvailable(): Boolean {
        val manager = context.getSystemService(BiometricManager::class.java) ?: return false
        val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            manager.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
        } else {
            @Suppress("DEPRECATION")
            manager.canAuthenticate()
        }
        return status == BiometricManager.BIOMETRIC_SUCCESS
    }

    override suspend fun authenticate(title: String, subtitle: String): BiometricGateOutcome {
        if (!isDeviceBiometricAvailable()) {
            return BiometricGateOutcome.UNAVAILABLE_FALLBACK_ALLOWED
        }
        return suspendCancellableCoroutine { cont ->
            val cancellationSignal = CancellationSignal()
            cont.invokeOnCancellation { cancellationSignal.cancel() }

            val builder = BiometricPrompt.Builder(context)
                .setTitle(title)
                .setSubtitle(subtitle)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                )
            } else {
                @Suppress("DEPRECATION")
                builder.setDeviceCredentialAllowed(true)
            }

            val executor = ContextCompat.getMainExecutor(context)
            val callback = object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    if (cont.isActive) cont.resume(BiometricGateOutcome.AUTHENTICATED)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    if (!cont.isActive) return
                    val outcome = when (errorCode) {
                        BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED,
                        BiometricPrompt.BIOMETRIC_ERROR_CANCELED -> BiometricGateOutcome.CANCELLED
                        BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS,
                        BiometricPrompt.BIOMETRIC_ERROR_NO_DEVICE_CREDENTIAL,
                        BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT,
                        BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE -> BiometricGateOutcome.UNAVAILABLE_FALLBACK_ALLOWED
                        else -> BiometricGateOutcome.FAILED
                    }
                    cont.resume(outcome)
                }

                override fun onAuthenticationFailed() {
                    Unit
                }
            }

            runCatching {
                builder.build().authenticate(cancellationSignal, executor, callback)
            }.onFailure {
                if (cont.isActive) cont.resume(BiometricGateOutcome.FAILED)
            }
        }
    }
}
