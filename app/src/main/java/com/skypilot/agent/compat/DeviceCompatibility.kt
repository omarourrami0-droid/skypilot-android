package com.skypilot.agent.compat

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.skypilot.agent.i18n.AppStrings
import java.util.Locale

/**
 * Cross-OEM Android Compatibility Doctor (Android 11-15+):
 * Identifies manufacturer-specific power/accessibility/overlay quirks across Samsung OneUI,
 * Xiaomi MIUI/HyperOS, OPPO/Realme/OnePlus ColorOS, Vivo/iQOO FuntouchOS, Huawei/Honor EMUI,
 * and Pixel/AOSP, and provides safe one-tap deep-links to fix them.
 */
object DeviceCompatibility {

    enum class OemFamily(val displayName: String) {
        SAMSUNG("Samsung OneUI"),
        XIAOMI("Xiaomi MIUI / HyperOS"),
        OPPO_ONEPLUS("OPPO / Realme / OnePlus"),
        VIVO("Vivo / iQOO"),
        HUAWEI_HONOR("Huawei / Honor"),
        PIXEL_AOSP("Google Pixel / AOSP"),
        OTHER("Android")
    }

    data class OemAdvice(
        val family: OemFamily,
        val headline: String,
        val steps: List<String>,
        val needsRestrictedSettingsHint: Boolean
    )

    fun detectOem(
        manufacturer: String = Build.MANUFACTURER.orEmpty(),
        brand: String = Build.BRAND.orEmpty()
    ): OemFamily {
        val m = "$manufacturer $brand".lowercase(Locale.US)
        return when {
            m.contains("samsung") -> OemFamily.SAMSUNG
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") -> OemFamily.XIAOMI
            m.contains("oppo") || m.contains("realme") || m.contains("oneplus") -> OemFamily.OPPO_ONEPLUS
            m.contains("vivo") || m.contains("iqoo") -> OemFamily.VIVO
            m.contains("huawei") || m.contains("honor") -> OemFamily.HUAWEI_HONOR
            m.contains("google") || m.contains("pixel") || m.contains("motorola") || m.contains("nothing") -> OemFamily.PIXEL_AOSP
            else -> OemFamily.OTHER
        }
    }

