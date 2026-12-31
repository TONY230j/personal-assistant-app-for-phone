package com.dayassistant

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.TileService
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow

enum class Lang(val label: String, val short: String, val tag: String) { ENGLISH("English", "EN", "en-IN"), TELUGU("Telugu", "TE", "te-IN"), HINDI("Hindi", "HI", "hi-IN") }

/** Listens inside the app and shows the words while you speak. The phone's own speech service does the work. */
class Voice(private val c: Context, private val heard: (String) -> Unit, private val fallback: () -> Unit) : RecognitionListener {
    private var rec: SpeechRecognizer? = null; private var tts: TextToSpeech? = null; private var ttsReady = false; private var plain = false; private var lang = "en-IN"
    private var next: String? = null

    fun start() {
        tts?.stop(); if (lang != language.value.tag) { lang = language.value.tag; plain = false }
        if (!SpeechRecognizer.isRecognitionAvailable(c)) return fallback()
        rec?.destroy(); note.value = ""
        rec = SpeechRecognizer.createSpeechRecognizer(c).also { it.setRecognitionListener(this); it.startListening(intent(if (plain) null else lang)) }
        now.value = ""
    }
    fun stop() { rec?.stopListening() }
    fun close() { rec?.destroy(); rec = null; now.value = null; tts?.shutdown(); tts = null }
    fun say(t: String) {
        val s = t.substringBefore("\n\nSources").replace(Regex("https?://\\S+|\\[\\d+]|•"), "").take(1200)
        if (ttsReady) { tts?.speak(s, TextToSpeech.QUEUE_FLUSH, null, "a"); return }
        next = s
        if (tts == null) tts = TextToSpeech(c) { ok -> if (ok == TextToSpeech.SUCCESS) { ttsReady = true; tts?.language = Locale.forLanguageTag("en-IN"); next?.let(::say) } }
    }

    override fun onPartialResults(b: Bundle?) { b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { now.value = it } }
    override fun onResults(b: Bundle?) {
        now.value = null; val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
        if (t.isEmpty()) note.value = "I heard nothing. Tap Speak and try again." else heard(Native.latin(t))
    }
    override fun onError(e: Int) {
        now.value = null
        when (e) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> note.value = "I heard nothing. Tap Speak and try again."
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> note.value = "The phone's speech service has no internet. Please type, or try again."
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> if (!plain) { plain = true; start(); if (lang != "en-IN") note.value = "Your phone's speech service does not have ${language.value.label}. In Google voice typing settings you may be able to add it." } else fallback()
            SpeechRecognizer.ERROR_AUDIO -> note.value = "The microphone is busy in another app."
            else -> fallback()
        }
    }
    override fun onReadyForSpeech(b: Bundle?) = Unit
    override fun onBeginningOfSpeech() = Unit
    override fun onRmsChanged(v: Float) = Unit
    override fun onBufferReceived(b: ByteArray?) = Unit
    override fun onEndOfSpeech() = Unit
    override fun onEvent(t: Int, b: Bundle?) = Unit

    companion object {
        val now = MutableStateFlow<String?>(null) // null = not listening
        val note = MutableStateFlow("")
        val wanted = MutableStateFlow(0)
        const val SPEAK = "com.dayassistant.SPEAK"
        val language = MutableStateFlow(Lang.ENGLISH)
        fun load(c: Context) { language.value = Lang.entries.find { it.name == c.getSharedPreferences("look", Context.MODE_PRIVATE).getString("lang", null) } ?: Lang.ENGLISH }
        fun choose(c: Context, l: Lang) { c.getSharedPreferences("look", Context.MODE_PRIVATE).edit().putString("lang", l.name).apply(); language.value = l }
        fun intent(tag: String? = language.value.tag): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true).putExtra(RecognizerIntent.EXTRA_PROMPT, "What should I do?").apply { if (tag != null) putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag) }
    }
}

/** A "Speak" button for the panel you pull down from the top of the phone. */
class SpeakTile : TileService() {
    override fun onClick() {
        val i = Intent(this, MainActivity::class.java).setAction(Voice.SPEAK).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 7, i, PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") startActivityAndCollapse(i)
    }
}
