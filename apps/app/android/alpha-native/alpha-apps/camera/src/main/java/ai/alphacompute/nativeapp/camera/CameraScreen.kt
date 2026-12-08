package ai.alphacompute.nativeapp.camera

import android.graphics.Bitmap
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val CameraBlack = Color(0xFF000000)
private val CameraObsidian = Color(0xFF0B0B0B)
private val CameraPanel = Color(0xFF141414)
private val CameraBorder = Color(0xFF262626)
private val CameraForeground = Color(0xFFFFFFFF)
private val CameraMuted = Color(0xFF8F8F8F)
private val CameraAlphaBlue = Color(0xFF0000FF)
private val CameraAccent = Color(0xFF8A93FF)
private val CameraRecordShutter = Color(0xFFEF4444)
private val CameraFocusTarget = Color(0xFFFACC15)

@Composable
fun CameraScreen(
    uiState: CameraUiState,
    lastThumbnail: Bitmap?,
    onPreviewViewReady: (PreviewView) -> Unit,
    onTapFocus: (xPx: Float, yPx: Float, widthPx: Float, heightPx: Float) -> Unit,
    onPinchZoom: (scaleFactor: Float) -> Unit,
    onSelectMode: (CameraMode) -> Unit,
    onTriggerShutter: () -> Unit,
    onSwitchLens: () -> Unit,
    onCycleFlash: () -> Unit,
    onCycleTimer: () -> Unit,
    onSelectZoomPreset: (ZoomPreset) -> Unit,
    onOpenGallery: () -> Unit,
    onRequestPermissions: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onCancelExternalCapture: () -> Unit,
    onDismissStatus: () -> Unit,
    onClearFocus: () -> Unit,
) {
    if (!uiState.hasCameraPermission) {
        CameraPermissionScreen(
            permanentlyDenied = uiState.permissionPermanentlyDenied,
            onRequestPermissions = onRequestPermissions,
            onOpenAppSettings = onOpenAppSettings,
            showCancel = uiState.launchMode.isExternalCapture,
            onCancel = onCancelExternalCapture,
        )
        return
    }

    var showShutterFlash by remember { mutableStateOf(false) }
    LaunchedEffect(uiState.shutterFlashTick) {
        if (uiState.shutterFlashTick > 0L) {
            showShutterFlash = true
            delay(110L)
            showShutterFlash = false
        }
    }

    LaunchedEffect(uiState.focusIndicator?.triggeredAtMs) {
        if (uiState.focusIndicator != null) {
            delay(1_600L)
            onClearFocus()
        }
    }

    LaunchedEffect(uiState.statusMessage) {
        if (uiState.statusMessage != null) {
            delay(1_800L)
            onDismissStatus()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CameraBlack),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(CameraBlack),
        ) {
            val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)

            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        onPreviewViewReady(this)
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(widthPx, heightPx) {
                        detectTapGestures { offset ->
                            onTapFocus(offset.x, offset.y, widthPx, heightPx)
                        }
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, _, zoom, _ ->
                            if (zoom != 1f) {
                                onPinchZoom(zoom)
                            }
                        }
                    },
            )

            androidx.compose.animation.AnimatedVisibility(
                visible = showShutterFlash,
                enter = fadeIn(tween(40)),
                exit = fadeOut(tween(110)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.White.copy(alpha = 0.65f)),
                )
            }

            uiState.focusIndicator?.let { focus ->
                val ringSizePx = with(androidx.compose.ui.platform.LocalDensity.current) { 72.dp.toPx() }
                val offsetX = (focus.xFraction * widthPx - ringSizePx / 2f).roundToInt()
                val offsetY = (focus.yFraction * heightPx - ringSizePx / 2f).roundToInt()
                Box(
                    modifier = Modifier
                        .offset { IntOffset(offsetX, offsetY) }
                        .size(72.dp)
                        .border(2.dp, CameraFocusTarget, RoundedCornerShape(8.dp)),
                )
            }

            CameraTopBar(
                uiState = uiState,
                onCycleFlash = onCycleFlash,
                onCycleTimer = onCycleTimer,
                onCancelExternalCapture = onCancelExternalCapture,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )

            val bannerText = uiState.errorMessage ?: uiState.statusMessage
            androidx.compose.animation.AnimatedVisibility(
                visible = !bannerText.isNullOrBlank(),
                enter = fadeIn(tween(140)),
                exit = fadeOut(tween(180)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 68.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (uiState.errorMessage != null) {
                        CameraRecordShutter.copy(alpha = 0.92f)
                    } else {
                        CameraObsidian.copy(alpha = 0.88f)
                    },
                    border = BorderStroke(1.dp, CameraBorder),
                ) {
                    Text(
                        text = bannerText.orEmpty(),
                        color = CameraForeground,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    )
                }
            }

            uiState.countdownRemainingSec?.let { count ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(CameraBlack.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = count.toString(),
                        color = CameraForeground,
                        fontSize = 96.sp,
                        fontWeight = FontWeight.Light,
                    )
                }
            }

            ZoomChipBar(
                presets = uiState.availableZoomPresets,
                currentZoom = uiState.zoomRatio,
                onSelectPreset = onSelectZoomPreset,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp),
            )
        }

        CameraControlDeck(
            uiState = uiState,
            lastThumbnail = lastThumbnail,
            onSelectMode = onSelectMode,
            onTriggerShutter = onTriggerShutter,
            onSwitchLens = onSwitchLens,
            onOpenGallery = onOpenGallery,
        )
    }
}

