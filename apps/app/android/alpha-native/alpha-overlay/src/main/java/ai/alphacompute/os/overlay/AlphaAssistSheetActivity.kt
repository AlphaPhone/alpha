package ai.alphacompute.os.overlay

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ai.alphacompute.os.overlay.model.AssistSheetReducer
import ai.alphacompute.os.overlay.model.AssistSheetState
import ai.alphacompute.os.overlay.ui.assist.AssistSheetScreen
import ai.alphacompute.os.overlay.ui.theme.AlphaOverlayTheme

/**
 * Pure native Android 16 system assistant translucent bottom sheet activity.
 * Handles `android.intent.action.ASSIST`, `ai.alphacompute.alphaphone.TEXT_ASK`,
 * and direct launcher invocation ("Ask Alpha").
 */
class AlphaAssistSheetActivity : ComponentActivity() {

    private var sheetState by mutableStateOf(AssistSheetState.defaultState())

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        applyInitialIntent(intent)

        setContent {
            AlphaOverlayTheme {
                AssistSheetScreen(
                    state = sheetState,
                    onComposerChanged = { text ->
                        sheetState = AssistSheetReducer.updateComposer(sheetState, text)
                    },
                    onSubmitPrompt = {
                        sheetState = AssistSheetReducer.submitPrompt(sheetState)
                    },
                    onToggleVoice = {
                        sheetState = AssistSheetReducer.toggleVoiceListening(sheetState)
                    },
                    onCycleContext = {
                        sheetState = AssistSheetReducer.cycleContext(sheetState)
                    },
                    onOpenPhoneUseHud = {
                        startActivity(
                            Intent(this, AlphaPhoneUseHudActivity::class.java)
                                .setAction(AlphaPhoneUseHudActivity.ACTION_PHONE_USE_HUD),
                        )
                    },
                    onDismiss = { finish() },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyInitialIntent(intent)
    }

    private fun applyInitialIntent(intent: Intent?) {
        val initialQuery = intent?.getStringExtra(EXTRA_INITIAL_PROMPT)?.trim()
        if (!initialQuery.isNullOrEmpty()) {
            sheetState = AssistSheetReducer.submitPrompt(sheetState, initialQuery)
        }
    }

    companion object {
        const val ACTION_TEXT_ASK: String = "ai.alphacompute.alphaphone.TEXT_ASK"
        const val EXTRA_INITIAL_PROMPT: String = "prompt"
    }
}
