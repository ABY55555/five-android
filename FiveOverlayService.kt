import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.SearchManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlin.math.abs

class FiveOverlayService : Service() {

    companion object {
        const val ACTION_START = "com.aby.five_android.OVERLAY_START"
        const val ACTION_STOP = "com.aby.five_android.OVERLAY_STOP"
        private const val CHANNEL_ID = "five_background_channel"
        private const val NOTIF_ID = 5001

        @Volatile
        var isRunning: Boolean = false
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var bubbleView: View? = null
    private var bubbleBg: GradientDrawable? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false
    private var handsFreeEnabled = false

    private val restartRunnable = Runnable {
        if (handsFreeEnabled && isRunning && !isListening) {
            startListeningInternal()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannel()
        startAsForeground()
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startAsForeground()
        if (canDrawOverlays()) {
            showBubble()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        handsFreeEnabled = false
        mainHandler.removeCallbacks(restartRunnable)
        stopListeningInternal()
        destroyRecognizer()
        removeBubble()
        releaseWakeLock()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // Runs ONLY when you swipe FIVE away from Recents (NOT when switching to WhatsApp/YouTube)
        try {
            FiveAccessibilityService.instance?.disableForPayments()
        } catch (_: Exception) {}
        try {
            stopService(Intent(this, FiveScreenCaptureService::class.java))
        } catch (_: Exception) {}
        stopSelf()
    }
    
    private fun canDrawOverlays(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "FIVE Background Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps FIVE hands-free floating control active over other apps"
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPending = PendingIntent.getActivity(this, 0, openIntent, piFlags)

        val stopIntent = Intent(this, FiveOverlayService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(this, 1, stopIntent, piFlags)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("FIVE floating control")
            .setContentText("Tap 5 orb for Hands-Free • Long-press to open app")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun startAsForeground() {
        val notification = buildNotification()
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasMic) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FIVE::BackgroundLock").apply {
                setReferenceCounted(false)
                acquire(60 * 60 * 1000L)
            }
        } catch (_: Exception) {}
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
        wakeLock = null
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private fun updateBubbleVisual() {
        val active = handsFreeEnabled || isListening
        val strokeColor = if (active) "#FFF59E0B" else "#FF60A5FA"
        val bgColor = if (active) "#F21E1B0A" else "#E60B1021"
        bubbleBg?.setColor(Color.parseColor(bgColor))
        bubbleBg?.setStroke(dp(if (active) 3 else 2), Color.parseColor(strokeColor))
    }

    private fun showBubble() {
        if (bubbleView != null) return
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val size = dp(56)
        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            size,
            size,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(220)
        }

        val container = FrameLayout(this)
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#E60B1021"))
            setStroke(dp(2), Color.parseColor("#FF60A5FA"))
        }
        bubbleBg = bg
        container.background = bg
        container.elevation = dp(8).toFloat()

        val label = TextView(this).apply {
            text = "5"
            setTextColor(Color.parseColor("#FFF8FAFC"))
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        container.addView(
            label,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    params.x = initialX + dx
                    params.y = initialY + dy
                    try {
                        windowManager?.updateViewLayout(container, params)
                    } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        toggleHandsFree()
                    }
                    true
                }
                else -> false
            }
        }

        container.setOnLongClickListener {
            disableHandsFree(showToast = false)
            val openIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            startActivity(openIntent)
            true
        }

