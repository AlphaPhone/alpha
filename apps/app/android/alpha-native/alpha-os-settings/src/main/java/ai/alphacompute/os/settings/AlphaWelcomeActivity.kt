package ai.alphacompute.os.settings

import ai.alphacompute.ipc.HostedInference
import ai.alphacompute.nativeipc.LocalAiJsonParser
import ai.alphacompute.nativeipc.LocalAiMeteredPrompt
import ai.alphacompute.nativeipc.LocalAiMode
import ai.alphacompute.nativeipc.LocalAiModelItem
import ai.alphacompute.nativeipc.LocalAiState
import ai.alphacompute.nativeui.components.StatusPill
import ai.alphacompute.nativeui.components.StatusTone
import ai.alphacompute.nativeui.theme.AlphaNativeTheme
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.os.settings.account.AccountBillingUiState
import ai.alphacompute.os.settings.byok.ByokPresets
import ai.alphacompute.os.settings.byok.HttpProviderKeyVerifier
import ai.alphacompute.os.settings.byok.ProviderKeysUiState
import ai.alphacompute.os.settings.oobe.AlphaOobeContract
import ai.alphacompute.os.settings.oobe.OobeAiOption
import ai.alphacompute.os.settings.oobe.OobeDeviceBasics
import ai.alphacompute.os.settings.oobe.OobeNavigationMode
import ai.alphacompute.os.settings.oobe.OobeStep
import ai.alphacompute.os.settings.oobe.OobeUiState
import ai.alphacompute.os.settings.screens.ByokLlmKeyEditorContent
import ai.alphacompute.os.settings.screens.PlanSwitchDialog
import ai.alphacompute.os.settings.screens.ByokVoiceKeyEditorContent
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Redeem
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SimCard
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val OledBlack = ComposeColor(0xFF000000)
private val ObsidianSurface = ComposeColor(0xFF0B0B0B)
private val ObsidianCard = ComposeColor(0xFF141414)
private val HairlineBorder = ComposeColor(0xFF262626)
private val AlphaAccent = ComposeColor(0xFFFFFFFF)
private val AlphaCobalt = ComposeColor(0xFF0000FF)
private val MutedText = ComposeColor(0xFF8F8F8F)

class AlphaWelcomeActivity : ComponentActivity() {
    private val viewModel: AlphaOsSettingsViewModel by viewModels()
    private var autoLaunched by mutableStateOf(false)
    private var resumedFromBrowserReturn by mutableStateOf(false)
    private var provisionMode by mutableStateOf(false)
    private var stopConnectivityObserver: (() -> Unit)? = null

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        viewModel.refreshOobePermissions()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        autoLaunched = intent?.getBooleanExtra(AlphaOobeContract.EXTRA_AUTO_LAUNCH, false) == true
        resumedFromBrowserReturn = intent?.getBooleanExtra(AlphaOobeContract.EXTRA_RESUME_RETURN, false) == true
        provisionMode = savedInstanceState?.getBoolean(STATE_PROVISION_MODE, false) == true ||
            intent?.getBooleanExtra(AlphaOobeContract.EXTRA_PROVISION_MODE, false) == true
        viewModel.setOobeProvisionMode(provisionMode)
        if (savedInstanceState == null) {
            if (!resumedFromBrowserReturn) {
                viewModel.resetOobeToWelcomePreview()
            }
            viewModel.refreshAccountBilling()
            viewModel.refreshLocalAiStatus()
        }

