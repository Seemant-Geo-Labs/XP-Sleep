package com.seemantgeolabs.xpsleep.alarms

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.media.ImageReader
import android.nfc.NfcAdapter
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.LocalActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.seemantgeolabs.xpsleep.core.Challenge
import com.seemantgeolabs.xpsleep.sensors.granted
import com.seemantgeolabs.xpsleep.ui.*
import java.io.Closeable
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** Compare only the code or tag fingerprint. Never follow scanned links or store the raw payload. */
private fun fingerprint(data: ByteArray): String =
    Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(data), Base64.NO_WRAP)

@Composable
fun ScanTask(kind: Challenge, match: (String) -> Unit) {
    val activity = requireNotNull(LocalActivity.current)
    val current by rememberUpdatedState(match)
    var error by remember { mutableStateOf("") }
    if (kind == Challenge.NFC) {
        Hint("Hold your phone against the NFC tag. Some phones require unlocking first.")
        LifecycleResumeEffect(activity) {
            val nfc = NfcAdapter.getDefaultAdapter(activity)
            if (nfc == null || !nfc.isEnabled) error = "NFC is off or unavailable on this device."
            else {
                error = ""
                val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_F or
                    NfcAdapter.FLAG_READER_NFC_V or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK
                nfc.enableReaderMode(activity, { tag ->
                    if (tag.id.isNotEmpty()) activity.runOnUiThread { current(fingerprint(tag.id)) }
                }, flags, null)
            }
            onPauseOrDispose { runCatching { nfc?.disableReaderMode(activity) } }
        }
    } else {
        var access by remember { mutableStateOf(activity.granted(Manifest.permission.CAMERA)) }
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { access = it }
        if (!access) Secondary("Allow camera", null) { permission.launch(Manifest.permission.CAMERA) }
        else {
            val texture = remember { TextureView(activity) }
            AndroidView({ texture }, Modifier.fillMaxWidth().height(220.dp).clip(MaterialTheme.shapes.medium))
            LifecycleResumeEffect(texture) {
                val scan = QrCamera(activity, texture,
                    { token -> activity.runOnUiThread { current(token) } },
                    { activity.runOnUiThread { error = "Camera unavailable. Check camera access." } })
                scan.start()
                onPauseOrDispose { scan.close() }
            }
            Hint("Center the QR code in the camera view.")
        }
    }
    if (error.isNotEmpty()) Hint(error, color = palette.error)
}

private class QrCamera(
    private val context: Context, private val preview: TextureView,
    private val onResult: (String) -> Unit, private val error: () -> Unit,
) : TextureView.SurfaceTextureListener, Closeable {
    private val thread = HandlerThread("XP QR").apply { start() }
    private val handler = Handler(thread.looper)
    private val closed = AtomicBoolean()
    private var camera: CameraDevice? = null
    private var reader: ImageReader? = null
    private var display: Surface? = null
    private var last = 0L

    fun start() {
        preview.surfaceTextureListener = this
        preview.surfaceTexture?.let { onSurfaceTextureAvailable(it, preview.width, preview.height) }
    }

    @SuppressLint("MissingPermission")
    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (closed.get() || !context.granted(Manifest.permission.CAMERA)) return
        val manager = context.getSystemService(CameraManager::class.java)
        runCatching {
            val id = manager.cameraIdList.firstOrNull {
                manager.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.first()
            texture.setDefaultBufferSize(640, 480)
            display = Surface(texture)
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (closed.get()) { device.close(); return }
                    camera = device
                    runCatching { stream(device) }.onFailure { error() }
                }
                override fun onDisconnected(device: CameraDevice) { device.close(); error() }
                override fun onError(device: CameraDevice, code: Int) { device.close(); error() }
            }, handler)
        }.onFailure { error() }
    }

    @Suppress("DEPRECATION")
    private fun stream(device: CameraDevice) {
        val sink = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2)
        reader = sink
        sink.setOnImageAvailableListener({ read(it) }, handler)
        val surfaces = listOf(requireNotNull(display), sink.surface)
        val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            surfaces.forEach(::addTarget)
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }.build()
        device.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                if (!closed.get()) runCatching { session.setRepeatingRequest(request, null, handler) }.onFailure { error() }
            }
            override fun onConfigureFailed(session: CameraCaptureSession) = error()
        }, handler)
    }

    private fun read(reader: ImageReader) {
        if (closed.get()) return
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        image.use {
            val t = android.os.SystemClock.elapsedRealtime()
            if (t - last < 250) return
            last = t
            val plane = it.planes[0]
            val buffer = plane.buffer
            val data = ByteArray(buffer.remaining()).also { bytes -> buffer.get(bytes) }
            val source = PlanarYUVLuminanceSource(data, plane.rowStride, it.height, 0, 0, it.width, it.height, false)
            val text = runCatching { QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text }.getOrNull()
            if (!text.isNullOrEmpty() && !closed.get()) onResult(fingerprint(text.toByteArray()))
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean { close(); return true }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        preview.surfaceTextureListener = null
        handler.post {
            camera?.close()
            reader?.close()
            display?.release()
            thread.quitSafely()
        }
    }
}
