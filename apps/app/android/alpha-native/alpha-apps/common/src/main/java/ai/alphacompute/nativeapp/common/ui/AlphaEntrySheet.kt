package ai.alphacompute.nativeapp.common.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlphaEntrySheet(
    onDismiss: () -> Unit,
    secure: Boolean = false,
    allowDismiss: () -> Boolean = { true },
    content: @Composable () -> Unit,
) {
    val latestDismiss = rememberUpdatedState(allowDismiss)
    ModalBottomSheet(
        contentWindowInsets = { alphaSheetInsets() },
        onDismissRequest = { if (latestDismiss.value()) onDismiss() },
        sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { it != SheetValue.Hidden || latestDismiss.value() },
        ),
        properties = ModalBottomSheetProperties(
            securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit,
        ),
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = null,
    ) {
        Box(Modifier.fillMaxWidth()) { content() }
    }
}

@Composable
fun AlphaEntryHeader(
    title: String,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    titleModifier: Modifier = Modifier,
    cancelModifier: Modifier = Modifier,
    cancelLabel: String = "Cancel",
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth()) {
        Spacer(
            Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp, bottom = 6.dp)
                .size(width = 34.dp, height = 4.dp)
                .background(colors.onSurface.copy(alpha = 0.24f), CircleShape),
        )
        Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                title, modifier = titleModifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
            IconButton(onClick = onCancel, modifier = cancelModifier.size(48.dp)) {
                Box(
                    Modifier.size(34.dp).background(colors.surfaceContainerHighest, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Outlined.Close, contentDescription = cancelLabel, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

/** Keep the editable node's accessible name as the prompt disappears. */
@Composable
fun AlphaEntryField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = label,
    icon: ImageVector? = null,
    multiline: Boolean = false,
    readOnly: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyLarge
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        readOnly = readOnly,
        keyboardOptions = keyboardOptions,
        textStyle = style.copy(color = colors.onSurface),
        singleLine = !multiline,
        maxLines = if (multiline) 4 else 1,
        cursorBrush = SolidColor(colors.primary),
        modifier = modifier.fillMaxWidth().semantics { contentDescription = label },
        decorationBox = { input ->
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = if (multiline) 100.dp else 56.dp)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = if (multiline) Alignment.Top else Alignment.CenterVertically,
            ) {
                if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text(
                        placeholder, style = style, color = colors.onSurfaceVariant,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                    input()
                }
            }
        },
    )
}

@Composable
fun AlphaEntryAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Button(
        enabled = enabled,
        onClick = onClick,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = AlphaBrandBlue,
            contentColor = Color.White,
            disabledContainerColor = colors.surfaceContainerHighest,
            disabledContentColor = colors.onSurfaceVariant,
        ),
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}
