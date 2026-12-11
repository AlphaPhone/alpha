package ai.alphacompute.os.overlay.ui.components

import ai.alphacompute.os.overlay.model.ScreenshotAttachment
import ai.alphacompute.os.overlay.ui.theme.LocalAlphaOverlayDockTokens
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Removable screenshot preview thumbnail chip row rendered directly above the Ask Alpha composer. */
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
    val tokens = LocalAlphaOverlayDockTokens.current
    val previewBitmap = remember(attachment.id, attachment.base64Data, attachment.isImage) {
        if (attachment.isImage) decodePreviewImageBitmap(attachment.base64Data) else null
    }
    val chipShape = RoundedCornerShape(16.dp)

    if (!attachment.isImage) {
        Box(modifier = Modifier.height(thumbnailSize)) {
            Surface(
                modifier = Modifier
                    .height(thumbnailSize)
                    .widthIn(min = 112.dp, max = 180.dp),
                shape = chipShape,
                color = tokens.composerSurface,
                border = BorderStroke(width = 1.dp, color = tokens.border),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 10.dp, end = if (onRemove != null) 28.dp else 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = AlphaLucideIcons.FileText,
                        contentDescription = null,
                        tint = tokens.accent,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = attachment.displayName,
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = attachment.mimeType.substringAfter('/').uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.muted,
                            maxLines = 1,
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
                        .background(tokens.dockSurface.copy(alpha = 0.92f))
                        .semantics { contentDescription = "Remove ${attachment.displayName}" }
                        .clickable(role = Role.Button, onClick = onRemove),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = AlphaLucideIcons.Close,
                        contentDescription = null,
                        tint = tokens.ink,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
        return
    }

    Box(
        modifier = Modifier.size(thumbnailSize),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = chipShape,
            color = tokens.composerSurface,
            border = BorderStroke(width = 1.dp, color = tokens.border),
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
                        imageVector = AlphaLucideIcons.Image,
                        contentDescription = attachment.displayName,
                        tint = tokens.muted,
                        modifier = Modifier.size(22.dp),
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
                    .background(tokens.dockSurface.copy(alpha = 0.92f))
                    .semantics { contentDescription = "Remove ${attachment.displayName}" }
                    .clickable(role = Role.Button, onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = AlphaLucideIcons.Close,
                    contentDescription = null,
                    tint = tokens.ink,
                    modifier = Modifier.size(12.dp),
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