        try {
            windowManager?.addView(container, params)
            bubbleView = container
        } catch (_: Exception) {}
    }

    private fun removeBubble() {
        try {
            bubbleView?.let { windowManager?.removeView(it) }
        } catch (_: Exception) {}
        bubbleView = null
        bubbleBg = null
    }

    private fun toast(msg: String) {
        mainHandler.post {
            Toast.makeText(applicationContext, "FIVE: $msg", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleHandsFree() {
        mainHandler.post {
            if (handsFreeEnabled) {
                disableHandsFree(showToast = true)
            } else {
                enableHandsFree()
            }
        }
    }

    private fun enableHandsFree() {
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            toast("Allow Microphone permission in Settings")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("Speech recognition unavailable")
            return
        }
        handsFreeEnabled = true
        updateBubbleVisual()
        toast("Hands-Free ON")
        startListeningInternal()
    }

    private fun disableHandsFree(showToast: Boolean) {
        handsFreeEnabled = false
        mainHandler.removeCallbacks(restartRunnable)
        stopListeningInternal()
        updateBubbleVisual()
        if (showToast) toast("Hands-Free OFF")
    }

    private fun scheduleRestart(delayMs: Long) {
        mainHandler.removeCallbacks(restartRunnable)
        if (handsFreeEnabled && isRunning) {
            mainHandler.postDelayed(restartRunnable, delayMs)
        }
    }

    private fun startListeningInternal() {
        if (!handsFreeEnabled || !isRunning || isListening) return
        ensureRecognizer()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        try {
            isListening = true
            updateBubbleVisual()
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            isListening = false
            updateBubbleVisual()
            scheduleRestart(1200L)
        }
    }

    private fun stopListeningInternal() {
        isListening = false
        updateBubbleVisual()
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
        } catch (_: Exception) {}
    }

    private fun ensureRecognizer() {
        if (speechRecognizer != null) return
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    isListening = false
                    updateBubbleVisual()
                }
                override fun onError(error: Int) {
                    isListening = false
                    updateBubbleVisual()
                    when (error) {
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                            disableHandsFree(showToast = false)
                            toast("Allow Microphone permission in Settings")
                        }
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                            scheduleRestart(400L)
                        }
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                        SpeechRecognizer.ERROR_CLIENT -> {
                            destroyRecognizer()
                            scheduleRestart(1000L)
                        }
                        SpeechRecognizer.ERROR_AUDIO -> {
                            // Another app or call may be holding the mic; retry gently
                            scheduleRestart(2500L)
                        }
                        else -> {
                            scheduleRestart(900L)
                        }
                    }
                }
                override fun onResults(results: Bundle?) {
                    isListening = false
                    updateBubbleVisual()
                    val heard = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                    if (!heard.isNullOrEmpty()) {
                        executeSpokenCommand(heard)
                    }
                    scheduleRestart(650L)
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
    }

    private fun destroyRecognizer() {
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        speechRecognizer = null
    }

    private fun executeSpokenCommand(raw: String) {
        val lower = raw.lowercase().trim()
        val svc = FiveAccessibilityService.instance

        // 0. Voice pause for Hands-Free
        if (lower == "stop listening" || lower == "pause listening" || lower == "go to sleep" || lower == "sleep") {
            disableHandsFree(showToast = true)
            return
        }

        // 1. Scroll / Navigation
        when {
            lower.contains("scroll down") || lower == "down" -> {
                val ok = svc?.scroll(true) == true
                toast(if (ok) "Scrolled down" else "Enable FIVE in Accessibility")
                return
            }
            lower.contains("scroll up") || lower == "up" -> {
                val ok = svc?.scroll(false) == true
                toast(if (ok) "Scrolled up" else "Enable FIVE in Accessibility")
                return
            }
            lower == "back" || lower.contains("go back") || lower.contains("close") -> {
                val ok = svc?.performNav("back") == true
                toast(if (ok) "Back" else "Enable FIVE in Accessibility")
                return
            }
            lower == "home" || lower.contains("go home") -> {
                val ok = svc?.performNav("home") == true
                toast(if (ok) "Home" else "Enable FIVE in Accessibility")
                return
            }
            lower.contains("recents") || lower.contains("recent apps") -> {
                svc?.performNav("recents")
                return
            }
            lower.contains("notification") -> {
                svc?.performNav("notifications")
                return
            }
            lower.contains("read screen") -> {
                val txt = svc?.readScreenText()?.take(80)?.replace("\n", " | ")
                toast(if (!txt.isNullOrBlank()) txt else "Nothing readable on screen")
                return
            }
        }

        // 2. YouTube search
        if (lower.startsWith("search youtube") || lower.startsWith("youtube search") ||
            (lower.contains("youtube") && lower.contains("search"))
        ) {
            val q = lower
                .replace("open youtube and search", "")
                .replace("search youtube for", "")
                .replace("search youtube", "")
                .replace("youtube search", "")
                .replace("on youtube", "")
                .replace("search", "")
                .trim()
            if (q.isNotEmpty()) {
                launchYouTubeSearch(q)
                return
            }
        }

        // 3. Type message
        val typePrefixes = listOf("type ", "write ", "message ")
        for (p in typePrefixes) {
            if (lower.startsWith(p)) {
                val text = raw.substring(p.length).trim()
                val ok = svc?.typeTextIntoFocusedOrInput(text) == true
                toast(if (ok) "Typed: $text" else "No text box found")
                return
            }
        }

        // 4. Explicit Send (safety: only triggers when user says "send message" or "tap send")
        if (lower == "tap send" || lower == "send message" || lower == "confirm send") {
            val ok = svc?.clickSendButton() == true
            toast(if (ok) "Sent" else "Send button not found")
            return
        }

        // 5. Ordinal tap ("open the third chat", "play first video", "tap 2nd")
        val ordinalMap = listOf(
            listOf("first", "1st", "one", " 1 ") to 1,
            listOf("second", "2nd", "two", " 2 ") to 2,
            listOf("third", "3rd", "three", " 3 ") to 3,
            listOf("fourth", "4th", "four", " 4 ") to 4,
            listOf("fifth", "5th", "five", " 5 ") to 5
        )
        if (lower.contains("chat") || lower.contains("video") || lower.contains("result") ||
            lower.contains("first") || lower.contains("second") || lower.contains("third") ||
            lower.contains("1st") || lower.contains("2nd") || lower.contains("3rd")
        ) {
            val padded = " $lower "
            for ((words, idx) in ordinalMap) {
                if (words.any { padded.contains(it) }) {
                    val ok = svc?.clickNthItem(idx) == true
                    toast(if (ok) "Opened #$idx" else "Couldn't open #$idx")
                    return
                }
            }
        }

        // 6. Open app or tap chat/text by name
        if (lower.startsWith("open ") || lower.startsWith("tap ") || lower.startsWith("click ")) {
            val cleaned = raw
                .replace(Regex("^(open|tap|click)\\s+(the\\s+)?", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s+chat$", RegexOption.IGNORE_CASE), "")
                .trim()

            // First try tapping on the CURRENT screen (e.g. "open Aby chat" while inside WhatsApp)
            if (svc != null && svc.clickByText(cleaned)) {
                toast("Tapped $cleaned")
                return
            }
            // Otherwise try launching an installed app (e.g. "open WhatsApp")
            if (openAppByName(cleaned)) {
                toast("Opening $cleaned")
                return
            }
            toast("Couldn't find: $cleaned")
            return
        }

        toast("Heard: $raw")
    }

    private fun launchYouTubeSearch(query: String) {
        val ytIntent = Intent(Intent.ACTION_SEARCH).apply {
            setPackage("com.google.android.youtube")
            putExtra("query", query)
            putExtra(SearchManager.QUERY, query)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        try {
            startActivity(ytIntent)
            toast("YouTube: $query")
        } catch (_: Exception) {
            val web = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(query))
            ).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK }
            startActivity(web)
        }
    }

    private fun openAppByName(name: String): Boolean {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(intent, 0)
        val lower = name.lowercase()
        val match = apps.firstOrNull {
            it.loadLabel(pm).toString().lowercase() == lower
        } ?: apps.firstOrNull {
            val label = it.loadLabel(pm).toString().lowercase()
            label.contains(lower) || it.activityInfo.packageName.lowercase().contains(lower)
        } ?: return false
        val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: return false
        launch.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        startActivity(launch)
        return true
    }
}
