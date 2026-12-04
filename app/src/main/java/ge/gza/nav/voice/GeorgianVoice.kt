package ge.gza.nav.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Speaks Georgian prompts through whichever installed text-to-speech engine supports
 * Georgian: the default engine if it does, otherwise the first other engine that does
 * (for example RHVoice, which has a free Georgian voice). Prompts duck the car's music.
 * All public methods may be called from any thread.
 */
class GeorgianVoice(private val context: Context) {

    enum class Status { LOADING, READY, NO_GEORGIAN }

    fun interface Listener {
        fun onVoiceStatus(status: Status)
    }

    private val georgian: Locale = Locale.Builder().setLanguage("ka").setRegion("GE").build()
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val prefs = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
    private val listeners = CopyOnWriteArraySet<Listener>()

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { }
        .build()

    // Main-thread state.
    private var tts: TextToSpeech? = null
    private var searching = false
    private val candidates = ArrayDeque<String>()
    private var engineLabels: Map<String, String> = emptyMap()
    private var pendingUtterances = 0
    private var nextId = 0

    @Volatile
    var status: Status = Status.LOADING
        private set

    /** Name of the engine in use, e.g. "RHVoice". */
    @Volatile
    var engineName: String = ""
        private set

    var muted: Boolean
        get() = prefs.getBoolean("muted", false)
        set(value) {
            prefs.edit().putBoolean("muted", value).apply()
            if (value) main.post { tts?.stop() }
        }

    fun addListener(listener: Listener) {
        listeners += listener
        listener.onVoiceStatus(status)
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    /** Finds a Georgian voice. Call again after the user installs one. */
    fun start(forceRescan: Boolean = false) {
        main.post { startOnMain(forceRescan) }
    }

    fun speak(text: String) {
        main.post { speakOnMain(text) }
    }

    private fun startOnMain(forceRescan: Boolean) {
        if (searching) return
        if (tts != null && status == Status.READY && !forceRescan) return
        tts?.shutdown()
        tts = null
        searching = true
        setStatus(Status.LOADING)
        lateinit var probe: TextToSpeech
        probe = TextToSpeech(context) { result -> main.post { onDefaultEngineReady(probe, result) } }
    }

    private fun speakOnMain(text: String) {
        val engine = tts
        if (engine == null || status != Status.READY || muted) return
        if (pendingUtterances++ == 0) audio.requestAudioFocus(focusRequest)
        val result = engine.speak(text, TextToSpeech.QUEUE_ADD, null, "gza-${nextId++}")
        if (result != TextToSpeech.SUCCESS) utteranceFinished()
    }

    private fun onDefaultEngineReady(probe: TextToSpeech, result: Int) {
        if (result == TextToSpeech.SUCCESS && supportsGeorgian(probe)) {
            engineLabels = probe.engines.associate { it.name to it.label }
            use(probe, probe.defaultEngine)
            return
        }
        val engines = runCatching { probe.engines }.getOrDefault(emptyList())
        engineLabels = engines.associate { it.name to it.label }
        val default = runCatching { probe.defaultEngine }.getOrNull()
        probe.shutdown()
        candidates.clear()
        // RHVoice first: it is the free engine most likely to have Georgian.
        engines.map { it.name }
            .filter { it != default }
            .sortedByDescending { it.contains("rhvoice", ignoreCase = true) }
            .forEach { candidates.addLast(it) }
        tryNextEngine()
    }

    private fun tryNextEngine() {
        val name = candidates.removeFirstOrNull()
        if (name == null) {
            searching = false
            setStatus(Status.NO_GEORGIAN)
            return
        }
        lateinit var candidate: TextToSpeech
        candidate = TextToSpeech(context, { result ->
            main.post {
                if (result == TextToSpeech.SUCCESS && supportsGeorgian(candidate)) {
                    use(candidate, name)
                } else {
                    candidate.shutdown()
                    tryNextEngine()
                }
            }
        }, name)
    }

    private fun supportsGeorgian(engine: TextToSpeech): Boolean =
        runCatching { engine.isLanguageAvailable(georgian) >= TextToSpeech.LANG_AVAILABLE }.getOrDefault(false)

    private fun use(engine: TextToSpeech, name: String?) {
        engine.setLanguage(georgian)
        engine.setAudioAttributes(attributes)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                main.post { utteranceFinished() }
            }

            @Deprecated("Deprecated in Android")
            override fun onError(utteranceId: String?) {
                main.post { utteranceFinished() }
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                main.post { utteranceFinished() }
            }
        })
        tts = engine
        engineName = engineLabels[name] ?: name.orEmpty()
        searching = false
        Log.i(TAG, "Georgian voice: $engineName")
        setStatus(Status.READY)
    }

    private fun utteranceFinished() {
        pendingUtterances = (pendingUtterances - 1).coerceAtLeast(0)
        if (pendingUtterances == 0) audio.abandonAudioFocusRequest(focusRequest)
    }

    private fun setStatus(s: Status) {
        status = s
        listeners.forEach { it.onVoiceStatus(s) }
    }

    private companion object {
        const val TAG = "GeorgianVoice"
    }
}
