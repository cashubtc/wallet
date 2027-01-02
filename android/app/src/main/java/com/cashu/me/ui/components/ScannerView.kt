package com.cashu.me.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.cashu.me.ui.theme.withMonoDigits
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.cashu.me.requests.AnimatedUrDecodeUpdate
import com.cashu.me.requests.AnimatedUrDecoder
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

internal enum class CameraPermissionState {
    Checking,
    Requesting,
    Granted,
    CanRequest,
    NeedsSettings,
}

internal fun cameraPermissionResultState(
    granted: Boolean,
    canShowRationale: Boolean,
): CameraPermissionState = when {
    granted -> CameraPermissionState.Granted
    canShowRationale -> CameraPermissionState.CanRequest
    else -> CameraPermissionState.NeedsSettings
}

data class ScannerQuickAction(
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
)

const val ScannerDefaultPrompt = "Scan Cashu Token, Payment Request, or Bitcoin Address"

@Composable
fun ScannerView(
    onClose: () -> Unit,
    onScanned: (String) -> Unit,
    useDeterministicPermission: Boolean = false,
    promptText: String = ScannerDefaultPrompt,
    quickActions: List<ScannerQuickAction> = emptyList(),
    // Bumped by the host every time the scanner opens. The exit animation keeps
    // this composable in composition, so a reopen that reverses that exit would
    // otherwise resurrect `completedScan = true` — a live camera that silently
    // drops every scan. Keying the scan state to the opening guarantees a
    // visible scanner is always an armed scanner.
    sessionId: Int = 0,
    // False once the scanner is on its way out. The camera keeps reading until
    // the overlay has gone, and a code it caught after Close (or Back) still
    // opened a claim page or the Send sheet the user had just turned down.
    armed: Boolean = true,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val lifecycleOwner = LocalLifecycleOwner.current
    // The scanner is black in both themes, so the status bar icons turn light
    // while it is up; in light mode the clock and signal were black on black.
    // They go back as the scanner starts to leave, when the app shows again.
    val view = LocalView.current
    DisposableEffect(activity, armed) {
        val window = activity?.window
        if (window == null || !armed || view.isInEditMode) return@DisposableEffect onDispose {}
        val controller = WindowCompat.getInsetsController(window, view)
        val wasLight = controller.isAppearanceLightStatusBars
        controller.isAppearanceLightStatusBars = false
        onDispose { controller.isAppearanceLightStatusBars = wasLight }
    }
    val haptics = rememberWalletHaptics()
    var cameraPermissionState by remember {
        mutableStateOf(
            when {
                useDeterministicPermission -> CameraPermissionState.CanRequest
                context.hasCameraPermission() -> CameraPermissionState.Granted
                else -> CameraPermissionState.Checking
            },
        )
    }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var completedScan by remember(sessionId) { mutableStateOf(false) }
    var animatedProgress by remember(sessionId) { mutableStateOf(0f) }
    var animatedError by remember(sessionId) { mutableStateOf<String?>(null) }
    val animatedUrDecoder = remember(sessionId) { AnimatedUrDecoder() }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraPermissionState = cameraPermissionResultState(
            granted = granted,
            canShowRationale = activity?.let {
                ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.CAMERA)
            } ?: true,
        )
    }

    LaunchedEffect(Unit) {
        if (!useDeterministicPermission &&
            cameraPermissionState != CameraPermissionState.Granted
        ) {
            cameraPermissionState = CameraPermissionState.Requesting
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (!useDeterministicPermission && event == Lifecycle.Event.ON_RESUME) {
                if (context.hasCameraPermission()) {
                    cameraPermissionState = CameraPermissionState.Granted
                } else if (cameraPermissionState == CameraPermissionState.Granted) {
                    cameraPermissionState = CameraPermissionState.CanRequest
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun requestCameraPermission() {
        if (useDeterministicPermission) {
            cameraPermissionState = CameraPermissionState.Granted
        } else {
            cameraPermissionState = CameraPermissionState.Requesting
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    when (cameraPermissionState) {
        CameraPermissionState.Granted -> Unit
        CameraPermissionState.Checking,
        CameraPermissionState.Requesting -> CameraPermissionView(
            title = "Camera Access",
            message = "Waiting for permission to use the camera.",
            showsProgress = true,
            onClose = onClose,
        )
        CameraPermissionState.CanRequest -> CameraPermissionView(
            title = "Camera Access Needed",
            message = "Allow camera access to scan QR codes.",
            quickActions = quickActions,
            actionText = "Allow Camera",
            onAction = { requestCameraPermission() },
            onClose = onClose,
        )
        CameraPermissionState.NeedsSettings -> CameraPermissionView(
            title = "Camera Access Needed",
            message = "Camera access is turned off. Enable it in Settings to scan QR codes.",
            quickActions = quickActions,
            actionText = "Open Settings",
            onAction = {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", context.packageName, null)
                    },
                )
            },
            onClose = onClose,
        )
    }
    if (cameraPermissionState != CameraPermissionState.Granted) return

    cameraError?.let { message ->
        CameraPermissionView(
            title = "Camera Unavailable",
            message = message,
            quickActions = quickActions,
            actionText = "Try Again",
            onAction = { cameraError = null },
            onClose = onClose,
        )
        return
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (useDeterministicPermission) {
            // Replace only the hardware preview. Keep the production scanner
            // chrome and key shortcuts available to app UI journeys.
            Text("Camera Ready", color = Color.White, modifier = Modifier.align(Alignment.Center))
        } else CameraPreviewScanner(
            sessionId = sessionId,
            animatedUrDecoder = animatedUrDecoder,
            onCode = { decoded ->
                if (completedScan || !armed) return@CameraPreviewScanner
                completedScan = true
                haptics.perform(WalletHaptic.Success)
                onScanned(decoded)
            },
            onAnimatedProgress = { progress, error ->
                animatedProgress = progress
                animatedError = error
            },
            onError = { error -> cameraError = error },
        )
        ScannerTopBar(
            onClose = onClose,
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
        )
        ScannerStatusOverlay(
            progress = animatedProgress,
            error = animatedError,
            promptText = promptText,
            quickActions = quickActions,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 50.dp, start = 24.dp, end = 24.dp),
        )
    }
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun ScannerStatusOverlay(
    progress: Float,
    error: String?,
    promptText: String,
    quickActions: List<ScannerQuickAction>,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.widthIn(max = 360.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (progress > 0f && progress < 1f) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        color = Color.Black.copy(alpha = 0.8f),
                        shape = RoundedCornerShape(16.dp),
                    )
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Scanning Animated QR…",
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                )
                LinearWavyProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "${(progress * 100).toInt()}%",
                    color = Color.White.copy(alpha = 0.8f),
                    // Tabular figures: the percentage ticks on every frame
                    // part, so proportional digits would shuffle it sideways.
                    style = MaterialTheme.typography.bodySmall.withMonoDigits(),
                )
            }
        } else {
            ScannerQuickActionButtons(quickActions)
            Text(
                text = promptText,
                color = Color.White,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .background(
                        color = Color.Black.copy(alpha = 0.6f),
                        shape = RoundedCornerShape(20.dp),
                    )
                    .padding(16.dp),
            )
        }
        error?.let {
            // The in-context component, positioned — not themed error text
            // floating on an unthemed camera surface, where the tonal container
            // is the only thing giving it a readable background. iOS's scanner
            // overlay makes the matching move to its own shared banner.
            // Caution, not Error: a QR that isn't a mint URL didn't break
            // anything. Point the camera somewhere else.
            InlineNotice(
                text = it,
                severity = NoticeSeverity.Caution,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** The ways to fill the scanner in without a camera. */
@Composable
private fun ScannerQuickActionButtons(quickActions: List<ScannerQuickAction>) {
    quickActions.forEach { action ->
        FilledTonalButton(
            onClick = action.onClick,
            modifier = Modifier.heightIn(min = 48.dp),
            shape = RoundedCornerShape(percent = 50),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 11.dp),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = Color.White.copy(alpha = 0.18f),
                contentColor = Color.White,
            ),
        ) {
            Icon(
                imageVector = action.icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
            Text(action.label)
        }
    }
}

@Composable
private fun CameraPermissionView(
    title: String,
    message: String,
    quickActions: List<ScannerQuickAction> = emptyList(),
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
    showsProgress: Boolean = false,
    onClose: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        ScannerTopBar(
            onClose = onClose,
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
        )

        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .widthIn(max = 440.dp)
                .fillMaxWidth()
                .padding(horizontal = 32.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = Icons.Default.CameraAlt,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = Color.White,
            )
            Text(
                text = title,
                color = Color.White,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Text(
                text = message,
                color = Color.White.copy(alpha = 0.75f),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            if (showsProgress) {
                LoadingIndicator(
                    modifier = Modifier.size(28.dp),
                    color = Color.White,
                )
            }
            if (actionText != null && onAction != null) {
                PrimaryButton(
                    text = actionText,
                    onClick = onAction,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color.Black,
                        disabledContainerColor = Color.White.copy(alpha = 0.5f),
                        disabledContentColor = Color.Black.copy(alpha = 0.5f),
                    ),
                )
            }
            ScannerQuickActionButtons(quickActions)
        }
    }
}

