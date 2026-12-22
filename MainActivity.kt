import android.app.Activity
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    private val CHANNEL = "com.aby.five/native"
    private val REQ_SCREEN_CAPTURE = 5002
    private var torchOn = false
    private var pendingScreenCaptureResult: MethodChannel.Result? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, CHANNEL)
            .setMethodCallHandler { call, result ->
                val args = call.arguments as? Map<*, *> ?: emptyMap<String, Any>()
                try {
                    when (call.method) {
                        "openApp" -> {
                            val name = args["name"]?.toString()?.trim().orEmpty()
                            result.success(openAppByName(name))
                        }
                        "openUrl" -> {
                            val url = args["url"]?.toString()?.trim().orEmpty()
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                            }
                            startActivity(intent)
                            result.success(mapOf("ok" to true, "message" to "Opened $url"))
                        }
                        "flashlight" -> {
                            val on = args["on"] == true
                            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
                            val camId = cm.cameraIdList.firstOrNull()
                            if (camId != null) {
                                cm.setTorchMode(camId, on)
                                torchOn = on
                                result.success(mapOf("ok" to true, "message" to "Flashlight ${if (on) "ON" else "OFF"}"))
                            } else {
                                result.success(mapOf("ok" to false, "message" to "No flashlight found"))
                            }
                        }
                        "volume" -> {
                            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                            val level = args["level"]?.toString()?.toIntOrNull()
                            val action = args["action"]?.toString()?.lowercase()
                            when {
                                level != null -> {
                                    val target = ((level.coerceIn(0, 100) / 100.0) * max).toInt()
                                    am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                                    result.success(mapOf("ok" to true, "message" to "Volume set to $level%"))
                                }
                                action == "up" -> {
                                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
                                    result.success(mapOf("ok" to true, "message" to "Volume increased"))
                                }
                                action == "down" -> {
                                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
                                    result.success(mapOf("ok" to true, "message" to "Volume decreased"))
                                }
                                action == "mute" -> {
                                    am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                                    result.success(mapOf("ok" to true, "message" to "Muted"))
                                }
                                else -> result.success(mapOf("ok" to false, "message" to "Invalid volume command"))
                            }
                        }
                        "setBrightness" -> {
                            val level = args["level"]?.toString()?.toIntOrNull()?.coerceIn(0, 100) ?: 50
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.System.canWrite(this)) {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_WRITE_SETTINGS,
                                    Uri.parse("package:$packageName")
                                ).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK }
                                startActivity(intent)
                                result.success(mapOf("ok" to false, "message" to "Grant Modify system settings permission to adjust brightness"))
                            } else {
                                val brightnessValue = ((level / 100.0) * 255).toInt().coerceIn(5, 255)
                                Settings.System.putInt(
                                    contentResolver,
                                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                                )
                                Settings.System.putInt(
                                    contentResolver,
                                    Settings.System.SCREEN_BRIGHTNESS,
                                    brightnessValue
                                )
                                result.success(mapOf("ok" to true, "message" to "Brightness set to $level%"))
                            }
                        }
                        "openSettingsPanel" -> {
                            val panel = args["panel"]?.toString()?.lowercase()?.trim().orEmpty()
                            val intent = when (panel) {
                                "wifi" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    Intent(Settings.Panel.ACTION_WIFI)
                                } else {
                                    Intent(Settings.ACTION_WIFI_SETTINGS)
                                }
                                "internet" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                                } else {
                                    Intent(Settings.ACTION_WIRELESS_SETTINGS)
                                }
                                "volume" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    Intent(Settings.Panel.ACTION_VOLUME)
                                } else {
                                    Intent(Settings.ACTION_SOUND_SETTINGS)
                                }
                                "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                                "display" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
                                "sound" -> Intent(Settings.ACTION_SOUND_SETTINGS)
                                "dnd" -> Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS)
                                "apps" -> Intent(Settings.ACTION_APPLICATION_SETTINGS)
                                "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                else -> Intent(Settings.ACTION_SETTINGS)
                            }.apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK }
                            startActivity(intent)
                            result.success(mapOf("ok" to true, "message" to "Opened $panel settings"))
                        }
                        "battery" -> {
                            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                            val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                            result.success(mapOf("ok" to true, "level" to pct, "message" to "Battery is $pct%"))
                        }
                        "setAlarm" -> {
                            val hour = args["hour"]?.toString()?.toIntOrNull() ?: 7
                            val minute = args["minute"]?.toString()?.toIntOrNull() ?: 0
                            val label = args["label"]?.toString() ?: "FIVE Alarm"
                            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                                putExtra(AlarmClock.EXTRA_HOUR, hour)
                                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                                putExtra(AlarmClock.EXTRA_MESSAGE, label)
                                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                            }
                            startActivity(intent)
                            result.success(mapOf("ok" to true, "message" to "Alarm set for %02d:%02d".format(hour, minute)))
                        }
                        "mediaKey" -> {
                            val key = args["key"]?.toString()?.lowercase().orEmpty()
                            val code = when (key) {
                                "play", "pause", "toggle" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                                "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                                "prev", "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                                else -> null
                            }
                            if (code != null) {
                                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                                result.success(mapOf("ok" to true, "message" to "Media key $key sent"))
                            } else {
                                result.success(mapOf("ok" to false, "message" to "Unknown media key"))
                            }
                        }
                        "youtubeSearch" -> {
                            val query = args["query"]?.toString()?.trim().orEmpty()
                            if (query.isEmpty()) {
                                result.success(mapOf("ok" to false, "message" to "Search query is empty"))
                            } else {
                                val ytIntent = Intent(Intent.ACTION_SEARCH).apply {
                                    setPackage("com.google.android.youtube")
                                    putExtra("query", query)
                                    putExtra(SearchManager.QUERY, query)
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                }
                                try {
                                    startActivity(ytIntent)
                                    result.success(mapOf("ok" to true, "message" to "Searching YouTube for $query"))
                                } catch (_: Exception) {
                                    val web = Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(query))
                                    ).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK }
                                    startActivity(web)
                                    result.success(mapOf("ok" to true, "message" to "Opened YouTube search for $query"))
                                }
                            }
                        }
                        "accessibilityStatus" -> {
                            val enabled = FiveAccessibilityService.instance != null
                            result.success(mapOf("ok" to true, "enabled" to enabled, "message" to if (enabled) "Accessibility ON" else "Accessibility OFF"))
                        }
                        "openAccessibilitySettings" -> {
                            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                            }
                            startActivity(intent)
                            result.success(mapOf("ok" to true, "message" to "Opened Accessibility settings"))
                        }
                        "getUiTree" -> {
                            val svc = FiveAccessibilityService.instance
                            if (svc == null) {
                                result.success(mapOf("ok" to false, "message" to "Enable FIVE in Accessibility settings first", "nodes" to emptyList<Any>()))
                            } else {
                                val maxNodes = args["maxNodes"]?.toString()?.toIntOrNull() ?: 80
                                val includeBounds = args["includeBounds"] != false
                                result.success(svc.getUiTree(maxNodes, includeBounds))
                            }
                        }
                        "tapNode" -> {
                            val svc = FiveAccessibilityService.instance
                            val nodeId = args["nodeId"]?.toString()?.trim().orEmpty()
                            if (svc == null) {
                                result.success(mapOf("ok" to false, "message" to "Enable FIVE in Accessibility settings first"))
                            } else {
                                val ok = svc.tapNode(nodeId)
                                result.success(mapOf("ok" to ok, "message" to if (ok) "Tapped $nodeId" else "Node $nodeId not found"))
                            }
                        }
                        "longPressNode" -> {
                            val svc = FiveAccessibilityService.instance
                            val nodeId = args["nodeId"]?.toString()?.trim().orEmpty()
                            val duration = args["durationMs"]?.toString()?.toLongOrNull() ?: 650L
                            if (svc == null) {
                                result.success(mapOf("ok" to false, "message" to "Enable FIVE in Accessibility settings first"))
                            } else {
                                val ok = svc.longPressNode(nodeId, duration)
                                result.success(mapOf("ok" to ok, "message" to if (ok) "Long-pressed $nodeId" else "Could not long-press $nodeId"))
                            }
                        }
                        "typeInNode" -> {
                            val svc = FiveAccessibilityService.instance
                            val nodeId = args["nodeId"]?.toString()?.trim().orEmpty()
                            val text = args["text"]?.toString().orEmpty()
                            val clearFirst = args["clearFirst"] != false
                            if (svc == null) {
                                result.success(mapOf("ok" to false, "message" to "Enable FIVE in Accessibility settings first"))
                            } else {
                                val ok = svc.typeInNode(nodeId, text, clearFirst)
                                result.success(mapOf("ok" to ok, "message" to if (ok) "Typed into $nodeId" else "Could not type into $nodeId"))
                            }
                        }
                        "tapCoords" -> {
                            val svc = FiveAccessibilityService.instance
                            val x = args["x"]?.toString()?.toDoubleOrNull()?.toFloat()
                            val y = args["y"]?.toString()?.toDoubleOrNull()?.toFloat()
                            if (svc == null || x == null || y == null) {
                                result.success(mapOf("ok" to false, "message" to "Accessibility off or invalid coordinates"))
                            } else {
                                val ok = svc.tapCoords(x, y)
                                result.success(mapOf("ok" to ok, "message" to if (ok) "Tapped ($x, $y)" else "Tap failed"))
                            }
                        }
                        "swipe" -> {
                            val svc = FiveAccessibilityService.instance
                            val dir = args["direction"]?.toString()?.trim().orEmpty()
                            if (svc == null) {
                                result.success(mapOf("ok" to false, "message" to "Enable FIVE in Accessibility settings first"))
                            } else if (dir.isNotEmpty()) {
                                val ok = svc.swipeDirection(dir)
                                result.success(mapOf("ok" to ok, "message" to if (ok) "Swiped $dir" else "Swipe failed"))
                            } else {
                                val x1 = args["x1"]?.toString()?.toDoubleOrNull()?.toFloat()
                                val y1 = args["y1"]?.toString()?.toDoubleOrNull()?.toFloat()
                                val x2 = args["x2"]?.toString()?.toDoubleOrNull()?.toFloat()
                                val y2 = args["y2"]?.toString()?.toDoubleOrNull()?.toFloat()
                                val dur = args["durationMs"]?.toString()?.toLongOrNull() ?: 320L
                                if (x1 == null || y1 == null || x2 == null || y2 == null) {
                                    result.success(mapOf("ok" to false, "message" to "Invalid swipe coordinates"))
                                } else {
                                    val ok = svc.swipe(x1, y1, x2, y2, dur)
                                    result.success(mapOf("ok" to ok, "message" to if (ok) "Swiped" else "Swipe failed"))
                                }
                            }
                        }
                        "swipeDirection" -> {
                            val svc = FiveAccessibilityService.instance
                            val dir = args["direction"]?.toString()?.trim().orEmpty()
                            if (svc == null) {
                                result.success(mapOf("ok" to false, "message" to "Enable FIVE in Accessibility settings first"))
                            } else {
                                val ok = svc.swipeDirection(dir)
                                result.success(mapOf("ok" to ok, "message" to if (ok) "Swiped $dir" else "Swipe failed"))
                            }
                        }
                        "readScreen" -> {
                            val svc = FiveAccessibilityService.instance
                            if (svc == null) {
                                result.success(mapOf("ok" to false, "message" to "Enable FIVE in Accessibility settings first"))
                            } else {
                                val text = svc.readScreenText()
                                result.success(mapOf("ok" to true, "screen" to text, "message" to "Screen read"))
                            }
                        }
                        "tapText" -> {
                            val svc = FiveAccessibilityService.instance
                            val target = args["text"]?.toString()?.trim().orEmpty()
                            if (svc == null) {
                                result.success(mapOf("ok" to false, "message" to "Enable FIVE in Accessibility settings first"))
                            } else {
                                val ok = svc.clickByText(target)
                                result.success(mapOf("ok" to ok, "message" to if (ok) "Tapped $target" else "Could not find $target"))
                            }
                        }
                        "typeText" -> {
                            val svc = FiveAccessibilityService.instance
                            val value = args["text"]?.toString().orEmpty()
                            if (svc == null) {
                                result.success(mapOf("ok" to false, "message" to "Enable FIVE in Accessibility settings first"))
                            } else {
                                val ok = svc.typeTextIntoFocusedOrInput(value)
                                result.success(mapOf("ok" to ok, "message" to if (ok) "Typed text" else "No input field found"))
                            }
                        }
                        "scroll" -> {
                            val svc = FiveAccessibilityService.instance
                            val dir = args["direction"]?.toString()?.lowercase() ?: "down"
                            if (svc == null) {
                                result.success(mapOf("ok" to false, "message" to "Enable FIVE in Accessibility settings first"))
                            } else {
                                val ok = svc.scroll(dir != "up")
                                result.success(mapOf("ok" to ok, "message" to if (ok) "Scrolled $dir" else "Could not scroll"))
                            }
                        }
                        "nav" -> {
                            val svc = FiveAccessibilityService.instance
                            val action = args["action"]?.toString()?.lowercase().orEmpty()
                            if (svc == null) {
                                result.success(mapOf("ok" to false, "message" to "Enable FIVE in Accessibility settings first"))
                            } else {
                                val ok = svc.performNav(action)
                                result.success(mapOf("ok" to ok, "message" to if (ok) "Done: $action" else "Unknown nav action"))
                            }
                        }
                        "systemAction" -> {
                            val svc = FiveAccessibilityService.instance
                            val action = args["action"]?.toString()?.lowercase().orEmpty()
                            if (svc == null) {
                                result.success(mapOf("ok" to false, "message" to "Enable FIVE in Accessibility settings first"))
                            } else {
                                val ok = svc.performSystemAction(action)
                                result.success(mapOf("ok" to ok, "message" to if (ok) "Done: $action" else "Action unsupported or failed"))
                            }
                        }
                        "overlayStatus" -> {
                            val canDraw = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)
                            result.success(
                                mapOf(
                                    "ok" to true,
                                    "canDrawOverlays" to canDraw,
                                    "running" to FiveOverlayService.isRunning,
                                    "message" to if (FiveOverlayService.isRunning) "Overlay running" else "Overlay stopped"
                                )
                            )
                        }
                        "requestOverlayPermission" -> {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:$packageName")
                                ).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK }
                                startActivity(intent)
                                result.success(mapOf("ok" to true, "message" to "Opened Display over other apps setting"))
                            } else {
                                result.success(mapOf("ok" to true, "message" to "Overlay permission already granted"))
                            }
                        }
                        "startOverlay" -> {
                            val canDraw = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)
                            val svcIntent = Intent(this, FiveOverlayService::class.java).apply {
                                action = FiveOverlayService.ACTION_START
                            }
                            ContextCompat.startForegroundService(this, svcIntent)
                            result.success(
                                mapOf(
                                    "ok" to true,
                                    "bubbleVisible" to canDraw,
                                    "message" to if (canDraw) "Background mode + floating bubble started" else "Background service started (grant overlay permission for bubble)"
                                )
                            )
                        }
                        "stopOverlay" -> {
                            val svcIntent = Intent(this, FiveOverlayService::class.java)
                            stopService(svcIntent)
                            result.success(mapOf("ok" to true, "message" to "Background mode stopped"))
                        }
                        "bringToFront" -> {
                            val intent = Intent(this, MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                            }
                            startActivity(intent)
                            result.success(mapOf("ok" to true, "message" to "FIVE brought to front"))
                        }
                        "screenCaptureStatus" -> {
                            result.success(
                                mapOf(
                                    "ok" to true,
                                    "active" to FiveScreenCaptureService.isRunning,
                                    "message" to if (FiveScreenCaptureService.isRunning) "Screen vision active" else "Screen vision off"
                                )
                            )
                        }
                        "startScreenCapture" -> {
                            if (FiveScreenCaptureService.isRunning) {
                                result.success(mapOf("ok" to true, "active" to true, "message" to "Screen vision already active"))
                            } else if (pendingScreenCaptureResult != null) {
                                result.success(mapOf("ok" to false, "message" to "Screen permission dialog already open"))
                            } else {
                                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                                pendingScreenCaptureResult = result
                                @Suppress("DEPRECATION")
                                startActivityForResult(mpm.createScreenCaptureIntent(), REQ_SCREEN_CAPTURE)
                            }
                        }
                        "captureScreenFrame" -> {
                            val svc = FiveScreenCaptureService.instance
                            if (svc == null || !FiveScreenCaptureService.isRunning) {
                                result.success(mapOf("ok" to false, "message" to "Start screen share first"))
                            } else {
                                val b64 = svc.captureFrameBase64()
                                if (b64 != null) {
                                    result.success(mapOf("ok" to true, "mimeType" to "image/jpeg", "base64" to b64))
                                } else {
                                    result.success(mapOf("ok" to false, "message" to "No new frame ready yet"))
                                }
                            }
                        }
                        "stopScreenCapture" -> {
                            val svcIntent = Intent(this, FiveScreenCaptureService::class.java)
                            stopService(svcIntent)
                            result.success(mapOf("ok" to true, "active" to false, "message" to "Screen vision stopped"))
                        }
                        else -> result.notImplemented()
                    }
                } catch (e: Exception) {
                    result.success(mapOf("ok" to false, "message" to (e.message ?: "Native error")))
                }
            }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SCREEN_CAPTURE) {
            val cb = pendingScreenCaptureResult
            pendingScreenCaptureResult = null
            if (resultCode == Activity.RESULT_OK && data != null) {
                val svcIntent = Intent(this, FiveScreenCaptureService::class.java).apply {
                    action = FiveScreenCaptureService.ACTION_START
                    putExtra(FiveScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(FiveScreenCaptureService.EXTRA_DATA, data)
                }
                ContextCompat.startForegroundService(this, svcIntent)
                cb?.success(mapOf("ok" to true, "active" to true, "message" to "Screen vision started"))
            } else {
                cb?.success(mapOf("ok" to false, "active" to false, "message" to "Screen share cancelled"))
            }
        }
    }

    private fun openAppByName(name: String): Map<String, Any> {
        if (name.isEmpty()) return mapOf("ok" to false, "message" to "App name is empty")
        val pm = packageManager
        val lower = name.lowercase().trim()

        val aliases = mapOf(
            "youtube" to "com.google.android.youtube",
            "whatsapp" to "com.whatsapp",
            "instagram" to "com.instagram.android",
            "telegram" to "org.telegram.messenger",
            "chrome" to "com.android.chrome",
            "spotify" to "com.spotify.music",
            "gmail" to "com.google.android.gm",
            "maps" to "com.google.android.apps.maps",
            "play store" to "com.android.vending",
            "settings" to "com.android.settings"
        )
        aliases[lower]?.let { pkg ->
            val direct = pm.getLaunchIntentForPackage(pkg)
            if (direct != null) {
                direct.flags = Intent.FLAG_ACTIVITY_NEW_TASK
                startActivity(direct)
                return mapOf("ok" to true, "message" to "Opened $name")
            }
        }

        val intent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(intent, 0)
        val match = apps.firstOrNull {
            it.loadLabel(pm).toString().lowercase() == lower
        } ?: apps.firstOrNull {
            val label = it.loadLabel(pm).toString().lowercase()
            label.contains(lower) || it.activityInfo.packageName.lowercase().contains(lower)
        }
        return if (match != null) {
            val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
            if (launch != null) {
                launch.flags = Intent.FLAG_ACTIVITY_NEW_TASK
                startActivity(launch)
                mapOf("ok" to true, "message" to "Opened ${match.loadLabel(pm)}")
            } else {
                mapOf("ok" to false, "message" to "Could not launch $name")
            }
        } else {
            mapOf("ok" to false, "message" to "App '$name' not found")
        }
    }
}
