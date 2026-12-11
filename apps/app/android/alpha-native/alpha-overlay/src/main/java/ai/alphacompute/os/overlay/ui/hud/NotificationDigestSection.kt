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
import ai.alphacompute.os.overlay.ui.components.AlphaLucideIcons
import ai.alphacompute.os.overlay.ui.theme.LocalAlphaOverlayDockTokens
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
    partial: Boolean,
    errorMessage: String?,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalAlphaOverlayStatusColors.current
    val tokens = LocalAlphaOverlayDockTokens.current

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
                color = tokens.ink,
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
                        imageVector = AlphaLucideIcons.ShieldCheck,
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

        if (partial) {
            DigestStatusCard(
                title = "Partial digest",
                detail = "Some notifications fall outside this check. Unread items may be missing.",
            )
        }
        if (entries.isEmpty() && !partial) {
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
    val tokens = LocalAlphaOverlayDockTokens.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = tokens.composerSurface,
        border = BorderStroke(width = 1.dp, color = tokens.border),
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
                color = tokens.ink,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.muted,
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
    val tokens = LocalAlphaOverlayDockTokens.current
    val isRedacted = entry.isPrivacyRedacted

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = tokens.composerSurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (isRedacted) {
                statusColors.verified.copy(alpha = 0.45f)
            } else {
                tokens.border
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
                                tokens.dockSurface
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isRedacted) AlphaLucideIcons.Lock else bundleIcon(entry.bundle),
                        contentDescription = null,
                        tint = if (isRedacted) {
                            statusColors.onVerifiedContainer
                        } else {
                            tokens.accent
                        },
                        modifier = Modifier.size(16.dp),
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.threadTitle,
                        style = MaterialTheme.typography.labelLarge,
                        color = tokens.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${entry.appName} - ${entry.bundle.displayLabel}" +
                            if (entry.messageCount > 1) " (${entry.messageCount})" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Text(
                    text = entry.timestampLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.muted,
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
                            imageVector = AlphaLucideIcons.Shield,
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
                color = tokens.muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun bundleIcon(bundle: DigestBundle): ImageVector = when (bundle) {
    DigestBundle.SECURITY_REDACTED -> AlphaLucideIcons.Lock
    DigestBundle.CONVERSATIONS -> AlphaLucideIcons.MessageSquare
    DigestBundle.SOCIAL -> AlphaLucideIcons.Users
    DigestBundle.NEWS -> AlphaLucideIcons.Newspaper
    DigestBundle.PROMOTIONS -> AlphaLucideIcons.Tag
    DigestBundle.UPDATES -> AlphaLucideIcons.Bell
}
