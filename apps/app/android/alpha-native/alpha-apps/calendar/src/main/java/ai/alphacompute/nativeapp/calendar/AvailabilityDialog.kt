package ai.alphacompute.nativeapp.calendar

import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy

// spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
@Composable
internal fun AvailabilityDialog(review: AvailabilityReview) = key(review) {
    val shown by review.state.collectAsState()
    if (shown !== AvailabilityStep.Closed) Dialog(
        onDismissRequest = review::cancel,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
    ) {
        val view = LocalView.current
        DisposableEffect(review, view) {
            val observer = view.viewTreeObserver
            val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
                if (focused) review.open(view::hasWindowFocus) else review.cancel()
            }
            observer.addOnWindowFocusChangeListener(listener)
            if (view.hasWindowFocus()) review.open(view::hasWindowFocus)
            onDispose {
                if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener)
                review.cancel()
            }
        }
        AvailabilityContent(review, shown)
    }
}

// spec/app/calendar/sharing.md, "The sheet offers the phone's calendars with none ticked, reads only the ticked ones, and shares only a free or busy answer it showed"
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AvailabilityContent(review: AvailabilityReview, shown: AvailabilityStep) {
    if (shown === AvailabilityStep.Closed) return
    Surface(shape = MaterialTheme.shapes.extraLarge) {
        key(review, shown::class) {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    if (shown is AvailabilityStep.Answered) "Share availability with Alpha?" else "Check availability",
                    style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() },
                )
                when (shown) {
                    AvailabilityStep.Waiting, AvailabilityStep.Loading -> Text("Checking calendars…")
                    AvailabilityStep.NeedsAccess -> {
                        Text(review.range)
                        Text("Calendar needs permission to read events. If you allow access, ask Alpha again.")
                    }
                    is AvailabilityStep.Choosing -> {
                        Text(review.range)
                        Text("Choose up to 16 calendars. Calendar names, accounts and event titles stay on this phone.")
                        for (choice in shown.offered) {
                            val checked = choice.id in shown.ticked
                            val enabled = shown.enabled(choice.id)
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                                    value = checked, enabled = enabled, role = Role.Checkbox,
                                    onValueChange = { review.toggle(shown, choice) },
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Checkbox(checked = checked, enabled = enabled, onCheckedChange = null)
                                Column(Modifier.weight(1f)) {
                                    Text(choice.label)
                                    Text(choice.account, style = MaterialTheme.typography.bodySmall)
                                    if (!choice.local) Text("Synced calendar. Availability is unknown.")
                                }
                            }
                        }
                    }
                    is AvailabilityStep.Reading -> Text("Checking availability…")
                    is AvailabilityStep.Answered -> Text(shown.summary)
                    AvailabilityStep.Sharing -> Text("Checking again before sharing…")
                    is AvailabilityStep.Unavailable -> Text(shown.message + " Nothing was shared.")
                    AvailabilityStep.Closed -> Unit
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    TextButton(onClick = review::cancel) { Text("Cancel") }
                    if (shown === AvailabilityStep.NeedsAccess) {
                        Button(onClick = review::requestAccess) { Text("Request access") }
                    }
                    if (shown is AvailabilityStep.Choosing) {
                        Button(onClick = { review.check(shown) }, enabled = shown.canCheck) { Text("Check") }
                    }
                    if (shown is AvailabilityStep.Answered) {
                        Button(onClick = { review.share(shown) }) { Text("Share") }
                    }
                }
            }
        }
    }
}
