package com.neurox

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var cursorView: CursorOverlay
    private lateinit var statusText: TextView
    private lateinit var cameraExecutor: ExecutorService
    private val detector by lazy {
        val options = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .enableTracking()
            .build()
        FaceDetection.getClient(options)
    }
    private var blinkClosedFrames = 0
    private var blinkArmed = true
    private var lastBlinkAt = 0L
    private var faceSeen = false
    private var filteredX = 0.5f
    private var filteredY = 0.5f
    private var hasPosition = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera() else statusText.text = "CAMERA PERMISSION REQUIRED"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraExecutor = Executors.newSingleThreadExecutor()
        buildInterface()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED) startCamera()
        else permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    private fun buildInterface() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(5, 9, 17)) }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        cursorView = CursorOverlay(this)
        root.addView(cursorView, FrameLayout.LayoutParams(-1, -1))

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 28, 24, 24)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xDD07111F.toInt())
                cornerRadius = 28f
                setStroke(1, 0x6648DFFF)
            }
        }
        val brand = TextView(this).apply {
            text = "N E U R O   X"
            setTextColor(0xFF64E6FF.toInt())
            textSize = 19f
            letterSpacing = .16f
            gravity = Gravity.CENTER
        }
        statusText = TextView(this).apply {
            text = "INITIALIZING CAMERA"
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, 12, 0, 4)
        }
        val hint = TextView(this).apply {
            text = "Move your head to guide the cursor  •  Blink to select"
            setTextColor(0xFFB8C7D9.toInt())
            textSize = 11f
            gravity = Gravity.CENTER
            setPadding(0, 4, 0, 0)
        }
        panel.addView(brand)
        panel.addView(statusText)
        panel.addView(hint)
        val topParams = FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            setMargins(18, 18, 18, 0)
        }
        root.addView(panel, topParams)

        val footer = TextView(this).apply {
            text = "CAMERA-BASED INTERACTION  /  NOT THOUGHT READING"
            setTextColor(0xFF8EA4B9.toInt())
            textSize = 10f
            letterSpacing = .08f
            gravity = Gravity.CENTER
            setPadding(12, 16, 12, 16)
            setBackgroundColor(0xCC07111F.toInt())
        }
        root.addView(footer, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(cameraExecutor) { proxy ->
                val mediaImage = proxy.image
                if (mediaImage == null) {
                    proxy.close()
                    return@setAnalyzer
                }
                val image = InputImage.fromMediaImage(mediaImage, proxy.imageInfo.rotationDegrees)
                detector.process(image)
                    .addOnSuccessListener { faces -> handleFaces(faces) }
                    .addOnFailureListener {
                        runOnUiThread { statusText.text = "FACE TRACKING RETRYING" }
                    }
                    .addOnCompleteListener { proxy.close() }
            }
            try {
                provider.unbindAll()
                provider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis
                )
                statusText.text = "LOOK AT THE SCREEN"
            } catch (e: Exception) {
                statusText.text = "CAMERA COULD NOT START"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun handleFaces(faces: List<Face>) {
        val face = faces.firstOrNull()
        if (face == null) {
            faceSeen = false
            hasPosition = false
            runOnUiThread {
                statusText.text = "FACE NOT DETECTED"
                cursorView.invalidate()
            }
            return
        }
        faceSeen = true
        val yaw = face.headEulerAngleY.coerceIn(-22f, 22f)
        val pitch = face.headEulerAngleX.coerceIn(-18f, 18f)
        // Front-camera horizontal direction is mirrored for natural cursor control.
        val rawX = (.5f - yaw / 70f).coerceIn(.12f, .88f)
        val rawY = (.5f + pitch / 58f).coerceIn(.15f, .85f)
        if (!hasPosition) {
            filteredX = rawX
            filteredY = rawY
            hasPosition = true
        } else {
            // Low-pass filtering suppresses frame-to-frame face landmark jitter.
            val dx = rawX - filteredX
            val dy = rawY - filteredY
            if (abs(dx) > .008f) filteredX += dx * .16f
            if (abs(dy) > .008f) filteredY += dy * .16f
        }
        val x = filteredX
        val y = filteredY

        val left = face.leftEyeOpenProbability ?: 1f
        val right = face.rightEyeOpenProbability ?: 1f
        val bothClosed = left < .30f && right < .30f
        val now = System.currentTimeMillis()
        if (bothClosed && blinkArmed) {
            blinkClosedFrames++
            if (blinkClosedFrames >= 3) blinkArmed = false
        } else if (!bothClosed && !blinkArmed) {
            if (now - lastBlinkAt > 900L) {
                lastBlinkAt = now
                runOnUiThread { cursorView.showSelection() }
            }
            blinkArmed = true
            blinkClosedFrames = 0
        } else if (!bothClosed) {
            blinkClosedFrames = 0
        }

        runOnUiThread {
            statusText.text = if (now - lastBlinkAt < 700L) "BLINK SELECTED" else "FACE LOCKED  •  MOVE HEAD"
            cursorView.setPosition(x, y)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        detector.close()
    }
}

private class CursorOverlay(context: android.content.Context) : View(context) {
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF53E6FF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF53E6FF.toInt() }
    private val pulse = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x8853E6FF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private var px = .5f
    private var py = .55f
    private var selectedUntil = 0L

    fun setPosition(x: Float, y: Float) {
        // A second gentle visual filter keeps the drawn cursor calm between ML frames.
        px += (x - px) * .42f
        py += (y - py) * .42f
        postInvalidateOnAnimation()
    }

    fun showSelection() {
        selectedUntil = System.currentTimeMillis() + 450L
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val x = px * width
        val y = py * height
        val selected = System.currentTimeMillis() < selectedUntil
        ring.color = if (selected) 0xFFFFC857.toInt() else 0xFF53E6FF.toInt()
        dot.color = ring.color
        pulse.color = if (selected) 0x88FFC857.toInt() else 0x8853E6FF.toInt()
        canvas.drawCircle(x, y, 22f, pulse)
        canvas.drawCircle(x, y, 13f, ring)
        canvas.drawCircle(x, y, 3.5f, dot)
        if (selected) postInvalidateDelayed(40)
    }
}