        setContent {
            val osState by viewModel.uiState.collectAsStateWithLifecycle()
            val accountState by viewModel.accountState.collectAsStateWithLifecycle()
            val session by viewModel.residentSession.collectAsStateWithLifecycle()
            val provider = key(session) { session?.inferenceProvider?.collectAsStateWithLifecycle()?.value }
            val providerKeysState by viewModel.providerKeysState.collectAsStateWithLifecycle()
            val oobeState by viewModel.oobeState.collectAsStateWithLifecycle()

            LaunchedEffect(oobeState.step, oobeState.deviceBasics.networkConnected) {
                if (oobeState.step == OobeStep.SIGN_IN && oobeState.deviceBasics.networkConnected &&
                    !accountState.isSignedIn && accountState.emailSignIn.attemptId == null && !accountState.emailSignIn.busy) {
                    viewModel.refreshAccountBilling()
                }
            }

            LaunchedEffect(
                autoLaunched,
                provisionMode,
                resumedFromBrowserReturn,
                accountState.loaded,
                accountState.isSignedIn,
                osState.localAi.loaded,
                osState.localAi.activeModel,
                osState.localAi.activeStatus,
                osState.localAi.mode,
                osState.localAi.brokerConnected,
                osState.localAi.engineAvailable,
                providerKeysState.coreBridgeSynced,
                providerKeysState.activeMode,
                provider,
            ) {
                val alreadyConfigured = accountState.isSignedIn ||
                    readyChatModel(osState.localAi) != null ||
                    configuredEngine(OobeAiOption.BYOK, accountState, providerKeysState, osState.localAi, provider) != null
                if (autoLaunched && !provisionMode && !resumedFromBrowserReturn && alreadyConfigured && oobeState.step == OobeStep.WELCOME) {
                    viewModel.markAlreadyConfiguredAndSuppressFirstBoot()
                    finish()
                }
            }

            BackHandler(enabled = provisionMode || oobeState.step != OobeStep.WELCOME) {
                if (oobeState.step != OobeStep.WELCOME) {
                    viewModel.previousOobeStep()
                }
            }

            AlphaNativeTheme(
                themeMode = AlphaThemeMode.InkDark,
                systemDarkTheme = true,
            ) {
                val reviewed = accountState
                val codeVisit = remember(oobeState.step, oobeState.selectedAiOption) { mutableStateOf<Any?>(null) }
                LifecycleResumeEffect(codeVisit) {
                    codeVisit.value = Any()
                    onPauseOrDispose { codeVisit.value = null }
                }
                if (oobeState.step == OobeStep.POWER_AI && oobeState.selectedAiOption == OobeAiOption.BYOK) {
                    LifecycleResumeEffect(viewModel) {
                        onPauseOrDispose { viewModel.retireProviderInput() }
                    }
                }
                val visit = codeVisit.value
                val codeCurrent = {
                    visit != null && codeVisit.value === visit && hasWindowFocus() && viewModel.oobeState.value.let {
                        it.step == OobeStep.POWER_AI && it.selectedAiOption == OobeAiOption.ALPHA_CLOUD
                    }
                }
                if (oobeState.step == OobeStep.POWER_AI && oobeState.selectedAiOption == OobeAiOption.ALPHA_CLOUD) {
                    PlanSwitchDialog(reviewed.planSwitch, viewModel::decidePlanSwitch, viewModel::leaveBilling)
                }
                AlphaWelcomeWizardScreen(
                    oobeState = oobeState,
                    provider = provider,
                    accountState = accountState,
                    providerKeysState = providerKeysState,
                    localAiState = osState.localAi,
                    onBeginSetup = viewModel::beginOobeSetup,
                    onOpenLanguageSettings = { viewModel.openOobeLanguageSettings() },
                    onOpenDateTimeSettings = { viewModel.openOobeDateTimeSettings() },
                    onOpenWifiSettings = { viewModel.openOobeWifiSettings() },
                    onOpenSimSettings = { viewModel.openOobeSimSettings() },
                    onOpenAccessibilitySettings = { viewModel.openOobeAccessibilitySettings() },
                    onOpenScreenLockSetup = { viewModel.openOobeScreenLockSetup() },
                    onOpenBiometricEnroll = { viewModel.openOobeBiometricEnroll() },
                    onSkipScreenLock = viewModel::skipOobeScreenLock,
                    onNextStep = viewModel::nextOobeStep,
                    onPreviousStep = viewModel::previousOobeStep,
                    onGoToStep = viewModel::goToOobeStep,
                    onSkipSignIn = viewModel::skipOobeSignIn,
                    onStartGoogleSignIn = viewModel::startWelcomeGoogleSignIn,
                    onSendEmailCode = viewModel::sendEmailSignInCode,
                    onRetrySms = viewModel::retrySmsCode,
                    onVerifyEmailCode = viewModel::verifyEmailSignInCode,
                    onCloseEmailForm = viewModel::closeEmailSignInForm,
                    onSelectAiOption = { option ->
                        viewModel.selectOobeAiOption(option)
                        when (option) {
                            OobeAiOption.ALPHA_CLOUD -> viewModel.selectAiEngine(LocalAiMode.CLOUD)
                            OobeAiOption.BYOK -> viewModel.selectAiEngine(LocalAiMode.OWN_KEY)
                            OobeAiOption.LOCAL_AI -> viewModel.refreshLocalAiStatus()
                        }
                    },
                    onChoosePlan = { viewModel.chooseBillingPlan(it, reviewed) },
                    onCheckPayment = { viewModel.checkPayment(reviewed) },
                    onOpenBillingPortal = { viewModel.openBillingPortal(reviewed) },
                    onRefreshAccount = viewModel::refreshAccountBilling,
                    onRedeemCode = { viewModel.redeemSubscriptionCode(it, reviewed, codeCurrent) },
                    onApplyReferralCode = { viewModel.applyReferralCode(it, reviewed, codeCurrent) },
                    onSelectLlmProvider = viewModel::selectByokLlmProvider,
                    onUpdateLlmBaseUrl = viewModel::updateByokLlmBaseUrl,
                    onUpdateLlmModel = viewModel::updateByokLlmModel,
                    onUpdateLlmApiKey = viewModel::updateByokLlmApiKey,
                    onTestLlmKey = viewModel::testByokLlmConnection,
                    onSaveLlmKey = viewModel::saveByokLlmKey,
                    onRemoveLlmKey = viewModel::removeByokLlmKey,
                    onSelectVoiceProvider = viewModel::selectByokVoiceProvider,
                    onUpdateVoiceModelId = viewModel::updateByokVoiceModelId,
                    onUpdateVoiceVoiceId = viewModel::updateByokVoiceVoiceId,
                    onUpdateVoiceApiKey = viewModel::updateByokVoiceApiKey,
                    onTestVoiceKey = viewModel::testByokVoiceConnection,
                    onSaveVoiceKey = viewModel::saveByokVoiceKey,
                    onRemoveVoiceKey = viewModel::removeByokVoiceKey,
                    onDownloadLocalModel = viewModel::downloadLocalAiModel,
                    onDismissMeteredPrompt = viewModel::dismissMeteredDownloadPrompt,
                    onCancelLocalDownload = viewModel::cancelLocalAiDownload,
                    onActivateLocalModel = viewModel::activateLocalAiModel,
                    onRefreshLocalAi = viewModel::refreshLocalAiStatus,
                    onConnectGoogle = {
                        viewModel.connectGoogleAccount(null, reviewed.signIn) {
                            visit != null && codeVisit.value === visit && hasWindowFocus() &&
                                viewModel.oobeState.value.step == OobeStep.CONNECT_ESSENTIALS
                        }
                    },
                    onRequestMicPermission = {
                        if (!viewModel.openOobeMicPermissionSettings()) {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onRequestOverlayPermission = {
                        viewModel.openOobeOverlaySettings()
                    },
                    onSelectTheme = { mode ->
                        viewModel.selectOobeTheme(mode)
                    },
                    onSelectNavigationMode = { navMode ->
                        viewModel.selectOobeNavigationMode(navMode)
                    },
                    onFinishAndGoHome = {
                        if (provisionMode) {
                            viewModel.completeOobeForProvision()
                            val (themeWireId, navWireId) = viewModel.buildOobeProvisionResultExtras()
                            val resultIntent = Intent()
                                .putExtra(AlphaOobeContract.EXTRA_RESULT_THEME_MODE, themeWireId)
                                .putExtra(AlphaOobeContract.EXTRA_RESULT_NAV_MODE, navWireId)
                            setResult(Activity.RESULT_OK, resultIntent)
                            finish()
                        } else if (viewModel.completeOobeAndGoHome()) {
                            finish()
                        }
                    },
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_PROVISION_MODE, provisionMode)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        autoLaunched = intent.getBooleanExtra(AlphaOobeContract.EXTRA_AUTO_LAUNCH, false)
        resumedFromBrowserReturn = intent.getBooleanExtra(AlphaOobeContract.EXTRA_RESUME_RETURN, false)
        if (intent.getBooleanExtra(AlphaOobeContract.EXTRA_PROVISION_MODE, false)) {
            provisionMode = true
        } else if (!resumedFromBrowserReturn) {
            provisionMode = false
        }
        viewModel.setOobeProvisionMode(provisionMode)
        if (!autoLaunched && !resumedFromBrowserReturn && !provisionMode) {
            viewModel.resetOobeToWelcomePreview()
        }
    }

    override fun onStart() {
        super.onStart()
        stopConnectivityObserver?.invoke()
        stopConnectivityObserver = viewModel.observeOobeConnectivity()
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshOobePermissions()
        viewModel.refreshOobeDeviceBasics()
        viewModel.refreshOobeSecurityStatus()
        viewModel.onSettingsResumed()
    }

    override fun onStop() {
        stopConnectivityObserver?.invoke()
        stopConnectivityObserver = null
        super.onStop()
    }

    companion object {
        private const val STATE_PROVISION_MODE = "alpha_oobe_provision_mode"
    }
}

@Composable
private fun AlphaWelcomeWizardScreen(
    oobeState: OobeUiState,
    provider: HostedInference?,
    accountState: AccountBillingUiState,
    providerKeysState: ProviderKeysUiState,
    localAiState: LocalAiState,
    onBeginSetup: () -> Unit,
    onOpenLanguageSettings: () -> Unit,
    onOpenDateTimeSettings: () -> Unit,
    onOpenWifiSettings: () -> Unit,
    onOpenSimSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenScreenLockSetup: () -> Unit,
    onOpenBiometricEnroll: () -> Unit,
    onSkipScreenLock: () -> Unit,
    onNextStep: () -> Unit,
    onPreviousStep: () -> Unit,
    onGoToStep: (OobeStep) -> Unit,
    onSkipSignIn: () -> Unit,
    onStartGoogleSignIn: () -> Unit,
    onSendEmailCode: (String) -> Unit,
    onRetrySms: () -> Unit,
    onVerifyEmailCode: (String) -> Unit,
    onCloseEmailForm: () -> Unit,
    onSelectAiOption: (OobeAiOption) -> Unit,
    onChoosePlan: (String) -> Unit,
    onCheckPayment: () -> Unit,
    onOpenBillingPortal: () -> Unit,
    onRefreshAccount: () -> Unit,
    onRedeemCode: (String) -> Unit,
    onApplyReferralCode: (String) -> Unit,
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
    onDownloadLocalModel: (String, Boolean) -> Unit,
    onDismissMeteredPrompt: (LocalAiMeteredPrompt) -> Unit,
    onCancelLocalDownload: (String) -> Unit,
    onActivateLocalModel: (String) -> Unit,
    onRefreshLocalAi: () -> Unit,
    onConnectGoogle: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onSelectTheme: (AlphaThemeMode) -> Unit,
    onSelectNavigationMode: (OobeNavigationMode) -> Unit,
    onFinishAndGoHome: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = OledBlack,
        contentColor = ComposeColor.White,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            if (oobeState.step != OobeStep.WELCOME) {
                WizardTopProgressBar(
                    step = oobeState.step,
                    stepNumber = oobeState.stepNumber,
                    totalSteps = oobeState.totalSteps,
                )
            }

            Box(modifier = Modifier.weight(1f)) {
                when (oobeState.step) {
                    OobeStep.WELCOME -> WelcomeStepContent(
                        oobeState = oobeState,
                        onOpenLanguageSettings = onOpenLanguageSettings,
                        onOpenDateTimeSettings = onOpenDateTimeSettings,
                        onOpenWifiSettings = onOpenWifiSettings,
                        onOpenSimSettings = onOpenSimSettings,
                        onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                        onGetStarted = onBeginSetup,
                    )
                    OobeStep.SCREEN_LOCK -> ScreenLockStepContent(
                        oobeState = oobeState,
                        onOpenScreenLockSetup = onOpenScreenLockSetup,
                        onOpenBiometricEnroll = onOpenBiometricEnroll,
                        onContinue = onNextStep,
                        onSkip = onSkipScreenLock,
                        onBack = onPreviousStep,
                    )
                    OobeStep.SIGN_IN -> SignInStepContent(
                        oobeState = oobeState,
                        accountState = accountState,
                        onOpenWifiSettings = onOpenWifiSettings,
                        onStartGoogleSignIn = onStartGoogleSignIn,
                        onRetrySignIn = onRefreshAccount,
                        onSendEmailCode = onSendEmailCode,
                        onRetrySms = onRetrySms,
                        onVerifyEmailCode = onVerifyEmailCode,
                        onCloseEmailForm = onCloseEmailForm,
                        onContinueSignedIn = onNextStep,
                        onSkipForNow = onSkipSignIn,
                        onBack = onPreviousStep,
                    )
                    OobeStep.POWER_AI -> PowerYourAiStepContent(
                        oobeState = oobeState,
                        accountState = accountState,
                        providerKeysState = providerKeysState,
                        localAiState = localAiState,
                        onSelectAiOption = onSelectAiOption,
                        onGoToSignIn = { onGoToStep(OobeStep.SIGN_IN) },
                        onChoosePlan = onChoosePlan,
                        onCheckPayment = onCheckPayment,
                        onOpenBillingPortal = onOpenBillingPortal,
                        onCheckPlan = onRefreshAccount,
                        onRedeemCode = onRedeemCode,
                        onApplyReferralCode = onApplyReferralCode,
                        onSelectLlmProvider = onSelectLlmProvider,
                        onUpdateLlmBaseUrl = onUpdateLlmBaseUrl,
                        onUpdateLlmModel = onUpdateLlmModel,
                        onUpdateLlmApiKey = onUpdateLlmApiKey,
                        onTestLlmKey = onTestLlmKey,
                        onSaveLlmKey = onSaveLlmKey,
                        onRemoveLlmKey = onRemoveLlmKey,
                        onSelectVoiceProvider = onSelectVoiceProvider,
                        onUpdateVoiceModelId = onUpdateVoiceModelId,
                        onUpdateVoiceVoiceId = onUpdateVoiceVoiceId,
                        onUpdateVoiceApiKey = onUpdateVoiceApiKey,
                        onTestVoiceKey = onTestVoiceKey,
                        onSaveVoiceKey = onSaveVoiceKey,
                        onRemoveVoiceKey = onRemoveVoiceKey,
                        onDownloadLocalModel = onDownloadLocalModel,
                        onDismissMeteredPrompt = onDismissMeteredPrompt,
                        onCancelLocalDownload = onCancelLocalDownload,
                        onActivateLocalModel = onActivateLocalModel,
                        onRefreshLocalAi = onRefreshLocalAi,
                        onBack = onPreviousStep,
                        onContinue = onNextStep,
                    )
                    OobeStep.CONNECT_ESSENTIALS -> ConnectEssentialsStepContent(
                        oobeState = oobeState,
                        accountState = accountState,
                        onConnectGoogle = onConnectGoogle,
                        onRequestMicPermission = onRequestMicPermission,
                        onRequestOverlayPermission = onRequestOverlayPermission,
                        onSelectTheme = onSelectTheme,
                        onSelectNavigationMode = onSelectNavigationMode,
                        onBack = onPreviousStep,
                        onContinue = onNextStep,
                    )
                    OobeStep.ALL_SET -> AllSetStepContent(
                        oobeState = oobeState,
                        provider = provider,
                        accountState = accountState,
                        providerKeysState = providerKeysState,
                        localAiState = localAiState,
                        onBack = onPreviousStep,
                        onFinishAndGoHome = onFinishAndGoHome,
                    )
                }
            }
        }
    }
}

@Composable
private fun WizardTopProgressBar(
    step: OobeStep,
    stepNumber: Int,
    totalSteps: Int,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "STEP $stepNumber OF $totalSteps",
                style = MaterialTheme.typography.labelMedium,
                color = AlphaAccent,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = step.title,
                style = MaterialTheme.typography.labelMedium,
                color = MutedText,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            OobeStep.entries.forEach { item ->
                val active = item.index <= step.index
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(if (active) AlphaAccent else HairlineBorder),
                )
            }
        }
    }
}

