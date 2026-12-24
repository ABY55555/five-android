import java.util.Locale

data class SpeechMatchResult(
    val command: String?,
    val targetAppAlias: String? = null,
    val confidence: Float,
    val needsAiFallback: Boolean
)

object FiveSpeechMatcher {
    private val appAliases = mapOf(
        "whatsapp" to "com.whatsapp",
        "whats app" to "com.whatsapp",
        "what's app" to "com.whatsapp",
        "instagram" to "com.instagram.android",
        "insta" to "com.instagram.android",
        "youtube" to "com.google.android.youtube",
        "yt" to "com.google.android.youtube",
        "chrome" to "com.android.chrome",
        "browser" to "com.android.chrome",
        "settings" to "com.android.settings",
        "camera" to "camera"
    )

    fun normalizeTranscript(raw: String): String {
        var text = raw.lowercase(Locale.ROOT).trim()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")

        // Fix common SpeechRecognizer phonetic drifts
        text = text
            .replace("open real section", "open reels")
            .replace("open real", "open reels")
            .replace("real section", "reels")
            .replace("next real", "next reel")
            .replace("previous real", "previous reel")
            .replace("scroll down real", "next reel")
        return text
    }

    fun matchLocalShortcut(rawTranscript: String): SpeechMatchResult {
        val text = normalizeTranscript(rawTranscript)
        if (text.isBlank()) {
            return SpeechMatchResult(null, null, 0f, false)
        }

        // Exact high-confidence instant shortcuts
        when (text) {
            "open reels", "reels", "go to reels" ->
                return SpeechMatchResult("OPEN_REELS", "com.instagram.android", 0.98f, false)
            "next reel", "scroll down", "swipe up" ->
                return SpeechMatchResult("SWIPE_DOWN_FEED", null, 0.96f, false)
            "previous reel", "scroll up", "swipe down" ->
                return SpeechMatchResult("SWIPE_UP_FEED", null, 0.96f, false)
            "go home", "home screen" ->
                return SpeechMatchResult("HOME", null, 0.98f, false)
            "go back", "back" ->
                return SpeechMatchResult("BACK", null, 0.98f, false)
            "stop", "cancel", "five stop" ->
                return SpeechMatchResult("CANCEL_AGENT", null, 0.99f, false)
        }

        // App alias matching for "open <app>"
        if (text.startsWith("open ")) {
            val appQuery = text.removePrefix("open ").trim()
            appAliases[appQuery]?.let { pkg ->
                return SpeechMatchResult("OPEN_APP", pkg, 0.95f, false)
            }
            val partial = appAliases.entries.firstOrNull { appQuery.contains(it.key) }
            if (partial != null) {
                return SpeechMatchResult("OPEN_APP", partial.value, 0.85f, false)
            }
        }

        // Fall back to Universal AI Agent only when needed
        return SpeechMatchResult(null, null, 0.35f, true)
    }
}
