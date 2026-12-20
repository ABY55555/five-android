import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.Settings
import android.view.KeyEvent
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    private val CHANNEL = "com.aby.five/native"

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, CHANNEL)
            .setMethodCallHandler { call, result ->
                try {
                    when (call.method) {
                        "openApp" -> {
                            val name = (call.argument<String>("app") ?: "").lowercase().trim()
                            val ok = launchAppByName(name)
                            result.success(mapOf("ok" to ok, "message" to if (ok) "Opened $name" else "App not found: $name"))
                        }
                        "youtubeSearch" -> {
                            val query = (call.argument<String>("query") ?: "").trim()
                            val encoded = Uri.encode(query)
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$encoded")).apply {
                                setPackage("com.google.android.youtube")
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            try {
                                startActivity(intent)
                            } catch (_: Exception) {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$encoded")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                            result.success(mapOf("ok" to true, "message" to "Searching YouTube for $query"))
                        }
                        "flashlight" -> {
                            val on = call.argument<Boolean>("on") ?: false
                            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
                            val cameraId = cm.cameraIdList.firstOrNull()
                            if (cameraId != null) {
                                cm.setTorchMode(cameraId, on)
                                result.success(mapOf("ok" to true, "message" to "Flashlight ${if (on) "ON" else "OFF"}"))
                            } else {
                                result.success(mapOf("ok" to false, "message" to "No flashlight found"))
                            }
                        }
                        "volume" -> {
                            val mode = call.argument<String>("mode") ?: "up"
                            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                            when (mode) {
                                "up" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                                "down" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                                "mute" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                                "unmute" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                            }
                            result.success(mapOf("ok" to true, "message" to "Volume $mode done"))
                        }
                        "battery" -> {
                            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                            val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                            result.success(mapOf("ok" to true, "level" to level, "message" to "Battery is at $level%"))
                        }
                        "setAlarm" -> {
                            val hour = call.argument<Int>("hour") ?: 7
                            val minute = call.argument<Int>("minute") ?: 0
                            val label = call.argument<String>("label") ?: "FIVE Alarm"
                            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                                putExtra(AlarmClock.EXTRA_HOUR, hour)
                                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                                putExtra(AlarmClock.EXTRA_MESSAGE, label)
                                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            startActivity(intent)
                            result.success(mapOf("ok" to true, "message" to "Alarm set for $hour:${minute.toString().padStart(2, '0')}"))
                        }
                        "mediaKey" -> {
                            val key = when (call.argument<String>("key")) {
                                "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                                "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                                else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                            }
                            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
                            result.success(mapOf("ok" to true, "message" to "Media command sent"))
                        }
                        "openUrl" -> {
                            val url = call.argument<String>("url") ?: ""
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            result.success(mapOf("ok" to true, "message" to "Opened link"))
                        }
                        "accessibilityStatus" -> {
                            val enabled = FiveAccessibilityService.isEnabled()
                            result.success(mapOf("ok" to true, "enabled" to enabled, "message" to if (enabled) "Accessibility active" else "Enable FIVE in Settings -> Accessibility"))
                        }
                        "openAccessibilitySettings" -> {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            result.success(mapOf("ok" to true, "message" to "Opened Accessibility Settings"))
                        }
                        "readScreen" -> {
                            val svc = FiveAccessibilityService.instance
                            if (svc == null) {
                                result.success(mapOf("ok" to false, "message" to "Enable FIVE in Android Accessibility Settings first"))
                            } else {
                                val items = svc.getScreenText()
                                result.success(mapOf("ok" to true, "items" to items, "message" to items.joinToString(" | ")))
                            }
                        }
                        "tapText" -> {
                            val svc = FiveAccessibilityService.instance
                            val text = call.argument<String>("text") ?: ""
                            if (svc == null) {
                                result.success(mapOf("ok" to false, "message" to "Enable FIVE in Android Accessibility Settings first"))
                            } else {
                                val ok = svc.tapText(text)
                                result.success(mapOf("ok" to ok, "message" to if (ok) "Tapped $text" else "Could not find '$text' on screen"))
                            }
                        }
                        "typeText" -> {
                            val svc = FiveAccessibilityService.instance
                            val text = call.argument<String>("text") ?: ""
                            val submit = call.argument<Boolean>("submit") ?: false
                            if (svc == null) {
                                result.success(mapOf("ok" to false, "message" to "Enable FIVE in Android Accessibility Settings first"))
                            } else {
                                val ok = svc.typeText(text, submit)
                                result.success(mapOf("ok" to ok, "message" to if (ok) "Typed text" else "No active input field found"))
                            }
                        }
                        "scroll" -> {
                            val svc = FiveAccessibilityService.instance
                            val dir = call.argument<String>("direction") ?: "down"
                            if (svc == null) {
                                result.success(mapOf("ok" to false, "message" to "Enable FIVE in Android Accessibility Settings first"))
                            } else {
                                val ok = svc.scroll(dir)
                                result.success(mapOf("ok" to ok, "message" to if (ok) "Scrolled $dir" else "Could not scroll $dir"))
                            }
                        }
                        "nav" -> {
                            val svc = FiveAccessibilityService.instance
                            val action = call.argument<String>("action") ?: "back"
                            if (svc == null) {
                                result.success(mapOf("ok" to false, "message" to "Enable FIVE in Android Accessibility Settings first"))
                            } else {
                                val ok = svc.nav(action)
                                result.success(mapOf("ok" to ok, "message" to if (ok) "Performed $action" else "Invalid nav action"))
                            }
                        }
                        else -> result.success(mapOf("ok" to false, "message" to "Unknown action: ${call.method}"))
                    }
                } catch (e: Exception) {
                    result.success(mapOf("ok" to false, "message" to (e.message ?: "Native error")))
                }
            }
    }

    private fun launchAppByName(name: String): Boolean {
        val knownPackages = mapOf(
            "youtube" to "com.google.android.youtube",
            "whatsapp" to "com.whatsapp",
            "instagram" to "com.instagram.android",
            "chrome" to "com.android.chrome",
            "spotify" to "com.spotify.music",
            "maps" to "com.google.android.apps.maps",
            "gmail" to "com.google.android.gm",
            "telegram" to "org.telegram.messenger",
            "calculator" to "com.google.android.calculator"
        )
        if (name == "settings") {
            startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return true
        }
        val pkg = knownPackages[name] ?: name
        val intent = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
        return true
    }
}
