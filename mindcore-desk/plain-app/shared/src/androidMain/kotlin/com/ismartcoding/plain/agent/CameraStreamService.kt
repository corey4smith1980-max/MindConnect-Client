package com.ismartcoding.plain.agent

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Base64
import android.util.Size
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.ismartcoding.plain.lib.logcat.LogCat
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * MindCore-Desk 4.0.14: remote camera view (front / back) for the admin web app.
 *
 * Always visible to the phone's user:
 *  - runs as a foreground service of type "camera" with an ongoing notification
 *    ("Admin is viewing your front/back camera") and a Stop button;
 *  - Android's own camera-in-use indicator stays on while frames are captured;
 *  - it only starts after the user granted the CAMERA permission through the normal
 *    MindCore-Desk "Grant access" request (Android's own permission dialog).
 *
 * Frames are JPEG, sent as CDAP "video_frame" messages over the existing agent WebSocket,
 * which the MindCore-Desk server relays to the web app's Camera page (cdap-video channel).
 */
class CameraStreamService : Service() {

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null

    @Volatile private var sessionId: String = ""
    @Volatile private var facing: String = FACING_BACK
    @Volatile private var quality: Int = 60
    @Volatile private var minIntervalMs: Long = 100L
    @Volatile private var lastSentAt: Long = 0L
    private var sensorRotation: Int = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            val sid = sessionId
            stopCapture()
            if (sid.isNotBlank()) BetterDeskCdapAgent.notifyVideoEnded(sid, "The phone's user stopped the camera.")
            stopSelfCompat()
            return START_NOT_STICKY
        }
        val sid = intent?.getStringExtra(EXTRA_SESSION).orEmpty()
        if (sid.isBlank()) {
            if (sessionId.isBlank()) stopSelfCompat()
            return START_NOT_STICKY
        }
        val newFacing = if (intent?.getStringExtra(EXTRA_FACING) == FACING_FRONT) FACING_FRONT else FACING_BACK
        quality = (intent?.getIntExtra(EXTRA_QUALITY, 60) ?: 60).coerceIn(30, 85)
        val fps = (intent?.getIntExtra(EXTRA_FPS, 8) ?: 8).coerceIn(1, 15)
        minIntervalMs = 1000L / fps

        if (!promoteForeground(newFacing)) {
            BetterDeskCdapAgent.notifyVideoEnded(sid, "Android did not allow the camera to start in the background. Open MindCore-Desk on the phone once, then press Start again.")
            stopSelfCompat()
            return START_NOT_STICKY
        }
        val previous = sessionId
        stopCapture()
        if (previous.isNotBlank() && previous != sid) {
            BetterDeskCdapAgent.notifyVideoEnded(previous, "Switched to another camera session.")
        }
        sessionId = sid
        facing = newFacing
        startCapture()
        return START_NOT_STICKY
    }

    @SuppressLint("InlinedApi")
    private fun promoteForeground(f: String): Boolean {
        val notification = buildNotification(this, f)
        return runCatching {
            val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            true
        }.getOrElse { err ->
            LogCat.w("CameraStreamService: startForeground failed: " + err.message)
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun startCapture() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            finishWithError("Camera permission is not granted on this phone.")
            return
        }
        val manager = getSystemService(CameraManager::class.java)
        if (manager == null) {
            finishWithError("This phone has no camera service.")
            return
        }
        val wantLens = if (facing == FACING_FRONT) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val ids = runCatching { manager.cameraIdList.toList() }.getOrDefault(emptyList())
        val camId = ids.firstOrNull { id ->
            runCatching { manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == wantLens }.getOrDefault(false)
        }
        if (camId == null) {
            finishWithError(if (facing == FACING_FRONT) "This phone has no front camera." else "This phone has no back camera.")
            return
        }
        val chars = manager.getCameraCharacteristics(camId)
        sensorRotation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        val sizes = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
        val size = pickSize(sizes)

        val thread = HandlerThread("MindCore-DeskCamera").apply { start() }
        cameraThread = thread
        val handler = Handler(thread.looper)
        cameraHandler = handler
        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
        imageReader = reader
        val sid = sessionId
        reader.setOnImageAvailableListener({ r ->
            val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastSentAt >= minIntervalMs && sessionId == sid) {
                    lastSentAt = now
                    val jpeg = encodeJpeg(img)
                    if (jpeg != null) {
                        val b64 = Base64.encodeToString(jpeg.bytes, Base64.NO_WRAP)
                        BetterDeskCdapAgent.sendVideoFrame(sid, jpeg.width, jpeg.height, b64)
                    }
                }
            } catch (err: Exception) {
                LogCat.e("CameraStreamService: frame error: " + err.message)
            } finally {
                img.close()
            }
        }, handler)

        runCatching {
            manager.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (sessionId != sid) { camera.close(); return }
                    cameraDevice = camera
                    runCatching {
                        @Suppress("DEPRECATION")
                        camera.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                captureSession = session
                                runCatching {
                                    val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                                    req.addTarget(reader.surface)
                                    req.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                    session.setRepeatingRequest(req.build(), null, handler)
                                }.onFailure { err -> finishWithError("Could not start the camera preview: " + err.message) }
                            }

                            override fun onConfigureFailed(session: CameraCaptureSession) {
                                finishWithError("The camera could not be configured.")
                            }
                        }, handler)
                    }.onFailure { err -> finishWithError("Could not open a camera session: " + err.message) }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (cameraDevice === camera) finishWithError("The camera was disconnected (another app may be using it).")
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    finishWithError("The camera reported error $error (it may be in use by another app).")
                }
            }, handler)
        }.onFailure { err -> finishWithError("Could not open the camera: " + err.message) }
    }

    private fun pickSize(sizes: List<Size>): Size {
        if (sizes.isEmpty()) return Size(640, 480)
        val target = 640 * 480
        val small = sizes.filter { it.width <= 1280 && it.height <= 1280 }
        return (small.ifEmpty { sizes }).minByOrNull { abs(it.width * it.height - target) } ?: Size(640, 480)
    }

    private class Jpeg(val bytes: ByteArray, val width: Int, val height: Int)

    private fun encodeJpeg(img: Image): Jpeg? {
        val w = img.width
        val h = img.height
        val nv21 = yuv420ToNv21(img) ?: return null
        val raw = ByteArrayOutputStream()
        if (!YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 90, raw)) return null
        val rotation = ((sensorRotation % 360) + 360) % 360
        val bytes = raw.toByteArray()
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val out = if (rotation != 0) {
            val m = Matrix()
            m.postRotate(rotation.toFloat())
            val rotated = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
            if (rotated !== src) src.recycle()
            rotated
        } else src
        val baos = ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.JPEG, quality, baos)
        val result = Jpeg(baos.toByteArray(), out.width, out.height)
        out.recycle()
        return result
    }

    private fun yuv420ToNv21(img: Image): ByteArray? {
        if (img.format != ImageFormat.YUV_420_888 || img.planes.size < 3) return null
        val w = img.width
        val h = img.height
        val out = ByteArray(w * h * 3 / 2)
        val y = img.planes[0]
        val u = img.planes[1]
        val v = img.planes[2]
        val yBuf = y.buffer
        val yRow = y.rowStride
        val yPix = y.pixelStride
        var pos = 0
        for (row in 0 until h) {
            val base = row * yRow
            if (yPix == 1) {
                yBuf.position(base)
                yBuf.get(out, pos, w)
                pos += w
            } else {
                for (col in 0 until w) { out[pos] = yBuf.get(base + col * yPix); pos++ }
            }
        }
        val uBuf = u.buffer
        val vBuf = v.buffer
        val uvRow = u.rowStride
        val uvPix = u.pixelStride
        val ch = h / 2
        val cw = w / 2
        for (row in 0 until ch) {
            val base = row * uvRow
            for (col in 0 until cw) {
                val idx = base + col * uvPix
                out[pos] = vBuf.get(idx); pos++
                out[pos] = uBuf.get(idx); pos++
            }
        }
        return out
    }

    private fun finishWithError(reason: String) {
        val sid = sessionId
        LogCat.w("CameraStreamService: $reason")
        stopCapture()
        if (sid.isNotBlank()) BetterDeskCdapAgent.notifyVideoEnded(sid, reason)
        stopSelfCompat()
    }

    private fun stopCapture() {
        sessionId = ""
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { cameraThread?.quitSafely() }
        cameraThread = null
        cameraHandler = null
    }

    private fun stopSelfCompat() {
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        val sid = sessionId
        stopCapture()
        if (sid.isNotBlank()) BetterDeskCdapAgent.notifyVideoEnded(sid, "Camera service stopped.")
        instance = null
        super.onDestroy()
    }

    companion object {
        const val FACING_FRONT = "front"
        const val FACING_BACK = "back"
        private const val ACTION_STOP = "com.ismartcoding.plain.agent.CAMERA_STOP"
        private const val EXTRA_SESSION = "session_id"
        private const val EXTRA_FACING = "facing"
        private const val EXTRA_QUALITY = "quality"
        private const val EXTRA_FPS = "fps"
        private const val CHANNEL_ID = "mindcore_remote_camera"
        private const val NOTIFICATION_ID = 9921

        @Volatile
        private var instance: CameraStreamService? = null

        fun isRunning(): Boolean = instance?.sessionId?.isNotBlank() == true

        /** Starts (or switches) the visible camera foreground service. Returns false if Android refused. */
        fun start(context: Context, sessionId: String, facing: String, quality: Int, fps: Int): Boolean =
            runCatching {
                val intent = Intent(context, CameraStreamService::class.java)
                intent.putExtra(EXTRA_SESSION, sessionId)
                intent.putExtra(EXTRA_FACING, facing)
                intent.putExtra(EXTRA_QUALITY, quality)
                intent.putExtra(EXTRA_FPS, fps)
                ContextCompat.startForegroundService(context, intent)
                true
            }.getOrElse { err ->
                LogCat.w("CameraStreamService: start refused: " + err.message)
                false
            }

        /** Stops capture for this session (the web app closed the Camera page or switched cameras). */
        fun stopSession(sessionId: String?) {
            val svc = instance ?: return
            if (!sessionId.isNullOrBlank() && svc.sessionId.isNotBlank() && svc.sessionId != sessionId) return
            svc.stopCapture()
            svc.stopSelfCompat()
        }

        private fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(CHANNEL_ID, "Remote camera", NotificationManager.IMPORTANCE_HIGH)
                ch.description = "Shown while the MindCore-Desk admin is viewing this phone's camera"
                ch.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                nm.createNotificationChannel(ch)
            }
        }

        fun buildNotification(context: Context, facing: String): Notification {
            ensureChannel(context)
            val stopIntent = Intent(context, CameraStreamService::class.java)
            stopIntent.action = ACTION_STOP
            val stop = PendingIntent.getService(
                context, 9922, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val icon = context.resources.getIdentifier("notification", "drawable", context.packageName)
                .takeIf { it != 0 } ?: context.applicationInfo.icon
            val which = if (facing == FACING_FRONT) "front" else "back"
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(icon)
                .setContentTitle("Admin is viewing your $which camera")
                .setContentText("MindCore-Desk remote camera is on. Tap Stop camera to turn it off.")
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(0, "Stop camera", stop)
                .build()
        }
    }
}