    fun adviceFor(
        langCode: String,
        manufacturer: String = Build.MANUFACTURER.orEmpty(),
        brand: String = Build.BRAND.orEmpty(),
        sdkInt: Int = Build.VERSION.SDK_INT
    ): OemAdvice {
        val family = detectOem(manufacturer, brand)
        val eff = AppStrings.resolveEffectiveCode(langCode)
        val restrictedHint = sdkInt >= Build.VERSION_CODES.TIRAMISU

        val headline = when (eff) {
            "ar" -> "توافق الجهاز: ${family.displayName} (Android API $sdkInt)"
            "fr" -> "Compatibilité : ${family.displayName} (Android API $sdkInt)"
            else -> "Device Compatibility: ${family.displayName} (Android API $sdkInt)"
        }

        val steps = mutableListOf<String>()
        if (restrictedHint) {
            steps.add(
                when (eff) {
                    "ar" -> "أندرويد 13+: إذا ظهر خيار إمكانية الوصول رمادياً، افتح معلومات التطبيق ← القائمة (⋮) ← السماح بالإعدادات المقيّدة."
                    "fr" -> "Android 13+ : si Accessibilité est grisée, ouvrez Infos appli → menu (⋮) → Autoriser les paramètres restreints."
                    else -> "Android 13+: if Accessibility is greyed out, open App Info → menu (⋮) → Allow restricted settings."
                }
            )
        }
        when (family) {
            OemFamily.SAMSUNG -> steps.add(
                when (eff) {
                    "ar" -> "Samsung OneUI: اضبط بطارية SkyPilot على «غير مقيد» وأضفه لقائمة التطبيقات التي لا تدخل في السكون."
                    "fr" -> "Samsung OneUI : réglez Batterie sur « Non restreinte » et excluez SkyPilot de la mise en veille."
                    else -> "Samsung OneUI: set Battery to Unrestricted and exclude SkyPilot from Sleeping Apps."
                }
            )
            OemFamily.XIAOMI -> steps.add(
                when (eff) {
                    "ar" -> "Xiaomi HyperOS/MIUI: فعّل التشغيل التلقائي (Autostart)، والنوافذ المنبثقة في الخلفية، وتصحيح USB (إعدادات الأمان) لعمل Shizuku."
                    "fr" -> "Xiaomi HyperOS/MIUI : activez Démarrage auto, Fenêtres pop-up en arrière-plan et Débogage USB (sécurité) pour Shizuku."
                    else -> "Xiaomi HyperOS/MIUI: enable Autostart, Display pop-up windows in background, and USB Debugging (Security Settings) for Shizuku."
                }
            )
            OemFamily.OPPO_ONEPLUS -> steps.add(
                when (eff) {
                    "ar" -> "OPPO/OnePlus/Realme: فعّل التشغيل التلقائي وأوقف «مراقبة الأذونات» في خيارات المطور لعمل Shizuku بسلاسة."
                    "fr" -> "OPPO/OnePlus/Realme : activez Lancement auto et désactivez la surveillance des permissions (Options développeur) pour Shizuku."
                    else -> "OPPO/OnePlus/Realme: enable Auto-Launch and disable Permission Monitoring in Developer Options for Shizuku."
                }
            )
            OemFamily.VIVO -> steps.add(
                when (eff) {
                    "ar" -> "Vivo/iQOO: فعّل التشغيل في الخلفية (High background power consumption) واستثنِ التطبيق من مدير iManager."
                    "fr" -> "Vivo/iQOO : autorisez l'exécution en arrière-plan et excluez SkyPilot d'iManager."
                    else -> "Vivo/iQOO: allow high background power usage and whitelist SkyPilot in iManager."
                }
            )
            OemFamily.HUAWEI_HONOR -> steps.add(
                when (eff) {
                    "ar" -> "Huawei/Honor: في البطارية ← تشغيل التطبيقات، اختر الإدارة اليدوية وفعّل التشغيل التلقائي والتشغيل في الخلفية."
                    "fr" -> "Huawei/Honor : Batterie → Lancement d'applications → Gérer manuellement (Auto-lancement + Arrière-plan)."
                    else -> "Huawei/Honor: Battery → App Launch → Manage manually (enable Auto-launch & Run in background)."
                }
            )
            else -> steps.add(
                when (eff) {
                    "ar" -> "يعمل SkyPilot بالكامل عبر خدمة إمكانية الوصول على جميع أجهزة أندرويد 11+، ويزيد Shizuku السرعة اختيارياً."
                    "fr" -> "SkyPilot fonctionne entièrement via Accessibilité sur Android 11+ ; Shizuku reste optionnel pour plus de vitesse."
                    else -> "SkyPilot works fully via Accessibility on Android 11+ devices; Shizuku is optional for sub-25ms turbo input."
                }
            )
        }
        return OemAdvice(family, headline, steps, restrictedHint)
    }

    /**
     * Opens the best OEM autostart / background-permission settings screen, falling back safely
     * to standard Android Application Details (where "Allow restricted settings" & Battery live).
     */
    fun openOemOptimizationSettings(context: Context): Boolean {
        val candidates = when (detectOem()) {
            OemFamily.XIAOMI -> listOf(
                ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                ComponentName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
            )
            OemFamily.OPPO_ONEPLUS -> listOf(
                ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity")
            )
            OemFamily.VIVO -> listOf(
                ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
                ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")
            )
            OemFamily.HUAWEI_HONOR -> listOf(
                ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
            )
            else -> emptyList()
        }

        for (comp in candidates) {
            try {
                val intent = Intent().setComponent(comp).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (intent.resolveActivity(context.packageManager) != null) {
                    context.startActivity(intent)
                    return true
                }
            } catch (_: Throwable) {}
        }

        return try {
            val details = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(details)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
