package com.thiru.assistant

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private var isTtsReady = false
    private var isListening = false
    private var hasSpokenWelcome = false

    private lateinit var tvStatus: TextView
    private lateinit var tvResult: TextView
    private lateinit var btnListen: Button

    private val conversationHistory = mutableListOf<String>()

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isFinishing || isDestroyed) return@registerForActivityResult
        if (isGranted) {
            startListeningSafely()
        } else {
            updateState(
                status = "ಮೈಕ್ರೊಫೋನ್ ಅನುಮತಿ ಅಗತ್ಯವಿದೆ",
                result = "ಧ್ವನಿ ಕೇಳಿಸಿಕೊಳ್ಳಲು ಸೆಟ್ಟಿಂಗ್ಸ್‌ನಲ್ಲಿ ಮೈಕ್ರೊಫೋನ್ ಅನುಮತಿ ನೀಡಿ.",
                speakText = "ದಯವಿಟ್ಟು ಮೈಕ್ರೊಫೋನ್ ಅನುಮತಿ ನೀಡಿ."
            )
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Permission result handled gracefully */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvResult = findViewById(R.id.tvResult)
        btnListen = findViewById(R.id.btnListen)

        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        createReminderNotificationChannel(this)
        requestNotificationPermissionIfNeeded()
        initTextToSpeechSafely()
        setupSpeechRecognizerSafely()

        val triggeredAlert = intent?.getStringExtra(EXTRA_ALERT_MESSAGE)
        if (!triggeredAlert.isNullOrBlank()) {
            updateState(
                status = "ತಿರು ರಿಮೈಂಡರ್ ಅಲರ್ಟ್",
                result = "ರಿಮೈಂಡರ್: $triggeredAlert",
                speakText = "This is Thiru. You asked me to remind you: $triggeredAlert"
            )
        } else {
            updateState(
                status = "ತಿರು ಸಿದ್ಧವಾಗಿದೆ",
                result = "This is Thiru. How can I help you?",
                speakText = null
            )
        }

        btnListen.setOnClickListener {
            if (isListening) {
                stopListeningSafely(resetStatus = true)
            } else {
                checkPermissionAndListen()
            }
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
            // Ignore permission prompt failures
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
                applyBluetoothFriendlyAudioAttributes(textToSpeech)
                val kannadaResult = textToSpeech?.setLanguage(Locale("kn", "IN"))
                if (kannadaResult == TextToSpeech.LANG_MISSING_DATA ||
                    kannadaResult == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    textToSpeech?.language = Locale.US
                }
                textToSpeech?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}

                    override fun onDone(utteranceId: String?) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                releaseAudioFocusSafely()
                            }
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                releaseAudioFocusSafely()
                            }
                        }
                    }
                })
                isTtsReady = true

                val triggeredAlert = intent?.getStringExtra(EXTRA_ALERT_MESSAGE)
                if (!triggeredAlert.isNullOrBlank() && !hasSpokenWelcome) {
                    hasSpokenWelcome = true
                    speakSafely("This is Thiru. Reminder: $triggeredAlert")
                } else if (!hasSpokenWelcome) {
                    hasSpokenWelcome = true
                    speakSafely("This is Thiru. How can I help you?")
                }
            } catch (_: Exception) {
                isTtsReady = false
            }
        } else {
            isTtsReady = false
        }
    }

    private fun checkPermissionAndListen() {
        try {
            val permissionStatus = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            )
            if (permissionStatus == PackageManager.PERMISSION_GRANTED) {
                startListeningSafely()
            } else {
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        } catch (_: Exception) {
            updateState(
                status = "ಮತ್ತೆ ಪ್ರಯತ್ನಿಸಿ",
                result = "ಮೈಕ್ರೊಫೋನ್ ಅನುಮತಿ ಪರಿಶೀಲಿಸುವಲ್ಲಿ ಸಮಸ್ಯೆ ಬಂದಿದೆ.",
                speakText = null
            )
        }
    }

    private fun setupSpeechRecognizerSafely() {
        try {
            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                tvStatus.text = "ಸ್ಪೀಚ್ ಸೇವೆ ಲಭ್ಯವಿಲ್ಲ"
                btnListen.isEnabled = false
                return
            }

            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
            }

            speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (isFinishing || isDestroyed) return
                    isListening = true
                    btnListen.text = "ನಿಲ್ಲಿಸಿ"
                    tvStatus.text = "ತಿರು ಕೇಳಿಸಿಕೊಳ್ಳುತ್ತಿದೆ... ಮಾತನಾಡಿ"
                }

                override fun onBeginningOfSpeech() {
                    if (isFinishing || isDestroyed) return
                    tvStatus.text = "ಮಾತು ಕೇಳುತ್ತಿದೆ..."
                }

                override fun onRmsChanged(rmsdB: Float) {}

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    if (isFinishing || isDestroyed) return
                    isListening = false
                    btnListen.text = "ಮಾತನಾಡಿ"
                    tvStatus.text = "ತಿರು ಯೋಚಿಸುತ್ತಿದೆ..."
                    releaseAudioFocusSafely()
                }

                override fun onError(error: Int) {
                    if (isFinishing || isDestroyed) return
                    isListening = false
                    btnListen.text = "ಮಾತನಾಡಿ"
                    releaseAudioFocusSafely()

                    val errorMsg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "ಮಾತು ಸ್ಪಷ್ಟವಾಗಿ ಕೇಳಿಸಲಿಲ್ಲ, ಮತ್ತೆ ಪ್ರಯತ್ನಿಸಿ."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "ಯಾವುದೇ ಮಾತು ಕೇಳಿಸಲಿಲ್ಲ, ಮತ್ತೆ ಪ್ರಯತ್ನಿಸಿ."
                        SpeechRecognizer.ERROR_NETWORK,
                        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "ನೆಟ್‌ವರ್ಕ್ ಸಮಸ್ಯೆ ಇದೆ, ಸ್ವಲ್ಪ ಸಮಯ ಬಿಟ್ಟು ಪ್ರಯತ್ನಿಸಿ."
                        SpeechRecognizer.ERROR_AUDIO -> "ಆಡಿಯೋ ರೆಕಾರ್ಡಿಂಗ್‌ನಲ್ಲಿ ತೊಂದರೆ ಇದೆ."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "ಸ್ಪೀಚ್ ಸೇವೆ ಬ್ಯುಸಿ ಇದೆ, ದಯವಿಟ್ಟು ಸ್ವಲ್ಪ ತಡೆದು ಪ್ರಯತ್ನಿಸಿ."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "ಮೈಕ್ರೊಫೋನ್ ಅನುಮತಿ ನೀಡಿ."
                        else -> "ಧ್ವನಿ ಗುರುತಿಸುವಲ್ಲಿ ಸಮಸ್ಯೆ ಬಂದಿದೆ (ಕೋಡ್: $error)."
                    }
                    updateState(
                        status = "ಮತ್ತೆ ಪ್ರಯತ್ನಿಸಿ",
                        result = errorMsg,
                        speakText = null
                    )
                }

                override fun onResults(results: Bundle?) {
                    if (isFinishing || isDestroyed) return
                    isListening = false
                    btnListen.text = "ಮಾತನಾಡಿ"
                    releaseAudioFocusSafely()

                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val userText = matches?.firstOrNull()?.trim().orEmpty()

                    if (userText.isEmpty()) {
                        updateState(
                            status = "ಮತ್ತೆ ಪ್ರಯತ್ನಿಸಿ",
                            result = "ಯಾವುದೇ ಪದಗಳು ಸಿಗಲಿಲ್ಲ.",
                            speakText = null
                        )
                        return
                    }

                    tvStatus.text = "ತಿರು ಯೋಚಿಸುತ್ತಿದೆ..."
                    tvResult.text = "ನೀವು: $userText\n\nತಿರು ಯೋಚಿಸುತ್ತಿದೆ..."

                    processUserQueryWithAiBrain(userText)
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (isFinishing || isDestroyed) return
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                    if (!partial.isNullOrBlank()) {
                        tvResult.text = "ಕೇಳಿಸುತ್ತಿರುವುದು: $partial"
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        } catch (_: Exception) {
            tvStatus.text = "ಸ್ಪೀಚ್ ಸೇವೆ ಪ್ರಾರಂಭಿಸಲು ಸಾಧ್ಯವಾಗಲಿಲ್ಲ"
            btnListen.isEnabled = false
        }
    }

    private fun startListeningSafely() {
        try {
            stopSpeakingSafely()
            requestAudioFocusSafely()

            if (speechRecognizer == null) {
                setupSpeechRecognizerSafely()
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale("kn", "IN"))
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            }

            tvResult.text = ""
            isListening = true
            btnListen.text = "ನಿಲ್ಲಿಸಿ"
            tvStatus.text = "ತಿರು ಕೇಳಿಸಿಕೊಳ್ಳುತ್ತಿದೆ..."
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            isListening = false
            btnListen.text = "ಮಾತನಾಡಿ"
            releaseAudioFocusSafely()
            updateState(
                status = "ಮತ್ತೆ ಪ್ರಯತ್ನಿಸಿ",
                result = "ಧ್ವನಿ ಕೇಳಿಸಿಕೊಳ್ಳಲು ಪ್ರಾರಂಭಿಸಲು ಆಗಲಿಲ್ಲ.",
                speakText = null
            )
        }
    }

    private fun stopListeningSafely(resetStatus: Boolean) {
        try {
            if (isListening) {
                speechRecognizer?.stopListening()
            } else {
                speechRecognizer?.cancel()
            }
        } catch (_: Exception) {
            // Ignore cleanup errors during stop
        } finally {
            isListening = false
            releaseAudioFocusSafely()
            if (!isFinishing && !isDestroyed) {
                btnListen.text = "ಮಾತನಾಡಿ"
                if (resetStatus) {
                    tvStatus.text = "ತಿರು ಸಿದ್ಧವಾಗಿದೆ"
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
            // Ignore audio focus issues on unsupported devices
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
            // Ignore audio focus release errors
        }
    }

    private fun processUserQueryWithAiBrain(userText: String) {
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

        // 1. ರಿಮೈಂಡರ್ ಡಿಲೀಟ್ / ಕ್ಲಿಯರ್ ಕಮಾಂಡ್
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

        // 2. ಹೊಸ ಜ್ಞಾನ ಕಲಿಸುವುದು ("ಕಲಿಸು <ಪ್ರಶ್ನೆ> ಅಂದ್ರೆ <ಉತ್ತರ>" / "teach <q> means <a>")
        val taughtReply = tryTeachNewKnowledge(rawInput)
        if (taughtReply != null) return taughtReply

        // 3. Recall ಪ್ರಶ್ನೆ ಮೊದಲು ಚೆಕ್ ಮಾಡುವುದು (ಹೊಸ ರಿಮೈಂಡರ್ ಆಗಿ ಸೇವ್ ಆಗದಂತೆ ತಡೆಯಲು)
        if (isRecallQuestion(text)) {
            val notes = loadOwnMemoryNotes()
            return if (notes.isEmpty()) {
                "ಈಗ ಯಾವುದೇ ರಿಮೈಂಡರ್ ಸೇವ್ ಆಗಿಲ್ಲ. ಉದಾಹರಣೆಗೆ 'ಸಂಜೆ 7 ಗಂಟೆಗೆ ಫ್ರೆಂಡ್ ಬರ್ತ್‌ಡೇ ಇದೆ ನೆನಪಿಸು' ಎಂದು ಹೇಳಿ."
            } else {
                val numbered = notes.mapIndexed { idx, item -> "${idx + 1}. $item" }.joinToString(" | ")
                "ನಿಮ್ಮ ಮೆಮೊರಿಯಲ್ಲಿರುವ ರಿಮೈಂಡರ್‌ಗಳು: $numbered."
            }
        }

        // 4. ಸಹಜ ಮಾತಿನಲ್ಲೇ ರಿಮೈಂಡರ್ + ನಿಖರ ಸಮಯ ಅಲರ್ಟ್ ಸೇವ್ ಮಾಡುವುದು
        val wantsSaveReminder = containsAny(
            text,
            listOf(
                "remind me", "you should remind", "should remind", "remind",
                "ನೆನಪಿಸು", "ನೆನಪು ಮಾಡು", "ರಿಮೈಂಡ್ ಮಾಡು", "ರಿಮೈಂಡರ್ ಇಡು", "ನೆನಪಿಟ್ಟುಕೋ", "remember that"
            )
        )
        if (wantsSaveReminder) {
            val cleanedNote = cleanReminderPhrase(rawInput)
            if (cleanedNote.isNotEmpty()) {
                saveOwnMemoryNote(cleanedNote)
                val scheduledTimeLabel = tryScheduleReminderAlarm(text, cleanedNote)
                return if (scheduledTimeLabel != null) {
                    "ಸರಿ, $scheduledTimeLabel ಗೆ ರಿಮೈಂಡರ್ ಅಲರ್ಟ್ ಸೆಟ್ ಮಾಡಿದ್ದೇನೆ: $cleanedNote."
                } else {
                    "ಸರಿ, ಹೊಸ ರಿಮೈಂಡರ್ ಸೇವ್ ಮಾಡಿದ್ದೇನೆ: $cleanedNote."
                }
            }
        }

        // 5. ಬಳಕೆದಾರ ಕಲಿಸಿದ ಸ್ವಂತ ಪ್ರಶ್ನೆ-ಉತ್ತರಗಳಲ್ಲಿ ಹುಡುಕುವುದು
        val customLearnedAnswer = findLearnedAnswer(text)
        if (customLearnedAnswer != null) return customLearnedAnswer

        // 6. ಸೇವ್ ಮಾಡಿದ ರಿಮೈಂಡರ್‌ಗಳಲ್ಲಿ ನಿಜವಾದ ವಿಷಯದ ಪದ ಹುಡುಕುವುದು
        val matchedNote = findRelevantSavedNote(text)
        if (matchedNote != null) {
            return "ನಿಮ್ಮ ರಿಮೈಂಡರ್ ಪ್ರಕಾರ: $matchedNote."
        }

        // 7. ಬಿಲ್ಟ್-ಇನ್ ನೆಕ್ಸ್ಟ್ ಲೆವೆಲ್ ಜ್ಞಾನ ಮತ್ತು ಸಂಭಾಷಣೆ
        val builtInKnowledge = checkBuiltInKnowledge(text)
        if (builtInKnowledge != null) return builtInKnowledge

        return "\"$rawInput\" ಎಂದು ಹೇಳಿದಿರಿ. ಇದನ್ನು ರಿಮೈಂಡರ್ ಆಗಿ ಉಳಿಸಲು ಕೊನೆಯಲ್ಲಿ 'ನೆನಪಿಸು' ಅಥವಾ 'remind me' ಎಂದು ಸೇರಿಸಿ ಹೇಳಿ."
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

    private fun tryScheduleReminderAlarm(lowerText: String, reminderMessage: String): String? {
        val timeMatch = Regex("""\b(\d{1,2})(?::(\d{2}))?\s*(a\.?m\.?|p\.?m\.?|am|pm|ಗಂಟೆ)?\b""")
            .find(lowerText) ?: return null

        var hour = timeMatch.groupValues[1].toIntOrNull() ?: return null
        val minute = timeMatch.groupValues[2].toIntOrNull() ?: 0
        val periodRaw = timeMatch.groupValues[3].replace(".", "")

        if (hour !in 1..23 || minute !in 0..59) return null

        val isEveningOrNight = containsAny(lowerText, listOf("evening", "night", "tonight", "ಸಂಜೆ", "ರಾತ್ರಿ"))
        val isMorning = containsAny(lowerText, listOf("morning", "ಬೆಳಿಗ್ಗೆ"))

        when {
            periodRaw == "pm" && hour in 1..11 -> hour += 12
            periodRaw == "am" && hour == 12 -> hour = 0
            periodRaw.isEmpty() && isEveningOrNight && hour in 1..11 -> hour += 12
            periodRaw.isEmpty() && isMorning && hour == 12 -> hour = 0
        }

        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)

            val isTomorrow = containsAny(lowerText, listOf("tomorrow", "ನಾಳೆ"))
            if (isTomorrow || before(Calendar.getInstance())) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }

        return try {
            val alarmManager = getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return null
            val requestCode = ((reminderMessage.hashCode() and 0x7FFFFFFF) % 90000) + 1000
            val intent = Intent(this, ReminderAlarmReceiver::class.java).apply {
                putExtra(EXTRA_ALERT_MESSAGE, reminderMessage)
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

    private fun cleanReminderPhrase(rawInput: String): String {
        var cleaned = rawInput
        val fillers = listOf(
            "hey bro", "listen clearly", "hey thiru", "ok thiru", "okay",
            "you should remind me", "should remind me", "remind me", "reminder", "remind",
            "ಹೇ ತಿರು", "ತಿರು", "ನೆನಪು ಮಾಡು", "ನೆನಪಿಸು", "ರಿಮೈಂಡ್ ಮಾಡು", "ರಿಮೈಂಡರ್ ಇಡು", "ನೆನಪಿಟ್ಟುಕೋ", "remember that"
        )
        for (phrase in fillers) {
            cleaned = cleaned.replace(Regex(Regex.escape(phrase), RegexOption.IGNORE_CASE), " ")
        }
        return cleaned.replace(Regex("""\s+"""), " ").trim().trim(',', '.', '-')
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
            containsAny(text, listOf("ನಮಸ್ಕಾರ", "ಹಾಯ್", "ಹಲೋ", "hello", "namaskara", "hey thiru")) ->
                "ಹೇ ದಿಸ್ ಇಸ್ ತಿರು! ನಮಸ್ಕಾರ, ನಾನು ನಿಮಗೆ ಹೇಗೆ ಸಹಾಯ ಮಾಡಲಿ?"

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
            status = "ತಿರು ಉತ್ತರ",
            result = "ನೀವು: $userText\n\nತಿರು: $reply",
            speakText = reply
        )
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
        tvStatus.text = status
        tvResult.text = result
        if (!speakText.isNullOrBlank()) {
            speakSafely(speakText)
        }
    }

    private fun speakSafely(text: String) {
        if (!isTtsReady || isFinishing || isDestroyed) return
        try {
            applyBluetoothFriendlyAudioAttributes(textToSpeech)
            requestAudioFocusSafely()
            textToSpeech?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "thiru_utterance")
        } catch (_: Exception) {
            releaseAudioFocusSafely()
        }
    }

    private fun stopSpeakingSafely() {
        try {
            if (isTtsReady) {
                textToSpeech?.stop()
            }
        } catch (_: Exception) {
            // Ignore TTS stop errors
        } finally {
            releaseAudioFocusSafely()
        }
    }

    override fun onPause() {
        stopListeningSafely(resetStatus = false)
        super.onPause()
    }

    override fun onDestroy() {
        stopListeningSafely(resetStatus = false)
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {
            // Ignore recognizer destroy errors
        } finally {
            speechRecognizer = null
        }

        try {
            textToSpeech?.stop()
            textToSpeech?.shutdown()
        } catch (_: Exception) {
            // Ignore TTS shutdown errors
        } finally {
            textToSpeech = null
            isTtsReady = false
        }

        super.onDestroy()
    }

    class ReminderAlarmReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val message = intent.getStringExtra(EXTRA_ALERT_MESSAGE).orEmpty().ifBlank {
                "ನಿಮ್ಮ ನಿಗದಿತ ರಿಮೈಂಡರ್ ಸಮಯವಾಗಿದೆ."
            }
            val pendingResult = goAsync()
            try {
                createReminderNotificationChannel(context)
                val openAppIntent = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(EXTRA_ALERT_MESSAGE, message)
                }
                val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                val contentPendingIntent = PendingIntent.getActivity(
                    context,
                    (message.hashCode() and 0x7FFFFFFF),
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
                    ((message.hashCode() and 0x7FFFFFFF) % 90000) + 5000,
                    notification
                )

                speakAlarmOverBluetoothIfPossible(context, "Reminder: $message") {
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
                var ttsRef: TextToSpeech? = null
                ttsRef = TextToSpeech(context.applicationContext) { initStatus ->
                    if (initStatus == TextToSpeech.SUCCESS && ttsRef != null) {
                        try {
                            applyBluetoothFriendlyAudioAttributes(ttsRef)
                            val kannadaResult = ttsRef.setLanguage(Locale("kn", "IN"))
                            if (kannadaResult == TextToSpeech.LANG_MISSING_DATA ||
                                kannadaResult == TextToSpeech.LANG_NOT_SUPPORTED
                            ) {
                                ttsRef.language = Locale.US
                            }
                            ttsRef.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) {}

                                override fun onDone(utteranceId: String?) {
                                    try {
                                        ttsRef?.shutdown()
                                    } catch (_: Exception) {
                                    }
                                    finishOnce()
                                }

                                @Deprecated("Deprecated in Java")
                                override fun onError(utteranceId: String?) {
                                    try {
                                        ttsRef?.shutdown()
                                    } catch (_: Exception) {
                                    }
                                    finishOnce()
                                }
                            })
                            ttsRef.speak(
                                spokenText,
                                TextToSpeech.QUEUE_FLUSH,
                                null,
                                "thiru_alarm_bluetooth"
                            )
                        } catch (_: Exception) {
                            try {
                                ttsRef?.shutdown()
                            } catch (_: Exception) {
                            }
                            finishOnce()
                        }
                    } else {
                        try {
                            ttsRef?.shutdown()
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

        fun applyBluetoothFriendlyAudioAttributes(tts: TextToSpeech?) {
            try {
                if (tts == null) return
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                tts.setAudioAttributes(attrs)
            } catch (_: Exception) {
                // Ignore audio attribute errors on older devices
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
                // Ignore channel creation failures
            }
        }
    }
}
