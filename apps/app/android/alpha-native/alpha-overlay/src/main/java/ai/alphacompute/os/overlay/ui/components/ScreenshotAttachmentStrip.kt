package ai.alphacompute.os.overlay.ui.components

import ai.alphacompute.os.overlay.model.ScreenshotAttachment
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Codex-style removable thumbnail chip row rendered directly above the Ask Alpha composer. */
@Composable
fun ScreenshotAttachmentStrip(
    attachments: List<ScreenshotAttachment>,
    onRemove: ((String) -> Unit)? = null,
    thumbnailSize: Dp = 64.dp,
    modifier: Modifier = Modifier,
) {
    if (attachments.isEmpty()) return

    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(vertical = 2.dp),
    ) {
        items(attachments, key = { it.id }) { attachment ->
            ScreenshotThumbnailChip(
                attachment = attachment,
                thumbnailSize = thumbnailSize,
                onRemove = onRemove?.let { remove -> { remove(attachment.id) } },
            )
        }
    }
}

@Composable
private fun ScreenshotThumbnailChip(
    attachment: ScreenshotAttachment,
    thumbnailSize: Dp,
    onRemove: (() -> Unit)?,
) {
    val previewBitmap = remember(attachment.id, attachment.base64Data) {
        decodePreviewImageBitmap(attachment.base64Data)
    }
    val chipShape = RoundedCornerShape(14.dp)

    Box(
        modifier = Modifier.size(thumbnailSize),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = chipShape,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            border = BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f),
            ),
            tonalElevation = 1.dp,
        ) {
            if (previewBitmap != null) {
                Image(
                    bitmap = previewBitmap,
                    contentDescription = attachment.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(chipShape),
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Image,
                        contentDescription = attachment.displayName,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }

        if (onRemove != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.88f))
                    .semantics { contentDescription = "Remove ${attachment.displayName}" }
                    .clickable(role = Role.Button, onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.inverseOnSurface,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}

private fun decodePreviewImageBitmap(base64Data: String): ImageBitmap? = runCatching {
    if (base64Data.isBlank()) return null
    val bytes = Base64.decode(base64Data, Base64.DEFAULT)
    if (bytes.isEmpty()) return null
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}.getOrNull()