@Composable
private fun WelcomeStepContent(
    oobeState: OobeUiState,
    onOpenLanguageSettings: () -> Unit,
    onOpenDateTimeSettings: () -> Unit,
    onOpenWifiSettings: () -> Unit,
    onOpenSimSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onGetStarted: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(96.dp)
                            .clip(CircleShape)
                            .background(ObsidianSurface)
                            .border(1.dp, HairlineBorder, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = painterResource(id = ai.alphacompute.nativeui.R.drawable.ic_alpha_splash_starburst),
                            contentDescription = "Alpha Compute Starburst",
                            modifier = Modifier.size(82.dp),
                        )
                    }

                    Text(
                        text = "Welcome to Alpha",
                        style = MaterialTheme.typography.headlineLarge,
                        color = ComposeColor.White,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                    )

                    if (!oobeState.deviceBasics.networkConnected) {
                        Text(
                            text = "Connect to Wi-Fi to sign in, or finish setup offline.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MutedText,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }

            item {
                DeviceBasicsCard(
                    basics = oobeState.deviceBasics,
                    onOpenLanguageSettings = onOpenLanguageSettings,
                    onOpenDateTimeSettings = onOpenDateTimeSettings,
                    onOpenWifiSettings = onOpenWifiSettings,
                    onOpenSimSettings = onOpenSimSettings,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                )
            }

            if (!oobeState.errorMessage.isNullOrBlank()) {
                item {
                    WizardNoticeCard(text = oobeState.errorMessage.orEmpty(), isError = true)
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(OledBlack)
                .padding(horizontal = 24.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Button(
                onClick = onGetStarted,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ComposeColor.White,
                    contentColor = OledBlack,
                ),
            ) {
                Text(
                    text = "Get started",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun DeviceBasicsCard(
    basics: OobeDeviceBasics,
    onOpenLanguageSettings: () -> Unit,
    onOpenDateTimeSettings: () -> Unit,
    onOpenWifiSettings: () -> Unit,
    onOpenSimSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
) {
    val wifiBadgeLabel = when {
        basics.wifiConnected && !basics.wifiLimited -> "Connected"
        basics.wifiConnected -> "Limited"
        basics.networkConnected -> "Online"
        else -> "Set up"
    }
    val wifiBadgeTone = when {
        basics.wifiConnected && !basics.wifiLimited -> StatusTone.Ok
        basics.networkConnected -> StatusTone.Ok
        else -> StatusTone.Warn
    }
    val simBadgeLabel = when {
        basics.simActive -> "Active"
        basics.esimSupported -> "Add eSIM"
        else -> null
    }
    val simBadgeTone = if (basics.simActive) StatusTone.Ok else StatusTone.Neutral

    ObsidianCardContainer {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "DEVICE BASICS",
                style = MaterialTheme.typography.labelMedium,
                color = AlphaAccent,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = 8.dp),
            )

            DeviceBasicsQuickRow(
                icon = Icons.Rounded.Language,
                title = "Language",
                value = basics.languageLabel.ifBlank { "System default" },
                onClick = onOpenLanguageSettings,
            )
            HorizontalDivider(color = HairlineBorder)
            val formattedTimeZone = remember(basics.timeZoneLabel) {
                val raw = basics.timeZoneLabel.trim()
                if (raw.isBlank()) {
                    "System time"
                } else if (raw.contains('/') || raw.contains('_')) {
                    val tz = java.util.TimeZone.getTimeZone(raw)
                    tz.getDisplayName(tz.inDaylightTime(java.util.Date()), java.util.TimeZone.LONG, java.util.Locale.getDefault())
                        .ifBlank { raw.substringAfterLast('/').replace('_', ' ') }
                } else {
                    raw
                }
            }
            DeviceBasicsQuickRow(
                icon = Icons.Rounded.Schedule,
                title = "Date & Time",
                value = formattedTimeZone,
                onClick = onOpenDateTimeSettings,
            )
            HorizontalDivider(color = HairlineBorder)
            DeviceBasicsQuickRow(
                icon = Icons.Rounded.Wifi,
                title = "Wi-Fi",
                value = basics.wifiStatusLabel.ifBlank { "Not connected" },
                badgeLabel = wifiBadgeLabel,
                badgeTone = wifiBadgeTone,
                onClick = onOpenWifiSettings,
            )
            HorizontalDivider(color = HairlineBorder)
            DeviceBasicsQuickRow(
                icon = Icons.Rounded.SimCard,
                title = if (basics.esimSupported) "SIM & eSIM" else "Mobile network",
                value = basics.simStatusLabel.ifBlank { "No SIM detected" },
                badgeLabel = simBadgeLabel,
                badgeTone = simBadgeTone,
                onClick = onOpenSimSettings,
            )
            HorizontalDivider(color = HairlineBorder)
            DeviceBasicsQuickRow(
                icon = Icons.Rounded.AccessibilityNew,
                title = "Accessibility",
                value = "Vision, display size, and screen reader",
                onClick = onOpenAccessibilitySettings,
            )
        }
    }
}

@Composable
private fun ScreenLockStepContent(
    oobeState: OobeUiState,
    onOpenScreenLockSetup: () -> Unit,
    onOpenBiometricEnroll: () -> Unit,
    onContinue: () -> Unit,
    onSkip: () -> Unit,
    onBack: () -> Unit,
) {
    val security = oobeState.securityStatus
    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Protect your phone",
                        style = MaterialTheme.typography.headlineMedium,
                        color = ComposeColor.White,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Set a PIN, password, or pattern to protect your encrypted data and unlock with fingerprint.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MutedText,
                    )
                }
            }

            if (!oobeState.errorMessage.isNullOrBlank()) {
                item {
                    WizardNoticeCard(text = oobeState.errorMessage.orEmpty(), isError = true)
                }
            }

            item {
                ObsidianCardContainer(selected = security.deviceSecure) {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(ObsidianSurface)
                                    .border(1.dp, HairlineBorder, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = null,
                                    tint = AlphaAccent,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Screen lock",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = ComposeColor.White,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = if (security.deviceSecure) {
                                        "PIN, password, or pattern is active"
                                    } else {
                                        "Recommended for encryption and app vault security"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MutedText,
                                )
                            }
                            StatusPill(
                                label = if (security.deviceSecure) "Protected" else "Not set",
                                tone = if (security.deviceSecure) StatusTone.Ok else StatusTone.Warn,
                            )
                        }

                        if (security.deviceSecure) {
                            OutlinedButton(
                                onClick = onOpenScreenLockSetup,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Text("Change screen lock")
                            }
                        } else {
                            Button(
                                onClick = onOpenScreenLockSetup,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ComposeColor.White,
                                    contentColor = OledBlack,
                                ),
                            ) {
                                Text("Set PIN, password, or pattern", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            if (security.biometricHardwarePresent) {
                item {
                    ObsidianCardContainer(selected = security.biometricEnrolled) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(ObsidianSurface)
                                        .border(1.dp, HairlineBorder, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Fingerprint,
                                        contentDescription = null,
                                        tint = AlphaAccent,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Fingerprint unlock",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = ComposeColor.White,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = if (security.biometricEnrolled) {
                                            "Fingerprint is enrolled for quick unlock and approvals"
                                        } else {
                                            "Unlock your phone and approve sensitive actions with a touch"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MutedText,
                                    )
                                }
                                StatusPill(
                                    label = if (security.biometricEnrolled) "Enrolled" else "Optional",
                                    tone = if (security.biometricEnrolled) StatusTone.Ok else StatusTone.Neutral,
                                )
                            }

                            OutlinedButton(
                                onClick = onOpenBiometricEnroll,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Text(
                                    if (security.biometricEnrolled) "Manage fingerprints" else "Enroll fingerprint",
                                )
                            }
                        }
                    }
                }
            }
        }

        WizardBottomBar(
            primaryLabel = if (security.deviceSecure) "Continue" else "Skip for now",
            onPrimary = if (security.deviceSecure) onContinue else onSkip,
            secondaryLabel = "Back",
            onSecondary = onBack,
            primaryIsQuiet = !security.deviceSecure,
        )
    }
}

