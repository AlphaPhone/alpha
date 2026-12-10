package ai.alphacompute.os.settings.screens

import ai.alphacompute.nativeipc.LocalAiMode
import ai.alphacompute.nativeipc.LocalAiState
import ai.alphacompute.nativeui.components.AndroidSettingsScaffold
import ai.alphacompute.nativeui.components.SettingsCardGroup
import ai.alphacompute.nativeui.components.SettingsInfoBanner
import ai.alphacompute.nativeui.components.SettingsRadioRow
import ai.alphacompute.nativeui.components.SettingsSectionHeader
import ai.alphacompute.nativeui.components.StatusPill
import ai.alphacompute.nativeui.components.StatusTone
import ai.alphacompute.os.settings.account.AccountBillingUiState
import ai.alphacompute.os.settings.byok.ByokPresets
import ai.alphacompute.os.settings.byok.ProviderKeysUiState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

@Composable
internal fun ProviderKeysScreen(
    state: ProviderKeysUiState,
    accountState: AccountBillingUiState,
    localAiState: LocalAiState,
    onBack: () -> Unit,
    onSelectEngine: (LocalAiMode) -> Unit,
    onSelectLlmProvider: (String) -> Unit,
    onUpdateLlmBaseUrl: (String) -> Unit,
    onUpdateLlmModel: (String) -> Unit,
    onUpdateLlmApiKey: (String) -> Unit,
    onTestLlmKey: () -> Unit,
    onSaveLlmKey: () -> Unit,
    onRemoveLlmKey: () -> Unit,
    onSelectVoiceProvider: (String) -> Unit,
    onUpdateVoiceModelId: (String) -> Unit,
    onUpdateVoiceVoiceId: (String) -> Unit,
    onUpdateVoiceApiKey: (String) -> Unit,
    onTestVoiceKey: () -> Unit,
    onSaveVoiceKey: () -> Unit,
    onRemoveVoiceKey: () -> Unit,
    onOpenLocalAi: () -> Unit = {},
) {
    val busy = state.busyAction != null

    AndroidSettingsScaffold(
        title = "AI engine & API keys",
        onNavigateBack = onBack,
    ) {
        if (!state.errorMessage.isNullOrBlank()) {
            item(key = "byok_error") {
                SettingsInfoBanner(
                    icon = Icons.Rounded.Key,
                    text = state.errorMessage.orEmpty(),
                )
            }
        } else if (!state.statusMessage.isNullOrBlank()) {
            item(key = "byok_status") {
                SettingsInfoBanner(
                    icon = Icons.Rounded.CheckCircle,
                    text = state.statusMessage.orEmpty(),
                )
            }
        }

        item(key = "engine_header") {
            SettingsSectionHeader(title = "Active AI engine")
        }

        item(key = "engine_selector") {
            val cloudSummary = when {
                accountState.plan != null ->
                    "${accountState.plan.planDisplayName} (${accountState.plan.formattedBalance} balance)"
                accountState.isSignedIn ->
                    "Signed in to Alpha Cloud"
                else ->
                    "Sign in to Alpha Cloud for hosted inference & plans"
            }
            val byokSummary = state.savedLlm?.let { saved ->
                "${saved.providerLabel} (${saved.model}) - ${saved.maskedKey}"
            } ?: "Use your own Cerebras, OpenAI, OpenRouter, Anthropic, or custom HTTPS key"
            val localSummary = when {
                localAiState.activeModel != null ->
                    "${localAiState.activeModel?.displayName} active locally"
                localAiState.installedCount > 0 -> {
                    val count = localAiState.installedCount
                    if (count == 1) "1 local model installed" else "$count local models installed"
                }
                else ->
                    "Gemma 4 E2B runs privately offline with zero cloud calls"
            }

            SettingsCardGroup {
                item {
                    SettingsRadioRow(
                        title = "Alpha Cloud",
                        summary = cloudSummary,
                        selected = state.activeMode == LocalAiMode.CLOUD,
                        enabled = !busy,
                        onClick = { onSelectEngine(LocalAiMode.CLOUD) },
                    )
                }
                item {
                    SettingsRadioRow(
                        title = "Bring Your Own Keys (BYOK)",
                        summary = byokSummary,
                        selected = state.activeMode == LocalAiMode.OWN_KEY,
                        enabled = !busy,
                        onClick = { onSelectEngine(LocalAiMode.OWN_KEY) },
                    )
                }
                item {
                    SettingsRadioRow(
                        title = "Local AI (Gemma 4 E2B)",
                        summary = localSummary,
                        selected = state.activeMode == LocalAiMode.LOCAL,
                        enabled = !busy,
                        onClick = { onSelectEngine(LocalAiMode.LOCAL) },
                    )
                }
            }
        }

        if (state.activeMode == LocalAiMode.LOCAL) {
            item(key = "manage_local_models_btn") {
                OutlinedButton(
                    onClick = onOpenLocalAi,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Manage local Gemma 4 models")
                }
            }
        }

        item(key = "llm_key_header") {
            SettingsSectionHeader(title = "LLM API key (BYOK)")
        }

        item(key = "llm_key_card") {
            SettingsCardGroup {
                item {
                    ByokLlmKeyEditorContent(
                        state = state,
                        onSelectLlmProvider = onSelectLlmProvider,
                        onUpdateLlmBaseUrl = onUpdateLlmBaseUrl,
                        onUpdateLlmModel = onUpdateLlmModel,
                        onUpdateLlmApiKey = onUpdateLlmApiKey,
                        onTestLlmKey = onTestLlmKey,
                        onSaveLlmKey = onSaveLlmKey,
                        onRemoveLlmKey = onRemoveLlmKey,
                    )
                }
            }
        }

        item(key = "voice_key_header") {
            SettingsSectionHeader(title = "Voice API key (optional)")
        }

        item(key = "voice_key_card") {
            SettingsCardGroup {
                item {
                    ByokVoiceKeyEditorContent(
                        state = state,
                        onSelectVoiceProvider = onSelectVoiceProvider,
                        onUpdateVoiceModelId = onUpdateVoiceModelId,
                        onUpdateVoiceVoiceId = onUpdateVoiceVoiceId,
                        onUpdateVoiceApiKey = onUpdateVoiceApiKey,
                        onTestVoiceKey = onTestVoiceKey,
                        onSaveVoiceKey = onSaveVoiceKey,
                        onRemoveVoiceKey = onRemoveVoiceKey,
                    )
                }
            }
        }

        item(key = "byok_security_banner") {
            SettingsInfoBanner(
                icon = Icons.Rounded.Shield,
                text = "API keys are encrypted with a hardware-backed Android Keystore AES-256-GCM key in no-backup storage and verified strictly over HTTPS without redirects.",
            )
        }

        item(key = "byok_bottom_spacer") {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ByokLlmKeyEditorContent(
    state: ProviderKeysUiState,
    onSelectLlmProvider: (String) -> Unit,
    onUpdateLlmBaseUrl: (String) -> Unit,
    onUpdateLlmModel: (String) -> Unit,
    onUpdateLlmApiKey: (String) -> Unit,
    onTestLlmKey: () -> Unit,
    onSaveLlmKey: () -> Unit,
    onRemoveLlmKey: () -> Unit,
) {
    val busy = state.busyAction != null
    val activePreset = ByokPresets.findLlm(state.llmProviderId) ?: ByokPresets.LLM_PROVIDERS.first()
    var showKey by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Key,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "LLM Provider",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (state.savedLlm != null) {
                StatusPill(
                    label = state.savedLlm.maskedKey,
                    tone = StatusTone.Ok,
                )
            } else {
                StatusPill(label = "Not set", tone = StatusTone.Neutral)
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ByokPresets.LLM_PROVIDERS.forEach { preset ->
                FilterChip(
                    selected = state.llmProviderId == preset.id,
                    onClick = { onSelectLlmProvider(preset.id) },
                    enabled = !busy,
                    label = { Text(preset.label) },
                )
            }
        }

        OutlinedTextField(
            value = state.llmBaseUrl,
            onValueChange = onUpdateLlmBaseUrl,
            label = { Text("HTTPS Base URL") },
            placeholder = { Text("https://api.openai.com/v1") },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = state.llmModel,
            onValueChange = onUpdateLlmModel,
            label = { Text("Model ID") },
            placeholder = { Text(activePreset.defaultModel.ifBlank { "gpt-4o-mini" }) },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )

        if (activePreset.suggestedModels.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                activePreset.suggestedModels.forEach { modelId ->
                    FilterChip(
                        selected = state.llmModel == modelId,
                        onClick = { onUpdateLlmModel(modelId) },
                        enabled = !busy,
                        label = { Text(modelId) },
                    )
                }
            }
        }

        OutlinedTextField(
            value = state.llmApiKeyInput,
            onValueChange = onUpdateLlmApiKey,
            label = {
                Text(
                    if (state.savedLlm != null) {
                        "API key (leave blank to keep ${state.savedLlm.maskedKey})"
                    } else {
                        "API key"
                    },
                )
            },
            placeholder = { Text(activePreset.keyPlaceholder) },
            singleLine = true,
            enabled = !busy,
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showKey = !showKey }) {
                    Icon(
                        imageVector = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (showKey) "Hide API key" else "Show API key",
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )

        if (!state.llmVerifiedMessage.isNullOrBlank()) {
            Text(
                text = state.llmVerifiedMessage.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onTestLlmKey,
                enabled = !busy && (state.llmApiKeyInput.isNotBlank() || state.savedLlm != null),
                modifier = Modifier.weight(1f),
            ) {
                if (state.busyAction == "test-llm") {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Testing...")
                } else {
                    Text("Test key")
                }
            }
            Button(
                onClick = onSaveLlmKey,
                enabled = !busy && (state.llmApiKeyInput.isNotBlank() || state.savedLlm != null),
                modifier = Modifier.weight(1f),
            ) {
                if (state.busyAction == "save-llm") {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Saving...")
                } else {
                    Text("Verify & save")
                }
            }
        }

        if (state.savedLlm != null) {
            TextButton(
                onClick = onRemoveLlmKey,
                enabled = !busy,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Remove saved LLM key")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ByokVoiceKeyEditorContent(
    state: ProviderKeysUiState,
    onSelectVoiceProvider: (String) -> Unit,
    onUpdateVoiceModelId: (String) -> Unit,
    onUpdateVoiceVoiceId: (String) -> Unit,
    onUpdateVoiceApiKey: (String) -> Unit,
    onTestVoiceKey: () -> Unit,
    onSaveVoiceKey: () -> Unit,
    onRemoveVoiceKey: () -> Unit,
) {
    val busy = state.busyAction != null
    val activePreset = ByokPresets.findVoice(state.voiceProviderId) ?: ByokPresets.VOICE_PROVIDERS.first()
    var showKey by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.RecordVoiceOver,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Voice Provider",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (state.savedVoice != null) {
                StatusPill(
                    label = state.savedVoice.maskedKey,
                    tone = StatusTone.Ok,
                )
            } else {
                StatusPill(label = "Optional", tone = StatusTone.Neutral)
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ByokPresets.VOICE_PROVIDERS.forEach { preset ->
                FilterChip(
                    selected = state.voiceProviderId == preset.id,
                    onClick = { onSelectVoiceProvider(preset.id) },
                    enabled = !busy,
                    label = { Text(preset.label) },
                )
            }
        }

        OutlinedTextField(
            value = state.voiceModelId,
            onValueChange = onUpdateVoiceModelId,
            label = { Text("Voice model") },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = state.voiceVoiceId,
            onValueChange = onUpdateVoiceVoiceId,
            label = { Text("Voice ID / preset") },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )

        if (activePreset.suggestedVoices.size > 1) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                activePreset.suggestedVoices.forEach { voice ->
                    FilterChip(
                        selected = state.voiceVoiceId == voice,
                        onClick = { onUpdateVoiceVoiceId(voice) },
                        enabled = !busy,
                        label = { Text(voice) },
                    )
                }
            }
        }

        OutlinedTextField(
            value = state.voiceApiKeyInput,
            onValueChange = onUpdateVoiceApiKey,
            label = {
                Text(
                    if (state.savedVoice != null) {
                        "Voice API key (leave blank to keep ${state.savedVoice.maskedKey})"
                    } else {
                        "Voice API key"
                    },
                )
            },
            placeholder = { Text(activePreset.keyPlaceholder) },
            singleLine = true,
            enabled = !busy,
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showKey = !showKey }) {
                    Icon(
                        imageVector = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (showKey) "Hide voice API key" else "Show voice API key",
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )

        if (!state.voiceVerifiedMessage.isNullOrBlank()) {
            Text(
                text = state.voiceVerifiedMessage.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onTestVoiceKey,
                enabled = !busy && (state.voiceApiKeyInput.isNotBlank() || state.savedVoice != null),
                modifier = Modifier.weight(1f),
            ) {
                if (state.busyAction == "test-voice") {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Testing...")
                } else {
                    Text("Test key")
                }
            }
            Button(
                onClick = onSaveVoiceKey,
                enabled = !busy && (state.voiceApiKeyInput.isNotBlank() || state.savedVoice != null),
                modifier = Modifier.weight(1f),
            ) {
                if (state.busyAction == "save-voice") {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Saving...")
                } else {
                    Text("Verify & save")
                }
            }
        }

        if (state.savedVoice != null) {
            TextButton(
                onClick = onRemoveVoiceKey,
                enabled = !busy,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Remove saved voice key")
            }
        }
    }
}
