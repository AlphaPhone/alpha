package ai.alphacompute.nativeapp.common.theme

import ai.alphacompute.ipc.AlphaIpcContract
import android.content.Context
import android.database.ContentObserver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.Density
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

internal fun alphaFontScale(system: Float, percent: Int): Float =
    when (percent) {
        75, 100, 115, 130, 150 -> system * (percent / 100f)
        else -> system
    }

private fun readScale(context: Context): Int = runCatching {
    if (!AlphaIpcContract.hasSameSignatureAsCore(context) ||
        context.packageManager.resolveContentProvider(AlphaIpcContract.PREFERENCES_AUTHORITY, 0)?.packageName !=
        AlphaIpcContract.CORE_PACKAGE
    ) return 100
    context.contentResolver.call(
        AlphaIpcContract.PREFERENCES_URI_STRING.toUri(),
        AlphaIpcContract.PREF_METHOD_GET,
        AlphaIpcContract.KEY_TEXT_SCALE,
        null,
    )?.getString(AlphaIpcContract.PREF_ARG_VALUE)?.toIntOrNull() ?: 100
}.getOrDefault(100)

val LocalAlphaTextScaleApplied = staticCompositionLocalOf { false }

/** Alpha's own type adjustment composes with the Android accessibility scale. */
@Composable
fun rememberAlphaTextDensity(): Density {
    val base = LocalDensity.current
    if (LocalInspectionMode.current || LocalAlphaTextScaleApplied.current) return base
    val context = LocalContext.current.applicationContext
    val values = remember(context) {
        callbackFlow<Unit> {
            val observer = object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) { trySend(Unit) }
            }
            val registered = runCatching {
                context.contentResolver.registerContentObserver(
                    AlphaIpcContract.preferenceKeyUri(AlphaIpcContract.KEY_TEXT_SCALE), false, observer,
                )
            }.isSuccess
            trySend(Unit)
            awaitClose {
                if (registered) runCatching { context.contentResolver.unregisterContentObserver(observer) }
            }
        }.conflate().map { readScale(context) }.flowOn(Dispatchers.IO)
    }
    val percent = values.collectAsStateWithLifecycle(initialValue = 100).value
    return remember(base, percent) {
        if (percent == 100) base else Density(base.density, alphaFontScale(base.fontScale, percent))
    }
}