@Composable
private fun DeviceBasicsQuickRow(
    icon: ImageVector,
    title: String,
    value: String,
    badgeLabel: String? = null,
    badgeTone: StatusTone = StatusTone.Neutral,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(ObsidianSurface)
                .border(1.dp, HairlineBorder, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = AlphaAccent,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = ComposeColor.White,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                color = MutedText,
            )
        }
        if (badgeLabel != null) {
            StatusPill(label = badgeLabel, tone = badgeTone)
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MutedText,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun SignInStepContent(
    oobeState: OobeUiState,
    accountState: AccountBillingUiState,
    onOpenWifiSettings: () -> Unit,
    onStartGoogleSignIn: () -> Unit,
    onRetrySignIn: () -> Unit,
    onSendEmailCode: (String) -> Unit,
    onRetrySms: () -> Unit,
    onVerifyEmailCode: (String) -> Unit,
    onCloseEmailForm: () -> Unit,
    onContinueSignedIn: () -> Unit,
    onSkipForNow: () -> Unit,
    onBack: () -> Unit,
) {
    var emailInput by remember { mutableStateOf(accountState.emailSignIn.email) }
    val flow = accountState.emailSignIn
    var otpCodeInput by remember(flow.attemptId, flow.secondFactorMethod, flow.awaitingCode) { mutableStateOf("") }
    val busy = accountState.busyAction != null || accountState.emailSignIn.busy

    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Sign in to Alpha",
                        style = MaterialTheme.typography.headlineMedium,
                        color = ComposeColor.White,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Sign in or create an Alpha account. You can also do this later.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MutedText,
                    )
                }
            }

            if (!oobeState.errorMessage.isNullOrBlank()) {
                item {
                    WizardNoticeCard(text = oobeState.errorMessage.orEmpty(), isError = true)
                }
            }

            if (!accountState.isSignedIn && !oobeState.deviceBasics.networkConnected) {
                item {
                    ObsidianCardContainer(onClick = onOpenWifiSettings) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(ObsidianSurface)
                                    .border(1.dp, HairlineBorder, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Wifi,
                                    contentDescription = null,
                                    tint = AlphaAccent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Connect to Wi-Fi",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = ComposeColor.White,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = oobeState.deviceBasics.wifiStatusLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MutedText,
                                )
                            }
                            StatusPill(label = "Set up", tone = StatusTone.Warn)
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = null,
                                tint = MutedText,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }

            if (!accountState.errorMessage.isNullOrBlank()) {
                item {
                    WizardNoticeCard(text = accountState.errorMessage.orEmpty(), isError = true)
                }
            } else if (!accountState.statusMessage.isNullOrBlank()) {
                item {
                    WizardNoticeCard(text = accountState.statusMessage.orEmpty(), isError = false)
                }
            }

            if (accountState.isSignedIn) {
                item {
                    ObsidianCardContainer(selected = true) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = AlphaAccent,
                                modifier = Modifier.size(28.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Signed in to Alpha Cloud",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = ComposeColor.White,
                                )
                                accountState.profile?.primaryContact?.let { contact ->
                                    Text(
                                        text = contact,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MutedText,
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                item {
                    ObsidianCardContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) signInOptions@ {
                            if (flow.attemptId == null && !accountState.signIn.emailEnabled && !accountState.signIn.googleEnabled) {
                                OutlinedButton(onClick = onRetrySignIn, enabled = !busy && !accountState.loading) {
                                    Text("Retry sign-in")
                                }
                                return@signInOptions
                            }
                            if (flow.attemptId == null) {
                                Button(
                                    onClick = onStartGoogleSignIn,
                                    enabled = !busy && !accountState.loading && accountState.signIn.googleEnabled,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(50.dp),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = ComposeColor.White,
                                        contentColor = OledBlack,
                                    ),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.VerifiedUser,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Sign in with Google", fontWeight = FontWeight.SemiBold)
                                }

                                HorizontalDivider(color = HairlineBorder)
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = if (flow.awaitingSecondFactor) Icons.Rounded.VerifiedUser else Icons.Rounded.Mail,
                                    contentDescription = null,
                                    tint = AlphaAccent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = if (flow.awaitingSecondFactor) "Verify your account" else "Continue with email",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = ComposeColor.White,
                                )
                            }

                            if (!flow.awaitingCode && !flow.needsSmsDelivery) {
                                OutlinedTextField(
                                    value = emailInput,
                                    onValueChange = { emailInput = it },
                                    label = { Text("Email address") },
                                    placeholder = { Text("you@example.com") },
                                    singleLine = true,
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedButton(
                                    onClick = { onSendEmailCode(emailInput) },
                                    enabled = !busy && !accountState.loading && accountState.signIn.emailEnabled && emailInput.isNotBlank(),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    if (accountState.emailSignIn.busy) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Sending code...")
                                    } else {
                                        Text("Send verification code")
                                    }
                                }
                            } else {
                                if (flow.awaitingCode) {
                                    OutlinedTextField(
                                        value = otpCodeInput,
                                        onValueChange = { otpCodeInput = it },
                                        label = { Text(if (flow.awaitingSecondFactor) "Second-factor code" else "6-digit verification code") },
                                        singleLine = true,
                                        enabled = !busy,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            otpCodeInput = ""
                                            onCloseEmailForm()
                                        },
                                        enabled = !busy,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(if (flow.fromGoogle) "Cancel" else "Change email")
                                    }
                                    Button(
                                        onClick = { if (flow.needsSmsDelivery) onRetrySms() else onVerifyEmailCode(otpCodeInput) },
                                        enabled = !busy && (flow.needsSmsDelivery || otpCodeInput.isNotBlank()),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(if (flow.needsSmsDelivery) "Retry SMS" else "Verify code")
                                    }
                                }
                            }

                            if (!accountState.emailSignIn.feedback.isNullOrBlank()) {
                                Text(
                                    text = accountState.emailSignIn.feedback.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AlphaAccent,
                                )
                            }
                        }
                    }
                }
            }
        }

        WizardBottomBar(
            primaryLabel = if (accountState.isSignedIn) "Continue" else "Skip for now",
            onPrimary = if (accountState.isSignedIn) onContinueSignedIn else onSkipForNow,
            secondaryLabel = "Back",
            onSecondary = onBack,
            primaryIsQuiet = !accountState.isSignedIn,
            primaryEnabled = if (accountState.isSignedIn) !busy else accountState.canSkipSignIn,
        )
    }
}

