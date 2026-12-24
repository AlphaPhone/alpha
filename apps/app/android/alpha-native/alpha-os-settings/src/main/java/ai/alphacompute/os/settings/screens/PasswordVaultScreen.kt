package ai.alphacompute.os.settings.screens

import ai.alphacompute.nativeui.components.AndroidSettingsScaffold
import ai.alphacompute.nativeui.components.SettingsActionRow
import ai.alphacompute.nativeui.components.SettingsCardGroup
import ai.alphacompute.nativeui.components.SettingsInfoBanner
import ai.alphacompute.nativeui.components.SettingsSectionHeader
import ai.alphacompute.nativeui.components.StatusPill
import ai.alphacompute.nativeui.components.StatusTone
import ai.alphacompute.os.settings.vault.AlphaVaultContract
import ai.alphacompute.os.settings.vault.PasswordVaultUiState
import ai.alphacompute.os.settings.vault.VaultCredentialDraft
import ai.alphacompute.os.settings.vault.VaultCredentialRecord
import ai.alphacompute.os.settings.vault.VaultRow
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Password
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

internal class VaultAuthentication(private val selected: () -> Boolean, private val lockVault: () -> Unit) {
    class Request(val unlock: Boolean, val cancel: () -> Unit) {
        var reply: (() -> Unit)? = null
    }

    private var pending: Request? = null
    private var resumed = false
    private var retired = false

    fun active() = !retired && selected()

    fun current() = resumed && active()

    fun begin(unlock: Boolean, cancel: () -> Unit): Request? {
        if (!current() || pending != null) return null
        return Request(unlock, cancel).also { pending = it }
    }

    fun answer(request: Request, reply: () -> Unit) {
        if (request !== pending || request.reply != null) return
        if (!selected()) return close()
        request.reply = reply
        deliver()
    }

    private fun deliver() {
        val reply = pending?.reply ?: return
        if (!current()) return
        pending = null
        reply()
    }

    fun resume(beforeReply: () -> Unit = {}) {
        resumed = true
        if (!current()) return
        beforeReply()
        deliver()
    }

    fun pause() {
        resumed = false
        if (!selected()) close()
    }

    fun stop() {
        pause()
        if (!retired && pending?.unlock != true) lock()
    }

    private fun cancel() {
        val previous = pending
        pending = null
        runCatching { previous?.cancel?.invoke() }
    }

    fun cancelRow() {
        if (pending?.unlock == false) cancel()
    }

    fun lock() {
        cancel()
        lockVault()
    }

    fun close() {
        if (retired) return
        retired = true
        lock()
    }
}

// spec/app/passwords/index.md, "Story: Unlock my passwords"
internal class VaultWindowProtection {
    private var holders = 0
    private var added = false

    fun acquire(alreadySecure: Boolean, setSecure: (Boolean) -> Unit): AutoCloseable {
        if (holders == 0) {
            added = !alreadySecure
            if (added) setSecure(true)
        }
        holders++
        var release: ((Boolean) -> Unit)? = setSecure
        return AutoCloseable {
            val update = release ?: return@AutoCloseable
            release = null
            if (--holders == 0 && added) update(false)
        }
    }
}

