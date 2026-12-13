package ai.alphacompute.nativeapp.common.ipc

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics

internal fun alertSourceOptions(selected: AlertSession?, available: AlertSession?): List<Pair<String, AlertSession?>> =
    if (available == null || selected != null && selected != available) emptyList()
    else listOf("This device" to null, "Alpha" to available)

@Composable
fun AlertSourceMenu(
    selected: AlertSession?,
    available: AlertSession?,
    cover: @Composable () -> Unit,
    select: (AlertSession?) -> Unit,
) {
    val options = remember(selected, available) { alertSourceOptions(selected, available) }
    if (options.isEmpty()) return
    val current = options.single { it.second == selected }.first
    var expanded by remember(selected, available) { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                if (selected == null) Icons.Outlined.Smartphone else Icons.Outlined.AccountCircle,
                contentDescription = "Alert source, $current",
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            cover()
            for ((label, source) in options) {
                val active = source == selected
                DropdownMenuItem(
                    modifier = Modifier.semantics { this.selected = active },
                    text = { Text(label) },
                    trailingIcon = { if (active) Icon(Icons.Outlined.Check, contentDescription = null) },
                    onClick = {
                        expanded = false
                        if (!active) select(source)
                    },
                )
            }
        }
    }
}