@Composable
private fun PowerYourAiStepContent(
    oobeState: OobeUiState,
    accountState: AccountBillingUiState,
    providerKeysState: ProviderKeysUiState,
    localAiState: LocalAiState,
    onSelectAiOption: (OobeAiOption) -> Unit,
    onGoToSignIn: () -> Unit,
    onChoosePlan: (String) -> Unit,
    onCheckPayment: () -> Unit,
    onOpenBillingPortal: () -> Unit,
    onCheckPlan: () -> Unit,
    onRedeemCode: (String) -> Unit,
    onApplyReferralCode: (String) -> Unit,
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
    onDownloadLocalModel: (String, Boolean) -> Unit,
    onDismissMeteredPrompt: (LocalAiMeteredPrompt) -> Unit,
    onCancelLocalDownload: (String) -> Unit,
    onActivateLocalModel: (String) -> Unit,
    onRefreshLocalAi: () -> Unit,
    onBack: () -> Unit,
    onContinue: () -> Unit,
) {
    var promoCodeInput by remember(accountState.signIn) { mutableStateOf("") }
    var referralInput by remember(accountState.signIn) { mutableStateOf("") }
    var showVoiceKeys by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Power your AI",
                        style = MaterialTheme.typography.headlineMedium,
                        color = ComposeColor.White,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Choose how Alpha thinks. You can switch engines anytime in Alpha OS Settings.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MutedText,
                    )
                }
            }

            if (!providerKeysState.errorMessage.isNullOrBlank()) {
                item {
                    WizardNoticeCard(text = providerKeysState.errorMessage.orEmpty(), isError = true)
                }
            } else if (!providerKeysState.statusMessage.isNullOrBlank()) {
                item {
                    WizardNoticeCard(text = providerKeysState.statusMessage.orEmpty(), isError = false)
                }
            }

            if (!accountState.errorMessage.isNullOrBlank()) {
                item {
                    WizardNoticeCard(text = accountState.errorMessage.orEmpty(), isError = true)
                }
            } else if (!accountState.statusMessage.isNullOrBlank()) {
                item {
                    WizardNoticeCard(text = accountState.statusMessage.orEmpty(), isError = false)
                }
            }

            item {
                AiEngineChoiceCard(
                    icon = Icons.Rounded.Cloud,
                    title = "Alpha Cloud",
                    subtitle = when {
                        !accountState.isSignedIn -> "Chat and voice with your Alpha account"
                        accountState.loading -> "Checking your plan…"
                        accountState.needsCloudPlan && accountState.hasPlanChoices -> "Choose a plan or redeem a code to start chatting."
                        accountState.needsCloudPlan -> "Redeem a code or refresh to check available plans."
                        accountState.plan == null -> "Plan unavailable"
                        accountState.plan.sponsoredInference && !accountState.plan.includedPlanUsage -> "Chat included"
                        else -> "${accountState.plan.planDisplayName} · ${accountState.plan.usageLabel}"
                    },
                    badge = if (accountState.isSignedIn) "Signed in" else "Cloud",
                    badgeTone = if (accountState.isSignedIn) StatusTone.Ok else StatusTone.Active,
                    selected = oobeState.selectedAiOption == OobeAiOption.ALPHA_CLOUD,
                    onClick = { onSelectAiOption(OobeAiOption.ALPHA_CLOUD) },
                ) {
                    if (!accountState.isSignedIn) {
                        OutlinedButton(
                            onClick = onGoToSignIn,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Sign in to use Alpha Cloud")
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            accountState.plan?.personalComputeLabel?.let { Text(it, color = ComposeColor.White) }
                            accountState.checkoutNotice?.let { WizardNoticeCard(text = it, isError = false) }
                            accountState.codeNotice?.let { WizardNoticeCard(text = it, isError = true) }
                            if (accountState.canCheckPayment) {
                                OutlinedButton(onClick = onCheckPayment) { Text("Check payment status") }
                            } else if (accountState.codeNotice != null || (accountState.plan == null && !accountState.loading) ||
                                (accountState.needsCloudPlan && !accountState.hasPlanChoices)) {
                                OutlinedButton(onClick = onCheckPlan, enabled = !accountState.loading && accountState.busyAction == null) {
                                    Text("Refresh plan")
                                }
                            }
                            val plan = accountState.plan
                            if (plan != null && accountState.hasPlanChoices) {
                                accountState.offers.take(3).forEach { offer ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = offer.name,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = ComposeColor.White,
                                            )
                                            Text(
                                                text = offer.priceAndUsage,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MutedText,
                                            )
                                        }
                                        Button(
                                            onClick = { onChoosePlan(offer.key) },
                                            enabled = accountState.canChoosePlan(offer),
                                        ) {
                                            Text(when {
                                                plan.planSource == "free" -> "Choose"
                                                plan.subscriptionPlanKey == offer.key -> "Current plan"
                                                else -> "Review change"
                                            })
                                        }
                                    }
                                }
                            }

                            if (accountState.hasBillingCustomer) {
                                OutlinedButton(
                                    onClick = onOpenBillingPortal,
                                    enabled = accountState.busyAction == null && !accountState.loading &&
                                        !accountState.codePending && !accountState.awaitingBillingPageReturn && accountState.checkoutPendingUntil == null,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Manage billing")
                                }
                            }

                            val billingNotice = accountState.billingManagementNotice
                            if (!billingNotice.isNullOrBlank()) {
                                WizardNoticeCard(text = billingNotice, isError = false)
                            }

                            HorizontalDivider(color = HairlineBorder)

                            if (plan != null && !plan.includedPlanUsage) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Redeem,
                                        contentDescription = null,
                                        tint = AlphaAccent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = "Redeem code or referral",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = ComposeColor.White,
                                    )
                                }

                                val promoCodeInputIssue = accountState.codeIssue(promoCodeInput, redeem = true)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    OutlinedTextField(
                                        value = promoCodeInput,
                                        isError = promoCodeInputIssue != null,
                                        onValueChange = { promoCodeInput = it },
                                        label = { Text("Gift / promo code") },
                                        singleLine = true,
                                        enabled = !accountState.loading && accountState.busyAction == null,
                                        modifier = Modifier.weight(1f),
                                    )
                                    OutlinedButton(
                                        onClick = {
                                            onRedeemCode(promoCodeInput)
                                            promoCodeInput = ""
                                        },
                                        enabled = promoCodeInput.isNotBlank() && accountState.canSubmitCode && promoCodeInputIssue == null,
                                    ) {
                                        Text("Redeem")
                                    }
                                }
                                promoCodeInputIssue?.let { WizardNoticeCard(text = it, isError = true) }
                            }

                            val referralInputIssue = accountState.codeIssue(referralInput, redeem = false)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedTextField(
                                    value = referralInput,
                                    isError = referralInputIssue != null,
                                    onValueChange = { referralInput = it },
                                    label = { Text("Referral code") },
                                    singleLine = true,
                                    enabled = !accountState.loading && accountState.busyAction == null,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedButton(
                                    onClick = {
                                        onApplyReferralCode(referralInput)
                                        referralInput = ""
                                    },
                                    enabled = referralInput.isNotBlank() && accountState.canSubmitCode && referralInputIssue == null,
                                ) {
                                    Text("Apply")
                                }
                            }
                            referralInputIssue?.let { WizardNoticeCard(text = it, isError = true) }
                        }
                    }
                }
            }

            item {
                AiEngineChoiceCard(
                    icon = Icons.Rounded.Key,
                    title = "Own API key",
                    subtitle = providerKeysState.savedLlm?.let { saved ->
                        "${saved.providerLabel} (${saved.model}) - ${saved.maskedKey}"
                    } ?: "Use your own Cerebras, OpenAI, OpenRouter, Anthropic, or custom key",
                    badge = if (providerKeysState.hasSavedLlmKey) "Saved" else "API key",
                    badgeTone = if (providerKeysState.hasSavedLlmKey) StatusTone.Ok else StatusTone.Neutral,
                    selected = oobeState.selectedAiOption == OobeAiOption.BYOK,
                    onClick = { onSelectAiOption(OobeAiOption.BYOK) },
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ByokLlmKeyEditorContent(
                            state = providerKeysState,
                            onSelectLlmProvider = onSelectLlmProvider,
                            onUpdateLlmBaseUrl = onUpdateLlmBaseUrl,
                            onUpdateLlmModel = onUpdateLlmModel,
                            onUpdateLlmApiKey = onUpdateLlmApiKey,
                            onTestLlmKey = onTestLlmKey,
                            onSaveLlmKey = onSaveLlmKey,
                            onRemoveLlmKey = onRemoveLlmKey,
                        )
                        TextButton(
                            enabled = providerKeysState.busyAction == null,
                            onClick = {
                                if (showVoiceKeys) onUpdateVoiceApiKey("")
                                showVoiceKeys = !showVoiceKeys
                            },
                        ) {
                            Text(
                                if (showVoiceKeys) {
                                    "Hide optional Voice API key"
                                } else {
                                    "Configure optional Voice API key (Cartesia / OpenAI)"
                                },
                            )
                        }
                        if (showVoiceKeys) {
                            HorizontalDivider(color = HairlineBorder)
                            ByokVoiceKeyEditorContent(
                                state = providerKeysState,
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
            }

            item {
                val model = selectRecommendedLocalModel(localAiState.models)
                val ready = readyChatModel(localAiState)
                val supported = localAiState.loaded && localAiState.brokerConnected && localAiState.engineAvailable
                val selected = oobeState.selectedAiOption == OobeAiOption.LOCAL_AI
                AiEngineChoiceCard(
                    icon = Icons.Rounded.Memory,
                    title = "On this phone",
                    subtitle = when {
                        !supported -> "Connect to Alpha Core to check local model support."
                        model == null -> "No compatible chat model is available."
                        else -> "${model.displayName} · ${LocalAiJsonParser.formatBytes(model.sizeBytes)}"
                    },
                    badge = if (ready == null) "Local" else "Active",
                    badgeTone = if (ready == null) StatusTone.Neutral else StatusTone.Ok,
                    selected = selected,
                    onClick = { onSelectAiOption(OobeAiOption.LOCAL_AI) },
                ) {
                    if (selected) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val prompt = localAiState.meteredPrompt
                            when {
                                prompt != null -> {
                                    Text("Connect to Wi-Fi to download during setup. You can review cellular downloads later in Settings.")
                                    TextButton(onClick = { onDismissMeteredPrompt(prompt) }) { Text("Dismiss") }
                                }
                                !supported || model == null -> TextButton(onClick = onRefreshLocalAi) { Text("Check again") }
                                model.isDownloading -> {
                                    Text("${model.displayName} · ${model.percent}%")
                                    OutlinedButton(onClick = { onCancelLocalDownload(model.id) }, enabled = !localAiState.busy) {
                                        Text("Cancel download")
                                    }
                                }
                                ready != null -> Text("Using ${ready.displayName} on this phone")
                                model.installed -> OutlinedButton(onClick = { onActivateLocalModel(model.id) }, enabled = !localAiState.busy) {
                                    Text("Verify and use model")
                                }
                                else -> OutlinedButton(onClick = { onDownloadLocalModel(model.id, false) }, enabled = !localAiState.busy) {
                                    Text(if (model.isPartial) "Resume on Wi-Fi" else "Download on Wi-Fi")
                                }
                            }
                            localAiState.errorMessage?.let { Text(it) }
                        }
                    }
                }
            }
        }

        WizardBottomBar(
            primaryLabel = "Continue",
            onPrimary = onContinue,
            secondaryLabel = "Back",
            onSecondary = onBack,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectEssentialsStepContent(
    oobeState: OobeUiState,
    accountState: AccountBillingUiState,
    onConnectGoogle: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onSelectTheme: (AlphaThemeMode) -> Unit,
    onSelectNavigationMode: (OobeNavigationMode) -> Unit,
    onBack: () -> Unit,
    onContinue: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Connect essentials",
                        style = MaterialTheme.typography.headlineMedium,
                        color = ComposeColor.White,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Optional setup for Gmail, Calendar, permissions, system theme, and navigation style.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MutedText,
                    )
                }
            }

            item {
                ObsidianCardContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Mail,
                                contentDescription = null,
                                tint = AlphaAccent,
                                modifier = Modifier.size(22.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Google (Gmail & Calendar)",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = ComposeColor.White,
                                )
                                Text(
                                    text = if (accountState.googleAccounts.isNotEmpty()) {
                                        val count = accountState.googleAccounts.size
                                        if (count == 1) "1 Google account connected" else "$count Google accounts connected"
                                    } else {
                                        "Let Alpha read your inbox and manage calendar schedules"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MutedText,
                                )
                            }
                            if (accountState.googleAccounts.isNotEmpty()) {
                                StatusPill(label = "Linked", tone = StatusTone.Ok)
                            }
                        }
                        OutlinedButton(
                            onClick = onConnectGoogle,
                            enabled = accountState.canConnectGoogle,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                if (accountState.googleAccounts.isNotEmpty()) {
                                    "Connect another Google account"
                                } else {
                                    "Connect Google (Gmail & Calendar)"
                                },
                            )
                        }
                        val problem = when {
                            accountState.loading -> null
                            !accountState.signIn.signedIn -> "Sign in to Alpha Cloud before connecting Google."
                            accountState.googleLeaseUpgradeNeeded -> "Verify your Alpha sign-in in Account & billing first."
                            !accountState.googleAccountsKnown -> "Check your Google accounts in Account & billing."
                            else -> accountState.googleError?.message
                        }
                        if (problem != null) WizardNoticeCard(text = problem, isError = accountState.googleError != null)
                    }
                }
            }

            item {
                ObsidianCardContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Mic,
                                contentDescription = null,
                                tint = AlphaAccent,
                                modifier = Modifier.size(22.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Voice & Overlay permissions",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = ComposeColor.White,
                                )
                                Text(
                                    text = "Enable hands-free voice input and floating Ask Alpha overlay.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MutedText,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = onRequestMicPermission,
                                enabled = !oobeState.hasMicPermission,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                            ) {
                                Icon(Icons.Rounded.Mic, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (oobeState.hasMicPermission) "Mic granted" else "Grant mic",
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            OutlinedButton(
                                onClick = onRequestOverlayPermission,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                            ) {
                                Icon(Icons.Rounded.Layers, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (oobeState.hasOverlayPermission) "Overlay on" else "Enable overlay",
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            item {
                ObsidianCardContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Palette,
                                contentDescription = null,
                                tint = AlphaAccent,
                                modifier = Modifier.size(22.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "System theme",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = ComposeColor.White,
                                )
                                Text(
                                    text = "${oobeState.selectedTheme.displayName} selected",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MutedText,
                                )
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            val orderedThemes = listOf(
                                AlphaThemeMode.InkDark,
                                AlphaThemeMode.MaterialYou,
                                AlphaThemeMode.CrispLight,
                                AlphaThemeMode.TokyoNight,
                                AlphaThemeMode.Gruvbox,
                                AlphaThemeMode.Catppuccin,
                                AlphaThemeMode.Everforest,
                            )
                            orderedThemes.forEach { mode ->
                                FilterChip(
                                    selected = oobeState.selectedTheme == mode,
                                    onClick = { onSelectTheme(mode) },
                                    label = { Text(mode.displayName) },
                                )
                            }
                        }
                    }
                }
            }

            if (oobeState.provisionMode) item {
                ObsidianCardContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.TouchApp,
                                contentDescription = null,
                                tint = AlphaAccent,
                                modifier = Modifier.size(22.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "System navigation",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = ComposeColor.White,
                                )
                                Text(
                                    text = oobeState.selectedNavMode.displayName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MutedText,
                                )
                            }
                        }

                        OobeNavigationMode.entries.forEach { navMode ->
                            val isSelected = oobeState.selectedNavMode == navMode
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { onSelectNavigationMode(navMode) },
                                shape = RoundedCornerShape(14.dp),
                                color = ObsidianSurface,
                                border = BorderStroke(
                                    if (isSelected) 1.5.dp else 1.dp,
                                    if (isSelected) AlphaAccent else HairlineBorder,
                                ),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = navMode.displayName,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = ComposeColor.White,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        Text(
                                            text = navMode.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MutedText,
                                        )
                                    }
                                    if (isSelected) {
                                        StatusPill(label = "Selected", tone = StatusTone.Ok)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        WizardBottomBar(
            primaryLabel = "Continue",
            onPrimary = onContinue,
            secondaryLabel = "Back",
            onSecondary = onBack,
        )
    }
}

