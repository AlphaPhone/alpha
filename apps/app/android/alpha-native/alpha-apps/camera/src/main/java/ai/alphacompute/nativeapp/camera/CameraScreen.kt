package ai.alphacompute.nativeapp.camera

import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.screen.screenPlacement
import android.graphics.Bitmap
import android.view.ViewOutlineProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val CameraBlack = Color(0xFF000000)
private val CameraPanel = Color(0xFF161616)
private val CameraBorder = Color(0xFF262626)
private val CameraForeground = Color(0xFFFFFFFF)
private val CameraMuted = Color(0xFF9A9A9A)
private val CameraAlphaBlue = Color(0xFF0000FF)
private val CameraRecordShutter = Color(0xFFE5484D)
private val CameraFocusTarget = Color(0xFFF5D25B)
private val CameraAskAlphaDockClearance = 88.dp

internal val LocalCameraControlMounts = staticCompositionLocalOf<ScreenPlacements<Unit>?> { null }

@Composable
private fun Modifier.cameraControl(label: String): Modifier {
    val mounts = LocalCameraControlMounts.current ?: return this
    return screenPlacement(mounts, Unit, label)
}

private val CameraOgModeOrder = listOf(
    CameraMode.VIDEO,
    CameraMode.PHOTO,
)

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
    onSelectFlash: (FlashMode) -> Unit,
    onCycleTimer: () -> Unit,
    onCycleDocumentFilter: () -> Unit,
    onSelectZoomPreset: (ZoomPreset) -> Unit,
    onExecuteDetectedCode: (DetectedCode) -> Unit,
    onCopyDetectedCode: (DetectedCode) -> Unit,
    onDismissDetectedCode: () -> Unit,
    onRemoveScannedPage: (String) -> Unit,
    onClearScannedPages: () -> Unit,
    onSaveScannedPdf: () -> Unit,
    onOpenSavedPdf: (String) -> Unit,
    onOpenGallery: () -> Unit,
    onManageAccess: () -> Unit,
    onCancelExternalCapture: () -> Unit,
    onDismissStatus: () -> Unit,
    onClearFocus: () -> Unit,
    onAgentDecision: ((Boolean) -> Unit)? = null,
) {
    if (!uiState.hasCameraPermission) {
        CameraPermissionScreen(
            access = uiState.access,
            onManageAccess = onManageAccess,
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
        if (uiState.statusMessage != null && !uiState.isSavingPdf) {
            delay(2_200L)
            onDismissStatus()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CameraBlack),
    ) {
        CameraTopChromeBar(
            uiState = uiState,
            onManageAccess = onManageAccess,
            onSwitchLens = onSwitchLens,
            onSelectFlash = onSelectFlash,
            onCycleTimer = onCycleTimer,
            onCycleDocumentFilter = onCycleDocumentFilter,
            onCancelExternalCapture = onCancelExternalCapture,
        )

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(CameraBlack),
        ) {
            val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)

            key(uiState.mode, uiState.lens, uiState.launchMode) {
                AndroidView(
                    factory = { ctx ->
                        PreviewView(ctx).apply {
                            outlineProvider = ViewOutlineProvider.BOUNDS
                            clipToOutline = true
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
            }

            if (uiState.mode == CameraMode.SCAN) {
                DocumentScanFrameOverlay(modifier = Modifier.fillMaxSize())
            }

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
                val ringSizePx = with(LocalDensity.current) { 64.dp.toPx() }
                val offsetX = (focus.xFraction * widthPx - ringSizePx / 2f).roundToInt()
                val offsetY = (focus.yFraction * heightPx - ringSizePx / 2f).roundToInt()
                Box(
                    modifier = Modifier
                        .offset { IntOffset(offsetX, offsetY) }
                        .size(64.dp)
                        .border(1.5.dp, CameraFocusTarget, RoundedCornerShape(8.dp)),
                )
            }

            val bannerText = uiState.errorMessage ?: uiState.statusMessage
            androidx.compose.animation.AnimatedVisibility(
                visible = !bannerText.isNullOrBlank(),
                enter = fadeIn(tween(140)),
                exit = fadeOut(tween(180)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (uiState.errorMessage != null) {
                            CameraRecordShutter.copy(alpha = 0.92f)
                        } else {
                            CameraBlack.copy(alpha = 0.72f)
                        },
                    ) {
                        Text(
                            text = bannerText.orEmpty(),
                            color = CameraForeground,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }
                    val savedPdf = uiState.lastSavedPdfUri
                    if (savedPdf != null && uiState.canOpenSavedPdf(savedPdf)) {
                        Surface(
                            onClick = { onOpenSavedPdf(savedPdf) },
                            shape = CircleShape,
                            color = CameraAlphaBlue,
                        ) {
                            Text(
                                text = "Open PDF",
                                color = CameraForeground,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
            }

            // spec/app/camera/index.md, "The owner is shown the request only over a live viewfinder, and approves or declines it"
            if (onAgentDecision != null) {
                key(onAgentDecision) {
                    Surface(
                        modifier = Modifier.align(Alignment.TopCenter).padding(12.dp),
                        color = CameraPanel,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            val lens = if (uiState.lens == CameraLens.FRONT) "front" else "back"
                            Text("Let Alpha take a photo with the $lens camera?", color = CameraForeground)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { onAgentDecision(false) }) {
                                    Text("Decline", color = CameraForeground)
                                }
                                Button(onClick = { onAgentDecision(true) }) { Text("Take photo") }
                            }
                        }
                    }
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

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                uiState.detectedCode?.let { detected ->
                    DetectedCodePill(
                        code = detected,
                        onPrimaryAction = { onExecuteDetectedCode(detected) },
                        onCopy = { onCopyDetectedCode(detected) },
                        onDismiss = onDismissDetectedCode,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }

                if (uiState.mode == CameraMode.SCAN && uiState.scannedPages.isNotEmpty()) {
                    ScannedPagesTray(
                        pages = uiState.scannedPages,
                        isSavingPdf = uiState.isSavingPdf || uiState.isCapturingPhoto,
                        onRemovePage = onRemoveScannedPage,
                        onClearPages = onClearScannedPages,
                        onSavePdf = onSaveScannedPdf,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                } else {
                    OgZoomCircles(
                        presets = uiState.availableZoomPresets,
                        currentZoom = uiState.zoomRatio,
                        onSelectPreset = onSelectZoomPreset,
                    )
                }
            }
        }

        CameraOgControlDeck(
            uiState = uiState,
            lastThumbnail = lastThumbnail,
            onSelectMode = onSelectMode,
            onTriggerShutter = onTriggerShutter,
            onOpenGallery = onOpenGallery,
        )
    }
}

@Composable
private fun CameraTopChromeBar(
    uiState: CameraUiState,
    onManageAccess: () -> Unit,
    onSwitchLens: () -> Unit,
    onSelectFlash: (FlashMode) -> Unit,
    onCycleTimer: () -> Unit,
    onCycleDocumentFilter: () -> Unit,
    onCancelExternalCapture: () -> Unit,
) {
    val timerLabel = cameraTimerButtonLabel(uiState.timerOption)
    val switchLensLabel = cameraSwitchLensLabel(uiState.lens)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(CameraBlack)
            .statusBarsPadding()
            .height(52.dp)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (uiState.launchMode.isExternalCapture) {
                IconButton(
                    onClick = onCancelExternalCapture,
                    enabled = !uiState.isSavingPdf,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Cancel capture",
                        tint = CameraForeground,
                        modifier = Modifier.size(24.dp),
                    )
                }
            } else if (uiState.mode == CameraMode.SCAN) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(enabled = !uiState.isSavingPdf, onClick = onCycleDocumentFilter)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .semantics {
                            contentDescription = cameraFilterButtonLabel(uiState.documentFilter)
                            role = Role.Button
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoFixHigh,
                        contentDescription = null,
                        tint = if (uiState.documentFilter != DocumentFilterMode.ORIGINAL) {
                            CameraForeground
                        } else {
                            CameraForeground.copy(alpha = 0.55f)
                        },
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = uiState.documentFilter.label,
                        color = CameraForeground,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            } else if (!uiState.isRecordingVideo && uiState.timerOption != TimerOption.OFF) {
                Row(
                    modifier = Modifier
                        .cameraControl(timerLabel)
                        .clip(CircleShape)
                        .clickable(onClick = onCycleTimer)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .semantics {
                            contentDescription = timerLabel
                            role = Role.Button
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Timer,
                        contentDescription = null,
                        tint = CameraFocusTarget,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = uiState.timerOption.label,
                        color = CameraFocusTarget,
                        style = TextStyle(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            } else if (!uiState.isRecordingVideo) {
                IconButton(
                    onClick = onCycleTimer,
                    modifier = Modifier
                        .cameraControl(timerLabel)
                        .size(48.dp)
                        .semantics {
                            contentDescription = timerLabel
                            role = Role.Button
                        },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Timer,
                        contentDescription = null,
                        tint = CameraForeground.copy(alpha = 0.48f),
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
        }

        if (uiState.isRecordingVideo) {
            Surface(
                shape = CircleShape,
                color = CameraPanel,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(CameraRecordShutter),
                    )
                    Text(
                        text = uiState.recordingTimeLeft?.let { "${uiState.recordingLabel}\n$it" } ?: uiState.recordingLabel,
                        color = CameraForeground,
                        style = TextStyle(
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }
        } else if (uiState.hasFlashUnit && uiState.lens == CameraLens.BACK) {
            val choices = cameraFlashChoices(uiState.mode)
            val activeFlash = cameraEffectiveFlash(uiState.mode, uiState.flashMode)
            Surface(
                shape = CircleShape,
                color = CameraPanel,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 3.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    for (choice in choices) {
                        val isSelected = choice == activeFlash
                        val label = cameraFlashChoiceLabel(uiState.mode, choice)
                        val shortText = when (choice) {
                            FlashMode.OFF -> "Off"
                            FlashMode.AUTO -> "Auto"
                            FlashMode.ON -> "On"
                        }
                        Row(
                            modifier = Modifier
                                .cameraControl(label)
                                .clip(CircleShape)
                                .background(
                                    if (isSelected) {
                                        if (choice == FlashMode.ON) CameraFocusTarget else CameraForeground
                                    } else {
                                        Color.Transparent
                                    },
                                )
                                .clickable { onSelectFlash(choice) }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                                .semantics {
                                    contentDescription = label
                                    role = Role.RadioButton
                                    selected = isSelected
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = when (choice) {
                                    FlashMode.AUTO -> Icons.Rounded.FlashAuto
                                    FlashMode.ON -> Icons.Rounded.FlashOn
                                    FlashMode.OFF -> Icons.Rounded.FlashOff
                                },
                                contentDescription = null,
                                tint = if (isSelected) CameraBlack else CameraForeground.copy(alpha = 0.78f),
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = shortText,
                                color = if (isSelected) CameraBlack else CameraForeground.copy(alpha = 0.85f),
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            if (uiState.access == CameraAccess.ASK_MICROPHONE || uiState.access == CameraAccess.MICROPHONE_SETTINGS) {
                IconButton(onClick = onManageAccess, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.MicOff,
                        contentDescription = if (uiState.askedMicrophone) "Open microphone settings" else "Enable video sound",
                        tint = CameraForeground,
                    )
                }
            }
            if (uiState.canSwitchLens) {
                IconButton(
                    onClick = onSwitchLens,
                    modifier = Modifier
                        .cameraControl(switchLensLabel)
                        .size(48.dp)
                        .semantics {
                            contentDescription = switchLensLabel
                            role = Role.Button
                        },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Cameraswitch,
                        contentDescription = switchLensLabel,
                        tint = CameraForeground,
                        modifier = Modifier.size(23.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun OgZoomCircles(
    presets: List<ZoomPreset>,
    currentZoom: Float,
    onSelectPreset: (ZoomPreset) -> Unit,
    modifier: Modifier = Modifier,
) {
    val activePreset = CameraFormatters.closestZoomPreset(currentZoom, presets)
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (preset in presets) {
            val selected = preset == activePreset
            val circleSize = if (selected) 40.dp else 34.dp
            val shortLabel = when (preset) {
                ZoomPreset.ULTRA_WIDE -> ".5"
                ZoomPreset.STANDARD -> "1"
                ZoomPreset.TELE -> "2"
            }
            Box(
                modifier = Modifier
                    .size(circleSize)
                    .clip(CircleShape)
                    .background(if (selected) CameraForeground else CameraBlack.copy(alpha = 0.65f))
                    .clickable { onSelectPreset(preset) }
                    .cameraControl(preset.label)
                    .semantics {
                        contentDescription = preset.label
                        role = Role.Button
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (selected) CameraFormatters.formatZoomLabel(currentZoom) else shortLabel,
                    color = if (selected) CameraBlack else CameraForeground,
                    style = TextStyle(
                        fontSize = if (selected) 13.sp else 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 1,
                )
            }
        }
        if (activePreset == null) {
            Box(
                modifier = Modifier
                    .height(40.dp)
                    .clip(CircleShape)
                    .background(CameraForeground)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = CameraFormatters.formatZoomLabel(currentZoom),
                    color = CameraBlack,
                    style = TextStyle(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun CameraOgControlDeck(
    uiState: CameraUiState,
    lastThumbnail: Bitmap?,
    onSelectMode: (CameraMode) -> Unit,
    onTriggerShutter: () -> Unit,
    onOpenGallery: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(CameraBlack)
            .navigationBarsPadding()
            .padding(top = 14.dp, bottom = CameraAskAlphaDockClearance),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val visibleModes = if (uiState.mode == CameraMode.SCAN) {
            listOf(CameraMode.SCAN)
        } else {
            CameraOgModeOrder
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (mode in visibleModes) {
                val selected = uiState.mode == mode
                val enabled = !uiState.isModeLocked || selected
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = enabled) { onSelectMode(mode) }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                        .cameraControl(mode.label)
                        .semantics {
                            contentDescription = mode.label
                            role = Role.Tab
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = mode.label,
                        color = if (selected) CameraForeground else CameraForeground.copy(alpha = 0.55f),
                        fontSize = 15.sp,
                        fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                    )
                    Box(
                        modifier = Modifier
                            .size(4.dp)
                            .clip(CircleShape)
                            .background(if (selected) CameraForeground else Color.Transparent),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 36.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!uiState.launchMode.isExternalCapture && !uiState.launchMode.isSecure && uiState.mode != CameraMode.SCAN) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (lastThumbnail != null) CameraBlack else CameraPanel)
                        .border(
                            width = if (lastThumbnail != null) 1.5.dp else 1.dp,
                            color = if (lastThumbnail != null) {
                                CameraForeground.copy(alpha = 0.7f)
                            } else {
                                CameraForeground.copy(alpha = 0.18f)
                            },
                            shape = RoundedCornerShape(10.dp),
                        )
                        .clickable(enabled = uiState.canOpenGallery(uiState.lastCapturedMedia), onClick = onOpenGallery)
                        .semantics {
                            contentDescription = uiState.lastCapturedMedia?.description ?: CAMERA_OPEN_GALLERY_LABEL
                            role = Role.Button
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (lastThumbnail != null) {
                        Image(
                            bitmap = lastThumbnail.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            imageVector = if (uiState.lastCapturedMedia?.isVideo == true) Icons.Rounded.Videocam else Icons.Rounded.PhotoLibrary,
                            contentDescription = null,
                            tint = CameraForeground.copy(alpha = 0.55f),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.size(52.dp))
            }

            ShutterButton(
                mode = uiState.mode,
                isRecording = uiState.isRecordingVideo,
                isCapturing = uiState.isCapturingPhoto || uiState.isSavingPdf ||
                    (uiState.isRecordingVideo && !uiState.canStopVideo),
                countdownActive = uiState.countdownRemainingSec != null,
                onClick = onTriggerShutter,
            )

            Spacer(modifier = Modifier.size(52.dp))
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
            isRecording -> 30.dp
            isCapturing -> 56.dp
            else -> 64.dp
        },
        animationSpec = tween(160),
        label = "shutterSize",
    )
    val innerRadius by animateDpAsState(
        targetValue = if (isRecording) 8.dp else 32.dp,
        animationSpec = tween(160),
        label = "shutterRadius",
    )
    val fillColor = when {
        countdownActive -> CameraAlphaBlue
        mode == CameraMode.VIDEO -> CameraRecordShutter
        else -> CameraForeground
    }
    val actionLabel = when {
        countdownActive -> CAMERA_CANCEL_TIMER_LABEL
        mode == CameraMode.SCAN -> CAMERA_SHUTTER_SCAN_LABEL
        mode == CameraMode.VIDEO && isRecording -> CAMERA_STOP_VIDEO_LABEL
        mode == CameraMode.VIDEO -> CAMERA_START_VIDEO_LABEL
        else -> CAMERA_SHUTTER_PHOTO_LABEL
    }

    Box(
        modifier = Modifier
            .size(80.dp)
            .clip(CircleShape)
            .border(3.5.dp, CameraForeground, CircleShape)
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
            contentAlignment = Alignment.Center,
        ) {
            if (countdownActive) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    tint = CameraForeground,
                    modifier = Modifier.size(26.dp),
                )
            } else if (mode == CameraMode.SCAN) {
                Icon(
                    imageVector = Icons.Rounded.DocumentScanner,
                    contentDescription = null,
                    tint = CameraBlack,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
    }
}

@Composable
private fun DocumentScanFrameOverlay(
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val padX = size.width * 0.08f
            val padTop = size.height * 0.12f
            val padBottom = size.height * 0.18f
            val left = padX
            val right = size.width - padX
            val top = padTop
            val bottom = size.height - padBottom
            val cornerLen = 32.dp.toPx()
            val stroke = 2.5.dp.toPx()

            drawLine(CameraForeground, Offset(left, top), Offset(left + cornerLen, top), stroke, StrokeCap.Round)
            drawLine(CameraForeground, Offset(left, top), Offset(left, top + cornerLen), stroke, StrokeCap.Round)

            drawLine(CameraForeground, Offset(right - cornerLen, top), Offset(right, top), stroke, StrokeCap.Round)
            drawLine(CameraForeground, Offset(right, top), Offset(right, top + cornerLen), stroke, StrokeCap.Round)

            drawLine(CameraForeground, Offset(left, bottom), Offset(left + cornerLen, bottom), stroke, StrokeCap.Round)
            drawLine(CameraForeground, Offset(left, bottom - cornerLen), Offset(left, bottom), stroke, StrokeCap.Round)

            drawLine(CameraForeground, Offset(right - cornerLen, bottom), Offset(right, bottom), stroke, StrokeCap.Round)
            drawLine(CameraForeground, Offset(right, bottom - cornerLen), Offset(right, bottom), stroke, StrokeCap.Round)
        }

        Surface(
            shape = CircleShape,
            color = CameraBlack.copy(alpha = 0.72f),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 14.dp),
        ) {
            Text(
                text = "Align document within frame",
                color = CameraForeground.copy(alpha = 0.85f),
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
    }
}

@Composable
private fun DetectedCodePill(
    code: DetectedCode,
    onPrimaryAction: () -> Unit,
    onCopy: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val leadIcon = when (code.kind) {
        DetectedCodeKind.URL -> Icons.Rounded.Link
        DetectedCodeKind.WIFI -> Icons.Rounded.Wifi
        else -> Icons.Rounded.QrCode2
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = CameraPanel.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, CameraBorder),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(CameraBlack),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = leadIcon,
                        contentDescription = code.kind.badgeLabel,
                        tint = CameraForeground,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = code.title,
                        color = CameraForeground,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (code.isSignalPairing) code.subtitle else "${code.kind.badgeLabel}  |  ${code.subtitle}",
                        color = CameraMuted,
                        fontSize = 12.sp,
                        maxLines = if (code.isSignalPairing) Int.MAX_VALUE else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = CAMERA_DISMISS_CODE_LABEL,
                        tint = CameraMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onPrimaryAction,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CameraAlphaBlue,
                        contentColor = CameraForeground,
                    ),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        text = code.primaryActionLabel,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!code.isSignalPairing) {
                    Surface(
                        onClick = onCopy,
                        shape = CircleShape,
                        color = CameraBlack,
                        border = BorderStroke(1.dp, CameraBorder),
                        modifier = Modifier.size(48.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = "Copy scanned content",
                                tint = CameraForeground,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScannedPagesTray(
    pages: List<ScannedDocPage>,
    isSavingPdf: Boolean,
    onRemovePage: (String) -> Unit,
    onClearPages: () -> Unit,
    onSavePdf: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = CameraPanel.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, CameraBorder),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                itemsIndexed(pages, key = { _, page -> page.id }) { index, page ->
                    ScannedPageChip(
                        index = index + 1,
                        page = page,
                        enabled = !isSavingPdf,
                        onRemove = { onRemovePage(page.id) },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onClearPages,
                    enabled = !isSavingPdf,
                ) {
                    Text("Clear", color = CameraMuted, fontSize = 14.sp)
                }

                Button(
                    onClick = onSavePdf,
                    enabled = !isSavingPdf,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CameraAlphaBlue,
                        contentColor = CameraForeground,
                    ),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                    modifier = Modifier.height(40.dp),
                ) {
                    if (isSavingPdf) {
                        CircularProgressIndicator(
                            color = CameraForeground,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Saving...", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.PictureAsPdf,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (pages.size == 1) "Save PDF (1 page)" else "Save PDF (${pages.size} pages)",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ScannedPageChip(
    index: Int,
    page: ScannedDocPage,
    enabled: Boolean,
    onRemove: () -> Unit,
) {
    val bitmap by produceState<Bitmap?>(initialValue = null, key1 = page.filePath) {
        value = DocumentPdfExporter.loadPageThumbnail(page.filePath, 160)
    }

    Box(
        modifier = Modifier
            .size(width = 56.dp, height = 72.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(CameraBlack)
            .border(1.dp, CameraBorder, RoundedCornerShape(10.dp)),
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = "Page $index",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Surface(
            shape = CircleShape,
            color = CameraBlack.copy(alpha = 0.78f),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(4.dp),
        ) {
            Text(
                text = index.toString(),
                color = CameraForeground,
                fontSize = 10.sp,
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
        if (enabled) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(2.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(CameraBlack.copy(alpha = 0.8f))
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Remove page $index",
                    tint = CameraForeground,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

@Composable
private fun CameraPermissionScreen(
    access: CameraAccess?,
    onManageAccess: () -> Unit,
    showCancel: Boolean,
    onCancel: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CameraBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(bottom = CameraAskAlphaDockClearance)
            .padding(horizontal = 32.dp),
    ) {
        if (showCancel) {
            IconButton(
                onClick = onCancel,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = 6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Cancel",
                    tint = CameraForeground,
                )
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.PhotoCamera,
                contentDescription = null,
                tint = CameraMuted,
                modifier = Modifier.size(38.dp),
            )
            var titleFits by remember { mutableStateOf(false) }
            Text(
                text = if (access == null) "Unlock and open Camera" else CAMERA_PERMISSION_HEADING,
                onTextLayout = { titleFits = !it.hasVisualOverflow },
                modifier = if (titleFits) Modifier.cameraControl(CAMERA_PERMISSION_HEADING) else Modifier,
                color = CameraMuted,
                fontSize = 16.sp,
                textAlign = TextAlign.Center,
            )
            if (access != null) Button(
                onClick = onManageAccess,
                colors = ButtonDefaults.buttonColors(
                    containerColor = CameraAlphaBlue,
                    contentColor = CameraForeground,
                ),
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 28.dp, vertical = 12.dp),
                modifier = Modifier.height(48.dp),
            ) {
                Text(
                    text = if (access == CameraAccess.CAMERA_SETTINGS) "Open settings" else CAMERA_GRANT_ACCESS_LABEL,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
