package ai.alphacompute.os.settings.vault

import ai.alphacompute.os.settings.R
import android.app.KeyguardManager
import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.Field
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.Presentations
import android.service.autofill.SaveCallback
import android.service.autofill.SaveInfo
import android.service.autofill.SaveRequest
import android.util.Log
import android.view.View
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class AlphaAutofillService : AutofillService() {

    private val worker: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "alpha-autofill-worker").apply { isDaemon = true }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onFillRequest(
        request: FillRequest,
        cancellationSignal: CancellationSignal,
        callback: FillCallback,
    ) {
        if (cancellationSignal.isCanceled) {
            callback.onSuccess(null)
            return
        }
        val latestStructure = request.fillContexts.lastOrNull()?.structure
        if (latestStructure == null) {
            callback.onSuccess(null)
            return
        }

        val extracted = extractStructure(latestStructure)
        val form = AlphaAutofillEngine.parseForm(
            packageName = extracted.packageName,
            nodes = extracted.nodes,
        )
        if (!form.hasCredentialFields) {
            callback.onSuccess(null)
            return
        }
        if (AlphaAutofillEngine.isBrowserPackage(form.packageName) && form.webDomain.isNullOrBlank()) {
            callback.onSuccess(null)
            return
        }

        val usernameId = form.usernameNodeId?.let { extracted.idMap[it] }
        val passwordId = form.passwordNodeId?.let { extracted.idMap[it] }
        val confirmPasswordId = form.confirmPasswordNodeId?.let { extracted.idMap[it] }
        val targetIds = listOfNotNull(usernameId, passwordId, confirmPasswordId)
        if (targetIds.isEmpty()) {
            callback.onSuccess(null)
            return
        }

        val future = worker.submit {
            if (cancellationSignal.isCanceled) {
                callback.onSuccess(null)
                return@submit
            }
            try {
                val response = buildFillResponseForForm(
                    context = applicationContext,
                    form = form,
                    usernameId = usernameId,
                    passwordId = passwordId,
                    confirmPasswordId = confirmPasswordId,
                    allowUnlockPrompt = true,
                )
                if (!cancellationSignal.isCanceled) {
                    callback.onSuccess(response)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Autofill fill request failed cleanly: ${t.javaClass.simpleName}")
                if (!cancellationSignal.isCanceled) {
                    callback.onSuccess(null)
                }
            }
        }
        cancellationSignal.setOnCancelListener {
            future.cancel(true)
        }
    }

    override fun onSaveRequest(
        request: SaveRequest,
        callback: SaveCallback,
    ) {
        val parsedForms = request.fillContexts.mapNotNull { fillContext ->
            val structure = fillContext.structure ?: return@mapNotNull null
            val extracted = extractStructure(structure)
            AlphaAutofillEngine.parseForm(
                packageName = extracted.packageName,
                nodes = extracted.nodes,
            )
        }
        if (parsedForms.isEmpty()) {
            callback.onSuccess()
            return
        }
        worker.submit {
            try {
                val deviceSecure = isDeviceSecure(applicationContext)
                val targetPackage = parsedForms.last().packageName
                val appLabel = resolveAppLabel(applicationContext, targetPackage)
                val vault = AlphaKeystorePasswordVault.forAndroid(applicationContext)
                when (
                    val outcome = AlphaAutofillEngine.evaluateSaveRequest(
                        deviceSecure = deviceSecure,
                        forms = parsedForms,
                        loadExisting = { vault.loadAll() },
                        appDisplayName = appLabel,
                    )
                ) {
                    AutofillSaveOutcome.Skipped -> callback.onSuccess()
                    is AutofillSaveOutcome.Failed -> callback.onFailure(outcome.reason)
                    is AutofillSaveOutcome.Upsert -> {
                        vault.save(outcome.draft)
                        callback.onSuccess()
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Autofill save request failed: ${t.javaClass.simpleName}")
                callback.onFailure("Could not save credential to Alpha Password Vault.")
            }
        }
    }

    internal data class ExtractedStructure(
        val packageName: String,
        val nodes: List<AutofillNodeSnapshot>,
        val idMap: Map<String, AutofillId>,
    )

    companion object {
        private const val TAG = "AlphaAutofillService"
        private const val MAX_TRAVERSE_NODES = 600
        private const val MAX_TRAVERSE_DEPTH = 48
        private val authRequestCode = AtomicInteger(4000)

        internal fun isDeviceSecure(context: Context): Boolean {
            return try {
                context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
            } catch (_: Throwable) {
                false
            }
        }

        internal fun buildFillResponseForForm(
            context: Context,
            form: ParsedAutofillForm,
            usernameId: AutofillId?,
            passwordId: AutofillId?,
            confirmPasswordId: AutofillId?,
            allowUnlockPrompt: Boolean,
        ): FillResponse? {
            if (!isDeviceSecure(context)) {
                return null
            }
            val saveInfo = buildSaveInfo(
                usernameId = usernameId,
                passwordId = passwordId,
            )
            val vault = AlphaKeystorePasswordVault.forAndroid(context)

            if (!vault.hasVaultFile()) {
                return saveInfo?.let { FillResponse.Builder().setSaveInfo(it).build() }
            }

            val records = try {
                vault.loadAll()
            } catch (t: Throwable) {
                Log.w(TAG, "Autofill vault load failed cleanly: ${t.javaClass.simpleName}")
                return null
            }
            val matches = AlphaAutofillEngine.matchCredentials(form, records)
            if (matches.isEmpty()) {
                return saveInfo?.let { FillResponse.Builder().setSaveInfo(it).build() }
            }

            val responseBuilder = FillResponse.Builder()
            if (saveInfo != null) {
                responseBuilder.setSaveInfo(saveInfo)
            }

            if (!AlphaAutofillSession.isUnlocked() && allowUnlockPrompt) {
                val authIds = listOfNotNull(usernameId, passwordId, confirmPasswordId).toTypedArray()
                val authIntent = AlphaAutofillAuthActivity.createIntent(
                    context = context,
                    packageName = form.packageName,
                    webDomain = form.webDomain,
                    webScheme = form.webScheme,
                    usernameId = usernameId,
                    passwordId = passwordId,
                    confirmPasswordId = confirmPasswordId,
                    isSignUpForm = form.isSignUpForm,
                )
                val pendingIntent = PendingIntent.getActivity(
                    context,
                    authRequestCode.incrementAndGet(),
                    authIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                val subtitle = if (matches.size == 1) {
                    "1 saved login ready"
                } else {
                    "${matches.size} saved logins ready"
                }
                val presentation = buildPresentation(
                    packageName = context.packageName,
                    title = "Unlock Alpha Password Vault",
                    subtitle = subtitle,
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val presentations = Presentations.Builder()
                        .setMenuPresentation(presentation)
                        .build()
                    responseBuilder.setAuthentication(authIds, pendingIntent.intentSender, presentations)
                } else {
                    @Suppress("DEPRECATION")
                    responseBuilder.setAuthentication(authIds, pendingIntent.intentSender, presentation)
                }
                return responseBuilder.build()
            }

            var datasetCount = 0
            for (match in matches) {
                val dataset = buildDataset(
                    appPackageName = context.packageName,
                    record = match.record,
                    usernameId = usernameId,
                    passwordId = passwordId,
                    confirmPasswordId = confirmPasswordId,
                )
                if (dataset != null) {
                    responseBuilder.addDataset(dataset)
                    datasetCount += 1
                }
            }
            return if (datasetCount > 0 || saveInfo != null) {
                responseBuilder.build()
            } else {
                null
            }
        }

        internal fun buildDataset(
            appPackageName: String,
            record: VaultCredentialRecord,
            usernameId: AutofillId?,
            passwordId: AutofillId?,
            confirmPasswordId: AutofillId?,
        ): Dataset? {
            val subtitle = record.username.ifBlank { record.website.ifBlank { "Alpha Password Vault" } }
            val presentation = buildPresentation(
                packageName = appPackageName,
                title = record.label,
                subtitle = subtitle,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val presentations = Presentations.Builder()
                    .setMenuPresentation(presentation)
                    .build()
                val builder = Dataset.Builder(presentations)
                var hasValue = false
                if (usernameId != null && record.username.isNotBlank()) {
                    builder.setField(
                        usernameId,
                        Field.Builder().setValue(AutofillValue.forText(record.username)).build(),
                    )
                    hasValue = true
                }
                if (passwordId != null && record.password.isNotEmpty()) {
                    builder.setField(
                        passwordId,
                        Field.Builder().setValue(AutofillValue.forText(record.password)).build(),
                    )
                    hasValue = true
                }
                if (confirmPasswordId != null && record.password.isNotEmpty()) {
                    builder.setField(
                        confirmPasswordId,
                        Field.Builder().setValue(AutofillValue.forText(record.password)).build(),
                    )
                    hasValue = true
                }
                return if (hasValue) builder.build() else null
            }
            @Suppress("DEPRECATION")
            val builder = Dataset.Builder(presentation)
            var hasValue = false
            if (usernameId != null && record.username.isNotBlank()) {
                @Suppress("DEPRECATION")
                builder.setValue(usernameId, AutofillValue.forText(record.username))
                hasValue = true
            }
            if (passwordId != null && record.password.isNotEmpty()) {
                @Suppress("DEPRECATION")
                builder.setValue(passwordId, AutofillValue.forText(record.password))
                hasValue = true
            }
            if (confirmPasswordId != null && record.password.isNotEmpty()) {
                @Suppress("DEPRECATION")
                builder.setValue(confirmPasswordId, AutofillValue.forText(record.password))
                hasValue = true
            }
            return if (hasValue) builder.build() else null
        }

        internal fun buildSaveInfo(
            usernameId: AutofillId?,
            passwordId: AutofillId?,
        ): SaveInfo? {
            if (passwordId != null) {
                val saveType = if (usernameId != null) {
                    SaveInfo.SAVE_DATA_TYPE_USERNAME or SaveInfo.SAVE_DATA_TYPE_PASSWORD
                } else {
                    SaveInfo.SAVE_DATA_TYPE_PASSWORD
                }
                val builder = SaveInfo.Builder(saveType, arrayOf(passwordId))
                if (usernameId != null) {
                    builder.setOptionalIds(arrayOf(usernameId))
                }
                builder.setFlags(SaveInfo.FLAG_SAVE_ON_ALL_VIEWS_INVISIBLE)
                return builder.build()
            }
            if (usernameId != null) {
                return SaveInfo.Builder(SaveInfo.SAVE_DATA_TYPE_USERNAME, arrayOf(usernameId))
                    .setFlags(SaveInfo.FLAG_DELAY_SAVE)
                    .build()
            }
            return null
        }

        internal fun buildPresentation(
            packageName: String,
            title: String,
            subtitle: String,
        ): RemoteViews = RemoteViews(packageName, R.layout.alpha_autofill_item).apply {
            setTextViewText(R.id.autofill_item_title, title)
            setTextViewText(R.id.autofill_item_subtitle, subtitle)
        }

        internal fun extractStructure(structure: AssistStructure): ExtractedStructure {
            val packageName = structure.activityComponent?.packageName.orEmpty()
            val nodes = mutableListOf<AutofillNodeSnapshot>()
            val idMap = LinkedHashMap<String, AutofillId>()
            var counter = 0

            fun traverse(node: AssistStructure.ViewNode, depth: Int) {
                if (depth > MAX_TRAVERSE_DEPTH || nodes.size >= MAX_TRAVERSE_NODES) return
                val autofillId = node.autofillId
                val nodeId = "n-${counter++}"
                if (autofillId != null) {
                    idMap[nodeId] = autofillId
                }

                val htmlAttrs = LinkedHashMap<String, String>()
                val htmlInfo = node.htmlInfo
                htmlInfo?.attributes?.forEach { pair ->
                    val k = pair.first?.trim()?.lowercase().orEmpty()
                    val v = pair.second?.trim().orEmpty()
                    if (k.isNotEmpty() && v.isNotEmpty()) {
                        htmlAttrs[k] = v
                    }
                }
                val textVal = runCatching {
                    val afValue = node.autofillValue
                    if (afValue != null && afValue.isText) {
                        afValue.textValue?.toString().orEmpty()
                    } else {
                        node.text?.toString().orEmpty()
                    }
                }.getOrDefault("")

                nodes.add(
                    AutofillNodeSnapshot(
                        nodeId = nodeId,
                        autofillHints = node.autofillHints?.map { it.orEmpty() }.orEmpty(),
                        hint = node.hint.orEmpty(),
                        idEntry = node.idEntry.orEmpty(),
                        contentDescription = node.contentDescription?.toString().orEmpty(),
                        className = node.className.orEmpty(),
                        inputType = node.inputType,
                        autofillType = node.autofillType,
                        textValue = textVal,
                        webDomain = node.webDomain.orEmpty(),
                        webScheme = node.webScheme.orEmpty(),
                        htmlTag = htmlInfo?.tag.orEmpty(),
                        htmlAttrs = htmlAttrs,
                        isFocused = node.isFocused,
                        isVisible = node.visibility == View.VISIBLE,
                        isFocusable = node.isFocusable,
                    ),
                )

                val childCount = node.childCount
                for (i in 0 until childCount) {
                    if (nodes.size >= MAX_TRAVERSE_NODES) break
                    val child = node.getChildAt(i) ?: continue
                    traverse(child, depth + 1)
                }
            }

            val windowCount = structure.windowNodeCount
            for (i in 0 until windowCount) {
                val root = structure.getWindowNodeAt(i)?.rootViewNode ?: continue
                traverse(root, 0)
            }
            return ExtractedStructure(
                packageName = packageName,
                nodes = nodes,
                idMap = idMap,
            )
        }

        private fun resolveAppLabel(context: Context, packageName: String): String? {
            if (packageName.isBlank()) return null
            return runCatching {
                val appInfo = context.packageManager.getApplicationInfo(packageName, 0)
                context.packageManager.getApplicationLabel(appInfo)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            }.getOrNull()
        }
    }
}