@Composable
private fun AllSetStepContent(
    oobeState: OobeUiState,
    provider: HostedInference?,
    accountState: AccountBillingUiState,
    providerKeysState: ProviderKeysUiState,
    localAiState: LocalAiState,
    onBack: () -> Unit,
    onFinishAndGoHome: () -> Unit,
) {
    val engineSummary = configuredEngine(oobeState.selectedAiOption, accountState, providerKeysState, localAiState, provider)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(96.dp)
                    .clip(CircleShape)
                    .background(ObsidianCard)
                    .border(1.dp, AlphaAccent, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(id = ai.alphacompute.nativeui.R.drawable.ic_alpha_splash_starburst),
                    contentDescription = "Alpha Compute Starburst",
                    modifier = Modifier.size(76.dp),
                )
            }

            Text(
                text = "Phone setup complete",
                style = MaterialTheme.typography.headlineLarge,
                color = ComposeColor.White,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )

            Text(
                text = when {
                    engineSummary != null -> "Hold power or tap Ask Alpha on your home screen."
                    oobeState.selectedAiOption == OobeAiOption.ALPHA_CLOUD && accountState.needsCloudPlan ->
                        "To use Alpha Cloud, choose a plan or redeem a code in Account & billing."
                    else -> "You can finish AI setup later in Alpha OS Settings."
                },
                style = MaterialTheme.typography.bodyLarge,
                color = MutedText,
                textAlign = TextAlign.Center,
            )

            ObsidianCardContainer(selected = true) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SummaryKeyValueRow(
                        "Screen lock",
                        if (oobeState.securityStatus.deviceSecure) "Protected" else "Not set",
                    )
                    HorizontalDivider(color = HairlineBorder)
                    SummaryKeyValueRow("AI engine", engineSummary ?: "Setup pending")
                    HorizontalDivider(color = HairlineBorder)
                    SummaryKeyValueRow(
                        "Account",
                        if (accountState.isSignedIn) {
                            accountState.profile?.primaryContact ?: "Signed in"
                        } else {
                            "Private / No cloud sign-in"
                        },
                    )
                    HorizontalDivider(color = HairlineBorder)
                    SummaryKeyValueRow("Theme", oobeState.selectedTheme.displayName)
                    if (oobeState.provisionMode) {
                        HorizontalDivider(color = HairlineBorder)
                        SummaryKeyValueRow("Navigation", oobeState.selectedNavMode.displayName)
                    }
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            oobeState.errorMessage?.let { WizardNoticeCard(text = it, isError = true) }
            Button(
                onClick = onFinishAndGoHome,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ComposeColor.White,
                    contentColor = OledBlack,
                ),
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Finish & Go Home",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            TextButton(
                onClick = onBack,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Back", color = MutedText)
            }
        }
    }
}