@Composable
private fun ScannerTopBar(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .statusBarsPadding()
            .heightIn(min = 56.dp)
            .padding(horizontal = 4.dp),
    ) {
        IconButton(
            onClick = onClose,
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Close",
                tint = Color.White,
            )
        }
        Text(
            text = "Scan QR Code",
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.align(Alignment.Center),
        )
    }
}

internal sealed interface ScannerFrameOutcome {
    data class Progress(
        val sessionId: Int,
        val progress: Float,
        val errorMessage: String?,
    ) : ScannerFrameOutcome

    data class Completed(
        val sessionId: Int,
        val content: String,
    ) : ScannerFrameOutcome
}

internal class ScannerFrameProcessor {
    private var completedSessionId: Int? = null

    fun process(
        sessionId: Int,
        rawCode: String,
        decoder: AnimatedUrDecoder,
    ): ScannerFrameOutcome? = process(
        sessionId = sessionId,
        rawCode = rawCode,
        receiveUrPart = decoder::receivePart,
        resetUrDecoder = decoder::reset,
    )

    internal fun process(
        sessionId: Int,
        rawCode: String,
        receiveUrPart: (String) -> AnimatedUrDecodeUpdate,
        resetUrDecoder: () -> Unit,
    ): ScannerFrameOutcome? {
        if (completedSessionId == sessionId) return null
        val trimmed = rawCode.trim()
        return if (trimmed.startsWith("ur:", ignoreCase = true)) {
            val update = receiveUrPart(trimmed)
            if (update.content != null) {
                completedSessionId = sessionId
                ScannerFrameOutcome.Completed(sessionId = sessionId, content = update.content)
            } else {
                ScannerFrameOutcome.Progress(
                    sessionId = sessionId,
                    progress = update.progress,
                    errorMessage = update.errorMessage,
                )
            }
        } else {
            completedSessionId = sessionId
            resetUrDecoder()
            ScannerFrameOutcome.Completed(sessionId = sessionId, content = trimmed)
        }
    }
}

