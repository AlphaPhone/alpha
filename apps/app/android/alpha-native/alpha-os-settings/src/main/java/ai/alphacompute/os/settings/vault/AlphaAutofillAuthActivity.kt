package ai.alphacompute.os.settings.vault

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.view.WindowManager
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import java.util.concurrent.Executors

class AlphaAutofillAuthActivity : Activity() {

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "alpha-autofill-auth").apply { isDaemon = true }
    }
    private var cancellationSignal: CancellationSignal? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        val targetPackage = intent.getStringExtra(EXTRA_PACKAGE_NAME).orEmpty()
        val webDomain = intent.getStringExtra(EXTRA_WEB_DOMAIN)
        val usernameId = readAutofillId(EXTRA_USERNAME_ID)
        val passwordId = readAutofillId(EXTRA_PASSWORD_ID)
        val confirmPasswordId = readAutofillId(EXTRA_CONFIRM_PASSWORD_ID)
        val isSignUpForm = intent.getBooleanExtra(EXTRA_IS_SIGN_UP, false)

        if (targetPackage.isBlank() || (usernameId == null && passwordId == null)) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        val form = ParsedAutofillForm(
            packageName = targetPackage,
            webDomain = webDomain,
            webScheme = if (!webDomain.isNullOrBlank()) "https" else null,
            usernameNodeId = if (usernameId != null) "user" else null,
            passwordNodeId = if (passwordId != null) "pass" else null,
            confirmPasswordNodeId = if (confirmPasswordId != null) "confirm" else null,
            usernameValue = "",
            passwordValue = "",
            isSignUpForm = isSignUpForm,
        )

        val signal = CancellationSignal()
        cancellationSignal = signal
        val builder = BiometricPrompt.Builder(this)
            .setTitle(AlphaVaultContract.UNLOCK_TITLE)
            .setSubtitle(AlphaVaultContract.UNLOCK_SUBTITLE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
        } else {
            @Suppress("DEPRECATION")
            builder.setDeviceCredentialAllowed(true)
        }

        runCatching {
            builder.build().authenticate(
                signal,
                mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        AlphaAutofillSession.markUnlocked()
                        worker.submit {
                            val response = AlphaAutofillService.buildFillResponseForForm(
                                context = applicationContext,
                                form = form,
                                usernameId = usernameId,
                                passwordId = passwordId,
                                confirmPasswordId = confirmPasswordId,
                                allowUnlockPrompt = false,
                            )
                            runOnUiThread {
                                if (response != null) {
                                    val reply = Intent().putExtra(
                                        AutofillManager.EXTRA_AUTHENTICATION_RESULT,
                                        response,
                                    )
                                    setResult(RESULT_OK, reply)
                                } else {
                                    setResult(RESULT_CANCELED)
                                }
                                finish()
                            }
                        }
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        setResult(RESULT_CANCELED)
                        finish()
                    }
                },
            )
        }.onFailure {
            setResult(RESULT_CANCELED)
            finish()
        }
    }

    override fun onDestroy() {
        cancellationSignal?.cancel()
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun readAutofillId(key: String): AutofillId? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(key, AutofillId::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(key)
        }

    companion object {
        private const val EXTRA_PACKAGE_NAME = "alpha.autofill.PACKAGE_NAME"
        private const val EXTRA_WEB_DOMAIN = "alpha.autofill.WEB_DOMAIN"
        private const val EXTRA_USERNAME_ID = "alpha.autofill.USERNAME_ID"
        private const val EXTRA_PASSWORD_ID = "alpha.autofill.PASSWORD_ID"
        private const val EXTRA_CONFIRM_PASSWORD_ID = "alpha.autofill.CONFIRM_PASSWORD_ID"
        private const val EXTRA_IS_SIGN_UP = "alpha.autofill.IS_SIGN_UP"

        fun createIntent(
            context: Context,
            packageName: String,
            webDomain: String?,
            usernameId: AutofillId?,
            passwordId: AutofillId?,
            confirmPasswordId: AutofillId?,
            isSignUpForm: Boolean,
        ): Intent = Intent(context, AlphaAutofillAuthActivity::class.java).apply {
            putExtra(EXTRA_PACKAGE_NAME, packageName)
            putExtra(EXTRA_WEB_DOMAIN, webDomain)
            putExtra(EXTRA_USERNAME_ID, usernameId)
            putExtra(EXTRA_PASSWORD_ID, passwordId)
            putExtra(EXTRA_CONFIRM_PASSWORD_ID, confirmPasswordId)
            putExtra(EXTRA_IS_SIGN_UP, isSignUpForm)
        }
    }
}
