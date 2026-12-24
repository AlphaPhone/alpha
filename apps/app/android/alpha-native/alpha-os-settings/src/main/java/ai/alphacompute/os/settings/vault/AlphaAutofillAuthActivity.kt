package ai.alphacompute.os.settings.vault

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.util.Log
import android.view.WindowManager
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import java.util.concurrent.Executor
import java.util.concurrent.Executors

internal object AlphaAutofillAuthRunner {
    fun <T> execute(
        executor: Executor,
        work: () -> T?,
        onCompleteOnUi: (T?) -> Unit,
        onErrorLog: (Throwable) -> Unit = {},
    ) {
        try {
            executor.execute {
                var result: T? = null
                try {
                    result = work()
                } catch (t: Throwable) {
                    onErrorLog(t)
                    result = null
                } finally {
                    onCompleteOnUi(result)
                }
            }
        } catch (t: Throwable) {
            onErrorLog(t)
            onCompleteOnUi(null)
        }
    }
}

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
        val webScheme = intent.getStringExtra(EXTRA_WEB_SCHEME)
        val usernameId = readAutofillId(EXTRA_USERNAME_ID)
        val passwordId = readAutofillId(EXTRA_PASSWORD_ID)
        val confirmPasswordId = readAutofillId(EXTRA_CONFIRM_PASSWORD_ID)
        val newPasswordId = readAutofillId(EXTRA_NEW_PASSWORD_ID)
        val isSignUpForm = intent.getBooleanExtra(EXTRA_IS_SIGN_UP, false)

        if (targetPackage.isBlank() || (usernameId == null && passwordId == null)) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        val form = ParsedAutofillForm(
            packageName = targetPackage,
            webDomain = webDomain,
            webScheme = webScheme?.trim()?.takeIf { it.isNotEmpty() },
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
                        if (signal.isCanceled || isFinishing || isDestroyed) return
                        AlphaAutofillAuthRunner.execute(
                            executor = worker,
                            work = {
                                AlphaAutofillService.buildFillResponseForForm(
                                    context = applicationContext,
                                    form = form,
                                    usernameId = usernameId,
                                    passwordId = passwordId,
                                    confirmPasswordId = confirmPasswordId,
                                    newPasswordId = newPasswordId,
                                    authenticatedForFill = true,
                                )
                            },
                            onCompleteOnUi = { response ->
                                runOnUiThread {
                                    if (!isFinishing && !isDestroyed) {
                                        if (response != null && !signal.isCanceled && AlphaAutofillService.isDeviceSecure(applicationContext)) {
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
                            },
                            onErrorLog = { err ->
                                Log.w(TAG, "Autofill auth fill build failed: ${err.javaClass.simpleName}")
                            },
                        )
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        if (signal.isCanceled || isFinishing || isDestroyed) return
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
        private const val TAG = "AlphaAutofillAuthActivity"
        private const val EXTRA_PACKAGE_NAME = "alpha.autofill.PACKAGE_NAME"
        private const val EXTRA_WEB_DOMAIN = "alpha.autofill.WEB_DOMAIN"
        private const val EXTRA_WEB_SCHEME = "alpha.autofill.WEB_SCHEME"
        private const val EXTRA_USERNAME_ID = "alpha.autofill.USERNAME_ID"
        private const val EXTRA_PASSWORD_ID = "alpha.autofill.PASSWORD_ID"
        private const val EXTRA_CONFIRM_PASSWORD_ID = "alpha.autofill.CONFIRM_PASSWORD_ID"
        private const val EXTRA_NEW_PASSWORD_ID = "alpha.autofill.NEW_PASSWORD_ID"
        private const val EXTRA_IS_SIGN_UP = "alpha.autofill.IS_SIGN_UP"

        fun createIntent(
            context: Context,
            packageName: String,
            webDomain: String?,
            webScheme: String? = null,
            usernameId: AutofillId?,
            passwordId: AutofillId?,
            confirmPasswordId: AutofillId?,
            newPasswordId: AutofillId?,
            isSignUpForm: Boolean,
        ): Intent = Intent(context, AlphaAutofillAuthActivity::class.java).apply {
            putExtra(EXTRA_PACKAGE_NAME, packageName)
            putExtra(EXTRA_WEB_DOMAIN, webDomain)
            putExtra(EXTRA_WEB_SCHEME, webScheme)
            putExtra(EXTRA_USERNAME_ID, usernameId)
            putExtra(EXTRA_PASSWORD_ID, passwordId)
            putExtra(EXTRA_CONFIRM_PASSWORD_ID, confirmPasswordId)
            putExtra(EXTRA_NEW_PASSWORD_ID, newPasswordId)
            putExtra(EXTRA_IS_SIGN_UP, isSignUpForm)
        }
    }
}