@Composable
internal fun PasswordVaultScreen(
    protection: VaultWindowProtection,
    state: PasswordVaultUiState,
    current: () -> Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onUnlockAuthenticated: (() -> Boolean) -> Unit,
    onAuthenticationFailed: (String) -> Unit,
    onLockVault: () -> Unit,
    onRevealAuthenticated: (VaultRow) -> Unit,
    onHidePassword: (String) -> Unit,
    onCopyPassword: (String, Int, Long) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onOpenNewEntry: () -> Unit,
    onOpenEditEntry: (VaultRow, Boolean) -> Unit,
    onUpdateDraft: ((VaultCredentialDraft) -> VaultCredentialDraft) -> Unit,
    onGeneratePassword: () -> Unit,
    onSaveDraft: (Long) -> Unit,
    onDismissEditor: () -> Unit,
    onDeleteEntry: (VaultRow) -> Unit,
    onOpenAutofillSettings: (preferProton: Boolean) -> Unit,
    onOpenCredentialProviderSettings: () -> Unit,
    onOpenSecurityLockSettings: () -> Unit,
    onOpenProtonPass: () -> Unit,
    onInstallProtonPass: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val auth = remember(lifecycleOwner, current) { VaultAuthentication(current, onLockVault) }
    val visit = state.unlockVisit
    var deleteTarget by remember(auth, state.unlocked, visit) { mutableStateOf<VaultRow?>(null) }

    val window = context.findActivity()?.window
    DisposableEffect(window, protection) {
        val lease = window?.let { host ->
            val secure = WindowManager.LayoutParams.FLAG_SECURE
            protection.acquire((host.attributes.flags and secure) != 0) { enabled ->
                if (enabled) host.addFlags(secure) else host.clearFlags(secure)
            }
        }
        onDispose { lease?.close() }
    }

    DisposableEffect(auth) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> auth.pause()
                Lifecycle.Event.ON_STOP -> auth.stop()
                Lifecycle.Event.ON_RESUME -> auth.resume(onRefresh)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            auth.close()
        }
    }

    val unlocked = state.unlocked
    DisposableEffect(auth, unlocked, visit) {
        onDispose { if (unlocked) auth.cancelRow() }
    }

    fun authenticateAndRun(
        title: String,
        subtitle: String,
        unlock: Boolean = false,
        onSuccess: () -> Unit,
    ) {
        if (!state.autofill.deviceSecure) {
            onAuthenticationFailed("Set a screen lock (PIN, pattern, or biometric) in Android Security Settings first.")
            return
        }
        val cancellation = CancellationSignal()
        val request = auth.begin(unlock, cancellation::cancel) ?: return
        launchBiometricOrDeviceAuth(
            context = context,
            cancellation = cancellation,
            title = title,
            subtitle = subtitle,
            onSuccess = { auth.answer(request, onSuccess) },
            onFailure = { reason -> auth.answer(request) { onAuthenticationFailed(reason) } },
        )
    }

    deleteTarget?.let { row ->
        val target = state.resolve(row) ?: return@let
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete saved credential?") },
            text = {
                Text("Permanently remove ${target.label} (${target.username.ifBlank { target.website }}) from this device's encrypted vault?")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (auth.current() && deleteTarget === row) {
                            deleteTarget = null
                            onDeleteEntry(row)
                        }
                    },
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    state.editorDraft?.let { draft ->
        VaultCredentialEditorDialog(
            draft = draft,
            onUpdateDraft = onUpdateDraft,
            onGeneratePassword = onGeneratePassword,
            onSave = { if (auth.current()) onSaveDraft(visit) },
            onDismiss = onDismissEditor,
        )
    }

    AndroidSettingsScaffold(
        title = "Password vault",
        onNavigateBack = onBack,
        actions = {
            if (state.unlocked) {
                IconButton(onClick = auth::lock) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = "Lock vault",
                    )
                }
            }
            IconButton(onClick = onRefresh, enabled = !state.loading) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Refresh autofill status",
                )
            }
        },
    ) {
        item(key = "vault_hero") {
            SettingsCardGroup {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (state.unlocked) Icons.Rounded.LockOpen else Icons.Rounded.Lock,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (state.unlocked) "Alpha Password Vault" else "Vault locked",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = when {
                                        !state.autofill.deviceSecure ->
                                            "Screen lock required before unlocking hardware-encrypted credentials."
                                        state.unlocked -> {
                                            val count = state.entries.size
                                            val label = if (count == 1) "1 saved password" else "$count saved passwords"
                                            "$label - Hardware-encrypted"
                                        }
                                        else ->
                                            "Authenticate with biometrics or device PIN to view or edit saved credentials."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            StatusPill(
                                label = when {
                                    !state.autofill.deviceSecure -> "No lock"
                                    state.unlocked -> "Unlocked"
                                    else -> "Locked"
                                },
                                tone = when {
                                    !state.autofill.deviceSecure -> StatusTone.Warn
                                    state.unlocked -> StatusTone.Ok
                                    else -> StatusTone.Neutral
                                },
                            )
                        }

                        if (!state.errorMessage.isNullOrBlank()) {
                            Text(
                                text = state.errorMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else if (!state.statusMessage.isNullOrBlank()) {
                            Text(
                                text = state.statusMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        if (!state.autofill.deviceSecure) {
                            Button(
                                onClick = onOpenSecurityLockSettings,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Security,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Set screen lock")
                            }
                        } else if (!state.unlocked) {
                            Button(
                                onClick = {
                                    authenticateAndRun(
                                        title = AlphaVaultContract.UNLOCK_TITLE,
                                        subtitle = AlphaVaultContract.UNLOCK_SUBTITLE,
                                        unlock = true,
                                        onSuccess = { onUnlockAuthenticated(auth::active) },
                                    )
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Fingerprint,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Unlock vault")
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Button(
                                    onClick = onOpenNewEntry,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Add credential")
                                }
                                OutlinedButton(
                                    onClick = auth::lock,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Lock,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Lock now")
                                }
                            }
                        }
                    }
                }
            }
        }

        if (state.unlocked) {
            item(key = "vault_entries_header") {
                SettingsSectionHeader(title = "Saved credentials")
            }

            if (state.entries.isNotEmpty()) {
                item(key = "vault_search") {
                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = onSearchQueryChange,
                        placeholder = { Text("Search by site, app, or username") },
                        leadingIcon = {
                            Icon(imageVector = Icons.Rounded.Search, contentDescription = null)
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp),
                    )
                }
            }

            if (state.visibleEntries.isEmpty()) {
                item(key = "vault_empty") {
                    SettingsCardGroup {
                        item {
                            SettingsActionRow(
                                title = if (state.entries.isEmpty()) {
                                    "No saved credentials yet"
                                } else {
                                    "No credentials match \"${state.searchQuery}\""
                                },
                                summary = if (state.entries.isEmpty()) {
                                    "Tap Add credential to encrypt a login under Android Keystore."
                                } else {
                                    "Clear or adjust your search query."
                                },
                                leadingIcon = Icons.Rounded.Password,
                                onClick = if (state.entries.isEmpty()) onOpenNewEntry else null,
                            )
                        }
                    }
                }
            } else {
                item(key = "vault_entries_group") {
                    SettingsCardGroup {
                        state.visibleEntries.forEach { entry ->
                            val row = state.row(entry)
                            val isRevealed = row.id in state.revealedEntryIds
                            item {
                                VaultEntryRow(
                                    entry = entry,
                                    revealed = isRevealed,
                                    onRequestReveal = {
                                        authenticateAndRun(
                                            title = "Reveal password",
                                            subtitle = "Verify your identity to view this password.",
                                            onSuccess = { onRevealAuthenticated(row) },
                                        )
                                    },
                                    onHide = { onHidePassword(row.id) },
                                    onCopyPassword = {
                                        if (isRevealed) {
                                            onCopyPassword(row.id, row.revision, row.visit)
                                        } else {
                                            authenticateAndRun(
                                                title = "Copy password",
                                                subtitle = "Verify your identity to copy this password.",
                                                onSuccess = { onCopyPassword(row.id, row.revision, row.visit) },
                                            )
                                        }
                                    },
                                    onEdit = {
                                        if (isRevealed) {
                                            onOpenEditEntry(row, false)
                                        } else {
                                            authenticateAndRun(
                                                title = "Edit credential",
                                                subtitle = "Verify your identity to edit this password.",
                                                onSuccess = { onOpenEditEntry(row, true) },
                                            )
                                        }
                                    },
                                    onDelete = { deleteTarget = row },
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "autofill_header") {
            SettingsSectionHeader(title = "Autofill")
        }

        item(key = "autofill_group") {
            val isAlphaAutofillActive = state.autofill.autofillSelection == "this-app"
            val autofillLabel = when (state.autofill.autofillSelection) {
                "this-app" -> "Active"
                "alpha-core" -> "Alpha Core"
                "proton" -> "Proton Pass"
                "other" -> state.autofill.autofillServicePackage.ifBlank { "Other" }
                "none" -> "Off"
                else -> "Off"
            }
            val autofillTone = when (state.autofill.autofillSelection) {
                "this-app", "proton" -> StatusTone.Ok
                "alpha-core", "other" -> StatusTone.Active
                else -> StatusTone.Neutral
            }
            val autofillSummary = when {
                !state.autofill.autofillSupported ->
                    "Autofill is not supported on this device"
                isAlphaAutofillActive ->
                    "Alpha Password Vault fills and saves logins across apps and browsers"
                state.autofill.autofillSelection == "alpha-core" ->
                    "Switch to Alpha Password Vault to fill and save logins from this vault"
                state.autofill.autofillSelection == "proton" ->
                    "Proton Pass is active. Switch to Alpha Password Vault anytime."
                state.autofill.autofillSelection == "other" ->
                    "Active provider: ${state.autofill.autofillServicePackage.ifBlank { "Other service" }}"
                else ->
                    "Enable Alpha Password Vault to fill and save logins across apps and browsers"
            }
            val credLabel = when (state.autofill.credentialManagerStatus) {
                "held" -> "Alpha active"
                "configured" -> "Configured"
                "available" -> "Ready"
                "system-managed" -> "Android 14+"
                "android-14-required" -> "API 34+"
                else -> "Unavailable"
            }
            val credTone = when (state.autofill.credentialManagerStatus) {
                "held", "configured" -> StatusTone.Ok
                "available", "system-managed" -> StatusTone.Active
                else -> StatusTone.Neutral
            }
            SettingsCardGroup {
                item {
                    SettingsActionRow(
                        title = "Autofill service",
                        summary = autofillSummary,
                        leadingIcon = Icons.Rounded.Key,
                        showChevron = true,
                        onClick = { onOpenAutofillSettings(false) },
                        trailingContent = {
                            StatusPill(label = autofillLabel, tone = autofillTone)
                        },
                    )
                }
                if (state.autofill.autofillSupported) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                        ) {
                            if (isAlphaAutofillActive) {
                                OutlinedButton(
                                    onClick = { onOpenAutofillSettings(false) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Change autofill service")
                                }
                            } else {
                                Button(
                                    onClick = { onOpenAutofillSettings(false) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Key,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Enable Alpha autofill")
                                }
                            }
                        }
                    }
                }
                item {
                    SettingsActionRow(
                        title = "Passkey providers",
                        summary = if (state.autofill.credentialManagerSupported) {
                            "Manage Android passkey and sign-in providers"
                        } else {
                            "Passkey providers require Android 14 or newer"
                        },
                        leadingIcon = Icons.Rounded.Security,
                        showChevron = true,
                        onClick = onOpenCredentialProviderSettings,
                        trailingContent = {
                            StatusPill(label = credLabel, tone = credTone)
                        },
                    )
                }
                item {
                    val coreSummary = when {
                        state.autofill.coreVaultAvailable == true ->
                            "Encrypted vault ready on this device"
                        state.autofill.coreVaultReason == "no-screen-lock" ->
                            "Set a screen lock to unlock saved passwords"
                        else ->
                            "Stored encrypted on this device with no cloud backup"
                    }
                    SettingsActionRow(
                        title = "Vault security",
                        summary = coreSummary,
                        leadingIcon = Icons.Rounded.Shield,
                        trailingContent = {
                            StatusPill(
                                label = if (state.autofill.deviceSecure) "Protected" else "Lock needed",
                                tone = if (state.autofill.deviceSecure) StatusTone.Ok else StatusTone.Warn,
                            )
                        },
                    )
                }
            }
        }

        item(key = "proton_header") {
            SettingsSectionHeader(title = "Verified third-party provider")
        }

        item(key = "proton_group") {
            val installLabel = when (state.protonPass.installation) {
                "installed" -> "Verified"
                "disabled" -> "Disabled"
                "absent" -> "Not installed"
                "unrecognized-publisher" -> "Unrecognized"
                else -> "Unknown"
            }
            val installTone = when (state.protonPass.installation) {
                "installed" -> StatusTone.Ok
                "disabled" -> StatusTone.Warn
                "unrecognized-publisher" -> StatusTone.Error
                else -> StatusTone.Neutral
            }
            val protonSelected = state.protonPass.selection == "proton" && state.protonPass.isVerifiedInstalled
            SettingsCardGroup {
                item {
                    SettingsActionRow(
                        title = "Proton Pass",
                        summary = when (state.protonPass.installation) {
                            "installed" -> "Publisher signing certificate verified"
                            "unrecognized-publisher" -> "Installed package does not match Proton's pinned signing root"
                            "disabled" -> "Proton Pass is installed but disabled"
                            "absent" -> "Optional external password manager verified by signing certificate"
                            else -> "Tap refresh to check Proton Pass installation status"
                        },
                        leadingIcon = Icons.Rounded.Shield,
                        trailingContent = {
                            StatusPill(
                                label = if (protonSelected) "Selected" else installLabel,
                                tone = if (protonSelected) StatusTone.Ok else installTone,
                            )
                        },
                    )
                }
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (state.protonPass.isVerifiedInstalled) {
                            OutlinedButton(
                                onClick = onOpenProtonPass,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Open Proton")
                            }
                            Button(
                                onClick = { onOpenAutofillSettings(true) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Choose autofill")
                            }
                        } else {
                            if (state.protonPass.installation == "absent") {
                                OutlinedButton(
                                    onClick = onInstallProtonPass,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Download Proton Pass")
                                }
                            }
                            OutlinedButton(
                                onClick = { onOpenAutofillSettings(false) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Autofill settings")
                            }
                        }
                    }
                }
            }
        }

        item(key = "vault_footer") {
            SettingsInfoBanner(
                icon = Icons.Rounded.Shield,
                text = "Credentials stay encrypted on this device, protected from screenshots, auto-locked in the background, and masked in clipboard previews.",
            )
        }

        item(key = "vault_bottom_spacer") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun VaultEntryRow(
    entry: VaultCredentialRecord,
    revealed: Boolean,
    onRequestReveal: () -> Unit,
    onHide: () -> Unit,
    onCopyPassword: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.label,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = listOf(entry.username, entry.website)
                    .filter { it.isNotBlank() }
                    .joinToString(" - ")
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row {
                IconButton(onClick = onEdit) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = "Edit credential",
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = "Delete credential",
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        Text(
            text = if (revealed) entry.password else "****************",
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            color = if (revealed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        if (entry.notes.isNotBlank()) {
            Text(
                text = entry.notes,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = if (revealed) onHide else onRequestReveal,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = if (revealed) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (revealed) "Hide" else "Reveal")
            }
            OutlinedButton(
                onClick = onCopyPassword,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Copy password")
            }
        }
    }
}

@Composable
private fun VaultCredentialEditorDialog(
    draft: VaultCredentialDraft,
    onUpdateDraft: ((VaultCredentialDraft) -> VaultCredentialDraft) -> Unit,
    onGeneratePassword: () -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    var showPassword by remember(draft.editingId) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (draft.editingId != null) "Edit credential" else "Add credential")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = draft.label,
                    onValueChange = { value -> onUpdateDraft { it.copy(label = value) } },
                    label = { Text("Name (e.g. GitHub)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.website,
                    onValueChange = { value -> onUpdateDraft { it.copy(website = value) } },
                    label = { Text("Website or domain") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.username,
                    onValueChange = { value -> onUpdateDraft { it.copy(username = value) } },
                    label = { Text("Username or email") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.password,
                    onValueChange = { value -> onUpdateDraft { it.copy(password = value) } },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showPassword) "Hide password" else "Show password",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = onGeneratePassword,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoFixHigh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Generate strong password")
                }
                OutlinedTextField(
                    value = draft.notes,
                    onValueChange = { value -> onUpdateDraft { it.copy(notes = value) } },
                    label = { Text("Notes (optional)") },
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onSave) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext?.findActivity()
    else -> null
}

private fun launchBiometricOrDeviceAuth(
    context: Context,
    cancellation: CancellationSignal,
    title: String,
    subtitle: String,
    onSuccess: () -> Unit,
    onFailure: (String) -> Unit,
) {
    runCatching {
        val builder = BiometricPrompt.Builder(context)
            .setTitle(title)
            .setSubtitle(subtitle)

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

        val prompt = builder.build()
        val executor = context.mainExecutor
        prompt.authenticate(
            cancellation,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    onFailure("Authentication was not completed.")
                }
            },
        )
    }.onFailure {
        onFailure("Biometric authentication is unavailable on this device.")
    }
}
