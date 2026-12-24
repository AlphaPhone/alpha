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

        val extracted = extractStructure(latestStructure, forSave = false)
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
        val newPasswordId = form.newPasswordNodeId?.let { extracted.idMap[it] }
        val targetIds = listOfNotNull(usernameId, passwordId, confirmPasswordId)
        if (targetIds.isEmpty() || targetIds.size != form.autofillTargetNodeIds.size ||
            targetIds.distinct().size != targetIds.size
        ) {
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
                    newPasswordId = newPasswordId,
                    authenticatedForFill = false,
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
        val parsedForms = request.fillContexts.map { fillContext ->
            val structure = fillContext.structure ?: run {
                callback.onSuccess()
                return
            }
            val extracted = extractStructure(structure, forSave = true)
            AlphaAutofillEngine.parseForm(
                packageName = extracted.packageName,
                nodes = extracted.nodes,
                forSave = true,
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
        private val credentialAttributes = setOf("type", "autocomplete", "id", "name", "placeholder", "aria-label")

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
            newPasswordId: AutofillId?,
            authenticatedForFill: Boolean,
        ): FillResponse? {
            if (!isDeviceSecure(context)) {
                return null
            }
            val saveInfo = buildSaveInfo(
                usernameId = usernameId,
                passwordId = passwordId,
                newPasswordId = newPasswordId,
            )
            val matches = try {
                AlphaAutofillEngine.matchesForFill(form, authenticatedForFill) {
                    AlphaKeystorePasswordVault.forAndroid(context).loadAll()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Autofill vault load failed cleanly: ${t.javaClass.simpleName}")
                return null
            }

            val responseBuilder = FillResponse.Builder()
            if (saveInfo != null) {
                responseBuilder.setSaveInfo(saveInfo)
            }

            if (matches == null) {
                val authIds = listOfNotNull(usernameId, passwordId, confirmPasswordId).toTypedArray()
                val authIntent = AlphaAutofillAuthActivity.createIntent(
                    context = context,
                    packageName = form.packageName,
                    webDomain = form.webDomain,
                    webScheme = form.webScheme,
                    usernameId = usernameId,
                    passwordId = passwordId,
                    confirmPasswordId = confirmPasswordId,
                    newPasswordId = newPasswordId,
                    isSignUpForm = form.isSignUpForm,
                )
                val pendingIntent = PendingIntent.getActivity(
                    context,
                    authRequestCode.incrementAndGet(),
                    authIntent,
                    PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val presentation = buildPresentation(
                    packageName = context.packageName,
                    title = "Unlock Alpha Password Vault",
                    subtitle = "Check for saved logins",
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
            newPasswordId: AutofillId?,
        ): SaveInfo? {
            if (passwordId != null) {
                val saveType = if (usernameId != null) {
                    SaveInfo.SAVE_DATA_TYPE_USERNAME or SaveInfo.SAVE_DATA_TYPE_PASSWORD
                } else {
                    SaveInfo.SAVE_DATA_TYPE_PASSWORD
                }
                val builder = SaveInfo.Builder(saveType, arrayOf(passwordId))
                val optionalIds = listOfNotNull(usernameId, newPasswordId)
                if (optionalIds.isNotEmpty()) {
                    builder.setOptionalIds(optionalIds.toTypedArray())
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

        internal fun extractStructure(structure: AssistStructure, forSave: Boolean): ExtractedStructure {
            val packageName = structure.activityComponent?.packageName.orEmpty()
            val nodes = mutableListOf<AutofillNodeSnapshot>()
            val idMap = LinkedHashMap<String, AutofillId>()
            var counter = 0

            var complete = true
            fun traverse(
                node: AssistStructure.ViewNode,
                depth: Int,
                parentDomain: String = "",
                parentScheme: String = "",
                parentVisible: Boolean = true,
            ) {
                if (depth > MAX_TRAVERSE_DEPTH || nodes.size >= MAX_TRAVERSE_NODES) {
                    complete = false
                    return
                }
                // Inherit only within a single Android view subtree. A sibling WebView cannot
                // supply a site for a native field or another window.
                val domain = node.webDomain.orEmpty().ifBlank { parentDomain }
                val scheme = node.webScheme.orEmpty().ifBlank { parentScheme }
                val visible = parentVisible && node.visibility == View.VISIBLE
                val autofillId = node.autofillId
                val nodeId = "n-${counter++}"
                if (autofillId != null) {
                    idMap[nodeId] = autofillId
                }

                val htmlAttrs = LinkedHashMap<String, String>()
                val htmlInfo = node.htmlInfo
                htmlInfo?.attributes?.forEach { pair ->
                    val k = pair.first?.trim()?.lowercase().orEmpty()
                    if (k !in credentialAttributes) return@forEach
                    val v = pair.second?.trim().orEmpty()
                    if (v.isNotEmpty()) {
                        htmlAttrs[k] = v
                    }
                }
                val textVal = if (!forSave) "" else runCatching {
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
                        webDomain = domain,
                        webScheme = scheme,
                        htmlTag = htmlInfo?.tag.orEmpty(),
                        htmlAttrs = htmlAttrs,
                        isFocused = node.isFocused,
                        isVisible = visible,
                        isFocusable = node.isFocusable,
                    ),
                )

                val childCount = node.childCount
                for (i in 0 until childCount) {
                    if (!complete) break
                    val child = node.getChildAt(i)
                    if (child == null) {
                        complete = false
                        break
                    }
                    traverse(child, depth + 1, domain, scheme, visible)
                }
            }

            val windowCount = structure.windowNodeCount
            for (i in 0 until windowCount) {
                if (!complete) break
                val root = structure.getWindowNodeAt(i)?.rootViewNode
                if (root == null) {
                    complete = false
                    break
                }
                traverse(root, 0)
            }
            return ExtractedStructure(
                packageName = packageName,
                nodes = if (complete) nodes else emptyList(),
                idMap = if (complete) idMap else emptyMap(),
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
