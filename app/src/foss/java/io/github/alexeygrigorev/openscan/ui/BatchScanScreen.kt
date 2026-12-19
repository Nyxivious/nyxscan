package io.github.alexeygrigorev.openscan.ui

import io.github.alexeygrigorev.openscan.ui.theme.BarTitle
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import io.github.alexeygrigorev.openscan.ui.theme.hudGrid
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import io.github.alexeygrigorev.openscan.ui.theme.ChakraPetch
import io.github.alexeygrigorev.openscan.ui.theme.HexagonShape
import io.github.alexeygrigorev.openscan.ui.theme.HudLabel
import io.github.alexeygrigorev.openscan.ui.theme.NyxColors
import io.github.alexeygrigorev.openscan.ui.theme.hudPanel
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.alexeygrigorev.openscan.OpenScanApp
import io.github.alexeygrigorev.openscan.scan.ManualCorners
import io.github.alexeygrigorev.openscan.util.formatPageCount
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * The foss flavor's own batch capture (docs/FEATURES.md "In-app capture" +
 * "Auto-capture"): the camera stays open, every page is snapped automatically
 * once the detector holds its corners steady, and the user keeps flipping
 * pages until Stop. Stop opens the review grid, where each page can be
 * corrected — drag the detected corners, re-detect, rotate, delete — and the
 * whole batch is warped and saved as one document.
 */
@Composable
fun BatchScanRoute(
    documentId: Long?,
    onDone: (documentId: Long, added: Int, failed: Int) -> Unit,
    onCancel: () -> Unit,
) {
    val appContext = LocalContext.current.applicationContext
    val container = (appContext as OpenScanApp).container
    val batchViewModel = viewModel { BatchScanViewModel(documentId, container.repository, container.settings, appContext) }
    // The gallery fallback reuses the shared import flow over the same repo.
    val galleryViewModel = viewModel { CaptureViewModel(container.repository) }

    val permission = Manifest.permission.CAMERA
    var granted by rememberSaveable {
        mutableStateOf(
            ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED
        )
    }
    var showRationale by rememberSaveable { mutableStateOf(false) }
    var galleryFallback by rememberSaveable { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { grantedNow ->
        granted = grantedNow
        showRationale = !grantedNow
    }

    val phase by batchViewModel.phase.collectAsState()
    val pageCount by batchViewModel.pageCount.collectAsState()
    val busy by batchViewModel.busy.collectAsState()
    val error by batchViewModel.error.collectAsState()
    val screenResult by batchViewModel.screenResult.collectAsState()

    LaunchedEffect(Unit) {
        if (!granted) permissionLauncher.launch(permission)
    }

    // Saving swallows back (half-way imports must not die); otherwise back
    // leaves review for more capture, and capture asks before discarding.
    BackHandler(enabled = !busy) {
        when {
            galleryFallback -> galleryFallback = false
            screenResult != null -> batchViewModel.keepScreenResult()
            phase == BatchScanViewModel.Phase.REVIEW -> batchViewModel.resumeCapture()
            pageCount > 0 -> confirmDiscard = true
            else -> onCancel()
        }
    }

    when {
        galleryFallback -> GalleryImportRoute(galleryViewModel, onDone, onCancel)
        !granted -> PermissionGate(
            showRationale = showRationale,
            onGrant = { permissionLauncher.launch(permission) },
            onGallery = { galleryFallback = true },
            onCancel = onCancel,
        )
        phase == BatchScanViewModel.Phase.CAPTURE && screenResult != null -> ScreenResultPanel(
            viewModel = batchViewModel,
            pageId = screenResult!!,
            onDone = onDone,
        )
        phase == BatchScanViewModel.Phase.CAPTURE -> BatchCapturePhase(
            viewModel = batchViewModel,
            error = error,
            onDismissError = batchViewModel::dismissError,
            onClose = {
                if (pageCount > 0) confirmDiscard = true
                else {
                    batchViewModel.discard()
                    onCancel()
                }
            },
        )
        else -> ReviewPhase(viewModel = batchViewModel, onDone = onDone)
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard captured pages?") },
            text = { Text("${formatPageCount(pageCount, "captured")} will be deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    batchViewModel.discard()
                    onCancel()
                }) { Text("Discard") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text("Keep capturing") }
            },
        )
    }
}

