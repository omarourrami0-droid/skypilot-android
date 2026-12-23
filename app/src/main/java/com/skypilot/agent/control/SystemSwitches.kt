package com.skypilot.agent.control

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import com.skypilot.agent.accessibility.SkyPilotAccessibilityService
import kotlinx.coroutines.delay

/** The system's own on/off switches: what they are set to, and how to flip them without special rights. */
object SystemSwitches {
    /** Names of the tiles in the quick settings panel, as phones in the supported languages show them. */
    private val tiles = mapOf(
        "wifi" to listOf("Wi-Fi", "WiFi", "Internet", "واي فاي", "الإنترنت"),
        "bluetooth" to listOf("Bluetooth", "بلوتوث", "البلوتوث"),
        "dnd" to listOf("Do not disturb", "عدم الإزعاج", "Ne pas déranger"),
        "airplane" to listOf("Airplane mode", "Flight mode", "وضع الطيران", "Mode avion", "Mode Avion"),
        "auto_rotate" to listOf("Auto rotate", "Auto-rotate", "Portrait", "تدوير تلقائي", "التدوير التلقائي", "Rotation auto", "Rotation automatique"),
        "battery_saver" to listOf("Power saving", "Battery Saver", "توفير الطاقة", "موفر البطارية", "Économie d'énergie", "Économiseur de batterie")
    )

    /** Null when Android does not tell. */
    fun isOn(context: Context, setting: String): Boolean? {
        val r = context.contentResolver
        fun global(key: String) = Settings.Global.getInt(r, key, -1).takeIf { it >= 0 }?.let { it != 0 }
        return when (setting) {
            "wifi" -> global(Settings.Global.WIFI_ON)
            "bluetooth" -> global(Settings.Global.BLUETOOTH_ON)
            "airplane" -> global(Settings.Global.AIRPLANE_MODE_ON)
            "dnd" -> global("zen_mode")
            "auto_rotate" -> Settings.System.getInt(r, Settings.System.ACCELEROMETER_ROTATION, -1).takeIf { it >= 0 }?.let { it != 0 }
            "battery_saver" -> context.getSystemService(PowerManager::class.java)?.isPowerSaveMode
            else -> null
        }
    }

    /** Opens the quick settings, presses the tile once, and believes only the setting itself. Returns true when it has changed. */
    suspend fun flipInQuickSettings(context: Context, a11y: SkyPilotAccessibilityService, setting: String, enabled: Boolean): Boolean {
        val names = tiles[setting] ?: return false
        if (isOn(context, setting) == null || !a11y.performSystemKey("quick_settings")) return false
        delay(700)
        a11y.settle()
        val tile = names.firstNotNullOfOrNull { name -> a11y.findElementsByText(name).firstOrNull { it.clickable && !it.editable } }
        val pressed = tile != null && a11y.tapPx(tile.boundsPx.centerX().toFloat(), tile.boundsPx.centerY().toFloat())
        var done = false
        if (pressed) {
            for (i in 0 until 12) {
                delay(200)
                done = isOn(context, setting) == enabled
                if (done) break
            }
        }
        closePanel(a11y)
        return done
    }

    /** Moves the brightness slider of the quick settings panel. True when the brightness has really changed or was already there. */
    suspend fun setBrightness(context: Context, a11y: SkyPilotAccessibilityService, percent: Int): Boolean {
        fun level() = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)
        val before = level()
        if (!a11y.performSystemKey("quick_settings")) return false
        delay(700)
        a11y.settle()
        // Asked for what it already is: nothing will change, and that is right.
        val already = a11y.sliderPosition(brightnessNames)?.let { kotlin.math.abs(it - percent / 100f) < 0.02f } == true
        fun there(now: Int) = percent >= 98 && now >= 250 || percent <= 2 && now <= 5 || percent in 3..97 && (now != before || already)
        val asked = a11y.moveSlider(brightnessNames, percent / 100f)
        if (asked) for (i in 0 until 5) { delay(100); if (there(level())) break }
        // Some sliders take the value without passing it on, or stop short of the end; a finger always works.
        val dragged = !there(level()) && a11y.dragSlider(brightnessNames, percent / 100f)
        if (dragged) for (i in 0 until 6) { delay(100); if (there(level())) break }
        val after = level()
        Log.i("PhoneToolExecutor", "Brightness $percent%: $before -> $after, asked=$asked dragged=$dragged")
        closePanel(a11y)
        return there(after)
    }

    private val brightnessNames = listOf("brightness", "سطوع", "luminosité")

    private suspend fun closePanel(a11y: SkyPilotAccessibilityService) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        } else {
            a11y.performSystemKey("back")
        }
        a11y.settle()
    }
}
