package com.freefall.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class FloatingService : Service() {

    private lateinit var windowManager: WindowManager
    private var bubbleView: View? = null
    private var riskView: View? = null
    private var statusText: TextView? = null
    private var speechRecognizer: SpeechRecognizer? = null

    private val brain = FreefallBrain()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var activeTaskJob: Job? = null
    private var isListening = false
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startOverlayForeground()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        showBubble()
        setupSpeechRecognizer()
    }

    private fun startOverlayForeground() {
        val channelId = "freefall_overlay_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(channelId, "Freefall Bubble", NotificationManager.IMPORTANCE_LOW)
        )

        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Freefall bubble ready")
            .setContentText("Tap mic to speak a Hinglish or English command.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun showBubble() {
        val view = LayoutInflater.from(this).inflate(R.layout.view_floating_bubble, null)
        statusText = view.findViewById(R.id.tvBubbleStatus)
        val btnMic = view.findViewById<ImageButton>(R.id.btnBubbleMic)
        val btnStop = view.findViewById<ImageButton>(R.id.btnBubbleStop)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 260
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - touchX).toInt()
                    params.y = initialY + (event.rawY - touchY).toInt()
                    windowManager.updateViewLayout(view, params)
                    true
                }
                else -> false
            }
        }

        btnMic.setOnClickListener {
            if (isListening) {
                stopListening()
            } else {
                startListening()
            }
        }

        btnStop.setOnClickListener {
            stopAll("Stopped")
        }

        bubbleView = view
        windowManager.addView(view, params)
    }

    private fun setupSpeechRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            updateStatus("No Speech App")
            return
        }
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    updateStatus("Listening...")
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    isListening = false
                }

                override fun onError(error: Int) {
                    isListening = false
                    updateStatus("Tap mic again")
                }

                override fun onResults(results: Bundle?) {
                    isListening = false
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (spoken.isNotBlank()) {
                        handleVoiceCommand(spoken)
                    } else {
                        updateStatus("Ready")
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (partial.isNotBlank()) {
                        updateStatus(partial)
                        if (partial.equals("stop", true) || partial.equals("ruko", true)) {
                            stopAll("Stopped")
                        }
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
    }

    private fun startListening() {
        val settings = AppConfig.load(this)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, settings.voiceLanguage)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        isListening = true
        updateStatus("Listening...")
        try {
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            isListening = false
            updateStatus("Mic error")
        }
    }

    private fun stopListening() {
        isListening = false
        try {
            speechRecognizer?.stopListening()
        } catch (_: Exception) {}
        updateStatus("Ready")
    }

    private fun handleVoiceCommand(command: String) {
        if (command.equals("stop", true) || command.equals("ruko", true) || command.equals("cancel", true)) {
            stopAll("Stopped")
            return
        }

        // Instant command check (zero API latency)
        val instant = brain.matchInstantCommand(command)
        if (instant != null) {
            val acc = FreefallAccessibilityService.instance
            if (acc == null) {
                updateStatus("Enable Accessibility")
                return
            }
            val settings = AppConfig.load(this)
            if (settings.dryRun) {
                updateStatus("Dry: ${instant.first().type}")
            } else {
                instant.forEach { acc.execute(it) }
                updateStatus("Done: ${instant.first().type}")
            }
            return
        }

        activeTaskJob?.cancel()
        activeTaskJob = serviceScope.launch {
            runAgentLoop(command)
        }
    }

    private suspend fun runAgentLoop(userTask: String) {
        val acc = FreefallAccessibilityService.instance
        if (acc == null) {
            updateStatus("Enable Accessibility")
            return
        }

        val settings = AppConfig.load(this)
        if (settings.activeApiKey().isBlank()) {
            updateStatus("Add API key in app")
            return
        }

        val history = mutableListOf<String>()
        val maxSteps = 8

        for (step in 1..maxSteps) {
            updateStatus("Thinking ($step/$maxSteps)...")
            val (uiSummary, _) = withContext(Dispatchers.Main) {
                acc.captureUiSnapshot()
            }
            val screenshot = ScreenCaptureService.instance?.getLatestScreenshotBase64()

            val reply = brain.planNextStep(settings, userTask, uiSummary, history, screenshot)
            if (reply.error != null) {
                updateStatus(reply.error.take(36))
                return
            }

            if (reply.say.isNotBlank()) {
                updateStatus(reply.say)
            }

            if (reply.done || reply.actions.isEmpty()) {
                updateStatus(if (reply.say.isNotBlank()) reply.say else "Done")
                return
            }

            for (action in reply.actions) {
                if (action.type == "wait") {
                    delay((action.waitMs ?: 700L).coerceIn(200L, 4000L))
                    continue
                }

                val nodeLabel = acc.getNodeLabel(action.nodeIndex)
                val risk = brain.fastRiskCheck(settings, userTask, action, nodeLabel)
                if (risk.isRisky) {
                    updateStatus("Paused: confirm")
                    val allowed = awaitRiskConfirmation(risk.reason)
                    if (!allowed) {
                        updateStatus("Cancelled")
                        return
                    }
                }

                if (settings.dryRun) {
                    history.add("DRY-RUN ${action.type} ${nodeLabel ?: action.targetLabel ?: ""}")
                    updateStatus("Dry: ${action.type}")
                } else {
                    val ok = withContext(Dispatchers.Main) { acc.execute(action) }
                    history.add("${if (ok) "OK" else "FAIL"} ${action.type} ${nodeLabel ?: action.targetLabel ?: ""}")
                    if (!ok) {
                        updateStatus("Action failed")
                    }
                }
                delay(650L)
            }
        }
        updateStatus("Max steps reached")
    }

    private suspend fun awaitRiskConfirmation(reason: String): Boolean {
        val decision = CompletableDeferred<Boolean>()
        withContext(Dispatchers.Main) {
            removeRiskDialog()
            val dialog = LayoutInflater.from(this@FloatingService)
                .inflate(R.layout.view_risk_dialog, null)
            dialog.findViewById<TextView>(R.id.tvRiskReason).text = reason
            dialog.findViewById<Button>(R.id.btnRiskCancel).setOnClickListener {
                removeRiskDialog()
                decision.complete(false)
            }
            dialog.findViewById<Button>(R.id.btnRiskAllow).setOnClickListener {
                removeRiskDialog()
                decision.complete(true)
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
            }
            riskView = dialog
            windowManager.addView(dialog, params)
        }
        return decision.await()
    }

    private fun removeRiskDialog() {
        riskView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {}
        }
        riskView = null
    }

    private fun stopAll(message: String) {
        activeTaskJob?.cancel()
        activeTaskJob = null
        stopListening()
        removeRiskDialog()
        updateStatus(message)
    }

    private fun updateStatus(text: String) {
        mainHandler.post {
            statusText?.text = text
        }
    }

    override fun onDestroy() {
        stopAll("Stopped")
        speechRecognizer?.destroy()
        speechRecognizer = null
        bubbleView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {}
        }
        bubbleView = null
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 1001
    }
}