@Composable
private fun AiEngineChoiceCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badge: String,
    badgeTone: StatusTone,
    selected: Boolean,
    onClick: () -> Unit,
    expandedContent: @Composable () -> Unit,
) {
    ObsidianCardContainer(
        selected = selected,
        onClick = onClick,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(if (selected) AlphaCobalt.copy(alpha = 0.24f) else ObsidianSurface),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (selected) AlphaAccent else ComposeColor.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = ComposeColor.White,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MutedText,
                    )
                }
                StatusPill(label = badge, tone = badgeTone)
            }
            if (selected) {
                HorizontalDivider(color = HairlineBorder)
                expandedContent()
            }
        }
    }
}

@Composable
private fun ObsidianCardContainer(
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val borderColor = if (selected) AlphaAccent else HairlineBorder
    val shape = RoundedCornerShape(20.dp)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = shape,
        color = ObsidianCard,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor),
    ) {
        Box(modifier = Modifier.padding(18.dp)) {
            content()
        }
    }
}

@Composable
private fun WizardNoticeCard(
    text: String,
    isError: Boolean,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = ObsidianSurface,
        border = BorderStroke(
            1.dp,
            if (isError) MaterialTheme.colorScheme.error else AlphaAccent,
        ),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) MaterialTheme.colorScheme.error else ComposeColor.White,
            modifier = Modifier.padding(14.dp),
        )
    }
}