/** Camera viewfinder with the auto-capture loop. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BatchCapturePhase(
    viewModel: BatchScanViewModel,
    error: String?,
    onDismissError: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current

    val previewView = remember {
        PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
    }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var torch by remember { mutableStateOf(false) }
    var cameraBroken by remember { mutableStateOf<String?>(null) }
    val analyzerExecutor = remember { Executors.newSingleThreadExecutor() }
    val stillExecutor = remember { Executors.newSingleThreadExecutor() }

    val detection by viewModel.detection.collectAsState()
    val pageCount by viewModel.pageCount.collectAsState()
    val snapTick by viewModel.snapTick.collectAsState()
    val savingCapture by viewModel.savingCapture.collectAsState()
    val autoOn by viewModel.autoCaptureEnabled.collectAsState(initial = false)
    val screenMode by viewModel.screenMode.collectAsState()
    var zoom by remember { mutableStateOf(1f) }
    var focusRing by remember { mutableStateOf<Offset?>(null) }

    // Focus and expose on one spot of the preview (tap, or the centre when
    // SCREEN mode starts). A slide is a bright box in a dark room: metering
    // on it, not the whole room, stops the hunting and the blown-out white.
    fun focusOn(x: Float, y: Float, showRing: Boolean) {
        val cam = camera ?: return
        val point = previewView.meteringPointFactory.createPoint(x, y)
        val action = androidx.camera.core.FocusMeteringAction.Builder(
            point,
            androidx.camera.core.FocusMeteringAction.FLAG_AF or androidx.camera.core.FocusMeteringAction.FLAG_AE,
        ).setAutoCancelDuration(4, java.util.concurrent.TimeUnit.SECONDS).build()
        runCatching { cam.cameraControl.startFocusAndMetering(action) }
        if (showRing) focusRing = Offset(x, y)
    }

    // SCREEN mode: a little darker (about -1 EV) so slide text isn't washed
    // out, and lock focus on the middle where the slide usually is.
    LaunchedEffect(screenMode, camera) {
        val cam = camera ?: return@LaunchedEffect
        val exposure = cam.cameraInfo.exposureState
        if (exposure.isExposureCompensationSupported) {
            val step = exposure.exposureCompensationStep.toFloat().takeIf { it > 0f } ?: 1f
            val wanted = if (screenMode) Math.round(-1f / step) else 0
            val range = exposure.exposureCompensationRange
            runCatching { cam.cameraControl.setExposureCompensationIndex(wanted.coerceIn(range.lower, range.upper)) }
        }
        if (screenMode && previewView.width > 0) {
            focusOn(previewView.width / 2f, previewView.height / 2f, showRing = false)
        }
    }

    LaunchedEffect(focusRing) {
        if (focusRing != null) {
            kotlinx.coroutines.delay(900)
            focusRing = null
        }
    }
    fun applyZoom(target: Float) {
        val cam = camera ?: return
        val state = cam.cameraInfo.zoomState.value
        val lo = state?.minZoomRatio ?: 1f
        val hi = state?.maxZoomRatio ?: 1f
        zoom = target.coerceIn(lo, hi)
        cam.cameraControl.setZoomRatio(zoom)
    }
    var flash by remember { mutableStateOf(false) }

    LaunchedEffect(snapTick) {
        if (snapTick > 0) {
            flash = true
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            delay(180)
            flash = false
        }
    }

    // Orientation sensor: works even with the phone's auto-rotate switched off.
    DisposableEffect(Unit) {
        val listener = object : android.view.OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                viewModel.deviceRotation = when (orientation) {
                    in 45 until 135 -> 90
                    in 135 until 225 -> 180
                    in 225 until 315 -> 270
                    else -> 0
                }
            }
        }
        if (listener.canDetectOrientation()) listener.enable()
        onDispose { listener.disable() }
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.captureShutter = null
            analyzerExecutor.shutdown()
            camera?.cameraControl?.enableTorch(false)
            runCatching {
                ProcessCameraProvider.getInstance(context).get().unbindAll()
            }
            stillExecutor.shutdown()
        }
    }

    LaunchedEffect(Unit) {
        try {
            val provider = ProcessCameraProvider
                .getInstance(context)
                .await(ContextCompat.getMainExecutor(context))
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            // Enough resolution for the detector's 1000px
                            // working scale; the still is captured separately.
                            ResolutionStrategy(
                                Size(1280, 720),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                            )
                        )
                        .build()
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { it.setAnalyzer(analyzerExecutor, FrameAnalyzer(viewModel)) }
            val imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()

            viewModel.captureShutter = {
                imageCapture.takePicture(
                    stillExecutor,
                    object : ImageCapture.OnImageCapturedCallback() {
                        override fun onCaptureSuccess(image: ImageProxy) {
                            viewModel.onExposure()
                            try {
                                viewModel.onStillCaptured(image.toUprightBitmap())
                            } catch (e: Exception) {
                                viewModel.onCaptureFailed(e)
                            } finally {
                                image.close()
                            }
                        }

                        override fun onError(exception: ImageCaptureException) {
                            viewModel.onCaptureFailed(exception)
                        }
                    },
                )
            }

            camera = provider.bindToLifecycle(
                lifecycleOwner,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                analysis,
                imageCapture,
            )
        } catch (e: Throwable) {
            cameraBroken = e.message ?: "The camera is unavailable on this device."
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(NyxColors.Ground)) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

        // Pinch to zoom: far-away slides fill the frame, so the screen finder
        // and the saved page are the screen, not the room around it.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, _, gestureZoom, _ ->
                        if (gestureZoom != 1f) applyZoom(zoom * gestureZoom)
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures { at -> focusOn(at.x, at.y, showRing = true) }
                },
        )

        // Tap-to-focus ring.
        focusRing?.let { at ->
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawCircle(NyxColors.Cyan, radius = 34.dp.toPx(), center = at, style = Stroke(width = 2.dp.toPx()))
                drawCircle(NyxColors.Cyan, radius = 3.dp.toPx(), center = at)
            }
        }

        // Document-corners guide, mapped from analysis-frame coordinates into
        // the FILL_CENTER preview view. NyxScan HUD: cyan edge box, red
        // corner brackets once the page is locked.
        val det = detection
        if (det?.quad != null) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val (scale, off) = fillCenterTransform(
                    det.frameWidth, det.frameHeight, size.width, size.height,
                )
                val pts = FloatArray(8) { i ->
                    if (i % 2 == 0) det.quad[i] * scale + off.x else det.quad[i] * scale + off.y
                }
                val path = quadPath(pts)
                drawPath(path, color = NyxColors.Cyan.copy(alpha = if (det.stable) 0.16f else 0.08f))
                drawPath(
                    path = path,
                    color = if (det.stable) NyxColors.Cyan else NyxColors.Cyan.copy(alpha = 0.6f),
                    style = Stroke(width = (if (det.stable) 3 else 2).dp.toPx()),
                )
                if (det.stable) {
                    val arm = 22.dp.toPx()
                    for (k in 0 until 4) {
                        val cx = pts[2 * k]
                        val cy = pts[2 * k + 1]
                        val nx = pts[(2 * k + 2) % 8]
                        val ny = pts[(2 * k + 3) % 8]
                        val px = pts[(2 * k + 6) % 8]
                        val py = pts[(2 * k + 7) % 8]
                        fun toward(tx: Float, ty: Float): Offset {
                            val dx = tx - cx
                            val dy = ty - cy
                            val len = kotlin.math.hypot(dx, dy).coerceAtLeast(1f)
                            return Offset(cx + dx / len * arm, cy + dy / len * arm)
                        }
                        val c = Offset(cx, cy)
                        drawLine(NyxColors.Red, c, toward(nx, ny), 5.dp.toPx())
                        drawLine(NyxColors.Red, c, toward(px, py), 5.dp.toPx())
                        drawCircle(NyxColors.Red, 4.dp.toPx(), c)
                    }
                }
            }
        }

        // Snap feedback.
        if (flash) {
            Box(modifier = Modifier.fillMaxSize().background(NyxColors.Cyan.copy(alpha = 0.35f)))
        }

        Column(
            modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
        ) {
            val locked = det?.quad != null && det.stable
            val status = when {
                savingCapture -> "SAVING PHOTO"
                screenMode -> "AIM AT THE SLIDE · TAP THE SHUTTER"
                !autoOn && (det == null || det.quad == null) -> if (screenMode) "LOOKING FOR A SCREEN" else "LOOKING FOR A PAGE"
                !autoOn -> "TAP THE SHUTTER"
                det == null || det.quad == null -> if (screenMode) "LOOKING FOR A SCREEN" else "LOOKING FOR A PAGE"
                det.stable -> "CAPTURING"
                else -> "HOLD STILL"
            }

            // Top controls: close, HUD title, torch.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(44.dp).hudPanel(fill = NyxColors.Ground.copy(alpha = 0.7f), cut = 10.dp),
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "Stop capturing", tint = NyxColors.Cyan)
                }
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        buildAnnotatedString {
                            append(if (screenMode) "SCREEN " else "EDGE ")
                            withStyle(SpanStyle(color = if (locked || screenMode) NyxColors.Cyan else NyxColors.RedSoft)) {
                                append(if (screenMode) "MODE" else if (locked) "LOCKED" else "SEARCH")
                            }
                        },
                        color = NyxColors.Text,
                        fontFamily = ChakraPetch,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        letterSpacing = 3.sp,
                    )
                    HudLabel(status + if (autoOn) " · AUTO SNAP" else "")
                }
                IconButton(
                    onClick = {
                        torch = !torch
                        camera?.cameraControl?.enableTorch(torch)
                    },
                    modifier = Modifier.size(44.dp).hudPanel(fill = NyxColors.Ground.copy(alpha = 0.7f), cut = 10.dp),
                ) {
                    Icon(
                        if (torch) Icons.Filled.FlashOn else Icons.Filled.FlashOff,
                        contentDescription = "Toggle torch",
                        tint = NyxColors.Red,
                    )
                }
            }

            // HUD readouts.
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                HudLabel(
                    when { locked -> "QUAD: LOCK"; det?.quad != null -> "QUAD: SEEK"; else -> "QUAD: ----" },
                    color = NyxColors.Cyan,
                    modifier = Modifier.background(NyxColors.Ground.copy(alpha = 0.7f)).padding(horizontal = 6.dp, vertical = 3.dp),
                )
                Box(Modifier.weight(1f))
                HudLabel(
                    "ZOOM %.1fx · PAGE %02d".format(zoom, pageCount + 1),
                    color = NyxColors.RedSoft,
                    modifier = Modifier.background(NyxColors.Ground.copy(alpha = 0.7f)).padding(horizontal = 6.dp, vertical = 3.dp),
                )
            }

            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {}

            error?.let {
                Surface(
                    color = NyxColors.RedDeep,
                    shape = CutCornerShape(topEnd = 10.dp),
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(8.dp),
                ) {
                    TextButton(onClick = onDismissError) {
                        Text(it, color = NyxColors.RedSoft)
                    }
                }
            }

            // Zoom presets (pinch works too).
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                for (preset in listOf(1f, 2f, 3f, 5f)) {
                    val on = kotlin.math.abs(zoom - preset) < 0.05f
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .size(48.dp)
                            .clip(HexagonShape)
                            .background(if (on) NyxColors.Cyan else NyxColors.Ground.copy(alpha = 0.75f))
                            .semantics(mergeDescendants = true) {
                                contentDescription = "Zoom ${preset.toInt()} times" + if (on) ", selected" else ""
                            }
                            .clickable { applyZoom(preset) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "${preset.toInt()}x",
                            color = if (on) NyxColors.Ground else NyxColors.Cyan,
                            fontFamily = ChakraPetch,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                        )
                    }
                }
            }

            // Mode tabs: paper or screen (slide / TV / monitor).
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(NyxColors.Ground.copy(alpha = 0.85f))
                    .padding(top = 12.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                for ((label, isScreen) in listOf("DOC" to false, "SCREEN" to true)) {
                    val on = screenMode == isScreen
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .size(width = 96.dp, height = 40.dp)
                            .background(if (on) NyxColors.Red else NyxColors.Ground)
                            .border(1.dp, if (on) NyxColors.Red else NyxColors.Line)
                            .semantics(mergeDescendants = true) {
                                contentDescription = "$label mode" + if (on) ", selected" else ""
                            }
                            .clickable { viewModel.setScreenMode(isScreen) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label,
                            color = if (on) NyxColors.Ground else NyxColors.TextDim,
                            fontFamily = ChakraPetch,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.sp,
                        )
                    }
                }
            }

            // Bottom controls: page count, hex shutter, Done.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(NyxColors.Ground.copy(alpha = 0.85f))
                    .padding(horizontal = 24.dp, vertical = 18.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.size(width = 72.dp, height = 56.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        "$pageCount",
                        color = NyxColors.Cyan,
                        fontFamily = ChakraPetch,
                        fontWeight = FontWeight.Bold,
                        fontSize = 26.sp,
                    )
                    HudLabel(if (pageCount == 1) "PAGE" else "PAGES")
                }
                // Manual shutter (item 2): one thumb tap away when
                // auto-capture doesn't fire (or is switched off).
                val shutterEnabled = !savingCapture && camera != null
                Box(
                    modifier = Modifier
                        .size(84.dp)
                        .clip(HexagonShape)
                        .background(if (shutterEnabled) NyxColors.Red else NyxColors.RedDeep)
                        .padding(4.dp)
                        .clip(HexagonShape)
                        .background(NyxColors.Ground)
                        .padding(7.dp)
                        .clip(HexagonShape)
                        .background(if (shutterEnabled) NyxColors.Red else NyxColors.RedDeep)
                        .semantics(mergeDescendants = true) { contentDescription = "Take photo" }
                        .clickable(enabled = shutterEnabled) { viewModel.requestCapture() },
                )
                Box(
                    modifier = Modifier
                        .size(width = 72.dp, height = 48.dp)
                        .border(1.dp, if (pageCount > 0 && !savingCapture) NyxColors.Cyan else NyxColors.Line)
                        .semantics(mergeDescendants = true) { contentDescription = "Stop" }
                        .clickable(enabled = pageCount > 0 && !savingCapture) { viewModel.stop() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "DONE",
                        color = if (pageCount > 0 && !savingCapture) NyxColors.Cyan else NyxColors.TextDim,
                        fontFamily = ChakraPetch,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 2.sp,
                    )
                }
            }
        }
    }

    if (cameraBroken != null) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Camera unavailable") },
            text = { Text(cameraBroken ?: "") },
            confirmButton = {
                TextButton(onClick = { cameraBroken = null }) { Text("Close") }
            },
        )
    }
}

/** Review grid: correct each page, then save the batch as one document. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReviewPhase(
    viewModel: BatchScanViewModel,
    onDone: (documentId: Long, added: Int, failed: Int) -> Unit,
) {
    val pages by viewModel.pages.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val progress by viewModel.saveProgress.collectAsState()
    val error by viewModel.error.collectAsState()
    var editing by remember { mutableStateOf<Long?>(null) }

    BackHandler(enabled = busy) {}

    Scaffold(
        topBar = {
            TopAppBar(
                title = { BarTitle("Review pages (${pages.size})") },
                navigationIcon = {
                    IconButton(onClick = { if (!busy) viewModel.resumeCapture() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to camera")
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            viewModel.save { documentId, added, failed ->
                                BatchImport.summary.value = added to failed
                                onDone(documentId, added, failed)
                            }
                        },
                        enabled = !busy && pages.isNotEmpty(),
                    ) { Text("Save") }
                },
            )
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(pages, key = { it.id }) { page ->
                    PageThumbnail(
                        viewModel = viewModel,
                        page = page,
                        onClick = { editing = page.id },
                    )
                }
            }

            if (busy) {
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.align(Alignment.Center).padding(48.dp),
                    ) {
                        val (done, total) = progress ?: (0 to pages.size)
                        Text(
                            if (progress == null) "Preparing…" else "Saving page ${done + 1} of $total…",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        LinearProgressIndicator(
                            progress = { if (total == 0) 0f else (done + 1f) / total },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            error?.let {
                TextButton(
                    onClick = { viewModel.dismissError() },
                    modifier = Modifier.align(Alignment.Center),
                ) { Text(it) }
            }
        }
    }

    editing?.let { id ->
        pages.firstOrNull { it.id == id }?.let { page ->
            PageEditor(viewModel = viewModel, page = page, onDismiss = { editing = null })
        }
    }
}

/** One review-grid tile: warped preview, delete control, rotation badge. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PageThumbnail(
    viewModel: BatchScanViewModel,
    page: CapturedPage,
    onClick: () -> Unit,
) {
    var thumb by remember(page.id, page.version) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(page.id, page.version) {
        thumb = viewModel.thumbnail(page)
    }

    Surface(
        shape = RoundedCornerShape(8.dp),
        onClick = onClick,
        modifier = Modifier.aspectRatio(0.75f),
    ) {
        Box {
            val image = thumb
            if (image == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                }
            } else {
                Image(
                    bitmap = image,
                    contentDescription = "Page",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (page.rotation != 0) {
                Text(
                    "↻ ${page.rotation * 90}°",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
            if (page.quad == null) {
                Text(
                    "uncropped",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(4.dp)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
            // Post-capture refinement (item 8b) flagged this quad: ask the
            // user to verify the corners before saving.
            if (page.needsCheck && page.quad != null) {
                Text(
                    "check corners",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFFFD60A),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(4.dp)
                        .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
            IconButton(
                onClick = { viewModel.deletePage(page.id) },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(28.dp),
            ) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = "Delete page",
                    tint = Color.White,
                    modifier = Modifier.background(Color.Black.copy(alpha = 0.5f), CircleShape),
                )
            }
        }
    }
}

/** Full-screen editor: drag the quad corners, re-detect, rotate, delete. */
@OptIn(ExperimentalMaterial3Api::class)
/**
 * SCREEN mode, after the shot: the slide already found, straightened and
 * enhanced on the full photo, shown before anything is kept (CamScanner flow).
 */