@Composable
private fun CameraTopBar(
    uiState: CameraUiState,
    onCycleFlash: () -> Unit,
    onCycleTimer: () -> Unit,
    onCancelExternalCapture: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (uiState.launchMode.isExternalCapture) {
            Surface(
                shape = CircleShape,
                color = CameraObsidian.copy(alpha = 0.78f),
                border = BorderStroke(1.dp, CameraBorder),
            ) {
                IconButton(
                    onClick = onCancelExternalCapture,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Cancel capture",
                        tint = CameraForeground,
                    )
                }
            }
        } else {
            TopControlChip(
                label = uiState.flashMode.label,
                contentDesc = cameraFlashButtonLabel(uiState.flashMode),
                active = uiState.flashMode == FlashMode.ON,
                enabled = !uiState.isRecordingVideo && uiState.hasFlashUnit,
                icon = {
                    Icon(
                        imageVector = when (uiState.flashMode) {
                            FlashMode.AUTO -> Icons.Rounded.FlashAuto
                            FlashMode.ON -> Icons.Rounded.FlashOn
                            FlashMode.OFF -> Icons.Rounded.FlashOff
                        },
                        contentDescription = null,
                        tint = if (uiState.flashMode == FlashMode.ON) CameraAccent else CameraForeground,
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = onCycleFlash,
            )
        }

        if (uiState.isRecordingVideo) {
            Surface(
                shape = CircleShape,
                color = CameraObsidian.copy(alpha = 0.90f),
                border = BorderStroke(1.dp, CameraRecordShutter),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(CameraRecordShutter),
                    )
                    Text(
                        text = CameraFormatters.formatRecordingDuration(uiState.recordingElapsedSec),
                        color = CameraForeground,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        } else if (uiState.launchMode.isExternalCapture) {
            TopControlChip(
                label = uiState.flashMode.label,
                contentDesc = cameraFlashButtonLabel(uiState.flashMode),
                active = uiState.flashMode == FlashMode.ON,
                enabled = uiState.hasFlashUnit,
                icon = {
                    Icon(
                        imageVector = when (uiState.flashMode) {
                            FlashMode.AUTO -> Icons.Rounded.FlashAuto
                            FlashMode.ON -> Icons.Rounded.FlashOn
                            FlashMode.OFF -> Icons.Rounded.FlashOff
                        },
                        contentDescription = null,
                        tint = if (uiState.flashMode == FlashMode.ON) CameraAccent else CameraForeground,
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = onCycleFlash,
            )
        } else {
            Spacer(modifier = Modifier.width(8.dp))
        }

        TopControlChip(
            label = uiState.timerOption.label,
            contentDesc = cameraTimerButtonLabel(uiState.timerOption),
            active = uiState.timerOption != TimerOption.OFF,
            enabled = !uiState.isRecordingVideo,
            icon = {
                Icon(
                    imageVector = Icons.Rounded.Timer,
                    contentDescription = null,
                    tint = if (uiState.timerOption != TimerOption.OFF) CameraAccent else CameraForeground,
                    modifier = Modifier.size(18.dp),
                )
            },
            onClick = onCycleTimer,
        )
    }
}

@Composable
private fun TopControlChip(
    label: String,
    contentDesc: String,
    active: Boolean,
    enabled: Boolean,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (active) CameraPanel.copy(alpha = 0.92f) else CameraObsidian.copy(alpha = 0.78f),
        border = BorderStroke(1.dp, if (active) CameraAccent else CameraBorder),
        modifier = Modifier
            .height(44.dp)
            .semantics {
                contentDescription = contentDesc
                role = Role.Button
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            icon()
            Text(
                text = label,
                color = if (active) CameraAccent else CameraForeground,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun ZoomChipBar(
    presets: List<ZoomPreset>,
    currentZoom: Float,
    onSelectPreset: (ZoomPreset) -> Unit,
    modifier: Modifier = Modifier,
) {
    val activePreset = CameraFormatters.closestZoomPreset(currentZoom, presets)
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = CameraObsidian.copy(alpha = 0.84f),
        border = BorderStroke(1.dp, CameraBorder),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (preset in presets) {
                val selected = preset == activePreset
                Surface(
                    onClick = { onSelectPreset(preset) },
                    shape = CircleShape,
                    color = if (selected) CameraPanel else Color.Transparent,
                    border = if (selected) BorderStroke(1.dp, CameraAccent) else null,
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = if (selected) CameraFormatters.formatZoomLabel(currentZoom) else preset.label,
                            color = if (selected) CameraAccent else CameraMuted,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        )
                    }
                }
            }
            if (activePreset == null) {
                Surface(
                    shape = CircleShape,
                    color = CameraPanel,
                    border = BorderStroke(1.dp, CameraAccent),
                    modifier = Modifier.height(36.dp),
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = CameraFormatters.formatZoomLabel(currentZoom),
                            color = CameraAccent,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraControlDeck(
    uiState: CameraUiState,
    lastThumbnail: Bitmap?,
    onSelectMode: (CameraMode) -> Unit,
    onTriggerShutter: () -> Unit,
    onSwitchLens: () -> Unit,
    onOpenGallery: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(CameraBlack)
            .navigationBarsPadding()
            .padding(top = 12.dp, bottom = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (mode in CameraMode.entries) {
                val selected = uiState.mode == mode
                Surface(
                    onClick = { onSelectMode(mode) },
                    enabled = !uiState.isModeLocked || selected,
                    shape = CircleShape,
                    color = if (selected) CameraPanel else Color.Transparent,
                    border = if (selected) BorderStroke(1.dp, CameraBorder) else null,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = if (mode == CameraMode.PHOTO) Icons.Rounded.PhotoCamera else Icons.Rounded.Videocam,
                            contentDescription = null,
                            tint = when {
                                selected && mode == CameraMode.VIDEO -> CameraRecordShutter
                                selected -> CameraAccent
                                else -> CameraMuted
                            },
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = mode.label,
                            color = if (selected) CameraForeground else CameraMuted,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!uiState.launchMode.isExternalCapture) {
                Surface(
                    onClick = onOpenGallery,
                    enabled = !uiState.isRecordingVideo,
                    shape = RoundedCornerShape(14.dp),
                    color = CameraPanel,
                    border = BorderStroke(1.dp, CameraBorder),
                    modifier = Modifier
                        .size(54.dp)
                        .semantics { contentDescription = CAMERA_OPEN_GALLERY_LABEL },
                ) {
                    if (lastThumbnail != null) {
                        Image(
                            bitmap = lastThumbnail.asImageBitmap(),
                            contentDescription = "Latest photo",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.PhotoLibrary,
                                contentDescription = "Photos",
                                tint = CameraMuted,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }
            } else {
                Spacer(modifier = Modifier.size(54.dp))
            }

            ShutterButton(
                mode = uiState.mode,
                isRecording = uiState.isRecordingVideo,
                isCapturing = uiState.isCapturingPhoto,
                countdownActive = uiState.countdownRemainingSec != null,
                onClick = onTriggerShutter,
            )

            Surface(
                onClick = onSwitchLens,
                enabled = uiState.canSwitchLens,
                shape = CircleShape,
                color = CameraPanel,
                border = BorderStroke(1.dp, CameraBorder),
                modifier = Modifier
                    .size(54.dp)
                    .semantics { contentDescription = CAMERA_SWITCH_LENS_LABEL },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Cameraswitch,
                        contentDescription = CAMERA_SWITCH_LENS_LABEL,
                        tint = if (uiState.canSwitchLens) CameraForeground else CameraMuted,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ShutterButton(
    mode: CameraMode,
    isRecording: Boolean,
    isCapturing: Boolean,
    countdownActive: Boolean,
    onClick: () -> Unit,
) {
    val innerSize by animateDpAsState(
        targetValue = when {
            isRecording -> 28.dp
            isCapturing -> 54.dp
            else -> 60.dp
        },
        animationSpec = tween(160),
        label = "shutterSize",
    )
    val innerRadius by animateDpAsState(
        targetValue = if (isRecording) 8.dp else 30.dp,
        animationSpec = tween(160),
        label = "shutterRadius",
    )
    val fillColor = when {
        countdownActive -> CameraAccent
        mode == CameraMode.VIDEO -> CameraRecordShutter
        else -> CameraForeground
    }
    val actionLabel = when {
        countdownActive -> CAMERA_CANCEL_TIMER_LABEL
        mode == CameraMode.VIDEO && isRecording -> CAMERA_STOP_VIDEO_LABEL
        mode == CameraMode.VIDEO -> CAMERA_START_VIDEO_LABEL
        else -> CAMERA_SHUTTER_PHOTO_LABEL
    }

    Box(
        modifier = Modifier
            .size(76.dp)
            .clip(CircleShape)
            .border(3.dp, CameraForeground, CircleShape)
            .clickable(enabled = !isCapturing, onClick = onClick)
            .semantics {
                contentDescription = actionLabel
                role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(innerSize)
                .clip(RoundedCornerShape(innerRadius))
                .background(fillColor),
        )
    }
}

@Composable
private fun CameraPermissionScreen(
    permanentlyDenied: Boolean,
    onRequestPermissions: () -> Unit,
    onOpenAppSettings: () -> Unit,
    showCancel: Boolean,
    onCancel: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CameraBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(24.dp),
    ) {
        if (showCancel) {
            IconButton(
                onClick = onCancel,
                modifier = Modifier.align(Alignment.TopStart),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Cancel",
                    tint = CameraForeground,
                )
            }
        }

        Surface(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = CameraPanel,
            border = BorderStroke(1.dp, CameraBorder),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(CameraObsidian)
                        .border(1.dp, CameraBorder, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhotoCamera,
                        contentDescription = null,
                        tint = CameraAccent,
                        modifier = Modifier.size(30.dp),
                    )
                }

                Text(
                    text = "Camera access needed",
                    color = CameraForeground,
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )

                Text(
                    text = "Allow Camera and Microphone access to capture photos and record videos directly to your Alpha library.",
                    color = CameraMuted,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(6.dp))

                Button(
                    onClick = onRequestPermissions,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CameraAlphaBlue,
                        contentColor = CameraForeground,
                    ),
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text(
                        text = CAMERA_GRANT_ACCESS_LABEL,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                if (permanentlyDenied) {
                    OutlinedButton(
                        onClick = onOpenAppSettings,
                        border = BorderStroke(1.dp, CameraBorder),
                        shape = CircleShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Text(
                            text = "Open app settings",
                            color = CameraForeground,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}
