package de.qspool.clementineremote.ui.connect

import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.qspool.clementineremote.R
import java.util.concurrent.Executors
import zxingcpp.BarcodeReader

/**
 * The camera, full screen, scanning for Clementine's pairing code. [onScanned] gets the text of
 * each new QR code it sees, and says whether it was a pairing code: if it was, the caller closes
 * this; if not, this says so and goes on scanning.
 */
@Composable
fun ScanCodeScreen(
    onScanned: (String) -> Boolean,
    onOpenAppSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val context = LocalContext.current
        var allowed by remember {
            mutableStateOf(
                ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED,
            )
        }
        var refused by remember { mutableStateOf(false) }
        val askForCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            allowed = it
            refused = !it
        }
        LaunchedEffect(Unit) {
            if (!allowed) askForCamera.launch(Manifest.permission.CAMERA)
        }
        var notAPairingCode by remember { mutableStateOf(false) }

        Box(Modifier.fillMaxSize().background(Color.Black).testTag("scanner")) {
            if (allowed) {
                CameraPreview(onCode = { notAPairingCode = !onScanned(it) })
            }
            Column(
                Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.pairing_scanner_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White,
                        modifier = Modifier.weight(1f).semantics { heading() },
                    )
                    TextButton(onClick = onDismiss, modifier = Modifier.testTag("btnCloseScanner")) {
                        Text(stringResource(R.string.dialog_cancel), color = Color.White)
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(
                                when {
                                    refused -> R.string.pairing_camera_denied
                                    notAPairingCode -> R.string.pairing_scanner_not_a_code
                                    else -> R.string.pairing_scanner_hint
                                },
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (refused) {
                            Button(onClick = onOpenAppSettings) {
                                Text(stringResource(R.string.open_settings))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The camera's picture, the back one's if there is one, reading the QR codes in it and passing [onCode] each new one. */
@Composable
private fun CameraPreview(onCode: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnCode by rememberUpdatedState(onCode)
    val previewView = remember { PreviewView(context) }

    DisposableEffect(lifecycleOwner) {
        val analysisExecutor = Executors.newSingleThreadExecutor()
        val main = Handler(Looper.getMainLooper())
        val reader = BarcodeReader(BarcodeReader.Options(formats = setOf(BarcodeReader.Format.QR_CODE)))
        var last: String? = null
        val futureProvider = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        var disposed = false
        futureProvider.addListener({
            // Closed before the camera was ready.
            if (disposed) return@addListener
            val cameras = futureProvider.get()
            provider = cameras
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(analysisExecutor) { image ->
                val text = image.use { reader.read(it) }.firstNotNullOfOrNull { it.text }
                // Each code once, while it stays in view.
                if (text != null && text != last) {
                    last = text
                    main.post { currentOnCode(text) }
                }
            }
            cameras.unbindAll()
            // Some tablets and Chromebooks only have a front camera.
            val camera = listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA)
                .firstOrNull(cameras::hasCamera) ?: return@addListener
            cameras.bindToLifecycle(lifecycleOwner, camera, preview, analysis)
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            disposed = true
            provider?.unbindAll()
            analysisExecutor.shutdown()
        }
    }

    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
}
