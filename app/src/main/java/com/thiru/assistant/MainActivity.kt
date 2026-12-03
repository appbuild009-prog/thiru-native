package com.thiru.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var isTtsReady = false
    private var isListening = false

    private lateinit var tvStatus: TextView
    private lateinit var tvResult: TextView
    private lateinit var btnListen: Button

    private val conversationHistory = mutableListOf<String>()

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            startListening()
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

        textToSpeech = TextToSpeech(this, this)
        setupSpeechRecognizer()

        updateState(
            status = "ತಿರು ಸಿದ್ಧವಾಗಿದೆ",
            result = "ಮಾತನಾಡಿ ಬಟನ್ ಒತ್ತಿ ನಿಮ್ಮ ಪ್ರಶ್ನೆ ಕೇಳಿ.",
            speakText = null
        )

        btnListen.setOnClickListener {
            if (isListening) {
                stopListening()
            } else {
                checkPermissionAndListen()
            }
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val kannadaResult = textToSpeech?.setLanguage(Locale("kn", "IN"))
            if (kannadaResult == TextToSpeech.LANG_MISSING_DATA ||
                kannadaResult == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                textToSpeech?.language = Locale.getDefault()
            }
            isTtsReady = true
        }
    }

    private fun checkPermissionAndListen() {
        val permissionStatus = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        )
        if (permissionStatus == PackageManager.PERMISSION_GRANTED) {
            startListening()
        } else {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun setupSpeechRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            tvStatus.text = "ಸ್ಪೀಚ್ ಸೇವೆ ಲಭ್ಯವಿಲ್ಲ"
            btnListen.isEnabled = false
            return
        }

        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListening = true
                    btnListen.text = "ನಿಲ್ಲಿಸಿ"
                    tvStatus.text = "ತಿರು ಕೇಳಿಸಿಕೊಳ್ಳುತ್ತಿದೆ... ಮಾತನಾಡಿ"
                }

                override fun onBeginningOfSpeech() {
                    tvStatus.text = "ಮಾತು ಕೇಳುತ್ತಿದೆ..."
                }

                override fun onRmsChanged(rmsdB: Float) {}

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    isListening = false
                    btnListen.text = "ಮಾತನಾಡಿ"
                    tvStatus.text = "ತಿರು ಯೋಚಿಸುತ್ತಿದೆ..."
                }

                override fun onError(error: Int) {
                    isListening = false
                    btnListen.text = "ಮಾತನಾಡಿ"
                    val errorMsg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "ಮಾತು ಸ್ಪಷ್ಟವಾಗಿ ಕೇಳಿಸಲಿಲ್ಲ, ಮತ್ತೆ ಪ್ರಯತ್ನಿಸಿ."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "ಯಾವುದೇ ಮಾತು ಕೇಳಿಸಲಿಲ್ಲ, ಮತ್ತೆ ಪ್ರಯತ್ನಿಸಿ."
                        SpeechRecognizer.ERROR_NETWORK,
                        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "ನೆಟ್‌ವರ್ಕ್ ಸಮಸ್ಯೆ ಇದೆ, ಸ್ವಲ್ಪ ಸಮಯ ಬಿಟ್ಟು ಪ್ರಯತ್ನಿಸಿ."
                        SpeechRecognizer.ERROR_AUDIO -> "ಆಡಿಯೋ ರೆಕಾರ್ಡಿಂಗ್‌ನಲ್ಲಿ ತೊಂದರೆ ಇದೆ."
                        else -> "ಧ್ವನಿ ಗುರುತಿಸುವಲ್ಲಿ ಸಮಸ್ಯೆ ಬಂದಿದೆ (ಕೋಡ್: $error)."
                    }
                    updateState(
                        status = "ಮತ್ತೆ ಪ್ರಯತ್ನಿಸಿ",
                        result = errorMsg,
                        speakText = errorMsg
                    )
                }

                override fun onResults(results: Bundle?) {
                    isListening = false
                    btnListen.text = "ಮಾತನಾಡಿ"
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val userText = matches?.firstOrNull()?.trim().orEmpty()

                    if (userText.isEmpty()) {
                        updateState(
                            status = "ಮತ್ತೆ ಪ್ರಯತ್ನಿಸಿ",
                            result = "ಯಾವುದೇ ಪದಗಳು ಸಿಗಲಿಲ್ಲ.",
                            speakText = "ದಯವಿಟ್ಟು ಮತ್ತೆ ಮಾತನಾಡಿ."
                        )
                        return
                    }

                    tvStatus.text = "ತಿರು ಯೋಚಿಸುತ್ತಿದೆ..."
                    val reply = generateThiruReply(userText)
                    recordTurn(userText, reply)

                    updateState(
                        status = "ತಿರು ಉತ್ತರ",
                        result = "ನೀವು: $userText\n\nತಿರು: $reply",
                        speakText = reply
                    )
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                    if (!partial.isNullOrBlank()) {
                        tvResult.text = "ಕೇಳಿಸುತ್ತಿರುವುದು: $partial"
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
    }

    private fun startListening() {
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
        speechRecognizer?.startListening(intent)
    }

    private fun stopListening() {
        speechRecognizer?.stopListening()
        isListening = false
        btnListen.text = "ಮಾತನಾಡಿ"
        tvStatus.text = "ತಿರು ಸಿದ್ಧವಾಗಿದೆ"
    }

    private fun generateThiruReply(rawInput: String): String {
        val text = rawInput.lowercase(Locale.ROOT)

        return when {
            containsAny(text, listOf("ನಮಸ್ಕಾರ", "ಹಾಯ್", "ಹಲೋ", "hi", "hello", "namaskara")) ->
                "ನಮಸ್ಕಾರ! ನಾನು ತಿರು. ಇಂದು ನಾನು ನಿಮಗೆ ಹೇಗೆ ಸಹಾಯ ಮಾಡಲಿ?"

            containsAny(text, listOf("ಹೇಗಿದ್ದೀಯ", "ಹೇಗಿದ್ದೀರಾ", "how are you", "ಚೆನ್ನಾಗಿದ್ದೀಯಾ")) ->
                "ನಾನು ತುಂಬಾ ಚೆನ್ನಾಗಿದ್ದೇನೆ, ಧನ್ಯವಾದ! ನೀವು ಹೇಗಿದ್ದೀರಾ? ಏನು ಕೆಲಸ ಮಾಡೋಣ?"

            containsAny(text, listOf("ಸಮಯ", "ಟೈಮ್", "time", "ಎಷ್ಟು ಗಂಟೆ")) -> {
                val currentTime = SimpleDateFormat("hh:mm a", Locale("kn", "IN")).format(Date())
                "ಈಗಿನ ಸಮಯ $currentTime."
            }

            containsAny(text, listOf("ದಿನಾಂಕ", "ತಾರೀಕು", "date", "ಇವತ್ತು ಯಾವ ದಿನ")) -> {
                val currentDate = SimpleDateFormat("dd MMMM yyyy, EEEE", Locale("kn", "IN")).format(Date())
                "ಇವತ್ತಿನ ದಿನಾಂಕ $currentDate."
            }

            containsAny(text, listOf("ನೀನು ಯಾರು", "ತಿರು ಯಾರು", "who are you", "ನಿನ್ನ ಹೆಸರೇನು")) ->
                "ನಾನು ತಿರು — ನಿಮ್ಮ ಸ್ವಂತ ನೇಟಿವ್ ಆಂಡ್ರಾಯ್ಡ್ AI ಅಸಿಸ್ಟೆಂಟ್. ಹಂತ ಹಂತವಾಗಿ ಇನ್ನಷ್ಟು ಸ್ಮಾರ್ಟ್ ಆಗುತ್ತಿದ್ದೇನೆ."

            containsAny(text, listOf("ಏನು ಮಾಡಬಲ್ಲೆ", "ಏನು ಮಾಡ್ತೀಯ", "ಸಹಾಯ", "help", "features")) ->
                "ನಾನು ನಿಮ್ಮ ಮಾತು ಕೇಳಿಸಿಕೊಳ್ಳಬಲ್ಲೆ, ಸಮಯ ಮತ್ತು ದಿನಾಂಕ ಹೇಳಬಲ್ಲೆ, ಹಾಗೂ ಸಂಭಾಷಣೆಯಲ್ಲಿ ಸಹಾಯ ಮಾಡಬಲ್ಲೆ. ಮುಂದಿನ ದಿನಗಳಲ್ಲಿ ರಿಮೈಂಡರ್ ಮತ್ತು ಹೆಚ್ಚಿನ ಫೀಚರ್‌ಗಳು ಬರುತ್ತವೆ."

            containsAny(text, listOf("ಧನ್ಯವಾದ", "ಥ್ಯಾಂಕ್ಸ್", "thank you", "thanks")) ->
                "ನಿಮಗೆ ಸ್ವಾಗತ! ಇನ್ನೇನಾದರೂ ಸಹಾಯ ಬೇಕೇ?"

            containsAny(text, listOf("ಬಾಯ್", "bye", "ಹೋಗ್ತೀನಿ")) ->
                "ಸರಿ, ಮತ್ತೆ ಮಾತನಾಡೋಣ. ಶುಭವಾಗಲಿ!"

            else ->
                "\"$rawInput\" ಎಂದು ಹೇಳಿದಿರಿ. ಇದರ ಬಗ್ಗೆ ಇನ್ನಷ್ಟು ವಿವರವಾಗಿ ಹೇಳಿದರೆ ನಾನು ಸರಿಯಾಗಿ ಉತ್ತರಿಸಲು ಸಹಾಯ ಮಾಡಬಲ್ಲೆ."
        }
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
        tvStatus.text = status
        tvResult.text = result
        if (!speakText.isNullOrBlank()) {
            speak(speakText)
        }
    }

    private fun speak(text: String) {
        if (isTtsReady) {
            textToSpeech?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "thiru_utterance")
        }
    }

    override fun onDestroy() {
        speechRecognizer?.destroy()
        speechRecognizer = null
        textToSpeech?.stop()
        textToSpeech?.shutdown()
        textToSpeech = null
        super.onDestroy()
    }
}