@Composable
private fun SummaryKeyValueRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = MutedText)
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = ComposeColor.White,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun WizardBottomBar(
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String,
    onSecondary: () -> Unit,
    primaryIsQuiet: Boolean = false,
    primaryEnabled: Boolean = true,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(OledBlack)
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (primaryIsQuiet) {
            OutlinedButton(
                onClick = onPrimary,
                enabled = primaryEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text(primaryLabel)
            }
        } else {
            Button(
                onClick = onPrimary,
                enabled = primaryEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ComposeColor.White,
                    contentColor = OledBlack,
                ),
            ) {
                Text(
                    text = primaryLabel,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        TextButton(
            onClick = onSecondary,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(secondaryLabel, color = MutedText)
        }
    }
}

internal fun readyChatModel(state: LocalAiState): LocalAiModelItem? =
    state.activeModel?.takeIf {
        state.loaded && state.brokerConnected && state.engineAvailable && state.mode == LocalAiMode.LOCAL &&
            state.activeStatus == "ready" && state.activeModelId == it.id && it.active && it.installed && it.isChatModel && it.fit.fitsRam
    }

// spec/app/account/provider.md, "Story: See where my requests go"
private fun servedBy(baseUrl: String, provider: HostedInference?): Boolean {
    if (provider == null || provider == HostedInference.CLOUD) return false
    val endpoint = HttpProviderKeyVerifier.validateHttpsBaseUrl(baseUrl) ?: return false
    val host = java.net.URI(endpoint).host ?: return false
    val named = ByokPresets.LLM_PROVIDERS.firstOrNull { preset ->
        preset.defaultBaseUrl.isNotEmpty() && host.equals(java.net.URI(preset.defaultBaseUrl).host, ignoreCase = true)
    }
    return provider.id == (named?.id ?: "custom")
}

internal fun configuredEngine(
    option: OobeAiOption,
    account: AccountBillingUiState,
    keys: ProviderKeysUiState,
    local: LocalAiState,
    provider: HostedInference?,
): String? = when (option) {
    OobeAiOption.LOCAL_AI -> readyChatModel(local)?.displayName
    OobeAiOption.BYOK -> keys.savedLlm?.takeIf {
        keys.activeMode == LocalAiMode.OWN_KEY && keys.coreBridgeSynced &&
            local.loaded && local.brokerConnected && local.mode == LocalAiMode.OWN_KEY && servedBy(it.baseUrl, provider)
    }?.let { "${it.providerLabel} (${it.model})" }
    OobeAiOption.ALPHA_CLOUD -> account.plan?.planDisplayName?.takeIf {
        account.cloudChatReady && provider == HostedInference.CLOUD && local.mode == LocalAiMode.CLOUD
    }
}

internal fun selectRecommendedLocalModel(models: List<LocalAiModelItem>): LocalAiModelItem? {
    val eligible = models.filter { it.isChatModel && it.fit.fitsRam && (it.installed || it.fit.fitsDisk) }
    return eligible.firstOrNull { it.active && it.installed }
        ?: eligible.firstOrNull { it.isDownloading }
        ?: eligible.firstOrNull { it.installed }
        ?: eligible.firstOrNull { it.id.contains("gemma-4-e2b", ignoreCase = true) }
        ?: eligible.firstOrNull { it.recommended }
        ?: eligible.firstOrNull()
}
