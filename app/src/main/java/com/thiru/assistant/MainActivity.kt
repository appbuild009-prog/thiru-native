package com.thiru.assistant

import android.Manifest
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
import androidx.core.content.ContextCompat
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private var isTtsReady = false
    private var isListening = false

    private lateinit var tvStatus: TextView
    private lateinit var tvResult: TextView
    private lateinit var btnListen: Button

    private val conversationHistory = mutableListOf<String>()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    // ಮುಂದೆ ಇಲ್ಲಿ ನಿನ್ನ AI API Key ಸೇರಿಸಬಹುದು (ಖಾಲಿ ಇದ್ದರೆ ಸುರಕ್ಷಿತ ಸ್ಥಳೀಯ/ಫಾಲ್‌ಬ್ಯಾಕ್ ಉತ್ತರ ಬಳಸುತ್ತದೆ)
    private val aiApiKey: String = ""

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvResult = findViewById(R.id.tvResult)
        btnListen = findViewById(R.id.btnListen)

        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        initTextToSpeechSafely()
        setupSpeechRecognizerSafely()

        updateState(
            status = "ತಿರು ಸಿದ್ಧವಾಗಿದೆ",
            result = "ಮಾತನಾಡಿ ಬಟನ್ ಒತ್ತಿ ನಿಮ್ಮ ಪ್ರಶ್ನೆ ಕೇಳಿ.",
            speakText = null
        )

        btnListen.setOnClickListener {
            if (isListening) {
                stopListeningSafely(resetStatus = true)
            } else {
                checkPermissionAndListen()
            }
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
                val kannadaResult = textToSpeech?.setLanguage(Locale("kn", "IN"))
                if (kannadaResult == TextToSpeech.LANG_MISSING_DATA ||
                    kannadaResult == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    textToSpeech?.language = Locale.getDefault()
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
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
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
        // ವೇಗದ ಸ್ಥಳೀಯ ಕಮಾಂಡ್‌ಗಳಿಗೆ ತಕ್ಷಣ ಉತ್ತರ ಕೊಡುತ್ತೇವೆ
        val instantReply = checkInstantLocalCommands(userText)
        if (instantReply != null) {
            deliverReply(userText, instantReply)
            return
        }

        // API Key ಇಲ್ಲದಿದ್ದರೆ ಸುರಕ್ಷಿತ ಫಾಲ್‌ಬ್ಯಾಕ್ ಉತ್ತರ ಕೊಡುತ್ತೇವೆ (ಯಾವುದೇ ಕ್ರ್ಯಾಶ್ ಇಲ್ಲ)
        if (aiApiKey.isBlank()) {
            val fallback = generateLocalFallbackReply(userText)
            deliverReply(userText, fallback)
            return
        }

        askAiApiSafely(userText)
    }

    private fun checkInstantLocalCommands(rawInput: String): String? {
        val text = rawInput.lowercase(Locale.ROOT)
        return when {
            containsAny(text, listOf("ಸಮಯ", "ಟೈಮ್", "time", "ಎಷ್ಟು ಗಂಟೆ")) -> {
                val currentTime = SimpleDateFormat("hh:mm a", Locale("kn", "IN")).format(Date())
                "ಈಗಿನ ಸಮಯ $currentTime."
            }
            containsAny(text, listOf("ದಿನಾಂಕ", "ತಾರೀಕು", "date", "ಇವತ್ತು ಯಾವ ದಿನ")) -> {
                val currentDate = SimpleDateFormat("dd MMMM yyyy, EEEE", Locale("kn", "IN")).format(Date())
                "ಇವತ್ತಿನ ದಿನಾಂಕ $currentDate."
            }
            else -> null
        }
    }

    private fun askAiApiSafely(userText: String) {
        try {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=${aiApiKey.trim()}"
            val systemPrompt = "ನೀನು ತಿರು (Thiru) ಎಂಬ ನೆಕ್ಸ್ಟ್ ಲೆವೆಲ್ ಆಂಡ್ರಾಯ್ಡ್ AI ಅಸಿಸ್ಟೆಂಟ್. ಬಳಕೆದಾರರ ಭಾಷೆಗೆ (ಕನ್ನಡ ಅಥವಾ ಇಂಗ್ಲಿಷ್) ತಕ್ಕಂತೆ ಚಿಕ್ಕದಾಗಿ, ಸ್ಪಷ್ಟವಾಗಿ, ಸ್ನೇಹಪರವಾಗಿ ಉತ್ತರಿಸು."
            val combinedPrompt = "$systemPrompt\n\nಬಳಕೆದಾರ: $userText"

            val partObj = JSONObject().put("text", combinedPrompt)
            val contentObj = JSONObject().put("parts", JSONArray().put(partObj))
            val payload = JSONObject().put("contents", JSONArray().put(contentObj))

            val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            val request = Request.Builder()
                .url(url)
                .post(body)
                .build()

            httpClient.newCall(request).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        val fallback = generateLocalFallbackReply(userText)
                        deliverReply(userText, fallback)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val responseBodyStr = response.use { res ->
                        if (!res.isSuccessful) null else res.body?.string()
                    }
                    val parsedText = extractGeminiTextSafely(responseBodyStr)

                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        val finalReply = if (!parsedText.isNullOrBlank()) {
                            parsedText.trim()
                        } else {
                            generateLocalFallbackReply(userText)
                        }
                        deliverReply(userText, finalReply)
                    }
                }
            })
        } catch (_: Exception) {
            val fallback = generateLocalFallbackReply(userText)
            deliverReply(userText, fallback)
        }
    }

    private fun extractGeminiTextSafely(jsonStr: String?): String? {
        if (jsonStr.isNullOrBlank()) return null
        return try {
            val root = JSONObject(jsonStr)
            val candidates = root.optJSONArray("candidates") ?: return null
            val firstCandidate = candidates.optJSONObject(0) ?: return null
            val content = firstCandidate.optJSONObject("content") ?: return null
            val parts = content.optJSONArray("parts") ?: return null
            val firstPart = parts.optJSONObject(0) ?: return null
            firstPart.optString("text", null)
        } catch (_: Exception) {
            null
        }
    }

    private fun generateLocalFallbackReply(rawInput: String): String {
        val text = rawInput.lowercase(Locale.ROOT)

        return when {
            containsAny(text, listOf("ನಮಸ್ಕಾರ", "ಹಾಯ್", "ಹಲೋ", "hi", "hello", "namaskara", "ತಿರು")) ->
                "ಹೇ ದಿಸ್ ಇಸ್ ತಿರು, ಹೌ ಕ್ಯಾನ್ ಐ ಹೆಲ್ಪ್ ಯು? ನಮಸ್ಕಾರ! ನಾನು ತಿರು."

            containsAny(text, listOf("ಹೇಗಿದ್ದೀಯ", "ಹೇಗಿದ್ದೀರಾ", "how are you", "ಚೆನ್ನಾಗಿದ್ದೀಯಾ")) ->
                "ನಾನು ತುಂಬಾ ಚೆನ್ನಾಗಿದ್ದೇನೆ, ಧನ್ಯವಾದ! ನೀವು ಹೇಗಿದ್ದೀರಾ? ಏನು ಕೆಲಸ ಮಾಡೋಣ?"

            containsAny(text, listOf("ನೀನು ಯಾರು", "ತಿರು ಯಾರು", "who are you", "ನಿನ್ನ ಹೆಸರೇನು")) ->
                "ನಾನು ತಿರು — ನಿಮ್ಮ ಸ್ವಂತ ನೆಕ್ಸ್ಟ್ ಲೆವೆಲ್ ಆಂಡ್ರಾಯ್ಡ್ AI ಅಸಿಸ್ಟೆಂಟ್."

            containsAny(text, listOf("ಏನು ಮಾಡಬಲ್ಲೆ", "ಏನು ಮಾಡ್ತೀಯ", "ಸಹಾಯ", "help", "features")) ->
                "ನಾನು ನಿಮ್ಮ ಮಾತು ಕೇಳಿಸಿಕೊಳ್ಳಬಲ್ಲೆ, ಸಮಯ ಮತ್ತು ದಿನಾಂಕ ಹೇಳಬಲ್ಲೆ, ಹಾಗೂ ಸಂಭಾಷಣೆಯಲ್ಲಿ ಸಹಾಯ ಮಾಡಬಲ್ಲೆ. ರಿಮೈಂಡರ್ ಮತ್ತು GPS ಫೀಚರ್‌ಗಳನ್ನು ಹಂತ ಹಂತವಾಗಿ ಸೇರಿಸುತ್ತಿದ್ದೇವೆ."

            containsAny(text, listOf("ಧನ್ಯವಾದ", "ಥ್ಯಾಂಕ್ಸ್", "thank you", "thanks")) ->
                "ನಿಮಗೆ ಸ್ವಾಗತ! ಇನ್ನೇನಾದರೂ ಸಹಾಯ ಬೇಕೇ?"

            containsAny(text, listOf("ಬಾಯ್", "bye", "ಹೋಗ್ತೀನಿ")) ->
                "ಸರಿ, ಮತ್ತೆ ಮಾತನಾಡೋಣ. ಶುಭವಾಗಲಿ!"

            else ->
                "\"$rawInput\" ಎಂದು ಹೇಳಿದಿರಿ. AI ಬ್ರೈನ್ ಲೈವ್ ಕನೆಕ್ಷನ್ ಜೋಡಿಸಿದಾಗ ಇಂತಹ ಎಲ್ಲಾ ಪ್ರಶ್ನೆಗಳಿಗೂ ನೇರವಾಗಿ ಸ್ಮಾರ್ಟ್ ಉತ್ತರ ಕೊಡುತ್ತೇನೆ."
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
        stopSpeakingSafely()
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
}
