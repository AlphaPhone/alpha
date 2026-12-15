package ai.alphacompute.os.settings.carrier

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.nativeapp.common.theme.rememberAlphaTextDensity
import ai.alphacompute.nativeui.components.AndroidSettingsScaffold
import ai.alphacompute.nativeui.components.SettingsActionRow
import ai.alphacompute.nativeui.components.SettingsCardGroup
import ai.alphacompute.nativeui.components.SettingsInfoBanner
import ai.alphacompute.nativeui.components.SettingsSectionHeader
import ai.alphacompute.nativeui.theme.AlphaNativeTheme
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import ai.alphacompute.os.settings.bridge.AndroidSettingsPlatformBridge
import ai.alphacompute.os.settings.vault.VaultClipboard
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope

// spec/app/settings/carrier.md, "Story: Read what my carrier needs to activate a SIM"
class CarrierSetupActivity : ComponentActivity() {
    private lateinit var bridge: AndroidSettingsPlatformBridge
    private lateinit var visit: CarrierVisit
    private var resumed = false
    private var top = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        window.decorView.apply {
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            }
            filterTouchesWhenObscured = true
        }
        enableEdgeToEdge()
        bridge = AndroidSettingsPlatformBridge(applicationContext)
        visit = CarrierVisit(
            lifecycleScope,
            SystemClock::elapsedRealtime,
            { AlphaIpcContract.isInteractiveAndUnlocked(this) },
            bridge::carrierSetup,
            { VaultClipboard.copy(applicationContext, it) },
        )
        setContent {
            CompositionLocalProvider(LocalDensity provides rememberAlphaTextDensity()) {
                AlphaNativeTheme(themeMode = rememberAlphaThemeMode()) {
                    val page by visit.page.collectAsState()
                    Setup(page)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        updateVisit()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) VaultClipboard.expire(applicationContext)
        updateVisit(hasFocus)
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        top = isTopResumedActivity
        updateVisit()
    }

    private fun updateVisit(focus: Boolean = hasWindowFocus()) {
        if (::visit.isInitialized) visit.foreground(focus && top && resumed && !isFinishing)
    }

    override fun onPause() {
        resumed = false
        visit.foreground(false)
        super.onPause()
    }

    override fun onDestroy() {
        visit.foreground(false)
        bridge.close()
        super.onDestroy()
    }

    private fun open(page: CarrierPage, action: String) {
        if (!visit.current(page)) return
        if (action == Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS &&
            (page !is CarrierPage.Shown || !page.details.smsChoice)
        ) return
        if (runCatching { startActivity(Intent(action)) }.isFailure) {
            Toast.makeText(this, "Android settings unavailable", Toast.LENGTH_SHORT).show()
        } else {
            visit.foreground(false)
        }
    }

    @Composable
    private fun Setup(page: CarrierPage) {
        AndroidSettingsScaffold(title = "Carrier & SIM setup", onNavigateBack = ::finish) {
            item {
                SettingsInfoBanner(
                    icon = Icons.Rounded.Info,
                    text = "You can check the IMEI before inserting a SIM. Details clear when you leave this screen. Copy uses the Android clipboard.",
                )
            }
            item {
                SettingsCardGroup {
                    when (page) {
                        is CarrierPage.Reading -> item { Status("Reading identifiers…") }
                        is CarrierPage.Guide -> {
                            if (page.failed) item { Status("Read unavailable. Try again or open About phone.") }
                            item { SettingsActionRow(title = "Show identifiers", onClick = { visit.request(page, false) }) }
                        }
                        is CarrierPage.Shown -> {
                            if (page.readingEid) item { Status("Reading EID…") }
                            else {
                                item { SettingsActionRow(title = "Refresh identifiers", onClick = { visit.request(page, false) }) }
                                if (page.details.esim) item {
                                    SettingsActionRow(title = "Read EID", onClick = { visit.request(page, true) })
                                }
                            }
                            page.eid?.let { item { Readout(page, it) } }
                        }
                    }
                }
            }
            if (page is CarrierPage.Shown) {
                page.details.groups.forEach { (heading, rows) ->
                    item { SettingsSectionHeader(title = heading) }
                    item {
                        SettingsCardGroup {
                            rows.forEach { field -> item { Readout(page, field) } }
                        }
                    }
                }
            }
            item { SettingsSectionHeader(title = "Android settings") }
            item {
                SettingsCardGroup {
                    fun link(label: String, action: String) = item {
                        SettingsActionRow(title = label, showChevron = true, onClick = { open(page, action) })
                    }
                    link("About phone", Settings.ACTION_DEVICE_INFO_SETTINGS)
                    link("SIMs", if (Build.VERSION.SDK_INT >= 31) Settings.ACTION_MANAGE_ALL_SIM_PROFILES_SETTINGS else Settings.ACTION_WIRELESS_SETTINGS)
                    link("Mobile networks", Settings.ACTION_DATA_ROAMING_SETTINGS)
                    link("Access point names", Settings.ACTION_APN_SETTINGS)
                    if (page is CarrierPage.Shown && page.details.smsChoice) {
                        link("Choose default SMS app", Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                    }
                }
            }
        }
    }

    @Composable
    private fun Status(message: String) {
        SettingsActionRow(title = message, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }

    @Composable
    private fun Readout(page: CarrierPage.Shown, field: CarrierField) {
        val tap = if (field.copyable) Modifier.clickable(role = Role.Button, onClickLabel = "Copy " + field.title) {
            if (!visit.current(page)) return@clickable
            val message = if (visit.copy(page, field)) "Copied" else "Could not copy"
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        } else Modifier
        Column(Modifier.fillMaxWidth().then(tap).padding(horizontal = 18.dp, vertical = 12.dp)) {
            Text(field.title, style = MaterialTheme.typography.titleMedium)
            Text(field.text, style = MaterialTheme.typography.bodyMedium)
            if (field.copyable) Text("Copy", color = MaterialTheme.colorScheme.primary)
        }
    }
}
