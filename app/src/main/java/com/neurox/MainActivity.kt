package com.neurox

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.RecognitionListener
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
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
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var cursorView: CursorOverlay
    private lateinit var statusText: TextView
    private lateinit var sensitivityText: TextView
    private lateinit var gamePanel: LinearLayout
    private lateinit var backgroundButton: Button
    private var backgroundEnabled = false
    private lateinit var cameraExecutor: ExecutorService
    private var speechRecognizer: SpeechRecognizer? = null
    private var sensitivity = 100
    private var trackingPaused = false
    private var gameMode = false
    private var gameScore = 0
    private var blinkClosedFrames = 0
    private var blinkArmed = true
    private var lastBlinkAt = 0L
    private var blinkThreshold = 30
    private var lastEyeActionAt = 0L
    private var previousLeftClosed = false
    private var previousRightClosed = false
    private var filteredX = 0.5f
    private var filteredY = 0.5f
    private var hasPosition = false
    private val detector by lazy {
        val options = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .enableTracking().build()
        FaceDetection.getClient(options)
    }

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startCamera() else statusText.text = "CAMERA PERMISSION REQUIRED"
    }
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startVoiceListening() else statusText.text = "MICROPHONE PERMISSION DENIED"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraExecutor = Executors.newSingleThreadExecutor()
        buildInterface()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else cameraPermission.launch(Manifest.permission.CAMERA)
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
            setPadding(18, 18, 18, 18)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xE607111F.toInt()); cornerRadius = 24f; setStroke(1, 0x6648DFFF)
            }
        }
        val brand = TextView(this).apply {
            text = "N E U R O   X"; setTextColor(0xFF64E6FF.toInt())
            textSize = 19f; letterSpacing = .16f; gravity = Gravity.CENTER
        }
        statusText = TextView(this).apply {
            text = "INITIALIZING CAMERA"; setTextColor(Color.WHITE)
            textSize = 12f; gravity = Gravity.CENTER; setPadding(0, 8, 0, 8)
        }
        panel.addView(brand); panel.addView(statusText)

        val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        nav.addView(makeButton("TRACK", 1f) { gameMode = false; gamePanel.visibility = View.GONE; statusText.text = "TRACKING MODE" })
        nav.addView(makeButton("GAMES", 1f) { gameMode = true; gamePanel.visibility = View.VISIBLE; statusText.text = "GAME MODE • BLINK TO SELECT" })
        panel.addView(nav)

        sensitivityText = TextView(this).apply {
            text = "SENSITIVITY  100"; setTextColor(0xFFB8C7D9.toInt()); textSize = 11f
            setPadding(2, 10, 0, 0)
        }
        panel.addView(sensitivityText)
        val slider = SeekBar(this).apply {
            max = 150; progress = 50
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    sensitivity = progress + 50
                    CameraTrackingService.sensitivity = sensitivity
                    sensitivityText.text = "SENSITIVITY  $sensitivity"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        panel.addView(slider)

        val blinkText = TextView(this).apply {
            text = "BLINK TRIGGER  30"; setTextColor(0xFFB8C7D9.toInt()); textSize = 11f
            setPadding(2, 10, 0, 0)
        }
        panel.addView(blinkText)
        val blinkSlider = SeekBar(this).apply {
            max = 70; progress = 20
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    blinkThreshold = progress + 10
                    CameraTrackingService.blinkThreshold = blinkThreshold / 100f
                    blinkText.text = "BLINK TRIGGER  $blinkThreshold"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        panel.addView(blinkSlider)

        gamePanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(12, 12, 12, 12); visibility = View.GONE
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xEE101D2D.toInt()); cornerRadius = 18f; setStroke(1, 0x8848DFFF.toInt())
            }
        }
        val gameTitle = TextView(this).apply {
            text = "BLINK TARGET"; setTextColor(0xFF64E6FF.toInt()); textSize = 15f; gravity = Gravity.CENTER
        }
        val gameInfo = TextView(this).apply {
            text = "Guide the cursor to the target and blink. Score: 0"
            setTag("game_info"); setTextColor(Color.WHITE); textSize = 12f; gravity = Gravity.CENTER; setPadding(0, 6, 0, 8)
        }
        val target = Button(this).apply {
            text = "◎  TARGET"; setOnClickListener { gameScore++; gameInfo.text = "Nice! Score: $gameScore" }
        }
        gamePanel.addView(gameTitle); gamePanel.addView(gameInfo); gamePanel.addView(target)
        panel.addView(gamePanel)

        val actionsTop = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        actionsTop.addView(makeButton("VOICE", 1f) { requestVoice() })
        actionsTop.addView(makeButton("GLOBAL CURSOR", 1f) {
            startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
            statusText.text = "ENABLE NEURO X SERVICE IN ACCESSIBILITY SETTINGS"
        })
        panel.addView(actionsTop)
        val actionsBottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        backgroundButton = makeButton("BACKGROUND TRACKING", 1f) {
            if (!backgroundEnabled) {
                val intent = Intent(this, CameraTrackingService::class.java)
                ContextCompat.startForegroundService(this, intent)
                backgroundEnabled = true
                backgroundButton.text = "STOP BACKGROUND"
                statusText.text = "BACKGROUND TRACKING STARTED • NOTIFICATION ACTIVE"
            } else {
                stopService(Intent(this, CameraTrackingService::class.java))
                backgroundEnabled = false
                backgroundButton.text = "BACKGROUND TRACKING"
                statusText.text = "BACKGROUND TRACKING STOPPED"
            }
        }
        actionsBottom.addView(backgroundButton)
        panel.addView(actionsBottom)

        val params = FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { setMargins(14, 14, 14, 0) }
        root.addView(panel, params)
        val footer = TextView(this).apply {
            text = "CAMERA-BASED INTERACTION  /  NOT THOUGHT READING"
            setTextColor(0xFF8EA4B9.toInt()); textSize = 10f; gravity = Gravity.CENTER
            setPadding(10, 12, 10, 12); setBackgroundColor(0xCC07111F.toInt())
        }
        root.addView(footer, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)
    }

    private fun makeButton(label: String, weight: Float, action: () -> Unit): Button =
        Button(this).apply {
            text = label; textSize = 10f; isAllCaps = false
            setPadding(4, 2, 4, 2)
            layoutParams = LinearLayout.LayoutParams(0, 48, weight).apply { setMargins(7, 6, 7, 6) }
            minHeight = 48
            maxLines = 2
            setOnClickListener { action() }
        }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysis.setAnalyzer(cameraExecutor) { proxy ->
                val media = proxy.image
                if (media == null) { proxy.close(); return@setAnalyzer }
                detector.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
                    .addOnSuccessListener { faces -> handleFaces(faces) }
                    .addOnFailureListener { runOnUiThread { statusText.text = "FACE TRACKING RETRYING" } }
                    .addOnCompleteListener { proxy.close() }
            }
            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis)
                statusText.text = "LOOK AT THE SCREEN"
            } catch (_: Exception) { statusText.text = "CAMERA COULD NOT START" }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun handleFaces(faces: List<Face>) {
        if (trackingPaused) return
        val face = faces.firstOrNull()
        if (face == null) {
            hasPosition = false
            runOnUiThread { statusText.text = "FACE NOT DETECTED"; cursorView.invalidate() }
            return
        }
        val yaw = face.headEulerAngleY.coerceIn(-22f, 22f)
        val pitch = face.headEulerAngleX.coerceIn(-18f, 18f)
        val gain = sensitivity / 100f
        val rawX = (.5f - yaw / (70f / gain)).coerceIn(.08f, .92f)
        // Invert pitch so looking up moves the pointer upward on screen.
        val rawY = (.5f - pitch / (58f / gain)).coerceIn(.08f, .92f)
        if (!hasPosition) {
            filteredX = rawX; filteredY = rawY; hasPosition = true
        } else {
            val dx = rawX - filteredX; val dy = rawY - filteredY
            if (abs(dx) > .003f) filteredX += dx * .22f
            if (abs(dy) > .003f) filteredY += dy * .22f
        }
        val x = filteredX; val y = filteredY
        NeuroAccessibilityService.updateCursor(x, y)
        val leftClosed = (face.leftEyeOpenProbability ?: 1f) < (blinkThreshold / 100f)
        val rightClosed = (face.rightEyeOpenProbability ?: 1f) < (blinkThreshold / 100f)
        val bothClosed = leftClosed && rightClosed
        val now = System.currentTimeMillis()
        if (now - lastEyeActionAt > 500L) {
            if (leftClosed && !rightClosed && !previousLeftClosed) {
                NeuroAccessibilityService.performScroll(true); lastEyeActionAt = now
            } else if (rightClosed && !leftClosed && !previousRightClosed) {
                NeuroAccessibilityService.performScroll(false); lastEyeActionAt = now
            }
        }
        previousLeftClosed = leftClosed; previousRightClosed = rightClosed
        if (bothClosed && blinkArmed) {
            blinkClosedFrames++
            if (blinkClosedFrames >= 3) blinkArmed = false
        } else if (!bothClosed && !blinkArmed) {
            lastBlinkAt = now
            if (gameMode) {
                runOnUiThread {
                    val info = gamePanel.findViewWithTag<TextView>("game_info")
                    info?.text = "Single blink ignored • double blink to select. Score: $gameScore"
                }
                NeuroAccessibilityService.registerBlink()
            } else {
                // Single blinks are ignored; the service acts only on a deliberate double blink.
                NeuroAccessibilityService.registerBlink()
            }
            blinkArmed = true; blinkClosedFrames = 0
        } else if (!bothClosed) blinkClosedFrames = 0
        runOnUiThread {
            statusText.text = if (now - lastBlinkAt < 700L) "BLINK SELECTED" else "FACE LOCKED • MOVE HEAD"
            cursorView.setPosition(x, y)
        }
    }

    private fun requestVoice() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO); return
        }
        startVoiceListening()
    }

    private fun startVoiceListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            statusText.text = "VOICE RECOGNITION UNAVAILABLE"; return
        }
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).also { recognizer ->
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { statusText.text = "LISTENING • SAY A COMMAND" }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) { statusText.text = "VOICE STOPPED • TAP VOICE TO TRY AGAIN" }
                override fun onResults(results: Bundle?) {
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.lowercase(Locale.ROOT).orEmpty()
                    runVoiceCommand(spoken)
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "NEURO X command")
            }
            recognizer.startListening(intent)
        }
    }

    private fun runVoiceCommand(command: String) {
        when {
            command.contains("pause") || command.contains("रोक") -> { trackingPaused = true; statusText.text = "TRACKING PAUSED" }
            command.contains("resume") || command.contains("start") || command.contains("शुरू") -> { trackingPaused = false; statusText.text = "TRACKING RESUMED" }
            command.contains("game") || command.contains("गेम") -> { gameMode = true; gamePanel.visibility = View.VISIBLE; statusText.text = "GAME MODE" }
            command.contains("track") || command.contains("tracking") -> { gameMode = false; gamePanel.visibility = View.GONE; statusText.text = "TRACKING MODE" }
            command.contains("increase") || command.contains("बढ़ा") -> { sensitivity = (sensitivity + 20).coerceAtMost(200); CameraTrackingService.sensitivity = sensitivity; sensitivityText.text = "SENSITIVITY  $sensitivity"; statusText.text = "SENSITIVITY INCREASED" }
            command.contains("decrease") || command.contains("कम") -> { sensitivity = (sensitivity - 20).coerceAtLeast(50); CameraTrackingService.sensitivity = sensitivity; sensitivityText.text = "SENSITIVITY  $sensitivity"; statusText.text = "SENSITIVITY DECREASED" }
            else -> statusText.text = "NOT RECOGNIZED: $command"
        }
    }

    override fun onDestroy() {
        speechRecognizer?.destroy()
        cameraExecutor.shutdown()
        detector.close()
        super.onDestroy()
    }
}

private class CursorOverlay(context: android.content.Context) : View(context) {
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF53E6FF.toInt(); style = Paint.Style.STROKE; strokeWidth = 4f }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF53E6FF.toInt() }
    private val pulse = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x8853E6FF.toInt(); style = Paint.Style.STROKE; strokeWidth = 2f }
    private var px = .5f; private var py = .55f; private var selectedUntil = 0L
    fun setPosition(x: Float, y: Float) { px += (x - px) * .5f; py += (y - py) * .5f; postInvalidateOnAnimation() }
    fun showSelection() { selectedUntil = System.currentTimeMillis() + 450L; postInvalidateOnAnimation() }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val x = px * width; val y = py * height
        val selected = System.currentTimeMillis() < selectedUntil
        ring.color = if (selected) 0xFFFFC857.toInt() else 0xFF53E6FF.toInt()
        dot.color = ring.color; pulse.color = if (selected) 0x88FFC857.toInt() else 0x8853E6FF.toInt()
        canvas.drawCircle(x, y, 22f, pulse); canvas.drawCircle(x, y, 13f, ring); canvas.drawCircle(x, y, 3.5f, dot)
        if (selected) postInvalidateDelayed(40)
    }
}