@Composable
private fun ScreenResultPanel(
    viewModel: BatchScanViewModel,
    pageId: Long,
    onDone: (documentId: Long, added: Int, failed: Int) -> Unit,
) {
    val pages by viewModel.pages.collectAsState()
    val working by viewModel.screenWorking.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val progress by viewModel.saveProgress.collectAsState()
    val page = pages.firstOrNull { it.id == pageId }
    var preview by remember { mutableStateOf<ImageBitmap?>(null) }
    var editing by remember { mutableStateOf(false) }

    LaunchedEffect(page?.id, page?.version, working) {
        preview = null
        if (page != null && !working) preview = viewModel.screenPreview(page)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .hudGrid()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            Text(
                buildAnnotatedString {
                    append("SCREEN ")
                    withStyle(SpanStyle(color = NyxColors.Cyan)) { append(if (working) "SCANNING" else "AUTO FIX") }
                },
                color = NyxColors.Text,
                fontFamily = ChakraPetch,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                letterSpacing = 3.sp,
            )
            HudLabel(
                when {
                    working -> "FINDING THE SLIDE · STRAIGHTENING · ENHANCING"
                    page?.needsCheck == true -> "NO SCREEN FOUND · TAP EDIT CORNERS"
                    else -> "SLIDE FOUND · CHECK IT, THEN KEEP"
                },
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .hudPanel(border = NyxColors.Cyan, fill = NyxColors.Panel, cut = 18.dp)
                .padding(8.dp),
            contentAlignment = Alignment.Center,
        ) {
            val img = preview
            if (img == null) {
                CircularProgressIndicator(color = NyxColors.Cyan)
            } else {
                Image(
                    bitmap = img,
                    contentDescription = "Enhanced slide",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        progress?.let { (done, total) ->
            LinearProgressIndicator(
                progress = { if (total == 0) 0f else done.toFloat() / total },
                color = NyxColors.Red,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ResultButton("RETAKE", NyxColors.TextDim, Modifier.weight(1f), enabled = !busy) {
                viewModel.retakeScreenResult()
            }
            ResultButton("CORNERS", NyxColors.Cyan, Modifier.weight(1f), enabled = !busy && !working && page != null) {
                editing = true
            }
            ResultButton("NEXT", NyxColors.Cyan, Modifier.weight(1f), enabled = !busy && !working) {
                viewModel.keepScreenResult()
            }
        }
        Box(
            modifier = Modifier
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                .fillMaxWidth()
                .height(56.dp)
                .background(if (!busy && !working) NyxColors.Red else NyxColors.RedDeep, CutCornerShape(topEnd = 14.dp))
                .semantics(mergeDescendants = true) { contentDescription = "Save document" }
                .clickable(enabled = !busy && !working) {
                    viewModel.keepScreenResult()
                    viewModel.save(onDone)
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (busy) "SAVING…" else "SAVE",
                color = NyxColors.Ground,
                fontFamily = ChakraPetch,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                letterSpacing = 3.sp,
            )
        }
    }

    if (editing && page != null) {
        PageEditor(viewModel = viewModel, page = page, onDismiss = { editing = false })
    }
}

@Composable
private fun ResultButton(label: String, tint: Color, modifier: Modifier, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .height(48.dp)
            .border(1.dp, if (enabled) tint else NyxColors.Line)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (enabled) tint else NyxColors.Line,
            fontFamily = ChakraPetch,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 2.sp,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PageEditor(
    viewModel: BatchScanViewModel,
    page: CapturedPage,
    onDismiss: () -> Unit,
) {
    var frame by remember(page.id) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(page.id) { frame = viewModel.editorFrame(page) }

    val bmp = frame
    // Work in the decoded bitmap's own pixel space. Map back only on Done.
    var quad by remember(page.id, bmp) { mutableStateOf<FloatArray?>(null) }
    var manuallyChanged by remember(page.id) { mutableStateOf(false) }
    LaunchedEffect(bmp, page.quad) {
        if (bmp != null && !manuallyChanged) {
            quad = page.quad?.let {
                ManualCorners.scale(it, page.frameWidth, page.frameHeight, bmp.width, bmp.height)
            }?.takeIf { ManualCorners.valid(it, bmp.width, bmp.height) }
                ?: defaultQuad(bmp.width, bmp.height)
        }
    }

    BackHandler { onDismiss() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { BarTitle("Correct page") },
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = "Close editor")
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.autoDetect(page.id) }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Re-detect edges")
                    }
                    IconButton(onClick = { viewModel.rotatePage(page.id) }) {
                        Icon(Icons.AutoMirrored.Filled.RotateRight, contentDescription = "Rotate 90°")
                    }
                    IconButton(onClick = {
                        viewModel.deletePage(page.id)
                        onDismiss()
                    }) {
                        Icon(Icons.Filled.Delete, contentDescription = "Delete page")
                    }
                },
            )
        },
        bottomBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = {
                        if (bmp != null) {
                            quad?.let {
                                viewModel.setQuad(
                                    page.id,
                                    ManualCorners.scale(it, bmp.width, bmp.height, page.frameWidth, page.frameHeight),
                                )
                            }
                            onDismiss()
                        }
                    },
                    enabled = quad != null,
                    modifier = Modifier.weight(1f),
                ) { Text("Done") }
                OutlinedButton(
                    onClick = {
                        viewModel.clearQuad(page.id)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Use full frame") }
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentAlignment = Alignment.Center,
        ) {
            val working = quad
            if (bmp == null || working == null) {
                CircularProgressIndicator()
            } else {
                CornerCanvas(
                    bitmap = bmp,
                    quad = working,
                    onQuadChange = {
                        manuallyChanged = true
                        quad = it
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/** Camera-permission gate with the gallery fallback. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PermissionGate(
    showRationale: Boolean,
    onGrant: () -> Unit,
    onGallery: () -> Unit,
    onCancel: () -> Unit,
) {
    Scaffold(
        topBar = { TopAppBar(title = { BarTitle("Batch capture") }) },
    ) { padding ->
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
        ) {
            Text(
                if (showRationale) {
                    "NyxScan needs the camera permission to capture pages. " +
                        "Nothing leaves the device unless you turn on sharing in Settings."
                } else {
                    "Batch capture uses the camera."
                },
                style = MaterialTheme.typography.bodyLarge,
            )
            Button(onClick = onGrant) { Text("Allow camera") }
            OutlinedButton(onClick = onGallery) { Text("Import images from the gallery") }
            OutlinedButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}

/** Analysis-stream pump: throttled frame conversion feeding the view model. */
private class FrameAnalyzer(private val viewModel: BatchScanViewModel) : ImageAnalysis.Analyzer {
    override fun analyze(imageProxy: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        if (!viewModel.wantsFrame(now)) {
            imageProxy.close()
            return
        }
        val bitmap = imageProxy.toUprightBitmap()
        imageProxy.close()
        viewModel.onAnalysisFrame(bitmap)
    }
}

/** Decodes the ImageProxy into an upright RGB bitmap (rotation applied). */
private fun ImageProxy.toUprightBitmap(): Bitmap {
    val bitmap = toBitmap()
    val rotation = imageInfo.rotationDegrees
    if (rotation == 0) return bitmap
    val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
    val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    if (rotated !== bitmap) bitmap.recycle()
    return rotated
}

private fun quadPath(pts: FloatArray): Path = Path().apply {
    moveTo(pts[0], pts[1])
    for (i in 1 until 4) lineTo(pts[i * 2], pts[i * 2 + 1])
    close()
}

/** Default crop when the detector found nothing: a 10% inset frame. */
private fun defaultQuad(w: Int, h: Int): FloatArray = floatArrayOf(
    w * 0.1f, h * 0.1f,
    w * 0.9f, h * 0.1f,
    w * 0.9f, h * 0.9f,
    w * 0.1f, h * 0.9f,
)

/** FILL_CENTER mapping, for overlaying quads on the viewfinder. */
private fun fillCenterTransform(frameW: Int, frameH: Int, viewW: Float, viewH: Float): Pair<Float, Offset> {
    val scale = max(viewW / frameW, viewH / frameH)
    return scale to Offset((viewW - frameW * scale) / 2f, (viewH - frameH * scale) / 2f)
}

/** ListenableFuture await without pulling in guava's coroutine adapter. */
private suspend fun <T> com.google.common.util.concurrent.ListenableFuture<T>.await(
    executor: Executor,
): T = suspendCancellableCoroutine { cont ->
    addListener({
        try {
            cont.resume(get())
        } catch (t: Throwable) {
            cont.resumeWithException(t)
        }
    }, executor)
}
