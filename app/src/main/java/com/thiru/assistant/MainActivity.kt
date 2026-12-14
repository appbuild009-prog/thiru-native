package com.thiru.assistant

import android.Manifest
import android.animation.ValueAnimator
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.cos
import kotlin.math.sin

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private var isTtsReady = false
    private var isListening = false
    private var isWakeListeningMode = false
    private var isSpeakingNow = false
    private var hasSpokenWelcome = false
    private var preferredLanguageTag: String = "kn-IN"

    private var tvStatus: TextView? = null
    private var btnMenu: ImageButton? = null
    private var ivAvatar: ImageView? = null
    private var mouthOverlayView: MouthGlowOverlayView? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lipSyncHandler = Handler(Looper.getMainLooper())
    private var lipMouthOpen = false
    private var lipStepCounter = 0
    private var savedNotificationVolume: Int = -1
    private var savedSystemVolume: Int = -1
    private var isBeepMuted = false

    private val autoWakeRestartRunnable = Runnable {
        if (!isFinishing && !isDestroyed && !isListening && !isSpeakingNow) {
            startWakeWordListeningSafely()
        }
    }

    private val lipSyncRunnable = object : Runnable {
        override fun run() {
            if (!isSpeakingNow || isFinishing || isDestroyed) {
                ivAvatar?.setImageResource(R.drawable.thiru_avatar)
                ivAvatar?.alpha = 1.0f
                lipMouthOpen = false
                lipStepCounter = 0
                return
            }
            lipStepCounter++
            lipMouthOpen = !lipMouthOpen
            ivAvatar?.setImageResource(
                if (lipMouthOpen) R.drawable.thiru_avatar_talk else R.drawable.thiru_avatar
            )
            ivAvatar?.animate()
                ?.alpha(if (lipMouthOpen) 0.985f else 1.0f)
                ?.setDuration(140)
                ?.start()
            val delayMs = when {
                lipStepCounter % 3 == 0 -> 470L
                lipMouthOpen -> 410L
                else -> 390L
            }
            lipSyncHandler.postDelayed(this, delayMs)
        }
    }

    private val conversationHistory = mutableListOf<String>()

    private data class ParsedTime(
        val hour24: Int,
        val minute: Int,
        val isTomorrow: Boolean
    )

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isFinishing || isDestroyed) return@registerForActivityResult
        if (isGranted) {
            scheduleAutoWakeListening(400L)
        } else {
            val msg = if (preferredLanguageTag == "en-IN") {
                "Please allow microphone permission in settings."
            } else {
                "ಧ್ವನಿ ಕೇಳಿಸಿಕೊಳ್ಳಲು ಸೆಟ್ಟಿಂಗ್ಸ್‌ನಲ್ಲಿ ಮೈಕ್ರೊಫೋನ್ ಅನುಮತಿ ನೀಡಿ."
            }
            updateState(
                status = if (preferredLanguageTag == "en-IN") "Mic permission needed" else "ಮೈಕ್ರೊಫೋನ್ ಅನುಮತಿ ಬೇಕು",
                result = msg,
                speakText = msg
            )
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableFullImmersiveBlackScreen()
        setContentView(R.layout.activity_main)

        preferredLanguageTag = loadPreferredLanguage()

        tvStatus = findViewById(R.id.tvStatus)
        btnMenu = findViewById(R.id.btnMenu)
        ivAvatar = findViewById(R.id.ivAvatar)

        tvStatus?.text = "This is Thiru. How can I help you?"

        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        setupAvatarAndBluetoothUi()
        setupTopMenu()
        createReminderNotificationChannel(this)
        requestNotificationPermissionIfNeeded()
        initTextToSpeechSafely()
        setupSpeechRecognizerSafely()

        handleIncomingAlertIntent(intent, speakImmediately = false)

        ivAvatar?.setOnClickListener {
            if (isListening && !isWakeListeningMode) {
                stopListeningSafely(resetStatus = true, scheduleWakeAfter = true)
            } else {
                checkPermissionAndListen(wakeMode = false)
            }
        }
    }

    private fun enableFullImmersiveBlackScreen() {
        try {
            supportActionBar?.hide()
            window.statusBarColor = Color.BLACK
            window.navigationBarColor = Color.BLACK
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window.attributes.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } catch (_: Exception) {
        }
    }

    private fun createTwoDotsBitmap(): Bitmap {
        val size = 72
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        canvas.drawCircle(size * 0.5f, size * 0.36f, 5.2f, paint)
        canvas.drawCircle(size * 0.5f, size * 0.64f, 5.2f, paint)
        return bmp
    }

    private fun setupAvatarAndBluetoothUi() {
        try {
            ivAvatar?.setImageResource(R.drawable.thiru_avatar)
            btnMenu?.setImageBitmap(createTwoDotsBitmap())

            val rootGroup = findViewById<ViewGroup>(R.id.rootLayout)
            if (rootGroup != null && mouthOverlayView == null) {
                val overlay = MouthGlowOverlayView(this).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    isClickable = false
                    isFocusable = false
                }
                val avatarIndex = rootGroup.indexOfChild(ivAvatar)
                if (avatarIndex >= 0) {
                    rootGroup.addView(overlay, avatarIndex + 1)
                } else {
                    rootGroup.addView(overlay, 0)
                }
                mouthOverlayView = overlay
                overlay.startAmbientDots()
            }
        } catch (_: Exception) {
        }

        refreshBluetoothIndicator()
    }

    private fun muteRecognizerBeepSafely() {
        try {
            if (isBeepMuted) return
            val am = audioManager ?: return
            savedNotificationVolume = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
            savedSystemVolume = am.getStreamVolume(AudioManager.STREAM_SYSTEM)
            am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, 0)
            am.setStreamVolume(AudioManager.STREAM_SYSTEM, 0, 0)
            isBeepMuted = true
        } catch (_: Exception) {
        }
    }

    private fun restoreRecognizerBeepSafely() {
        try {
            if (!isBeepMuted) return
            val am = audioManager ?: return
            if (savedNotificationVolume >= 0) {
                am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, savedNotificationVolume, 0)
            }
            if (savedSystemVolume >= 0) {
                am.setStreamVolume(AudioManager.STREAM_SYSTEM, savedSystemVolume, 0)
            }
            isBeepMuted = false
        } catch (_: Exception) {
        }
    }

    private fun refreshBluetoothIndicator() {
        try {
            val isBtOn = audioManager?.isBluetoothA2dpOn == true ||
                audioManager?.isBluetoothScoOn == true
            if (isBtOn && !isListening && !isSpeakingNow) {
                tvStatus?.text = if (preferredLanguageTag == "en-IN") "Bluetooth Active" else "Bluetooth ಸಕ್ರಿಯ"
            }
        } catch (_: Exception) {
        }
    }
        private fun scheduleAutoWakeListening(delayMs: Long = 800L) {
        mainHandler.removeCallbacks(autoWakeRestartRunnable)
        if (isFinishing || isDestroyed || isSpeakingNow) return
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) return
        mainHandler.postDelayed(autoWakeRestartRunnable, delayMs)
    }

    private fun cancelAutoWakeListening() {
        mainHandler.removeCallbacks(autoWakeRestartRunnable)
    }

    private fun setupTopMenu() {
        btnMenu?.setOnClickListener { view ->
            try {
                val popup = PopupMenu(this, view)
                val isEn = preferredLanguageTag == "en-IN"
                popup.menu.add(0, 1, 0, if (isEn) "Speak / Listen" else "ಮಾತನಾಡಿ / ಕೇಳಿಸಿಕೊಳ್ಳಿ")
                popup.menu.add(0, 2, 1, if (isEn) "Language: English (ಕನ್ನಡ)" else "Language: ಕನ್ನಡ (English)")
                popup.menu.add(0, 3, 2, if (isEn) "Permissions & Settings" else "Permissions & App Settings")
                popup.menu.add(0, 4, 3, if (isEn) "Greeting Voice" else "ಸ್ವಾಗತ ಧ್ವನಿ")
                popup.menu.add(0, 5, 4, if (isEn) "List Reminders" else "ರಿಮೈಂಡರ್ ಲಿಸ್ಟ್ ಕೇಳು")
                popup.menu.add(0, 6, 5, if (isEn) "Delete All Reminders" else "ಎಲ್ಲಾ ರಿಮೈಂಡರ್ ಡಿಲೀಟ್")
                popup.setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        1 -> {
                            checkPermissionAndListen(wakeMode = false)
                            true
                        }
                        2 -> {
                            preferredLanguageTag = if (preferredLanguageTag == "kn-IN") "en-IN" else "kn-IN"
                            savePreferredLanguage(preferredLanguageTag)
                            val msg = if (preferredLanguageTag == "kn-IN") {
                                "ಭಾಷೆ ಕನ್ನಡಕ್ಕೆ ಬದಲಾಯಿಸಲಾಗಿದೆ."
                            } else {
                                "Language switched to English."
                            }
                            updateState(
                                status = if (preferredLanguageTag == "kn-IN") "ಸಿದ್ಧವಾಗಿದೆ" else "Ready",
                                result = msg,
                                speakText = msg
                            )
                            true
                        }
                        3 -> {
                            try {
                                val settingsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.fromParts("package", packageName, null)
                                }
                                startActivity(settingsIntent)
                            } catch (_: Exception) {
                            }
                            true
                        }
                        4 -> {
                            val greeting = "This is Thiru. How can I help you?"
                            updateState(
                                status = greeting,
                                result = greeting,
                                speakText = greeting
                            )
                            true
                        }
                        5 -> {
                            val notes = loadOwnMemoryNotes()
                            val spoken = if (notes.isEmpty()) {
                                if (preferredLanguageTag == "en-IN") "No reminders saved yet." else "ಈಗ ಯಾವುದೇ ರಿಮೈಂಡರ್ ಸೇವ್ ಆಗಿಲ್ಲ."
                            } else {
                                if (preferredLanguageTag == "en-IN") {
                                    "Your reminders: " + notes.mapIndexed { i, n -> "${i + 1}. $n" }.joinToString(", ")
                                } else {
                                    "ನಿಮ್ಮ ರಿಮೈಂಡರ್‌ಗಳು: " + notes.mapIndexed { i, n -> "${i + 1}. $n" }.joinToString(", ")
                                }
                            }
                            updateState(
                                status = if (preferredLanguageTag == "en-IN") "Reminders (${notes.size})" else "ರಿಮೈಂಡರ್ (${notes.size})",
                                result = spoken,
                                speakText = spoken
                            )
                            true
                        }
                        6 -> {
                            clearAllMemoryNotes()
                            val clearedMsg = if (preferredLanguageTag == "en-IN") {
                                "All reminders deleted."
                            } else {
                                "ಎಲ್ಲಾ ರಿಮೈಂಡರ್‌ಗಳನ್ನು ಡಿಲೀಟ್ ಮಾಡಲಾಗಿದೆ."
                            }
                            updateState(
                                status = if (preferredLanguageTag == "en-IN") "Cleared" else "ಕ್ಲಿಯರ್ ಆಗಿದೆ",
                                result = clearedMsg,
                                speakText = clearedMsg
                            )
                            true
                        }
                        else -> false
                    }
                }
                popup.show()
            } catch (_: Exception) {
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingAlertIntent(intent, speakImmediately = isTtsReady)
    }

    private fun handleIncomingAlertIntent(targetIntent: Intent?, speakImmediately: Boolean) {
        refreshBluetoothIndicator()
        val triggeredAlert = targetIntent?.getStringExtra(EXTRA_ALERT_MESSAGE)
        if (!triggeredAlert.isNullOrBlank()) {
            val spoken = targetIntent?.getStringExtra(EXTRA_SPOKEN_MESSAGE)
                ?.takeIf { it.isNotBlank() }
                ?: "Reminder: $triggeredAlert"
            updateState(
                status = if (preferredLanguageTag == "en-IN") "Reminder Alert" else "ರಿಮೈಂಡರ್ ಅಲರ್ಟ್",
                result = triggeredAlert,
                speakText = if (speakImmediately) spoken else null
            )
            if (!speakImmediately) {
                setSpeakingAnimationState(active = true, isReminderAlert = true)
            }
        } else if (!hasSpokenWelcome) {
            updateState(
                status = "This is Thiru. How can I help you?",
                result = "",
                speakText = null
            )
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun initTextToSpeechSafely() {
        try {
            textToSpeech = TextToSpeech(this, this)
        } catch (_: Exception) {
            isTtsReady = false
            textToSpeech = null
        }
    }

    override fun onInit(status: Int) {
        if (isFinishing || isDestroyed) return

        if (status == TextToSpeech.SUCCESS) {
            try {
                textToSpeech?.language = Locale("kn", "IN")
                textToSpeech?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                cancelAutoWakeListening()
                                setSpeakingAnimationState(active = true, isReminderAlert = false)
                            }
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                setSpeakingAnimationState(active = false, isReminderAlert = false)
                                releaseAudioFocusSafely()
                                if (utteranceId == "thiru_wake_reply") {
                                    startCommandListeningSafely()
                                } else {
                                    if (!isListening) {
                                        tvStatus?.text = "This is Thiru. How can I help you?"
                                    }
                                    scheduleAutoWakeListening(600L)
                                }
                            }
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                setSpeakingAnimationState(active = false, isReminderAlert = false)
                                releaseAudioFocusSafely()
                                scheduleAutoWakeListening(750L)
                            }
                        }
                    }
                })
                isTtsReady = true

                val triggeredAlert = intent?.getStringExtra(EXTRA_ALERT_MESSAGE)
                if (!triggeredAlert.isNullOrBlank() && !hasSpokenWelcome) {
                    hasSpokenWelcome = true
                    val spoken = intent?.getStringExtra(EXTRA_SPOKEN_MESSAGE)
                        ?.takeIf { it.isNotBlank() }
                        ?: "Reminder: $triggeredAlert"
                    speakSafely(spoken)
                } else if (!hasSpokenWelcome) {
                    hasSpokenWelcome = true
                    val greeting = "This is Thiru. How can I help you?"
                    speakSafely(greeting)
                } else {
                    scheduleAutoWakeListening(600L)
                }
            } catch (_: Exception) {
                isTtsReady = false
                scheduleAutoWakeListening(750L)
            }
        } else {
            isTtsReady = false
            scheduleAutoWakeListening(750L)
        }
    }
        private fun checkPermissionAndListen(wakeMode: Boolean) {
        try {
            val permissionStatus = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            )
            if (permissionStatus == PackageManager.PERMISSION_GRANTED) {
                if (wakeMode) startWakeWordListeningSafely() else startCommandListeningSafely()
            } else {
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        } catch (_: Exception) {
            scheduleAutoWakeListening(900L)
        }
    }

    private fun isWakePhraseDetected(textLower: String): Boolean {
        val compact = textLower.replace(Regex("""[.,!?\-]+"""), " ").replace(Regex("""\s+"""), " ").trim()
        val wakeTokens = listOf(
            "hey thiru", "hi thiru", "hello thiru", "ok thiru", "okay thiru",
            "hey tiru", "hi tiru", "hey zero", "hey ziru", "thiru", "tiru", "ziru",
            "ಹೇ ತಿರು", "ಹಾಯ್ ತಿರು", "ಹಲೋ ತಿರು", "ತಿರು"
        )
        return wakeTokens.any { token ->
            compact == token || compact.startsWith("$token ") || compact.endsWith(" $token") || compact.contains(" $token ")
        }
    }

    private fun onWakePhraseTriggered() {
        isWakeListeningMode = false
        isListening = false
        try {
            speechRecognizer?.cancel()
        } catch (_: Exception) {
        }
        mouthOverlayView?.setListeningMode(false)
        val alertReply = "This is Thiru. How can I help you?"
        tvStatus?.text = alertReply
        speakSafely(alertReply, utteranceId = "thiru_wake_reply")
    }

    private fun setupSpeechRecognizerSafely() {
        try {
            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                tvStatus?.text = if (preferredLanguageTag == "en-IN") "Unavailable" else "ಲಭ್ಯವಿಲ್ಲ"
                return
            }

            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
            }

            speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (isFinishing || isDestroyed) return
                    isListening = true
                    if (!isWakeListeningMode) {
                        tvStatus?.text = if (preferredLanguageTag == "en-IN") "Listening..." else "ಕೇಳುತ್ತಿದೆ..."
                    }
                }

                override fun onBeginningOfSpeech() {
                    if (isFinishing || isDestroyed) return
                    if (!isWakeListeningMode) {
                        tvStatus?.text = if (preferredLanguageTag == "en-IN") "Speak now..." else "ಮಾತನಾಡಿ..."
                    }
                }

                override fun onRmsChanged(rmsdB: Float) {
                    if (isFinishing || isDestroyed) return
                    val level = ((rmsdB + 2f) / 10f).coerceIn(0.15f, 1.0f)
                    mouthOverlayView?.setVoiceEnergy(level)
                }

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    if (isFinishing || isDestroyed) return
                    isListening = false
                    mouthOverlayView?.setVoiceEnergy(0.25f)
                    if (!isWakeListeningMode) {
                        tvStatus?.text = if (preferredLanguageTag == "en-IN") "Thinking..." else "ಯೋಚಿಸುತ್ತಿದೆ..."
                    }
                }

                override fun onError(error: Int) {
                    if (isFinishing || isDestroyed) return
                    val wasWakeMode = isWakeListeningMode
                    isListening = false
                    isWakeListeningMode = false
                    mouthOverlayView?.setListeningMode(false)

                    if (wasWakeMode) {
                        val retryDelay = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1200L else 550L
                        scheduleAutoWakeListening(retryDelay)
                        return
                    }

                    val errorMsg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> if (preferredLanguageTag == "en-IN") "Didn't catch that, try again." else "ಮಾತು ಸ್ಪಷ್ಟವಾಗಿ ಕೇಳಿಸಲಿಲ್ಲ, ಮತ್ತೆ ಪ್ರಯತ್ನಿಸಿ."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> if (preferredLanguageTag == "en-IN") "No speech heard." else "ಯಾವುದೇ ಮಾತು ಕೇಳಿಸಲಿಲ್ಲ."
                        SpeechRecognizer.ERROR_NETWORK,
                        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> if (preferredLanguageTag == "en-IN") "Network issue." else "ನೆಟ್‌ವರ್ಕ್ ಸಮಸ್ಯೆ ಇದೆ."
                        SpeechRecognizer.ERROR_AUDIO -> if (preferredLanguageTag == "en-IN") "Audio issue." else "ಆಡಿಯೋ ಸಮಸ್ಯೆ ಇದೆ."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> if (preferredLanguageTag == "en-IN") "Please wait a moment." else "ಸ್ವಲ್ಪ ತಡೆದು ಪ್ರಯತ್ನಿಸಿ."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> if (preferredLanguageTag == "en-IN") "Allow mic permission." else "ಮೈಕ್ರೊಫೋನ್ ಅನುಮತಿ ನೀಡಿ."
                        else -> if (preferredLanguageTag == "en-IN") "Try again." else "ಮತ್ತೆ ಪ್ರಯತ್ನಿಸಿ."
                    }
                    tvStatus?.text = errorMsg
                    scheduleAutoWakeListening(850L)
                }

                override fun onResults(results: Bundle?) {
                    if (isFinishing || isDestroyed) return
                    val wasWakeMode = isWakeListeningMode
                    isListening = false
                    isWakeListeningMode = false
                    mouthOverlayView?.setListeningMode(false)

                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val userText = matches?.firstOrNull()?.trim().orEmpty()

                    if (wasWakeMode) {
                        if (userText.isNotEmpty() && isWakePhraseDetected(userText.lowercase(Locale.ROOT))) {
                            onWakePhraseTriggered()
                        } else {
                            scheduleAutoWakeListening(550L)
                        }
                        return
                    }

                    if (userText.isEmpty()) {
                        tvStatus?.text = "This is Thiru. How can I help you?"
                        scheduleAutoWakeListening(700L)
                        return
                    }

                    tvStatus?.text = if (preferredLanguageTag == "en-IN") "Thinking..." else "ಯೋಚಿಸುತ್ತಿದೆ..."
                    processUserQueryWithAiBrain(userText)
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (isFinishing || isDestroyed) return
                    if (isWakeListeningMode) {
                        val partial = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        if (partial.isNotEmpty() && isWakePhraseDetected(partial.lowercase(Locale.ROOT))) {
                            onWakePhraseTriggered()
                        }
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        } catch (_: Exception) {
            tvStatus?.text = if (preferredLanguageTag == "en-IN") "Unavailable" else "ಲಭ್ಯವಿಲ್ಲ"
        }
    }

    private fun startWakeWordListeningSafely() {
        if (isFinishing || isDestroyed || isSpeakingNow || isListening) return
        try {
            muteRecognizerBeepSafely()
            if (speechRecognizer == null) {
                setupSpeechRecognizerSafely()
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            }
            isWakeListeningMode = true
            isListening = true
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            isWakeListeningMode = false
            isListening = false
            scheduleAutoWakeListening(900L)
        }
    }

    private fun startCommandListeningSafely() {
        try {
            cancelAutoWakeListening()
            stopSpeakingSafely()
            muteRecognizerBeepSafely()
            refreshBluetoothIndicator()

            if (speechRecognizer == null) {
                setupSpeechRecognizerSafely()
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, preferredLanguageTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            }

            isWakeListeningMode = false
            isListening = true
            tvStatus?.text = if (preferredLanguageTag == "en-IN") "Listening..." else "ಕೇಳುತ್ತಿದೆ..."
            mouthOverlayView?.setListeningMode(true)
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            isListening = false
            isWakeListeningMode = false
            setSpeakingAnimationState(active = false, isReminderAlert = false)
            scheduleAutoWakeListening(850L)
        }
    }

    private fun stopListeningSafely(resetStatus: Boolean, scheduleWakeAfter: Boolean) {
        try {
            if (isListening) {
                speechRecognizer?.stopListening()
            } else {
                speechRecognizer?.cancel()
            }
        } catch (_: Exception) {
        } finally {
            isListening = false
            isWakeListeningMode = false
            mouthOverlayView?.setListeningMode(false)
            if (!isFinishing && !isDestroyed) {
                if (resetStatus) {
                    tvStatus?.text = "This is Thiru. How can I help you?"
                }
                if (scheduleWakeAfter) {
                    scheduleAutoWakeListening(750L)
                }
            }
        }
    }
        private fun requestAudioFocusSafely() {
        try {
            val manager = audioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(true)
                    .build()
                audioFocusRequest = req
                manager.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                manager.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseAudioFocusSafely() {
        try {
            val manager = audioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { manager.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                manager.abandonAudioFocus(null)
            }
        } catch (_: Exception) {
        }
    }

    private fun processUserQueryWithAiBrain(userText: String) {
        val normalizedLower = userText.lowercase(Locale.ROOT).trim()
        val isWakeOnly = normalizedLower in setOf(
            "hey thiru", "hey hi thiru", "hi hey thiru", "hi thiru",
            "hello thiru", "thiru", "ಹೇ ತಿರು", "ಹೇ ಹಾಯ್ ತಿರು", "ತಿರು"
        )
        if (isWakeOnly) {
            val greeting = "This is Thiru. How can I help you?"
            deliverReply(userText, greeting)
            return
        }

        val instantReply = checkInstantLocalCommands(userText)
        if (instantReply != null) {
            deliverReply(userText, instantReply)
            return
        }

        val ownBrainReply = processOwnThiruBrain(userText)
        deliverReply(userText, ownBrainReply)
    }

    private fun checkInstantLocalCommands(rawInput: String): String? {
        val text = rawInput.lowercase(Locale.ROOT)
        return when {
            containsAny(text, listOf("ಸಮಯ", "ಟೈಮ್", "time", "ಎಷ್ಟು ಗಂಟೆ")) -> {
                val currentTime = SimpleDateFormat("hh:mm a", Locale("kn", "IN")).format(Date())
                "ಈಗಿನ ಸಮಯ $currentTime."
            }
            containsAny(text, listOf("ದಿನಾಂಕ", "ತಾರೀಕು", "date", "ಇವತ್ತು ಯಾವ ದಿನ", "ಯಾವ ವಾರ")) -> {
                val currentDate = SimpleDateFormat("dd MMMM yyyy, EEEE", Locale("kn", "IN")).format(Date())
                "ಇವತ್ತಿನ ದಿನಾಂಕ $currentDate."
            }
            else -> trySolveMath(text)
        }
    }

    private fun trySolveMath(text: String): String? {
        val normalized = text
            .replace("plus", "+")
            .replace("ಕೂಡು", "+")
            .replace("minus", "-")
            .replace("ಕಳೆ", "-")
            .replace("into", "*")
            .replace("times", "*")
            .replace("ಗುಣಿಸು", "*")
            .replace("divided by", "/")
            .replace("ಭಾಗಿಸು", "/")

        val match = Regex("""(\d+(?:\.\d+)?)\s*([+\-*/])\s*(\d+(?:\.\d+)?)""").find(normalized)
            ?: return null

        val a = match.groupValues[1].toDoubleOrNull() ?: return null
        val op = match.groupValues[2]
        val b = match.groupValues[3].toDoubleOrNull() ?: return null

        val ans = when (op) {
            "+" -> a + b
            "-" -> a - b
            "*" -> a * b
            "/" -> if (b == 0.0) return "ಸೊನ್ನೆಯಿಂದ ಭಾಗಿಸಲು ಸಾಧ್ಯವಿಲ್ಲ." else a / b
            else -> return null
        }
        val formatted = if (ans % 1.0 == 0.0) ans.toLong().toString() else String.format(Locale.US, "%.2f", ans)
        return "ಉತ್ತರ $formatted."
    }

    private fun processOwnThiruBrain(rawInput: String): String {
        val text = rawInput.lowercase(Locale.ROOT).trim()

        val wantsDelete = containsAny(text, listOf("delete", "remove", "clear", "ಅಳಿಸು", "ಡಿಲೀಟ್", "ತೆಗೆದುಹಾಕು", "ಕ್ಲಿಯರ್"))
        val mentionsMemory = containsAny(text, listOf("reminder", "reminders", "note", "notes", "memory", "ರಿಮೈಂಡರ್", "ನೆನಪು", "ಟಿಪ್ಪಣಿ", "ಎಲ್ಲಾ", "all", "last"))
        if (wantsDelete && mentionsMemory) {
            return if (containsAny(text, listOf("all", "ಎಲ್ಲಾ", "ಪೂರ್ತಿ"))) {
                clearAllMemoryNotes()
                "ಸರಿ, ಹಳೆಯ ಎಲ್ಲಾ ರಿಮೈಂಡರ್ ಮತ್ತು ಟಿಪ್ಪಣಿಗಳನ್ನು ಡಿಲೀಟ್ ಮಾಡಿದ್ದೇನೆ."
            } else {
                val removed = deleteLastMemoryNote()
                if (removed == null) {
                    "ಡಿಲೀಟ್ ಮಾಡಲು ಯಾವುದೇ ರಿಮೈಂಡರ್ ಇಲ್ಲ."
                } else {
                    "ಸರಿ, ಈ ರಿಮೈಂಡರ್ ಡಿಲೀಟ್ ಮಾಡಿದ್ದೇನೆ: $removed."
                }
            }
        }

        val taughtReply = tryTeachNewKnowledge(rawInput)
        if (taughtReply != null) return taughtReply

        if (isRecallQuestion(text)) {
            val notes = loadOwnMemoryNotes()
            return if (notes.isEmpty()) {
                "ಈಗ ಯಾವುದೇ ರಿಮೈಂಡರ್ ಸೇವ್ ಆಗಿಲ್ಲ. ಉದಾಹರಣೆಗೆ 'ಸಂಜೆ 7 ಗಂಟೆಗೆ ಫ್ರೆಂಡ್ ಬರ್ತ್‌ಡೇ ಇದೆ ನೆನಪಿಸು' ಎಂದು ಹೇಳಿ."
            } else {
                val numbered = notes.mapIndexed { idx, item -> "${idx + 1}. $item" }.joinToString(" | ")
                "ನಿಮ್ಮ ಮೆಮೊರಿಯಲ್ಲಿರುವ ರಿಮೈಂಡರ್‌ಗಳು: $numbered."
            }
        }

        val wantsSaveReminder = containsAny(
            text,
            listOf(
                "remind me", "you should remind", "should remind", "remind",
                "ನೆನಪಿಸು", "ನೆನಪು ಮಾಡು", "ರಿಮೈಂಡ್ ಮಾಡು", "ರಿಮೈಂಡರ್ ಇಡು", "ನೆನಪಿಟ್ಟುಕೋ", "remember that"
            )
        )
        if (wantsSaveReminder) {
            val rawItems = splitMultipleReminderItems(rawInput)
            val fallbackTime = extractReminderTime(text)
            val cleanedItems = rawItems
                .map { cleanReminderPhrase(it) }
                .filter { it.isNotEmpty() }

            if (cleanedItems.isNotEmpty()) {
                val scheduledLabels = mutableListOf<String>()
                cleanedItems.forEachIndexed { idx, cleanedNote ->
                    saveOwnMemoryNote(cleanedNote)
                    val itemLower = rawItems.getOrElse(idx) { rawInput }.lowercase(Locale.ROOT)
                    val timeForItem = extractReminderTime(itemLower) ?: fallbackTime
                    val label = if (timeForItem != null) {
                        scheduleSingleReminderAlarm(
                            parsedTime = timeForItem,
                            reminderMessage = cleanedNote,
                            orderIndex = idx,
                            totalCount = cleanedItems.size
                        )
                    } else {
                        null
                    }
                    if (label != null) {
                        scheduledLabels.add("${idx + 1}. $cleanedNote ($label)")
                    }
                }

                return if (scheduledLabels.isNotEmpty()) {
                    "ಸರಿ, ${scheduledLabels.size} ರಿಮೈಂಡರ್ ಅಲರ್ಟ್ ಸೆಟ್ ಮಾಡಿದ್ದೇನೆ: ${scheduledLabels.joinToString(" | ")}."
                } else {
                    val listed = cleanedItems.mapIndexed { idx, item -> "${idx + 1}. $item" }.joinToString(" | ")
                    "ಸರಿ, ಹೊಸ ರಿಮೈಂಡರ್ ಸೇವ್ ಮಾಡಿದ್ದೇನೆ: $listed."
                }
            }
        }

        val customLearnedAnswer = findLearnedAnswer(text)
        if (customLearnedAnswer != null) return customLearnedAnswer

        val matchedNote = findRelevantSavedNote(text)
        if (matchedNote != null) {
            return "ನಿಮ್ಮ ರಿಮೈಂಡರ್ ಪ್ರಕಾರ: $matchedNote."
        }

        val builtInKnowledge = checkBuiltInKnowledge(text)
        if (builtInKnowledge != null) return builtInKnowledge

        return "\"$rawInput\" ಎಂದು ಹೇಳಿದಿರಿ. ಇದನ್ನು ರಿಮೈಂಡರ್ ಆಗಿ ಉಳಿಸಲು ಕೊನೆಯಲ್ಲಿ 'ನೆನಪಿಸು' ಅಥವಾ 'remind me' ಎಂದು ಸೇರಿಸಿ ಹೇಳಿ."
    }
        private fun splitMultipleReminderItems(rawInput: String): List<String> {
        val splitRegex = Regex(
            """(?i)\s*(?:,\s*|\s+(?:and\s+(?:i\s+should|you\s+should|to)?|ಮತ್ತು|ಆಮೇಲೆ|ಜೊತೆಗೆ)\s+)"""
        )
        val parts = rawInput.split(splitRegex)
            .map { it.trim() }
            .filter { cleanReminderPhrase(it).isNotEmpty() }
        return if (parts.size > 1) parts else listOf(rawInput)
    }

    private fun extractReminderTime(lowerText: String): ParsedTime? {
        val isTomorrow = containsAny(lowerText, listOf("tomorrow", "ನಾಳೆ"))
        val isEveningOrNight = containsAny(lowerText, listOf("evening", "night", "tonight", "ಸಂಜೆ", "ರಾತ್ರಿ"))
        val isAfternoon = containsAny(lowerText, listOf("afternoon", "ಮಧ್ಯಾಹ್ನ"))
        val isMorning = containsAny(lowerText, listOf("morning", "ಬೆಳಿಗ್ಗೆ"))

        val explicitMatch = Regex(
            """\b(\d{1,2})(?:\s*[:.]\s*(\d{2})|\s+(\d{2}))?\s*(a\.?\s*m\.?|p\.?\s*m\.?|am|pm|ಗಂಟೆ)\b"""
        ).find(lowerText)

        if (explicitMatch != null) {
            var hour = explicitMatch.groupValues[1].toIntOrNull() ?: return null
            val minuteStr = explicitMatch.groupValues[2].ifEmpty { explicitMatch.groupValues[3] }
            val minute = minuteStr.toIntOrNull() ?: 0
            val periodRaw = explicitMatch.groupValues[4].replace(Regex("""[\s.]"""), "")

            if (hour !in 1..23 || minute !in 0..59) return null

            when {
                periodRaw == "pm" && hour in 1..11 -> hour += 12
                periodRaw == "am" && hour == 12 -> hour = 0
                periodRaw == "ಗಂಟೆ" && (isEveningOrNight || isAfternoon) && hour in 1..11 -> hour += 12
                periodRaw == "ಗಂಟೆ" && isMorning && hour == 12 -> hour = 0
            }
            return ParsedTime(hour24 = hour, minute = minute, isTomorrow = isTomorrow)
        }

        val colonMatch = Regex("""\b(\d{1,2})\s*:\s*(\d{2})\b""").find(lowerText)
        if (colonMatch != null) {
            var hour = colonMatch.groupValues[1].toIntOrNull() ?: return null
            val minute = colonMatch.groupValues[2].toIntOrNull() ?: return null
            if (hour !in 0..23 || minute !in 0..59) return null

            if (hour in 1..11 && (isEveningOrNight || isAfternoon)) {
                hour += 12
            }
            return ParsedTime(hour24 = hour, minute = minute, isTomorrow = isTomorrow)
        }

        return null
    }

    private fun scheduleSingleReminderAlarm(
        parsedTime: ParsedTime,
        reminderMessage: String,
        orderIndex: Int,
        totalCount: Int
    ): String? {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, parsedTime.hour24)
            set(Calendar.MINUTE, parsedTime.minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)

            if (parsedTime.isTomorrow || before(Calendar.getInstance())) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
            if (orderIndex > 0) {
                add(Calendar.SECOND, orderIndex * 2)
            }
        }

        return try {
            val alarmManager = getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return null
            val seq = alarmSequenceCounter.incrementAndGet()
            val requestCode = (((reminderMessage.hashCode() xor (seq * 9973)) and 0x7FFFFFFF) % 890000) + 10000
            val spokenLabel = when {
                totalCount <= 1 -> "Reminder: $reminderMessage"
                orderIndex == 0 -> "First reminder: $reminderMessage"
                orderIndex == 1 -> "Second reminder: $reminderMessage"
                orderIndex == 2 -> "Third reminder: $reminderMessage"
                else -> "Reminder ${orderIndex + 1}: $reminderMessage"
            }
            val intent = Intent(this, ReminderAlarmReceiver::class.java).apply {
                putExtra(EXTRA_ALERT_MESSAGE, reminderMessage)
                putExtra(EXTRA_SPOKEN_MESSAGE, spokenLabel)
                putExtra(EXTRA_ALERT_INDEX, orderIndex)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pendingIntent = PendingIntent.getBroadcast(this, requestCode, intent, flags)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pendingIntent)
            } else {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pendingIntent)
            }

            SimpleDateFormat("dd MMM, hh:mm a", Locale("kn", "IN")).format(cal.time)
        } catch (_: Exception) {
            null
        }
    }

    private fun isRecallQuestion(text: String): Boolean {
        val recallPhrases = listOf(
            "ಏನು ನೆನಪಿದೆ", "ರಿಮೈಂಡರ್ ಏನು", "ರಿಮೈಂಡರ್ ಹೇಳು", "ಎಲ್ಲಾ ರಿಮೈಂಡರ್",
            "what did i tell", "what i told", "my reminders", "show reminders",
            "list reminders", "can you remind me now", "remind me now",
            "what did you remember", "ಏನು ಹೇಳಿದೆ", "can i told", "did i tell"
        )
        if (containsAny(text, recallPhrases)) return true

        val startsLikeQuestion = text.startsWith("can ") || text.startsWith("did ") ||
            text.startsWith("what ") || text.startsWith("when ") || text.startsWith("where ")
        val asksRecall = containsAny(text, listOf("told", "remember", "remind", "ನೆನಪು", "ಹೇಳಿ"))
        return startsLikeQuestion && asksRecall
    }

    private fun cleanReminderPhrase(rawInput: String): String {
        var cleaned = rawInput
        val patterns = listOf(
            """\b(he|hey|hi|hello|ok|okay|bro|listen clearly)\s*[,\.\-]?\s*(thiru|tiru)\b""",
            """\b(he|hey|hi|hello|ok|okay|bro)\b""",
            """\b(thiru|tiru)\b""",
            """\b(in|at|around|by|before|after)\s+\d{1,2}(?:\s*[:.]\s*\d{2}|\s+\d{2})?\s*(a\.?\s*m\.?|p\.?\s*m\.?|am|pm|ಗಂಟೆ)?\b""",
            """\b\d{1,2}(?:\s*[:.]\s*\d{2}|\s+\d{2})?\s*(a\.?\s*m\.?|p\.?\s*m\.?|am|pm|ಗಂಟೆ)\b""",
            """\b(today|tonight|tomorrow|morning|afternoon|evening|night)\b""",
            """\b(i|you)\s+(should|need to|have to|must|will)\s+(remind\s+me(\s+to)?|remember(\s+to)?|go\s+to\s+remind)?\b""",
            """\b(remind\s+me(\s+to)?|you\s+should\s+remind|should\s+remind|remind(\s+to)?|remember\s+that)\b""",
            """(ಹೇ\s*ತಿರು|ತಿರು|ಇವತ್ತು|ನಾಳೆ|ಬೆಳಿಗ್ಗೆ|ಮಧ್ಯಾಹ್ನ|ಸಂಜೆ|ರಾತ್ರಿ|ನೆನಪು\s*ಮಾಡು|ನೆನಪಿಸು|ರಿಮೈಂಡ್\s*ಮಾಡು|ರಿಮೈಂಡರ್\s*ಇಡು|ನೆನಪಿಟ್ಟುಕೋ)"""
        )
        for (pat in patterns) {
            cleaned = cleaned.replace(Regex(pat, RegexOption.IGNORE_CASE), " ")
        }
        val finalized = cleaned
            .replace(Regex("""\s+"""), " ")
            .replace(Regex("""^[,\.\-\s:]+|[,\.\-\s:]+$"""), "")
            .trim()
        return finalized.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.getDefault()) else ch.toString()
        }
    }

    private fun findRelevantSavedNote(userQueryLower: String): String? {
        val stopWords = setOf(
            "remind", "reminder", "reminders", "you", "should", "going", "am", "the",
            "for", "and", "can", "now", "tell", "something", "hey", "okay", "bro",
            "home", "time", "clock", "o'clock", "pm", "am", "one", "my", "to", "at", "in",
            "ನಾನು", "ನೀನು", "ಅದು", "ಇದು", "ಏನು", "ಹೇಳು", "ಮಾಡು", "ಇದೆ"
        )
        val keywords = userQueryLower
            .split(" ", ",", ".", "?", "!")
            .map { it.trim() }
            .filter { it.length >= 3 && it !in stopWords }

        if (keywords.isEmpty()) return null

        val notes = loadOwnMemoryNotes()
        return notes.lastOrNull { saved ->
            val savedLower = saved.lowercase(Locale.ROOT)
            keywords.any { kw -> savedLower.contains(kw) }
        }
    }

    private fun tryTeachNewKnowledge(rawInput: String): String? {
        val lower = rawInput.lowercase(Locale.ROOT).trim()
        val separators = listOf(" ಅಂದ್ರೆ ", " ಎಂದರೆ ", " means ", " is equal to ", " = ")

        if (lower.startsWith("ಕಲಿಸು ") || lower.startsWith("teach ")) {
            val body = rawInput
                .replace(Regex("^(ಕಲಿಸು|teach)\\s+", RegexOption.IGNORE_CASE), "")
                .trim()
            for (sep in separators) {
                val idx = body.lowercase(Locale.ROOT).indexOf(sep.trim())
                if (idx > 0) {
                    val q = body.substring(0, idx).trim()
                    val a = body.substring(idx + sep.trim().length).trim()
                    if (q.isNotEmpty() && a.isNotEmpty()) {
                        saveLearnedQa(q, a)
                        return "ಸರಿ, ಕಲಿತುಕೊಂಡಿದ್ದೇನೆ! '$q' ಎಂದು ಕೇಳಿದರೆ '$a' ಎಂದು ಹೇಳುತ್ತೇನೆ."
                    }
                }
            }
        }
        return null
    }

    private fun checkBuiltInKnowledge(text: String): String? {
        return when {
            containsAny(text, listOf("ನಮಸ್ಕಾರ", "ಹಾಯ್", "ಹಲೋ", "hello", "namaskara", "hey thiru", "hey hi thiru", "hi hey thiru")) ->
                "This is Thiru. How can I help you?"

            containsAny(text, listOf("ಹೇಗಿದ್ದೀಯ", "ಹೇಗಿದ್ದೀರಾ", "how are you", "ಚೆನ್ನಾಗಿದ್ದೀಯಾ")) ->
                "ನಾನು ಸೂಪರ್ ಆಗಿದ್ದೇನೆ! ನೀವು ಹೇಗಿದ್ದೀರಾ? ಯಾವ ಕೆಲಸ ಮಾಡೋಣ?"

            containsAny(text, listOf("ನೀನು ಯಾರು", "ತಿರು ಯಾರು", "who are you", "ನಿನ್ನ ಹೆಸರೇನು")) ->
                "ನಾನು ತಿರು — ನಿಮ್ಮ ಸ್ವಂತ ಆಂಡ್ರಾಯ್ಡ್ AI ಅಸಿಸ್ಟೆಂಟ್. ನಾನು ರಿಮೈಂಡರ್, ನಿಖರ ಸಮಯ ಅಲರ್ಟ್, ಲೆಕ್ಕಾಚಾರ, ಸಮಯ ಮತ್ತು ನೀವು ಕಲಿಸುವ ವಿಷಯಗಳನ್ನು ನೆನಪಿಟ್ಟುಕೊಳ್ಳುತ್ತೇನೆ."

            containsAny(text, listOf("ಏನು ಮಾಡಬಲ್ಲೆ", "ಏನು ಮಾಡ್ತೀಯ", "ಸಹಾಯ", "help", "features")) ->
                "ನಾನು ರಿಮೈಂಡರ್ ಸೇವ್ ಮತ್ತು ಡಿಲೀಟ್ ಮಾಡಬಲ್ಲೆ, ನಿಗದಿತ ಸಮಯಕ್ಕೆ ಅಲರ್ಟ್ ಸೆಟ್ ಮಾಡಬಲ್ಲೆ, ಸಮಯ-ದಿನಾಂಕ ಮತ್ತು ಲೆಕ್ಕ ಹೇಳಬಲ್ಲೆ, ಹಾಗೂ 'ಕಲಿಸು ... ಅಂದ್ರೆ ...' ಎಂದರೆ ಹೊಸ ವಿಷಯ ಕಲಿತುಕೊಳ್ಳುತ್ತೇನೆ."

            containsAny(text, listOf("ತುರ್ತು", "ಪೊಲೀಸ್", "ಆಂಬ್ಯುಲೆನ್ಸ್", "emergency", "police", "ambulance")) ->
                "ಭಾರತದಲ್ಲಿ ತುರ್ತು ಸಹಾಯಕ್ಕೆ 112 (ಪೊಲೀಸ್/ಎಮರ್ಜೆನ್ಸಿ), 108 (ಆಂಬ್ಯುಲೆನ್ಸ್), 101 (ಅಗ್ನಿಶಾಮಕ) ಮತ್ತು 181 (ಮಹಿಳಾ ಸಹಾಯವಾಣಿ) ಕರೆ ಮಾಡಿ."

            containsAny(text, listOf("ಕರ್ನಾಟಕ ರಾಜಧಾನಿ", "capital of karnataka")) ->
                "ಕರ್ನಾಟಕದ ರಾಜಧಾನಿ ಬೆಂಗಳೂರು."

            containsAny(text, listOf("ಭಾರತದ ರಾಜಧಾನಿ", "capital of india")) ->
                "ಭಾರತದ ರಾಜಧಾನಿ ನವದೆಹಲಿ."

            containsAny(text, listOf("ಕಲಬುರಗಿ", "kalaburagi", "gulbarga")) ->
                "ಕಲಬುರಗಿ ಕಲ್ಯಾಣ ಕರ್ನಾಟಕದ ಪ್ರಮುಖ ನಗರ; ತೊಗರಿ ಬೆಳೆ, ಶರಣಬಸವೇಶ್ವರ ದೇವಸ್ಥಾನ ಮತ್ತು ಐತಿಹಾಸಿಕ ಕೋಟೆಗೆ ಪ್ರಸಿದ್ಧವಾಗಿದೆ."

            containsAny(text, listOf("ಮೋಟಿವೇಷನ್", "motivate", "ಬೇಜಾರು", "ಕಷ್ಟ")) ->
                "ಯಾವುದೇ ದೊಡ್ಡ ಕೆಲಸ ಒಂದೇ ದಿನದಲ್ಲಿ ಆಗುವುದಿಲ್ಲ ದೋಸ್ತಾ—ಪ್ರತಿದಿನ ಒಂದು ಸಣ್ಣ ಹೆಜ್ಜೆ ಮುಂದಿಟ್ಟರೆ ಖಂಡಿತ ಗೆಲುವು ಸಿಗುತ್ತದೆ!"

            containsAny(text, listOf("ಧನ್ಯವಾದ", "ಥ್ಯಾಂಕ್ಸ್", "thank you", "thanks")) ->
                "ನಿಮಗೆ ಸ್ವಾಗತ! ಇನ್ನೇನಾದರೂ ಸಹಾಯ ಬೇಕೇ?"

            containsAny(text, listOf("ಬಾಯ್", "bye", "ಹೋಗ್ತೀನಿ")) ->
                "ಸರಿ, ಮತ್ತೆ ಮಾತನಾಡೋಣ. ಶುಭವಾಗಲಿ!"

            else -> null
        }
    }
        private fun deliverReply(userText: String, reply: String) {
        recordTurn(userText, reply)
        updateState(
            status = if (preferredLanguageTag == "en-IN") "Speaking..." else "ಮಾತನಾಡುತ್ತಿದೆ...",
            result = reply,
            speakText = reply
        )
    }

    private fun setSpeakingAnimationState(active: Boolean, isReminderAlert: Boolean) {
        isSpeakingNow = active
        mouthOverlayView?.setSpeakingMode(active, isReminderAlert)
        lipSyncHandler.removeCallbacks(lipSyncRunnable)
        try {
            if (active) {
                lipMouthOpen = true
                lipStepCounter = 1
                ivAvatar?.setImageResource(R.drawable.thiru_avatar_talk)
                lipSyncHandler.postDelayed(lipSyncRunnable, 410L)
            } else {
                lipMouthOpen = false
                lipStepCounter = 0
                ivAvatar?.setImageResource(R.drawable.thiru_avatar)
                ivAvatar?.alpha = 1.0f
            }
        } catch (_: Exception) {
        }
    }

    private fun savePreferredLanguage(tag: String) {
        val prefs = getSharedPreferences("thiru_own_brain_prefs", Context.MODE_PRIVATE)
        prefs.edit().putString("preferred_language", tag).apply()
    }

    private fun loadPreferredLanguage(): String {
        val prefs = getSharedPreferences("thiru_own_brain_prefs", Context.MODE_PRIVATE)
        return prefs.getString("preferred_language", "kn-IN").orEmpty().ifBlank { "kn-IN" }
    }

    private fun saveOwnMemoryNote(entry: String) {
        val prefs = getSharedPreferences("thiru_own_brain_prefs", Context.MODE_PRIVATE)
        val existing = loadOwnMemoryNotes().toMutableList()
        if (!existing.contains(entry)) {
            existing.add(entry)
            prefs.edit().putString("saved_notes", existing.joinToString("||")).apply()
        }
    }

    private fun loadOwnMemoryNotes(): List<String> {
        val prefs = getSharedPreferences("thiru_own_brain_prefs", Context.MODE_PRIVATE)
        val raw = prefs.getString("saved_notes", "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split("||").filter { it.isNotBlank() }
    }

    private fun deleteLastMemoryNote(): String? {
        val prefs = getSharedPreferences("thiru_own_brain_prefs", Context.MODE_PRIVATE)
        val existing = loadOwnMemoryNotes().toMutableList()
        if (existing.isEmpty()) return null
        val removed = existing.removeAt(existing.size - 1)
        prefs.edit().putString("saved_notes", existing.joinToString("||")).apply()
        return removed
    }

    private fun clearAllMemoryNotes() {
        val prefs = getSharedPreferences("thiru_own_brain_prefs", Context.MODE_PRIVATE)
        prefs.edit().remove("saved_notes").apply()
    }

    private fun saveLearnedQa(question: String, answer: String) {
        val prefs = getSharedPreferences("thiru_own_brain_prefs", Context.MODE_PRIVATE)
        val raw = prefs.getString("learned_qa", "").orEmpty()
        val list = if (raw.isBlank()) mutableListOf() else raw.split("||").toMutableList()
        list.add("${question.lowercase(Locale.ROOT)}::$answer")
        prefs.edit().putString("learned_qa", list.joinToString("||")).apply()
    }

    private fun findLearnedAnswer(userQueryLower: String): String? {
        val prefs = getSharedPreferences("thiru_own_brain_prefs", Context.MODE_PRIVATE)
        val raw = prefs.getString("learned_qa", "").orEmpty()
        if (raw.isBlank()) return null
        for (pair in raw.split("||")) {
            val parts = pair.split("::", limit = 2)
            if (parts.size == 2 && userQueryLower.contains(parts[0])) {
                return parts[1]
            }
        }
        return null
    }

    private fun containsAny(source: String, keywords: List<String>): Boolean {
        return keywords.any { source.contains(it) }
    }

    private fun recordTurn(userText: String, replyText: String) {
        conversationHistory.add("User: $userText")
        conversationHistory.add("Thiru: $replyText")
        if (conversationHistory.size > 20) {
            conversationHistory.removeAt(0)
            conversationHistory.removeAt(0)
        }
    }

    private fun updateState(status: String, result: String, speakText: String?) {
        if (isFinishing || isDestroyed) return
        tvStatus?.text = status
        if (!speakText.isNullOrBlank()) {
            speakSafely(speakText)
        }
    }

    private fun speakSafely(text: String, utteranceId: String = "thiru_utterance") {
        if (!isTtsReady || isFinishing || isDestroyed) return
        try {
            cancelAutoWakeListening()
            applySmartLocale(textToSpeech, text)
            requestAudioFocusSafely()
            textToSpeech?.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        } catch (_: Exception) {
            setSpeakingAnimationState(active = false, isReminderAlert = false)
            releaseAudioFocusSafely()
            scheduleAutoWakeListening(750L)
        }
    }

    private fun stopSpeakingSafely() {
        try {
            if (isTtsReady) {
                textToSpeech?.stop()
            }
        } catch (_: Exception) {
        } finally {
            setSpeakingAnimationState(active = false, isReminderAlert = false)
            releaseAudioFocusSafely()
        }
    }

    override fun onPause() {
        cancelAutoWakeListening()
        stopListeningSafely(resetStatus = false, scheduleWakeAfter = false)
        stopSpeakingSafely()
        restoreRecognizerBeepSafely()
        super.onPause()
    }

    override fun onDestroy() {
        cancelAutoWakeListening()
        stopListeningSafely(resetStatus = false, scheduleWakeAfter = false)
        restoreRecognizerBeepSafely()
        lipSyncHandler.removeCallbacks(lipSyncRunnable)
        mouthOverlayView?.stopAnimations()
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        } finally {
            speechRecognizer = null
        }

        try {
            textToSpeech?.stop()
            textToSpeech?.shutdown()
        } catch (_: Exception) {
        } finally {
            textToSpeech = null
            isTtsReady = false
        }

        super.onDestroy()
    }

    private class MouthGlowOverlayView(context: Context) : View(context) {
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private var isSpeaking = false
        private var isListeningMode = false
        private var isAmbient = true
        private var phase = 0f
        private var voiceEnergy = 0.30f

        private val dotSeeds = listOf(
            Triple(0.14f, 0.32f, 0.0085f),
            Triple(0.86f, 0.30f, 0.0095f),
            Triple(0.18f, 0.50f, 0.0075f),
            Triple(0.82f, 0.48f, 0.0085f),
            Triple(0.13f, 0.68f, 0.0090f),
            Triple(0.87f, 0.66f, 0.0080f),
            Triple(0.24f, 0.80f, 0.0075f),
            Triple(0.76f, 0.79f, 0.0090f),
            Triple(0.32f, 0.24f, 0.0065f),
            Triple(0.68f, 0.23f, 0.0070f)
        )

        private val animator = ValueAnimator.ofFloat(0f, (2.0 * Math.PI).toFloat()).apply {
            duration = 3200L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                phase = anim.animatedValue as? Float ?: 0f
                invalidate()
            }
        }

        fun startAmbientDots() {
            isAmbient = true
            updateAnimatorState()
        }

        fun setSpeakingMode(active: Boolean, isReminder: Boolean) {
            isSpeaking = active
            updateAnimatorState()
        }

        fun setListeningMode(active: Boolean) {
            isListeningMode = active
            updateAnimatorState()
        }

        fun setVoiceEnergy(level: Float) {
            voiceEnergy = level.coerceIn(0.15f, 1.0f)
            invalidate()
        }

        private fun updateAnimatorState() {
            if (isAmbient || isSpeaking || isListeningMode) {
                if (!animator.isRunning) {
                    animator.start()
                }
            } else {
                if (animator.isRunning) {
                    animator.cancel()
                }
                phase = 0f
                voiceEnergy = 0.30f
                invalidate()
            }
        }

        fun stopAnimations() {
            try {
                isAmbient = false
                animator.cancel()
            } catch (_: Exception) {
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val gentlePulse = 0.82f + 0.22f * sin(phase.toDouble()).toFloat()
            val energyScale = when {
                isSpeaking -> (0.95f + voiceEnergy * 0.45f) * gentlePulse
                isListeningMode -> 1.05f * gentlePulse
                else -> 0.85f * gentlePulse
            }

            dotSeeds.forEachIndexed { index, seed ->
                val driftFactor = 0.70f + 0.40f * ((index % 3) / 2f)
                val dx = w * seed.first + cos((phase + index * 0.95f).toDouble()).toFloat() * w * 0.032f * driftFactor
                val dy = h * seed.second + sin((phase * 0.85f + index * 1.15f).toDouble()).toFloat() * h * 0.028f * driftFactor
                val r = maxOf(w * seed.third * energyScale, 3.0f)
                val alpha = (68 + 42 * sin((phase + index * 0.85f).toDouble()))
                    .toInt()
                    .coerceIn(35, 135)
                dotPaint.color = Color.argb(alpha, 145, 225, 255)
                canvas.drawCircle(dx, dy, r, dotPaint)
            }
        }
    }

    class ReminderAlarmReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val message = intent.getStringExtra(EXTRA_ALERT_MESSAGE).orEmpty().ifBlank {
                "ನಿಮ್ಮ ನಿಗದಿತ ರಿಮೈಂಡರ್ ಸಮಯವಾಗಿದೆ."
            }
            val spokenMessage = intent.getStringExtra(EXTRA_SPOKEN_MESSAGE).orEmpty().ifBlank {
                "Reminder: $message"
            }
            val alertIndex = intent.getIntExtra(EXTRA_ALERT_INDEX, 0)
            val pendingResult = goAsync()
            try {
                createReminderNotificationChannel(context)
                val openAppIntent = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(EXTRA_ALERT_MESSAGE, message)
                    putExtra(EXTRA_SPOKEN_MESSAGE, spokenMessage)
                }
                val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                val uniqueRequestId = (((message.hashCode() xor (alertIndex * 7919)) and 0x7FFFFFFF) % 890000) + 10000
                val contentPendingIntent = PendingIntent.getActivity(
                    context,
                    uniqueRequestId,
                    openAppIntent,
                    piFlags
                )

                val notificationManager =
                    context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                val notification = NotificationCompat.Builder(context, REMINDER_CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setContentTitle("ತಿರು ರಿಮೈಂಡರ್")
                    .setContentText(message)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_REMINDER)
                    .setAutoCancel(true)
                    .setContentIntent(contentPendingIntent)
                    .build()

                notificationManager?.notify(
                    uniqueRequestId + 5000,
                    notification
                )

                speakAlarmOverBluetoothIfPossible(context, spokenMessage) {
                    try {
                        pendingResult.finish()
                    } catch (_: Exception) {
                    }
                }
            } catch (_: Exception) {
                try {
                    pendingResult.finish()
                } catch (_: Exception) {
                }
            }
        }

        private fun speakAlarmOverBluetoothIfPossible(
            context: Context,
            spokenText: String,
            onComplete: () -> Unit
        ) {
            var finished = false
            fun finishOnce() {
                if (finished) return
                finished = true
                onComplete()
            }

            try {
                lateinit var ttsEngine: TextToSpeech
                ttsEngine = TextToSpeech(context.applicationContext) { initStatus ->
                    if (initStatus == TextToSpeech.SUCCESS) {
                        try {
                            applySmartLocale(ttsEngine, spokenText)
                            ttsEngine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) {}

                                override fun onDone(utteranceId: String?) {
                                    try {
                                        ttsEngine.shutdown()
                                    } catch (_: Exception) {
                                    }
                                    finishOnce()
                                }

                                @Deprecated("Deprecated in Java")
                                override fun onError(utteranceId: String?) {
                                    try {
                                        ttsEngine.shutdown()
                                    } catch (_: Exception) {
                                    }
                                    finishOnce()
                                }
                            })
                            ttsEngine.speak(
                                spokenText,
                                TextToSpeech.QUEUE_FLUSH,
                                null,
                                "thiru_alarm_bluetooth"
                            )
                        } catch (_: Exception) {
                            try {
                                ttsEngine.shutdown()
                            } catch (_: Exception) {
                            }
                            finishOnce()
                        }
                    } else {
                        try {
                            ttsEngine.shutdown()
                        } catch (_: Exception) {
                        }
                        finishOnce()
                    }
                }
            } catch (_: Exception) {
                finishOnce()
            }
        }
    }

    companion object {
        const val REMINDER_CHANNEL_ID = "thiru_reminder_channel"
        const val EXTRA_ALERT_MESSAGE = "extra_alert_message"
        const val EXTRA_SPOKEN_MESSAGE = "extra_spoken_message"
        const val EXTRA_ALERT_INDEX = "extra_alert_index"
        private val alarmSequenceCounter = AtomicInteger(0)

        fun applySmartLocale(tts: TextToSpeech?, text: String) {
            try {
                if (tts == null) return
                val hasKannada = text.any { it.code in 0x0C80..0x0CFF }
                tts.language = if (hasKannada) Locale("kn", "IN") else Locale.US
            } catch (_: Exception) {
            }
        }

        fun createReminderNotificationChannel(context: Context) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val manager =
                        context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                            ?: return
                    val channel = NotificationChannel(
                        REMINDER_CHANNEL_ID,
                        "Thiru Reminders",
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        description = "Scheduled reminder alerts from Thiru"
                    }
                    manager.createNotificationChannel(channel)
                }
            } catch (_: Exception) {
            }
        }
    }
}
