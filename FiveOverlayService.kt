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
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

class FiveOverlayService : Service() {

    companion object {
        const val ACTION_START = "com.aby.five_android.OVERLAY_START"
        const val ACTION_STOP = "com.aby.five_android.OVERLAY_STOP"
        private const val CHANNEL_ID = "five_background_channel"
        private const val NOTIF_ID = 5001
        private const val MAX_AGENT_STEPS = 10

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

    // Phase C: Universal AI Agent loop state
    private val agentExecutor = Executors.newSingleThreadExecutor()
    private val agentRunning = AtomicBoolean(false)
    private val agentCancelled = AtomicBoolean(false)
    private var pendingConfirmAction: JSONObject? = null
    private var pendingConfirmGoal: String? = null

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
        cancelActiveAgent()
        agentExecutor.shutdownNow()
        mainHandler.removeCallbacks(restartRunnable)
        stopListeningInternal()
        destroyRecognizer()
        removeBubble()
        releaseWakeLock()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        try {
            FiveAccessibilityService.instance?.disableForPayments()
        } catch (_: Exception) {}
        try {
            stopService(Intent(this, FiveScreenCaptureService::class.java))
        } catch (_: Exception) {}
        stopSelf()
    }

    private fun cancelActiveAgent() {
        agentCancelled.set(true)
        pendingConfirmAction = null
        pendingConfirmGoal = null
        try {
            FiveApiClient.cancelActiveRequest()
        } catch (_: Exception) {}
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
        val active = handsFreeEnabled || isListening || agentRunning.get()
        val strokeColor = when {
            agentRunning.get() -> "#FF38BDF8"
            active -> "#FFF59E0B"
            else -> "#FF60A5FA"
        }
        val bgColor = when {
            agentRunning.get() -> "#F2082032"
            active -> "#F21E1B0A"
            else -> "#E60B1021"
        }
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
                        if (agentRunning.get() || FiveApiClient.isRequestInFlight()) {
                            cancelActiveAgent()
                            toast("Task cancelled")
                        } else {
                            toggleHandsFree()
                        }
                    }
                    true
                }
                else -> false
            }
        }

        container.setOnLongClickListener {
            cancelActiveAgent()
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
        val lower = FiveSpeechMatcher.normalizeTranscript(raw)
        val svc = FiveAccessibilityService.instance

        // 0. Voice pause / cancel
        if (lower == "stop listening" || lower == "pause listening" || lower == "go to sleep" || lower == "sleep") {
            cancelActiveAgent()
            disableHandsFree(showToast = true)
            return
        }
        if (lower == "stop task" || lower == "cancel task" || lower == "stop" || lower == "cancel" || lower == "five stop") {
            if (agentRunning.get() || pendingConfirmAction != null || FiveApiClient.isRequestInFlight()) {
                cancelActiveAgent()
                toast("Cancelled")
                return
            }
        }

        // 0b. Handle pending safety confirmation
        val pending = pendingConfirmAction
        if (pending != null) {
            if (lower == "yes" || lower == "confirm" || lower == "confirm send" || lower == "yes send" || lower == "go ahead" || lower == "do it") {
                pendingConfirmAction = null
                val goal = pendingConfirmGoal
                pendingConfirmGoal = null
                agentExecutor.execute {
                    val outcome = executeAgentAction(pending)
                    toast(outcome)
                    if (!goal.isNullOrBlank()) {
                        toast("Done")
                    }
                }
                return
            }
            if (lower == "no" || lower == "dont" || lower == "nope" || lower == "abort") {
                pendingConfirmAction = null
                pendingConfirmGoal = null
                toast("Action cancelled")
                return
            }
        }

        // 0c. Check FiveSpeechMatcher high-confidence instant shortcuts
        val matched = FiveSpeechMatcher.matchLocalShortcut(raw)
        if (!matched.needsAiFallback && matched.command != null) {
            when (matched.command) {
                "CANCEL_AGENT" -> {
                    cancelActiveAgent()
                    toast("Cancelled")
                    return
                }
                "OPEN_REELS" -> {
                    val ok = svc?.clickByText("Reels") == true
                    toast(if (ok) "Opened Reels" else "Couldn't find Reels tab")
                    return
                }
                "SWIPE_DOWN_FEED" -> {
                    val ok = svc?.swipeDirection("up") == true
                    toast(if (ok) "Scrolled down" else "Enable FIVE in Accessibility")
                    return
                }
                "SWIPE_UP_FEED" -> {
                    val ok = svc?.swipeDirection("down") == true
                    toast(if (ok) "Scrolled up" else "Enable FIVE in Accessibility")
                    return
                }
                "HOME" -> {
                    val ok = svc?.performNav("home") == true
                    toast(if (ok) "Home" else "Enable FIVE in Accessibility")
                    return
                }
                "BACK" -> {
                    val ok = svc?.performNav("back") == true
                    toast(if (ok) "Back" else "Enable FIVE in Accessibility")
                    return
                }
                "OPEN_APP" -> {
                    val pkg = matched.targetAppAlias
                    if (!pkg.isNullOrBlank()) {
                        val sec = FiveSecurityGuard.evaluate("openApp", pkg, raw)
                        if (sec.decision == SecurityDecision.HARD_BLOCK) {
                            toast(sec.reason)
                            return
                        }
                        if (pkg != "camera") {
                            try {
                                val launch = packageManager.getLaunchIntentForPackage(pkg)
                                if (launch != null) {
                                    launch.flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                    startActivity(launch)
                                    toast("Opening app")
                                    return
                                }
                            } catch (_: Exception) {}
                        }
                    }
                }
            }
        }

        // 1. Additional fast local Gesture Scroll & Swipe
        when {
            lower.contains("scroll down") || lower.contains("swipe up") ||
                lower == "down" || lower.contains("next reel") ||
                lower.contains("next video") || lower == "next" -> {
                val ok = svc?.swipeDirection("up") == true
                toast(if (ok) "Scrolled down" else "Enable FIVE in Accessibility")
                return
            }
            lower.contains("scroll up") || lower.contains("swipe down") ||
                lower == "up" || lower.contains("previous reel") ||
                lower.contains("previous video") || lower == "previous" -> {
                val ok = svc?.swipeDirection("down") == true
                toast(if (ok) "Scrolled up" else "Enable FIVE in Accessibility")
                return
            }
            lower.contains("scroll left") || lower.contains("swipe left") ||
                lower.contains("go left") || lower == "left" -> {
                val ok = svc?.swipeDirection("left") == true
                toast(if (ok) "Swiped left" else "Enable FIVE in Accessibility")
                return
            }
            lower.contains("scroll right") || lower.contains("swipe right") ||
                lower.contains("go right") || lower == "right" -> {
                val ok = svc?.swipeDirection("right") == true
                toast(if (ok) "Swiped right" else "Enable FIVE in Accessibility")
                return
            }
            lower == "recents" || lower == "recent apps" -> {
                svc?.performNav("recents")
                return
            }
            lower == "notifications" || lower == "open notifications" -> {
                svc?.performNav("notifications")
                return
            }
            lower == "read screen" -> {
                val txt = svc?.readScreenText()?.take(80)?.replace("\n", " | ")
                toast(if (!txt.isNullOrBlank()) txt else "Nothing readable on screen")
                return
            }
        }

        // 2. Simple one-step YouTube search
        if ((lower.startsWith("search youtube") || lower.startsWith("youtube search")) &&
            !lower.contains(" and ") && !lower.contains(" then ") && !lower.contains(" play ")
        ) {
            val q = lower
                .replace("search youtube for", "")
                .replace("search youtube", "")
                .replace("youtube search", "")
                .replace("on youtube", "")
                .trim()
            if (q.isNotEmpty()) {
                launchYouTubeSearch(q)
                return
            }
        }

        // 3. Explicit Type (gated by FiveSecurityGuard)
        val typePrefixes = listOf("type ", "write ")
        for (p in typePrefixes) {
            if (raw.lowercase().trim().startsWith(p) && !lower.contains(" and ")) {
                val text = raw.trim().substring(p.length).trim()
                val sec = FiveSecurityGuard.evaluate("typeText", null, raw, text)
                if (sec.decision == SecurityDecision.HARD_BLOCK) {
                    toast(sec.reason)
                    return
                }
                val ok = svc?.typeTextIntoFocusedOrInput(text) == true
                toast(if (ok) "Typed: $text" else "No text box found")
                return
            }
        }

        // 4. Explicit Send
        if (lower == "tap send" || lower == "send message" || lower == "confirm send") {
            val ok = svc?.clickSendButton() == true
            toast(if (ok) "Sent" else "Send button not found")
            return
        }

        // 5. Simple single-step Open app / Tap text
        if ((lower.startsWith("open ") || lower.startsWith("tap ") || lower.startsWith("click ")) &&
            !lower.contains(" and ") && !lower.contains(" then ") && !lower.contains(",")
        ) {
            val cleaned = raw
                .replace(Regex("^(open|tap|click)\\s+(the\\s+)?", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s+(chat|section|tab)$", RegexOption.IGNORE_CASE), "")
                .trim()

            if (svc != null && svc.clickByText(cleaned)) {
                toast("Tapped $cleaned")
                return
            }
            if (openAppByName(cleaned)) {
                toast("Opening $cleaned")
                return
            }
        }

        // 6. Phase C: Universal AI Agent Loop
        runUniversalAgentTask(raw)
    }

    // ---------- Phase C: Universal AI Agent Loop ----------

    private fun runUniversalAgentTask(goal: String) {
        if (FiveAccessibilityService.instance == null) {
            toast("Enable FIVE in Accessibility first")
            return
        }
        val goalSecurity = FiveSecurityGuard.evaluate("agentGoal", null, goal)
        if (goalSecurity.decision == SecurityDecision.HARD_BLOCK) {
            toast(goalSecurity.reason)
            return
        }
        if (agentRunning.get()) {
            toast("Task already running — say 'stop' first")
            return
        }

        agentCancelled.set(false)
        agentRunning.set(true)
        mainHandler.post { updateBubbleVisual() }
        toast("Working: $goal")

        agentExecutor.execute {
            val history = ArrayList<String>()
            var lastHash = ""
            var repeatHashCount = 0

            try {
                for (step in 1..MAX_AGENT_STEPS) {
                    if (agentCancelled.get() || !isRunning) break

                    val uiTree = captureUiTreeJson()
                    val currentPkg = uiTree.optString("packageName", "")
                    if (FiveSecurityGuard.isProtectedBankingPackage(currentPkg)) {
                        toast("Blocked on protected banking/payment app.")
                        break
                    }

                    val currentHash = uiTree.optString("treeHash", "")
                    if (currentHash.isNotEmpty() && currentHash == lastHash) {
                        repeatHashCount++
                        if (repeatHashCount >= 2) {
                            toast("Screen didn't change — stopped safely")
                            break
                        }
                    } else {
                        lastHash = currentHash
                        repeatHashCount = 0
                    }

                    val payload = JSONObject().apply {
                        put("goal", goal)
                        put("step", step)
                        put("history", JSONArray(history))
                        put("uiTree", uiTree)
                    }

                    val apiResult = FiveApiClient.postAgentStep(payload, isSensitiveAction = false)
                    val stepJson = when (apiResult) {
                        is AgentApiResult.Success -> apiResult.json
                        is AgentApiResult.Cancelled -> {
                            toast("Task cancelled")
                            break
                        }
                        is AgentApiResult.Error -> {
                            toast("${apiResult.kind}: ${apiResult.message}")
                            break
                        }
                    }

                    val actionObj = stepJson.optJSONObject("step") ?: stepJson
                    val action = actionObj.optString("action", actionObj.optString("type", "")).trim()
                    val reason = actionObj.optString("reason", actionObj.optString("message", ""))
                    val argsObj = actionObj.optJSONObject("args") ?: actionObj

                    if (action.isEmpty() || action.equals("done", ignoreCase = true) || action.equals("finish", ignoreCase = true)) {
                        toast(if (reason.isNotBlank()) reason else "Task completed")
                        break
                    }

                    if (action.equals("fail", ignoreCase = true) || action.equals("error", ignoreCase = true)) {
                        toast(if (reason.isNotBlank()) reason else "Couldn't complete task")
                        break
                    }

                    // Centralized Security Engine check
                    val secCheck = FiveSecurityGuard.evaluate(
                        actionType = action,
                        targetPackage = currentPkg,
                        spokenOrGoalText = "$goal $reason",
                        nodeTextOrDesc = argsObj.optString("text", "")
                    )
                    if (secCheck.decision == SecurityDecision.HARD_BLOCK) {
                        toast(secCheck.reason)
                        break
                    }

                    val requiresConfirm = actionObj.optBoolean("requiresConfirm", false) ||
                        action.equals("askConfirm", ignoreCase = true) ||
                        action.equals("confirm", ignoreCase = true) ||
                        secCheck.decision == SecurityDecision.REQUIRE_CONFIRMATION

                    if (requiresConfirm) {
                        pendingConfirmAction = actionObj
                        pendingConfirmGoal = goal
                        val prompt = if (reason.isNotBlank()) reason else secCheck.reason
                        toast("$prompt (say yes or no)")
                        break
                    }

                    val result = executeAgentAction(actionObj)
                    history.add("Step $step: $action -> $result")
                    if (reason.isNotBlank()) {
                        toast(reason)
                    }

                    Thread.sleep(650L)
                }
            } catch (_: InterruptedException) {
                // Stopped cleanly
            } catch (_: Exception) {
                toast("Task stopped")
            } finally {
                agentRunning.set(false)
                mainHandler.post { updateBubbleVisual() }
            }
        }
    }

    private fun captureUiTreeJson(): JSONObject {
        val svc = FiveAccessibilityService.instance ?: return JSONObject()
        val holder = AtomicReference?>(null)
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                holder.set(svc.getUiTree(80, true))
            } catch (_: Exception) {
                holder.set(null)
            } finally {
                latch.countDown()
            }
        }
        try {
            latch.await(2L, TimeUnit.SECONDS)
        } catch (_: Exception) {}
        val treeMap = holder.get() ?: emptyMap()
        return mapToJson(treeMap)
    }

    private fun mapToJson(map: Map<*, *>): JSONObject {
        val obj = JSONObject()
        for ((k, v) in map) {
            if (k == null) continue
            val key = k.toString()
            when (v) {
                null -> obj.put(key, JSONObject.NULL)
                is Map<*, *> -> obj.put(key, mapToJson(v))
                is List<*> -> obj.put(key, listToJson(v))
                else -> obj.put(key, v)
            }
        }
        return obj
    }

    private fun listToJson(list: List<*>): JSONArray {
        val arr = JSONArray()
        for (item in list) {
            when (item) {
                null -> arr.put(JSONObject.NULL)
                is Map<*, *> -> arr.put(mapToJson(item))
                is List<*> -> arr.put(listToJson(item))
                else -> arr.put(item)
            }
        }
        return arr
    }

    private fun executeAgentAction(obj: JSONObject): String {
        val svc = FiveAccessibilityService.instance ?: return "Accessibility off"
        val action = obj.optString("action", obj.optString("type", "")).trim().lowercase()
        val args = obj.optJSONObject("args") ?: obj

        return when (action) {
            "openapp", "open_app" -> {
                val name = args.optString("name", args.optString("app", "")).trim()
                if (name.isNotEmpty() && openAppByName(name)) "Opened $name" else "App not found: $name"
            }
            "tapnode", "tap_node" -> {
                val nodeId = args.optString("nodeId", "").trim()
                if (svc.tapNode(nodeId)) "Tapped $nodeId" else "Node not found: $nodeId"
            }
            "longpressnode", "long_press_node" -> {
                val nodeId = args.optString("nodeId", "").trim()
                val dur = args.optLong("durationMs", 700L)
                if (svc.longPressNode(nodeId, dur)) "Long-pressed $nodeId" else "Long-press failed"
            }
            "typeinnode", "type_in_node" -> {
                val nodeId = args.optString("nodeId", "").trim()
                val text = args.optString("text", "")
                val clearFirst = args.optBoolean("clearFirst", true)
                if (svc.typeInNode(nodeId, text, clearFirst)) "Typed text" else "Type failed"
            }
            "taptext", "tap_text" -> {
                val text = args.optString("text", "").trim()
                if (svc.clickByText(text)) "Tapped $text" else "Text not found: $text"
            }
            "typetext", "type_text" -> {
                val text = args.optString("text", "")
                if (svc.typeTextIntoFocusedOrInput(text)) "Typed text" else "No input found"
            }
            "tapcoords", "tap_coords" -> {
                val x = args.optDouble("x", -1.0).toFloat()
                val y = args.optDouble("y", -1.0).toFloat()
                if (x >= 0f && y >= 0f && svc.tapCoords(x, y)) "Tapped ($x,$y)" else "Tap failed"
            }
            "swipe" -> {
                val dir = args.optString("direction", "").trim()
                if (dir.isNotEmpty()) {
                    if (svc.swipeDirection(dir)) "Swiped $dir" else "Swipe failed"
                } else {
                    val x1 = args.optDouble("x1", -1.0).toFloat()
                    val y1 = args.optDouble("y1", -1.0).toFloat()
                    val x2 = args.optDouble("x2", -1.0).toFloat()
                    val y2 = args.optDouble("y2", -1.0).toFloat()
                    val dur = args.optLong("durationMs", 350L)
                    if (x1 >= 0f && svc.swipe(x1, y1, x2, y2, dur)) "Swiped" else "Swipe failed"
                }
            }
            "swipedirection", "swipe_direction" -> {
                val dir = args.optString("direction", "up")
                if (svc.swipeDirection(dir)) "Swiped $dir" else "Swipe failed"
            }
            "scroll" -> {
                val dir = args.optString("direction", "down").lowercase()
                val swipeDir = when (dir) {
                    "up" -> "down"
                    "left" -> "left"
                    "right" -> "right"
                    else -> "up"
                }
                if (svc.swipeDirection(swipeDir)) "Scrolled $dir" else "Scroll failed"
            }
            "nav", "performnav", "perform_nav", "systemaction", "system_action", "performsystemaction" -> {
                val nav = args.optString("action", args.optString("nav", "")).trim()
                if (svc.performSystemAction(nav)) "Done: $nav" else "Nav failed"
            }
            "opensettingspanel", "open_settings_panel" -> {
                val panel = args.optString("panel", "wifi").trim().lowercase()
                if (openSettingsPanel(panel)) "Opened $panel panel" else "Panel failed"
            }
            "setbrightness", "set_brightness" -> {
                val level = args.optInt("level", -1)
                if (setScreenBrightness(level)) "Brightness set to $level%" else "Allow Modify System Settings"
            }
            "wait" -> {
                val ms = args.optLong("ms", 800L).coerceIn(200L, 4000L)
                Thread.sleep(ms)
                "Waited ${ms}ms"
            }
            else -> "Unknown action: $action"
        }
    }

    private fun openSettingsPanel(panel: String): Boolean {
        return try {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                when (panel) {
                    "wifi" -> Intent(Settings.Panel.ACTION_WIFI)
                    "internet" -> Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                    "volume" -> Intent(Settings.Panel.ACTION_VOLUME)
                    "nfc" -> Intent(Settings.Panel.ACTION_NFC)
                    else -> Intent(Settings.ACTION_SETTINGS)
                }
            } else {
                when (panel) {
                    "wifi" -> Intent(Settings.ACTION_WIFI_SETTINGS)
                    "volume" -> Intent(Settings.ACTION_SOUND_SETTINGS)
                    else -> Intent(Settings.ACTION_SETTINGS)
                }
            }
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
            startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun setScreenBrightness(percent: Int): Boolean {
        if (percent !in 0..100) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.System.canWrite(this)) {
            val perm = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            startActivity(perm)
            return false
        }
        return try {
            val value = ((percent / 100f) * 255f).toInt().coerceIn(5, 255)
            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
            true
        } catch (_: Exception) {
            false
        }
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
