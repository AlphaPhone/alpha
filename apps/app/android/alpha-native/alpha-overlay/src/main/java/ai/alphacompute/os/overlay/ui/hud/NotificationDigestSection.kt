package ai.alphacompute.os.overlay.ui.hud

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Newspaper
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import ai.alphacompute.os.overlay.model.DigestBundle
import ai.alphacompute.os.overlay.model.NotificationDigestEntry
import ai.alphacompute.os.overlay.ui.theme.LocalAlphaOverlayStatusColors

/**
 * Compact Native Notification Digest Sheet section rendered inside the overlay HUD.
 * Displays live notifications screened fail-closed by `NotificationPrivacyFilter`,
 * with honest empty, disconnected, and error states when no notifications are available.
 */
@Composable
fun NotificationDigestSection(
    entries: List<NotificationDigestEntry>,
    brokerConnected: Boolean,
    digestLoaded: Boolean,
    errorMessage: String?,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalAlphaOverlayStatusColors.current

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Grouped summaries",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Surface(
                shape = CircleShape,
                color = statusColors.verifiedContainer,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VerifiedUser,
                        contentDescription = null,
                        tint = statusColors.onVerifiedContainer,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = "On-device - Zero GMS",
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColors.onVerifiedContainer,
                    )
                }
            }
        }

        if (entries.isEmpty()) {
            val (emptyTitle, emptyDetail) = when {
                !brokerConnected ->
                    "Alpha Core is not connected" to
                        "Open Alpha Phone to load live notifications with on-device privacy filtering."
                errorMessage != null ->
                    "Notification feed unavailable" to AlphaOverlayBrokerProtocol.formatBrokerErrorMessage(
                        errorCode = null,
                        errorMessage = errorMessage,
                        fallback = "Could not load notifications from Alpha Core.",
                    )
                !digestLoaded ->
                    "Loading notifications" to
                        "Checking Alpha Core for unread notifications."
                else ->
                    "No unread notifications" to
                        "New notifications appear here with sensitive 2FA, credential, and financial alerts redacted on-device."
            }
            DigestStatusCard(title = emptyTitle, detail = emptyDetail)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                entries.forEach { entry ->
                    DigestEntryCard(entry = entry)
                }
            }
        }
    }
}

@Composable
private fun DigestStatusCard(
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DigestEntryCard(
    entry: NotificationDigestEntry,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalAlphaOverlayStatusColors.current
    val isRedacted = entry.isPrivacyRedacted

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = if (isRedacted) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (isRedacted) {
                statusColors.verified.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            },
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(
                            if (isRedacted) {
                                statusColors.verifiedContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isRedacted) Icons.Rounded.Lock else bundleIcon(entry.bundle),
                        contentDescription = null,
                        tint = if (isRedacted) {
                            statusColors.onVerifiedContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        modifier = Modifier.size(16.dp),
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.threadTitle,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${entry.appName} - ${entry.bundle.displayLabel}" +
                            if (entry.messageCount > 1) " (${entry.messageCount})" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Text(
                    text = entry.timestampLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (isRedacted) {
                Surface(
                    shape = CircleShape,
                    color = statusColors.verifiedContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = "Privacy redacted",
                            tint = statusColors.onVerifiedContainer,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = entry.privacyState.badgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = statusColors.onVerifiedContainer,
                        )
                    }
                }
            }

            Text(
                text = entry.summaryText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun bundleIcon(bundle: DigestBundle): ImageVector = when (bundle) {
    DigestBundle.SECURITY_REDACTED -> Icons.Rounded.Lock
    DigestBundle.CONVERSATIONS -> Icons.Rounded.Forum
    DigestBundle.SOCIAL -> Icons.Rounded.Groups
    DigestBundle.NEWS -> Icons.Rounded.Newspaper
    DigestBundle.PROMOTIONS -> Icons.Rounded.LocalOffer
    DigestBundle.UPDATES -> Icons.Rounded.Notifications
}
