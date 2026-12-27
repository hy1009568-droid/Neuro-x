package com.neurox

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.util.concurrent.Executors
import kotlin.math.abs

class CameraTrackingService : LifecycleService() {
    private val executor = Executors.newSingleThreadExecutor()
    private val detector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .enableTracking().build()
        )
    }
    private var filteredX = .5f
    private var filteredY = .5f
    private var hasPosition = false
    private var blinkFrames = 0
    private var blinkArmed = true
    private var lastBlink = 0L
    private var lastEyeAction = 0L
    private var previousLeftClosed = false
    private var previousRightClosed = false

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        startCameraAnalysis()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "NEURO X background tracking", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, CameraTrackingService::class.java).setAction(ACTION_STOP)
        val pending = PendingIntent.getService(this, 41, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("NEURO X is tracking")
            .setContentText("Camera-based cursor control is active. Tap Stop to end.")
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop", pending)
            .build()
    }

    private fun startCameraAnalysis() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis.setAnalyzer(executor) { proxy ->
                    val media = proxy.image
                    if (media == null) { proxy.close(); return@setAnalyzer }
                    detector.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
                        .addOnSuccessListener { faces -> processFaces(faces) }
                        .addOnCompleteListener { proxy.close() }
                }
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
            } catch (_: Exception) {
                stopSelf()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun processFaces(faces: List<Face>) {
        val face = faces.firstOrNull() ?: run { hasPosition = false; return }
        val gain = sensitivity / 100f
        val yaw = face.headEulerAngleY.coerceIn(-22f, 22f)
        val pitch = face.headEulerAngleX.coerceIn(-18f, 18f)
        val rawX = (.5f - yaw / (70f / gain)).coerceIn(.08f, .92f)
        val rawY = (.5f - pitch / (58f / gain)).coerceIn(.08f, .92f)
        if (!hasPosition) {
            filteredX = rawX; filteredY = rawY; hasPosition = true
        } else {
            val dx = rawX-filteredX; val dy = rawY-filteredY
            if (abs(dx) > .003f) filteredX += dx*.22f
            if (abs(dy) > .003f) filteredY += dy*.22f
        }
        NeuroAccessibilityService.updateCursor(filteredX, filteredY)
        val leftClosed = (face.leftEyeOpenProbability ?: 1f) < blinkThreshold
        val rightClosed = (face.rightEyeOpenProbability ?: 1f) < blinkThreshold
        val closed = leftClosed && rightClosed
        val now = System.currentTimeMillis()
        if (now - lastEyeAction > 500L) {
            if (leftClosed && !rightClosed && !previousLeftClosed) {
                NeuroAccessibilityService.performScroll(true); lastEyeAction = now
            } else if (rightClosed && !leftClosed && !previousRightClosed) {
                NeuroAccessibilityService.performScroll(false); lastEyeAction = now
            }
        }
        previousLeftClosed = leftClosed; previousRightClosed = rightClosed
        if (closed && blinkArmed) {
            blinkFrames++
            if (blinkFrames >= 3) blinkArmed = false
        } else if (!closed && !blinkArmed) {
            lastBlink = now
            NeuroAccessibilityService.registerBlink()
            blinkArmed = true; blinkFrames = 0
        } else if (!closed) blinkFrames = 0
    }

    override fun onDestroy() {
        try { ProcessCameraProvider.getInstance(this).get().unbindAll() } catch (_: Exception) {}
        detector.close()
        executor.shutdown()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.neurox.action.STOP_BACKGROUND"
        private const val CHANNEL_ID = "neurox_camera_tracking"
        private const val NOTIFICATION_ID = 2401
        @Volatile var sensitivity: Int = 100
        @Volatile var blinkThreshold: Float = .30f
    }
}
