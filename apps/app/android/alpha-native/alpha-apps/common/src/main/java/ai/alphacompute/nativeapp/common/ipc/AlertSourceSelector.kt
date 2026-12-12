package ai.alphacompute.nativeapp.common.ipc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun AlertSourceSelector(
    selected: AlertSession?,
    available: AlertSession?,
    select: (AlertSession?) -> Unit,
) {
    if (available == null) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
        FilterChip(selected == null, { select(null) }, label = { Text("This device") })
        FilterChip(selected != null, { select(available) }, label = { Text("Alpha") })
    }
}