private data class ActiveAnalysisSession(
    val sessionId: Int,
    val decoder: AnimatedUrDecoder,
)

private class CameraBindingState {
    var boundProvider: ProcessCameraProvider? = null
    var imageAnalysis: ImageAnalysis? = null
    var analyzer: BarcodeAnalyzer? = null
    var isDisposed: Boolean = false
}

@Composable
private fun CameraPreviewScanner(
    sessionId: Int,
    animatedUrDecoder: AnimatedUrDecoder,
    onCode: (String) -> Unit,
    onAnimatedProgress: (Float, String?) -> Unit,
    onError: (String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val cameraProviderFuture = remember { ProcessCameraProvider.getInstance(context) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val safeAnalysisExecutor = remember(analysisExecutor) {
        Executor { command ->
            if (!analysisExecutor.isShutdown) {
                runCatching { analysisExecutor.execute(command) }
            }
        }
    }
    val bindingState = remember { CameraBindingState() }
    val frameProcessor = remember { ScannerFrameProcessor() }

    // Keep callbacks current across rapid close→reopen cycles during the
    // overlay's exit animation, when AndroidView(factory = ...) does not rerun.
    val currentOnCode by rememberUpdatedState(onCode)
    val currentOnAnimatedProgress by rememberUpdatedState(onAnimatedProgress)
    val currentOnError by rememberUpdatedState(onError)

    val activeSessionRef = remember {
        AtomicReference(ActiveAnalysisSession(sessionId, animatedUrDecoder))
    }
    SideEffect {
        val current = activeSessionRef.get()
        if (current.sessionId != sessionId || current.decoder !== animatedUrDecoder) {
            activeSessionRef.set(ActiveAnalysisSession(sessionId, animatedUrDecoder))
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            bindingState.isDisposed = true
            runCatching { bindingState.imageAnalysis?.clearAnalyzer() }
            bindingState.imageAnalysis = null
            runCatching { bindingState.boundProvider?.unbindAll() }
            bindingState.boundProvider = null
            val analyzer = bindingState.analyzer
            bindingState.analyzer = null
            if (analyzer != null) {
                analyzer.markClosed()
                val closedOnExecutor = runCatching {
                    analysisExecutor.execute {
                        runCatching { analyzer.close() }
                    }
                }.isSuccess
                if (!closedOnExecutor) {
                    runCatching { analyzer.close() }
                }
            }
            analysisExecutor.shutdown()
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { viewContext ->
            val previewView = PreviewView(viewContext).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
            }
            val mainExecutor = ContextCompat.getMainExecutor(viewContext)
            cameraProviderFuture.addListener(
                {
                    if (bindingState.isDisposed) return@addListener
                    runCatching {
                        val cameraProvider = cameraProviderFuture.get()
                        if (bindingState.isDisposed) return@addListener
                        bindingState.boundProvider = cameraProvider
                        val preview = Preview.Builder().build().also {
                            it.setSurfaceProvider(previewView.surfaceProvider)
                        }
                        val barcodeAnalyzer = BarcodeAnalyzer(
                            callbackExecutor = safeAnalysisExecutor,
                            onCode = { rawCode ->
                                val activeSession = activeSessionRef.get()
                                when (
                                    val outcome = frameProcessor.process(
                                        sessionId = activeSession.sessionId,
                                        rawCode = rawCode,
                                        decoder = activeSession.decoder,
                                    )
                                ) {
                                    is ScannerFrameOutcome.Progress -> {
                                        mainExecutor.execute {
                                            if (!bindingState.isDisposed &&
                                                activeSessionRef.get().sessionId == outcome.sessionId
                                            ) {
                                                currentOnAnimatedProgress(
                                                    outcome.progress,
                                                    outcome.errorMessage,
                                                )
                                            }
                                        }
                                    }
                                    is ScannerFrameOutcome.Completed -> {
                                        mainExecutor.execute {
                                            if (!bindingState.isDisposed &&
                                                activeSessionRef.get().sessionId == outcome.sessionId
                                            ) {
                                                currentOnAnimatedProgress(1f, null)
                                                currentOnCode(outcome.content)
                                            }
                                        }
                                    }
                                    null -> Unit
                                }
                            },
                        )
                        bindingState.analyzer = barcodeAnalyzer
                        val imageAnalysis = ImageAnalysis.Builder()
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                            .also {
                                it.setAnalyzer(analysisExecutor, barcodeAnalyzer)
                            }
                        bindingState.imageAnalysis = imageAnalysis
                        cameraProvider.unbindAll()
                        cameraProvider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            imageAnalysis,
                        )
                    }.onFailure { error ->
                        if (!bindingState.isDisposed) {
                            currentOnError(error.message ?: "Unable to start the camera.")
                        }
                    }
                },
                mainExecutor,
            )
            previewView
        },
    )
}

private class BarcodeAnalyzer(
    private val callbackExecutor: Executor,
    private val onCode: (String) -> Unit,
) : ImageAnalysis.Analyzer {
    private val closed = AtomicBoolean(false)
    private val scanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build(),
    )

    fun markClosed() {
        closed.set(true)
    }

    fun close() {
        closed.set(true)
        scanner.close()
    }

    @ExperimentalGetImage
    override fun analyze(imageProxy: ImageProxy) {
        if (closed.get()) {
            imageProxy.close()
            return
        }
        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            imageProxy.close()
            return
        }
        val image = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
        scanner.process(image)
            .addOnSuccessListener(callbackExecutor) { barcodes ->
                if (!closed.get()) {
                    barcodes.firstNotNullOfOrNull { it.rawValue }?.let(onCode)
                }
            }
            .addOnCompleteListener {
                imageProxy.close()
            }
    }
}

private fun Context.hasCameraPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
