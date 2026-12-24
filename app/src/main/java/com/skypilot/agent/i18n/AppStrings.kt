package com.skypilot.agent.i18n

import androidx.compose.runtime.staticCompositionLocalOf
import com.skypilot.agent.config.LiveModel
import com.skypilot.agent.config.ThinkingLevel
import com.skypilot.agent.config.TrustLevel
import com.skypilot.agent.live.AgentPhase
import com.skypilot.agent.live.MissionRecord
import com.skypilot.agent.live.MissionStepSummary
import java.util.Locale

enum class AppLanguage(val code: String, val nativeLabel: String) {
    ENGLISH("en", "English"),
    ARABIC("ar", "العربية"),
    FRENCH("fr", "Français"),
    SYSTEM("system", "System");

    companion object {
        fun fromCode(code: String?): AppLanguage =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: ENGLISH
    }
}

enum class UnlockStatusKey {
    ALREADY_UNLOCKED,
    SHIZUKU_UNLOCKED,
    SWIPE_UNLOCKED,
    PIN_MISSING,
    SHIZUKU_PIN_UNLOCKED,
    A11Y_PIN_UNLOCKED,
    FAILED
}

data class UiStrings(
    val langCode: String,
    val isRtl: Boolean,

    // Navigation & Top Bar
    val navPilot: String,
    val navMissions: String,
    val navAuthority: String,
    val topTitlePilot: String,
    val topTitleMissions: String,
    val topTitleAuthority: String,
    val statusShizukuActive: String,
    val statusAccessibilityReady: String,
    val statusSetupRequired: String,
    val selectModelDesc: String,
    val clearLogsDesc: String,
    val logsCleared: String,

    // Setup Banner
    val setupAddKey: String,
    val setupAddKeyCta: String,
    val setupEnableA11y: String,
    val setupEnableA11yCta: String,
    val setupAllowMic: String,
    val setupAllowMicCta: String,

    // Live Orb & Pilot Stage
    val orbStart: String,
    val orbStop: String,
    val orbStartDesc: String,
    val orbStopDesc: String,
    val liveTag: String,
    val taintGuardBadge: String,
    val thinkingPrefix: String,
    val livePlanTitle: String,
    val liveCaptionTitle: String,
    val logsCountFmt: String,
    val lastMissionFmt: String,
    val saveAsRoutineDesc: String,
    val replayDesc: String,

    // Quick Missions (2x2)
    val qmSeeScreenTitle: String,
    val qmSeeScreenPrompt: String,
    val qmNotificationsTitle: String,
    val qmNotificationsPrompt: String,
    val qmStatusTitle: String,
    val qmStatusPrompt: String,
    val qmWhatsAppTitle: String,
    val qmWhatsAppPrompt: String,

    // Action Chips & Input Bar
    val micLabel: String,
    val mutedLabel: String,
    val screenStreamFmt: String,
    val stepsCountFmt: String,
    val inputPlaceholder: String,
    val duplexPlaceholder: String,
    val sendDesc: String,

    // Missions & Timeline Tab
    val filterMissionCards: String,
    val filterRoutines: String,
    val filterAllLogs: String,
    val filterToolsOnly: String,
    val emptyMissionsTitle: String,
    val emptyMissionsSubtitle: String,
    val emptyRoutinesTitle: String,
    val emptyRoutinesSubtitle: String,
    val emptyLogsTitle: String,
    val emptyLogsSubtitle: String,
    val replayBtn: String,
    val saveRoutineBtn: String,
    val routineSavedMsg: String,
    val routineDeletedMsg: String,
    val copiedMsg: String,
    val copyDesc: String,
    val deleteDesc: String,
    val runRoutineDesc: String,
    val roleUser: String,
    val roleModel: String,
    val roleTool: String,
    val roleAlert: String,
    val roleSystem: String,

    // Model Picker Sheet
    val modelSheetTitle: String,
    val modelSheetStopHint: String,
    val modelThinkingHint: String,
    val modelSelectedFmt: String,
    val thinkingSelectedFmt: String,

    // Trust Dial & Authority Card
    val trustDialPrefix: String,
    val trustShortRead: String,
    val trustShortInteractive: String,
    val trustShortAuto: String,
    val trustShortFull: String,
    val biometricRequiredDesc: String,
    val shizukuFastActive: String,
    val shizukuConnected: String,
    val testShizukuBtn: String,
    val shizukuTapToGrant: String,
    val shizukuAutoDoctorStopped: String,
    val biometricTitle: String,
    val biometricSubtitleFmt: String,
    val biometricSuccessFmt: String,
    val biometricCancelled: String,
    val trustUpdatedFmt: String,

    // Settings Groups
    val grpPermissions: String,
    val permA11yTitle: String,
    val permA11ySub: String,
    val permShizukuTitle: String,
    val permShizukuGrantedSub: String,
    val permShizukuRunningSub: String,
    val permShizukuStoppedSub: String,
    val permRuntimeTitle: String,
    val permRuntimeSub: String,
    val permNotifTitle: String,
    val permNotifSub: String,
    val permOverlayTitle: String,
    val permOverlaySub: String,
    val permBatteryTitle: String,
    val permBatterySub: String,
    val btnEnabled: String,
    val btnEnable: String,
    val btnDefaultAssistant: String,

    val grpMemory: String,
    val memoryHint: String,
    val memoryKeyLabel: String,
    val memoryValLabel: String,
    val memorySaveBtn: String,
    val memorySavedMsg: String,
    val memoryDeletedFmt: String,
    val learnedTitle: String,
    val learnedFmt: String,
    val learnedForget: String,

    val grpApiKey: String,
    val apiKeyLabel: String,
    val apiKeySaveBtn: String,
    val apiKeySavedMsg: String,

    val grpPin: String,
    val pinHint: String,
    val pinLabelSaved: String,
    val pinLabelOptional: String,
    val pinSaveBtn: String,
    val pinClearBtn: String,
    val pinTestBtn: String,
    val pinSavedMsg: String,
    val pinClearedMsg: String,

    val grpAppearance: String,
    val uiLanguageLabel: String,
    val themeModeLabel: String,
    val themeDark: String,
    val themeLight: String,
    val themeSystem: String,
    val swDynamicColorTitle: String,
    val swDynamicColorSub: String,
    val swEdgeGlowTitle: String,
    val swEdgeGlowSub: String,
    val swAimReticleTitle: String,
    val swAimReticleSub: String,
    val swVolComboTitle: String,
    val swVolComboSub: String,

    val grpVoicePrivacy: String,
    val voicePresetLabel: String,
    val spokenLangLabel: String,
    val swPrivacyBlurTitle: String,
    val swPrivacyBlurSub: String,
    val swLiveStreamTitle: String,
    val swLiveStreamSub: String,
    val swSomTitle: String,
    val swSomSub: String,
    val swTurnTakingTitle: String,
    val swTurnTakingSub: String,
    val swFloatingHudTitle: String,
    val swFloatingHudSub: String,
    val swPreferShizukuTitle: String,
    val swPreferShizukuSub: String,
    val swProactiveVideoTitle: String,
    val swProactiveVideoSub: String,
    val swGoogleSearchTitle: String,
    val swGoogleSearchSub: String,
    val customPromptLabel: String,

    // Floating HUD & Confirmation Card
    val hudTapToOpen: String,
    val hudOpenAppBtn: String,
    val hudMuteDesc: String,
    val hudVisionDesc: String,
    val hudStopDesc: String,
    val confirmHint: String,
    val confirmCancelBtn: String,
    val confirmHoldBtn: String,
    val waitingConfirmBanner: String,

    // Service & Notifications
    val notifTitle: String,
    val notifStopAction: String,
    val notifActiveFmt: String,
    val notifConnectingFmt: String,
    val errMissingKey: String,
    val errMissingMic: String,
    val errMicInit: String,
    val sessionConnectedLog: String,
    val sessionStartedLogFmt: String,
    val thinkingCommandBanner: String,
    val duplexTextOnlyLog: String,
    val visionEnabledLog: String,
    val visionDisabledLog: String,
    val listeningBanner: String,
    val speakingBanner: String,
    val listeningToYouBanner: String,
    val thinkingBanner: String,
    val connectionErrorBanner: String,
    val reconnectingAttemptFmt: String,
    val dailyLimitFmt: String,
    val missionDoneOutcome: String,
    val missionEndedOutcome: String,
    val missionErrorOutcome: String,
    val sharedDocReceivedFmt: String,
    val shizukuGrantedToast: String,
    val shizukuDeniedToast: String,
    val shizukuNotActiveToast: String,
    val shizukuAlreadyGrantedToast: String,
    val shizukuTestOkFmt: String,
    val shizukuTestFailFmt: String,
    val micPermissionNeededToast: String,

    // M3 Resilience, Notifications, Search, Setup & System Entrypoints
    val typingProtectedText: String,
    val callPausedBanner: String,
    val networkOfflineBanner: String,
    val networkRestoredLog: String,
    val notifMuteAction: String,
    val notifUnmuteAction: String,
    val notifVisionOnAction: String,
    val notifVisionOffAction: String,
    val searchMissionsHint: String,
    val clearMissionsBtn: String,
    val clearMissionsConfirm: String,
    val missionsClearedMsg: String,
    val exportMissionDesc: String,
    val deleteMissionDesc: String,
    val setupChecklistTitle: String,
    val setupStepDone: String,
    val setupStepPending: String,
    val tileActiveSub: String,
    val tileIdleSub: String,
    val widgetActiveStatus: String,
    val needSetupLaunchToast: String
)

object AppStrings {

    fun resolveEffectiveCode(savedCode: String): String {
        val norm = savedCode.lowercase(Locale.US)
        if (norm == "en" || norm == "ar" || norm == "fr") return norm
        return when (Locale.getDefault().language.lowercase(Locale.US)) {
            "ar" -> "ar"
            "fr" -> "fr"
            else -> "en"
        }
    }

    fun forCode(savedCode: String): UiStrings = when (resolveEffectiveCode(savedCode)) {
        "ar" -> ARABIC
        "fr" -> FRENCH
        else -> ENGLISH
    }

    fun phaseLabel(phase: AgentPhase, code: String): String = when (resolveEffectiveCode(code)) {
        "ar" -> when (phase) {
            AgentPhase.IDLE -> "جاهز للانطلاق"
            AgentPhase.CONNECTING -> "جارٍ الاتصال بالذكاء الاصطناعي..."
            AgentPhase.LISTENING -> "يستمع ويرى الشاشة"
            AgentPhase.THINKING -> "يفكّر ويخطّط..."
            AgentPhase.ACTING -> "ينفّذ على الهاتف..."
            AgentPhase.SPEAKING -> "يتحدّث إليك"
            AgentPhase.RECONNECTING -> "إعادة الاتصال بسلاسة..."
            AgentPhase.ERROR -> "توقّف بسبب خطأ"
        }
        "fr" -> when (phase) {
            AgentPhase.IDLE -> "Prêt à démarrer"
            AgentPhase.CONNECTING -> "Connexion à l'IA..."
            AgentPhase.LISTENING -> "Écoute et observe l'écran"
            AgentPhase.THINKING -> "Réfléchit et planifie..."
            AgentPhase.ACTING -> "Contrôle le téléphone..."
            AgentPhase.SPEAKING -> "Vous parle"
            AgentPhase.RECONNECTING -> "Reconnexion fluide..."
            AgentPhase.ERROR -> "Arrêté suite à une erreur"
        }
        else -> when (phase) {
            AgentPhase.IDLE -> "Ready to launch"
            AgentPhase.CONNECTING -> "Connecting to AI..."
            AgentPhase.LISTENING -> "Listening & watching screen"
            AgentPhase.THINKING -> "Thinking & planning..."
            AgentPhase.ACTING -> "Controlling phone..."
            AgentPhase.SPEAKING -> "Speaking to you"
            AgentPhase.RECONNECTING -> "Reconnecting seamlessly..."
            AgentPhase.ERROR -> "Stopped due to error"
        }
    }

    fun trustTitle(level: TrustLevel, code: String): String = when (resolveEffectiveCode(code)) {
        "ar" -> level.arabicTitle
        "fr" -> when (level) {
            TrustLevel.READ_ONLY -> "Lecture seule"
            TrustLevel.INTERACTIVE -> "Interactif confirmé"
            TrustLevel.AUTONOMOUS -> "Autonome"
            TrustLevel.FULL_AUTHORITY -> "Autorité totale"
        }
        else -> when (level) {
            TrustLevel.READ_ONLY -> "Read-Only"
            TrustLevel.INTERACTIVE -> "Interactive"
            TrustLevel.AUTONOMOUS -> "Autonomous"
            TrustLevel.FULL_AUTHORITY -> "Full Authority"
        }
    }

    fun trustSubtitle(level: TrustLevel, code: String): String = when (resolveEffectiveCode(code)) {
        "ar" -> level.subtitle
        "fr" -> when (level) {
            TrustLevel.READ_ONLY -> "Voit l'écran, lit les notifications et répond à la voix sans toucher aucun bouton."
            TrustLevel.INTERACTIVE -> "Navigue normalement et demande confirmation avant messages, appels ou commandes système."
            TrustLevel.AUTONOMOUS -> "Exécute la plupart des tâches automatiquement avec confirmation pour les actions sensibles."
            TrustLevel.FULL_AUTHORITY -> "Pouvoir maximal tout en gardant la confirmation sur banques, suppressions et injections."
        }
        else -> when (level) {
            TrustLevel.READ_ONLY -> "Sees screen, reads notifications, and answers by voice without touching any control."
            TrustLevel.INTERACTIVE -> "Handles normal navigation and asks confirmation before sending messages, calls, or shell writes."
            TrustLevel.AUTONOMOUS -> "Runs multi-step tasks swiftly while still confirming sensitive outbound & banking actions."
            TrustLevel.FULL_AUTHORITY -> "Maximum device power while enforcing confirmation on banking apps, destructive wipes, and prompt injection."
        }
    }

    fun modelSubtitle(model: LiveModel, code: String): String = when (resolveEffectiveCode(code)) {
        "ar" -> model.subtitle
        "fr" -> when (model) {
            LiveModel.GEMINI_LIVE_1 -> "Idéal pour les outils multi-étapes et la voix multilingue (gratuit + payant)"
            LiveModel.GEMINI_LIVE_DUPLEX_1 -> "Voix & vision 1 FPS duplex (les outils nécessitent une réflexion en arrière-plan)"
            LiveModel.GEMINI_4_LIVE -> "Vidéo proactive + 70 langues + reprise de sessions longues"
            LiveModel.OPENAI_GPT_LIVE_1_2 -> "La voix la plus récente d'OpenAI ; GPT-6.2 Sol réfléchit et agit derrière (payant)"
            LiveModel.OPENAI_GPT_REALTIME -> "Voix bidirectionnelle instantanée + vision d'écran & outils via OpenAI Realtime"
            LiveModel.OPENAI_GPT_REALTIME_MINI -> "Version plus rapide et économique d'OpenAI Realtime"
            LiveModel.CLAUDE_SONNET -> "Raisonnement visuel et précision d'outils de pointe par Anthropic"
            LiveModel.CLAUDE_HAIKU -> "Modèle Anthropic rapide et léger pour le contrôle quotidien"
            LiveModel.OPENROUTER_VISION -> "Accès à des centaines de modèles vision (Claude / GPT / Qwen) avec une seule clé"
            LiveModel.LOCAL_COMPAT_VISION -> "100 % privé en local via Ollama, LM Studio, vLLM ou serveur OpenAI-compatible"
        }
        else -> when (model) {
            LiveModel.GEMINI_LIVE_1 -> "Best for reliable multi-step phone tools & voice (Free + Paid)"
            LiveModel.GEMINI_LIVE_DUPLEX_1 -> "Full-duplex voice & 1 FPS vision (tools require background thinking)"
            LiveModel.GEMINI_4_LIVE -> "Proactive video + 70 languages + long session resumption"
            LiveModel.OPENAI_GPT_LIVE_1_2 -> "OpenAI's newest voice, with GPT-6.2 Sol thinking and acting behind it (paid)"
            LiveModel.OPENAI_GPT_REALTIME -> "Real-time bidirectional voice + rolling screen vision & tools via OpenAI Realtime"
            LiveModel.OPENAI_GPT_REALTIME_MINI -> "Faster, lower-cost OpenAI Realtime for live voice & phone control"
            LiveModel.CLAUDE_SONNET -> "Frontier visual planning & tool accuracy via Anthropic Messages API"
            LiveModel.CLAUDE_HAIKU -> "Fast, lightweight Anthropic vision pilot for everyday phone tasks"
            LiveModel.OPENROUTER_VISION -> "Access 100+ vision models (Claude / GPT / Gemini / Qwen) with one key"
            LiveModel.LOCAL_COMPAT_VISION -> "100% local privacy via Ollama, LM Studio, vLLM, or any OpenAI-compatible host"
        }
    }

    fun thinkingLabel(level: ThinkingLevel, code: String): String = when (resolveEffectiveCode(code)) {
        "ar" -> level.label
        "fr" -> when (level) {
            ThinkingLevel.MINIMAL -> "Ultra-rapide"
            ThinkingLevel.LOW -> "Faible"
            ThinkingLevel.MEDIUM -> "Équilibré"
            ThinkingLevel.HIGH -> "Profond"
        }
        else -> when (level) {
            ThinkingLevel.MINIMAL -> "Ultra-Fast"
            ThinkingLevel.LOW -> "Low"
            ThinkingLevel.MEDIUM -> "Balanced"
            ThinkingLevel.HIGH -> "Deep"
        }
    }

    fun toolActionLabel(toolName: String, argPreview: String, code: String): String = when (resolveEffectiveCode(code)) {
        "ar" -> when (toolName) {
            "see_screen" -> "يفحص الشاشة..."
            "read_screen_text" -> "يقرأ كامل نص الشاشة..."
            "update_plan" -> "يحدّث خطة التنفيذ..."
            "create_automation" -> "ينشئ مهمة تلقائية..."
            "list_automations" -> "يعرض المهام التلقائية..."
            "report_result" -> "يدوّن النتيجة..."
            "show_me" -> "يشير إلى مكان..."
            "use_skill" -> "يقرأ مهارة..."
            "delete_automation" -> "يحذف مهمة تلقائية..."
            "tap_element" -> if (argPreview.isNotBlank()) "ينقر العنصر #$argPreview" else "ينقر عنصراً"
            "tap_text" -> if (argPreview.isNotBlank()) "ينقر «$argPreview»" else "ينقر نصاً"
            "tap" -> "ينقر على الشاشة"
            "tap_sequence" -> if (argPreview.isNotBlank()) "يضغط بالتتابع: $argPreview" else "يضغط عدة أزرار"
            "double_tap" -> "نقر مزدوج"
            "long_press" -> "ضغط مطوّل"
            "set_slider" -> "يحرّك الشريط"
            "swipe", "scroll" -> "يمرّر الشاشة"
            "type_text" -> "يكتب نصاً..."
            "press_key" -> if (argPreview.isNotBlank()) "يضغط زر $argPreview" else "يضغط زراً"
            "whatsapp_send" -> "يجهّز رسالة واتساب..."
            "resolve_contact", "search_contacts" -> "يبحث عن جهة الاتصال..."
            "toggle_setting" -> if (argPreview.isNotBlank()) "يبدّل $argPreview" else "يبدّل الإعداد"
            "navigate_to" -> "يشغّل الملاحة..."
            "play_media" -> "يبحث ويشغّل الوسائط..."
            "calendar_add" -> "يضيف موعداً للتقويم..."
            "share_screenshot" -> "يشارك لقطة الشاشة..."
            "read_document" -> "يحلّل المستند المشارك..."
            "read_file" -> "يقرأ الملف..."
            "zoom" -> "يكبّر جزءاً من الشاشة..."
            "open_settings_page" -> "يفتح صفحة الإعدادات..."
            "open_app" -> if (argPreview.isNotBlank()) "يفتح $argPreview" else "يفتح تطبيقاً"
            "list_apps" -> "يستعرض التطبيقات المثبتة..."
            "open_url" -> "يفتح رابطاً..."
            "wake_and_unlock" -> "يفتح قفل الهاتف..."
            "make_call" -> if (argPreview.isNotBlank()) "يتصل بـ $argPreview" else "يجري مكالمة"
            "send_sms" -> "يرسل رسالة نصية..."
            "set_alarm" -> "يضبط المنبّه..."
            "set_timer" -> "يضبط المؤقّت..."
            "read_notifications" -> "يقرأ الإشعارات..."
            "reply_notification" -> "يرد على الإشعار..."
            "run_shell" -> "ينفّذ أمر نظام (Shizuku)"
            "force_stop_app" -> if (argPreview.isNotBlank()) "يوقف تطبيق $argPreview" else "يوقف التطبيق"
            "wait_seconds" -> "ينتظر لحظة..."
            "remember_note" -> "يحفظ في الذاكرة..."
            "recall_notes" -> "يسترجع الذاكرة..."
            "device_control" -> "يضبط إعدادات الجهاز"
            "device_status" -> "يفحص حالة الهاتف..."
            else -> "ينفّذ $toolName"
        }
        "fr" -> when (toolName) {
            "see_screen" -> "Analyse de l'écran..."
            "read_screen_text" -> "Lecture du texte à l'écran..."
            "update_plan" -> "Mise à jour du plan..."
            "create_automation" -> "Création d'une automatisation..."
            "list_automations" -> "Lecture des automatisations..."
            "report_result" -> "Note du résultat..."
            "show_me" -> "Montre l'endroit..."
            "use_skill" -> "Lit une compétence..."
            "delete_automation" -> "Suppression d'une automatisation..."
            "tap_element" -> if (argPreview.isNotBlank()) "Appui sur #$argPreview" else "Appui sur élément"
            "tap_text" -> if (argPreview.isNotBlank()) "Appui « $argPreview »" else "Appui sur texte"
            "tap" -> "Appui sur l'écran"
            "tap_sequence" -> if (argPreview.isNotBlank()) "Appuis : $argPreview" else "Plusieurs appuis"
            "double_tap" -> "Double appui"
            "long_press" -> "Appui long"
            "set_slider" -> "Réglage du curseur..."
            "swipe", "scroll" -> "Défilement..."
            "type_text" -> "Saisie de texte..."
            "press_key" -> if (argPreview.isNotBlank()) "Touche $argPreview" else "Appui sur touche"
            "whatsapp_send" -> "Préparation WhatsApp..."
            "resolve_contact", "search_contacts" -> "Recherche de contact..."
            "toggle_setting" -> if (argPreview.isNotBlank()) "Bascule $argPreview" else "Bascule réglage"
            "navigate_to" -> "Lancement navigation..."
            "play_media" -> "Lecture média..."
            "calendar_add" -> "Ajout à l'agenda..."
            "share_screenshot" -> "Partage capture d'écran..."
            "read_document" -> "Analyse du document..."
            "read_file" -> "Lecture du fichier..."
            "zoom" -> "Zoom sur l'écran..."
            "open_settings_page" -> "Ouverture paramètres..."
            "open_app" -> if (argPreview.isNotBlank()) "Ouverture de $argPreview" else "Ouverture d'application"
            "list_apps" -> "Liste des applications..."
            "open_url" -> "Ouverture du lien..."
            "wake_and_unlock" -> "Déverrouillage..."
            "make_call" -> if (argPreview.isNotBlank()) "Appel vers $argPreview" else "Appel en cours"
            "send_sms" -> "Envoi du SMS..."
            "set_alarm" -> "Réglage de l'alarme..."
            "set_timer" -> "Lancement du minuteur..."
            "read_notifications" -> "Lecture notifications..."
            "reply_notification" -> "Réponse notification..."
            "run_shell" -> "Commande système (Shizuku)"
            "force_stop_app" -> if (argPreview.isNotBlank()) "Arrêt de $argPreview" else "Arrêt de l'application"
            "wait_seconds" -> "Patiente..."
            "remember_note" -> "Enregistrement en mémoire..."
            "recall_notes" -> "Lecture de la mémoire..."
            "device_control" -> "Réglage appareil"
            "device_status" -> "Vérification état téléphone..."
            else -> "Exécution : $toolName"
        }
        else -> when (toolName) {
            "see_screen" -> "Inspecting screen..."
            "read_screen_text" -> "Reading full screen text..."
            "update_plan" -> "Updating live plan..."
            "create_automation" -> "Creating an automation..."
            "list_automations" -> "Listing automations..."
            "report_result" -> "Noting the result..."
            "show_me" -> "Showing you where..."
            "use_skill" -> "Reading a skill..."
            "delete_automation" -> "Deleting an automation..."
            "tap_element" -> if (argPreview.isNotBlank()) "Tapping element #$argPreview" else "Tapping element"
            "tap_text" -> if (argPreview.isNotBlank()) "Tapping \"$argPreview\"" else "Tapping label"
            "tap" -> "Tapping screen"
            "tap_sequence" -> if (argPreview.isNotBlank()) "Pressing $argPreview" else "Pressing several buttons"
            "double_tap" -> "Double tapping"
            "long_press" -> "Long pressing"
            "set_slider" -> "Moving slider"
            "swipe", "scroll" -> "Scrolling screen"
            "type_text" -> "Typing text..."
            "press_key" -> if (argPreview.isNotBlank()) "Pressing $argPreview" else "Pressing key"
            "whatsapp_send" -> "Preparing WhatsApp message..."
            "resolve_contact", "search_contacts" -> "Resolving contact..."
            "toggle_setting" -> if (argPreview.isNotBlank()) "Toggling $argPreview" else "Toggling setting"
            "navigate_to" -> "Launching navigation..."
            "play_media" -> "Playing media..."
            "calendar_add" -> "Adding calendar event..."
            "share_screenshot" -> "Sharing screenshot..."
            "read_document" -> "Analyzing shared document..."
            "read_file" -> "Reading the file..."
            "zoom" -> "Looking closer..."
            "open_settings_page" -> "Opening settings page..."
            "open_app" -> if (argPreview.isNotBlank()) "Opening $argPreview" else "Opening app"
            "list_apps" -> "Listing installed apps..."
            "open_url" -> "Opening link..."
            "wake_and_unlock" -> "Waking & unlocking phone..."
            "make_call" -> if (argPreview.isNotBlank()) "Calling $argPreview" else "Placing call"
            "send_sms" -> "Sending SMS..."
            "set_alarm" -> "Setting alarm..."
            "set_timer" -> "Starting timer..."
            "read_notifications" -> "Reading notifications..."
            "reply_notification" -> "Replying to notification..."
            "run_shell" -> "Running shell command (Shizuku)"
            "force_stop_app" -> if (argPreview.isNotBlank()) "Stopping $argPreview" else "Force-stopping app"
            "wait_seconds" -> "Waiting..."
            "remember_note" -> "Saving to memory..."
            "recall_notes" -> "Recalling memory..."
            "device_control" -> "Adjusting device settings"
            "device_status" -> "Checking phone status..."
            else -> "Running $toolName"
        }
    }

    fun stepSummaryLabel(toolName: String, argPreview: String, code: String): String {
        val a = argPreview.trim()
        return when (resolveEffectiveCode(code)) {
            "ar" -> when (toolName) {
                "see_screen" -> "فحص الشاشة"
                "read_screen_text" -> "قراءة نص الشاشة كاملاً"
                "update_plan" -> "تحديث خطة التنفيذ"
                "create_automation" -> if (a.isNotEmpty()) "مهمة تلقائية: $a" else "إنشاء مهمة تلقائية"
                "list_automations" -> "عرض المهام التلقائية"
                "report_result" -> "دوّن النتيجة"
                "show_me" -> "أشار إلى مكان"
                "use_skill" -> "قرأ مهارة"
                "delete_automation" -> "حذف مهمة تلقائية"
                "tap_element" -> if (a.isNotEmpty()) "نقر «$a»" else "نقر عنصر"
                "tap_text" -> if (a.isNotEmpty()) "نقر «$a»" else "نقر نص"
                "tap" -> if (a.isNotEmpty()) "نقر ($a)" else "نقر على الشاشة"
                "tap_sequence" -> if (a.isNotEmpty()) "ضغط بالتتابع: $a" else "ضغط عدة أزرار"
                "double_tap" -> if (a.isNotEmpty()) "نقر مزدوج ($a)" else "نقر مزدوج"
                "long_press" -> if (a.isNotEmpty()) "ضغط مطوّل ($a)" else "ضغط مطوّل"
                "set_slider" -> "تحريك الشريط"
                "swipe" -> "تمرير الشاشة"
                "scroll" -> if (a.isNotEmpty()) "تمرير ($a)" else "تمرير الشاشة"
                "type_text" -> if (a.isNotEmpty()) "كتابة «$a»" else "كتابة نص"
                "press_key" -> if (a.isNotEmpty()) "ضغط زر $a" else "ضغط زر"
                "resolve_contact", "search_contacts" -> if (a.isNotEmpty()) "بحث عن جهة اتصال: $a" else "بحث في جهات الاتصال"
                "whatsapp_send" -> if (a.isNotEmpty()) "واتساب إلى $a" else "إرسال رسالة واتساب"
                "toggle_setting" -> if (a.isNotEmpty()) "تبديل $a" else "تبديل إعداد"
                "navigate_to" -> if (a.isNotEmpty()) "ملاحة إلى $a" else "بدء الملاحة"
                "play_media" -> if (a.isNotEmpty()) "تشغيل «$a»" else "تشغيل وسائط"
                "calendar_add" -> if (a.isNotEmpty()) "إضافة موعد: $a" else "إضافة موعد للتقويم"
                "share_screenshot" -> "مشاركة لقطة شاشة"
                "read_document" -> if (a.isNotEmpty()) "تحليل مستند: $a" else "تحليل المستند"
                "read_file" -> if (a.isNotEmpty()) "قراءة ملف: $a" else "قراءة ملف"
                "zoom" -> "تكبير جزء من الشاشة"
                "open_settings_page" -> if (a.isNotEmpty()) "فتح إعدادات: $a" else "فتح الإعدادات"
                "open_app" -> if (a.isNotEmpty()) "فتح $a" else "فتح تطبيق"
                "list_apps" -> "عرض قائمة التطبيقات"
                "open_url" -> if (a.isNotEmpty()) "فتح رابط: $a" else "فتح رابط"
                "wake_and_unlock" -> "إيقاظ وفتح القفل"
                "device_status" -> if (a.isNotEmpty()) "فحص حالة الهاتف ($a)" else "فحص حالة الهاتف"
                "device_control" -> if (a.isNotEmpty()) "ضبط الجهاز: $a" else "ضبط إعدادات الجهاز"
                "make_call" -> if (a.isNotEmpty()) "اتصال بـ $a" else "إجراء مكالمة"
                "send_sms" -> if (a.isNotEmpty()) "رسالة SMS إلى $a" else "إرسال رسالة SMS"
                "set_alarm" -> if (a.isNotEmpty()) "ضبط منبّه $a" else "ضبط منبّه"
                "set_timer" -> if (a.isNotEmpty()) "مؤقّت $a" else "ضبط مؤقّت"
                "read_notifications" -> if (a.isNotEmpty()) "قراءة الإشعارات ($a)" else "قراءة الإشعارات"
                "reply_notification" -> "رد على إشعار"
                "run_shell" -> if (a.isNotEmpty()) "أمر نظام: $a" else "تنفيذ أمر نظام"
                "force_stop_app" -> if (a.isNotEmpty()) "إيقاف $a" else "إيقاف تطبيق"
                "wait_seconds" -> if (a.isNotEmpty()) "انتظار $a" else "انتظار"
                "remember_note" -> if (a.isNotEmpty()) "حفظ ذاكرة: $a" else "حفظ في الذاكرة"
                "recall_notes" -> "استرجاع الذاكرة"
                else -> if (a.isNotEmpty()) "$toolName: $a" else toolName
            }
            "fr" -> when (toolName) {
                "see_screen" -> "Capture d'écran"
                "read_screen_text" -> "Lecture du texte"
                "update_plan" -> "Mise à jour du plan"
                "create_automation" -> if (a.isNotEmpty()) "Automatisation : $a" else "Nouvelle automatisation"
                "list_automations" -> "Liste des automatisations"
                "report_result" -> "Résultat noté"
                "show_me" -> "Endroit montré"
                "use_skill" -> "Compétence lue"
                "delete_automation" -> "Suppression d'une automatisation"
                "tap_element" -> if (a.isNotEmpty()) "Appui « $a »" else "Appui élément"
                "tap_text" -> if (a.isNotEmpty()) "Appui « $a »" else "Appui texte"
                "tap" -> if (a.isNotEmpty()) "Appui ($a)" else "Appui écran"
                "tap_sequence" -> if (a.isNotEmpty()) "Appuis : $a" else "Plusieurs appuis"
                "double_tap" -> if (a.isNotEmpty()) "Double appui ($a)" else "Double appui"
                "long_press" -> if (a.isNotEmpty()) "Appui long ($a)" else "Appui long"
                "set_slider" -> "Réglage du curseur"
                "swipe" -> "Balayage écran"
                "scroll" -> if (a.isNotEmpty()) "Défilement ($a)" else "Défilement"
                "type_text" -> if (a.isNotEmpty()) "Saisie « $a »" else "Saisie de texte"
                "press_key" -> if (a.isNotEmpty()) "Touche $a" else "Appui touche"
                "resolve_contact", "search_contacts" -> if (a.isNotEmpty()) "Recherche contact : $a" else "Recherche contact"
                "whatsapp_send" -> if (a.isNotEmpty()) "WhatsApp à $a" else "Message WhatsApp"
                "toggle_setting" -> if (a.isNotEmpty()) "Bascule $a" else "Bascule réglage"
                "navigate_to" -> if (a.isNotEmpty()) "Navigation vers $a" else "Navigation"
                "play_media" -> if (a.isNotEmpty()) "Lecture « $a »" else "Lecture média"
                "calendar_add" -> if (a.isNotEmpty()) "Événement : $a" else "Ajout agenda"
                "share_screenshot" -> "Partage capture d'écran"
                "read_document" -> if (a.isNotEmpty()) "Analyse : $a" else "Analyse document"
                "read_file" -> if (a.isNotEmpty()) "Lecture : $a" else "Lecture d\'un fichier"
                "zoom" -> "Zoom sur l\'écran"
                "open_settings_page" -> if (a.isNotEmpty()) "Paramètres : $a" else "Paramètres"
                "open_app" -> if (a.isNotEmpty()) "Ouverture $a" else "Ouverture app"
                "list_apps" -> "Liste des apps"
                "open_url" -> if (a.isNotEmpty()) "Lien : $a" else "Ouverture lien"
                "wake_and_unlock" -> "Réveil & déverrouillage"
                "device_status" -> if (a.isNotEmpty()) "État téléphone ($a)" else "État téléphone"
                "device_control" -> if (a.isNotEmpty()) "Contrôle : $a" else "Réglage appareil"
                "make_call" -> if (a.isNotEmpty()) "Appel vers $a" else "Appel"
                "send_sms" -> if (a.isNotEmpty()) "SMS à $a" else "Envoi SMS"
                "set_alarm" -> if (a.isNotEmpty()) "Alarme $a" else "Réglage alarme"
                "set_timer" -> if (a.isNotEmpty()) "Minuteur $a" else "Minuteur"
                "read_notifications" -> if (a.isNotEmpty()) "Notifications ($a)" else "Notifications"
                "reply_notification" -> "Réponse notification"
                "run_shell" -> if (a.isNotEmpty()) "Shell : $a" else "Commande shell"
                "force_stop_app" -> if (a.isNotEmpty()) "Arrêt $a" else "Arrêt app"
                "wait_seconds" -> if (a.isNotEmpty()) "Pause $a" else "Attente"
                "remember_note" -> if (a.isNotEmpty()) "Mémoire : $a" else "Mémorisation"
                "recall_notes" -> "Rappel mémoire"
                else -> if (a.isNotEmpty()) "$toolName : $a" else toolName
            }
            else -> when (toolName) {
                "see_screen" -> "Inspect screen"
                "read_screen_text" -> "Read screen text"
                "update_plan" -> "Update plan"
                "create_automation" -> if (a.isNotEmpty()) "Automation: $a" else "Create automation"
                "list_automations" -> "List automations"
                "report_result" -> "Noted the result"
                "show_me" -> "Showed where"
                "use_skill" -> "Read a skill"
                "delete_automation" -> "Delete automation"
                "tap_element" -> if (a.isNotEmpty()) "Tap \"$a\"" else "Tap element"
                "tap_text" -> if (a.isNotEmpty()) "Tap \"$a\"" else "Tap label"
                "tap" -> if (a.isNotEmpty()) "Tap ($a)" else "Tap screen"
                "tap_sequence" -> if (a.isNotEmpty()) "Pressed $a" else "Pressed several buttons"
                "double_tap" -> if (a.isNotEmpty()) "Double tap ($a)" else "Double tap"
                "long_press" -> if (a.isNotEmpty()) "Long press ($a)" else "Long press"
                "set_slider" -> "Move slider"
                "swipe" -> "Swipe screen"
                "scroll" -> if (a.isNotEmpty()) "Scroll ($a)" else "Scroll screen"
                "type_text" -> if (a.isNotEmpty()) "Type \"$a\"" else "Type text"
                "press_key" -> if (a.isNotEmpty()) "Press $a" else "Press key"
                "resolve_contact", "search_contacts" -> if (a.isNotEmpty()) "Find contact: $a" else "Find contact"
                "whatsapp_send" -> if (a.isNotEmpty()) "WhatsApp to $a" else "WhatsApp message"
                "toggle_setting" -> if (a.isNotEmpty()) "Toggle $a" else "Toggle setting"
                "navigate_to" -> if (a.isNotEmpty()) "Navigate to $a" else "Navigate"
                "play_media" -> if (a.isNotEmpty()) "Play \"$a\"" else "Play media"
                "calendar_add" -> if (a.isNotEmpty()) "Add event: $a" else "Add calendar event"
                "share_screenshot" -> "Share screenshot"
                "read_document" -> if (a.isNotEmpty()) "Analyze doc: $a" else "Analyze document"
                "read_file" -> if (a.isNotEmpty()) "Read file: $a" else "Read a file"
                "zoom" -> "Look closer"
                "open_settings_page" -> if (a.isNotEmpty()) "Settings: $a" else "Open settings"
                "open_app" -> if (a.isNotEmpty()) "Open $a" else "Open app"
                "list_apps" -> "List installed apps"
                "open_url" -> if (a.isNotEmpty()) "Open URL: $a" else "Open URL"
                "wake_and_unlock" -> "Wake & unlock"
                "device_status" -> if (a.isNotEmpty()) "Phone status ($a)" else "Phone status"
                "device_control" -> if (a.isNotEmpty()) "Device control: $a" else "Device control"
                "make_call" -> if (a.isNotEmpty()) "Call $a" else "Make call"
                "send_sms" -> if (a.isNotEmpty()) "SMS to $a" else "Send SMS"
                "set_alarm" -> if (a.isNotEmpty()) "Set alarm $a" else "Set alarm"
                "set_timer" -> if (a.isNotEmpty()) "Timer $a" else "Set timer"
                "read_notifications" -> if (a.isNotEmpty()) "Read notifications ($a)" else "Read notifications"
                "reply_notification" -> "Reply to notification"
                "run_shell" -> if (a.isNotEmpty()) "Shell: $a" else "Run shell"
                "force_stop_app" -> if (a.isNotEmpty()) "Force-stop $a" else "Force-stop app"
                "wait_seconds" -> if (a.isNotEmpty()) "Wait $a" else "Wait"
                "remember_note" -> if (a.isNotEmpty()) "Remember: $a" else "Save memory"
                "recall_notes" -> "Recall memory"
                else -> if (a.isNotEmpty()) "$toolName: $a" else toolName
            }
        }
    }

    fun wsErrorMsg(protocolTag: String, detail: String, code: String): String = when (resolveEffectiveCode(code)) {
        "ar" -> "فشل الاتصال ($protocolTag): $detail"
        "fr" -> "Échec de connexion ($protocolTag) : $detail"
        else -> "Connection failed ($protocolTag): $detail"
    }

    fun wsClosedMsg(reasonOrCode: String, code: String): String = when (resolveEffectiveCode(code)) {
        "ar" -> "انقطع الاتصال ($reasonOrCode)"
        "fr" -> "Connexion fermée ($reasonOrCode)"
        else -> "Connection closed ($reasonOrCode)"
    }

    fun wsReconnectingMsg(modelLabel: String, code: String): String = when (resolveEffectiveCode(code)) {
        "ar" -> "جارٍ تحديث الاتصال ($modelLabel)..."
        "fr" -> "Reconnexion en cours ($modelLabel)..."
        else -> "Refreshing connection ($modelLabel)..."
    }

    fun wsEndedMsg(eventType: String, code: String): String = when (resolveEffectiveCode(code)) {
        "ar" -> "انتهت الجلسة ($eventType)"
        "fr" -> "Session terminée ($eventType)"
        else -> "Session ended ($eventType)"
    }

    fun unlockStatusMsg(key: UnlockStatusKey, code: String): String = when (resolveEffectiveCode(code)) {
        "ar" -> when (key) {
            UnlockStatusKey.ALREADY_UNLOCKED -> "الشاشة مستيقظة والهاتف مفتوح بالفعل."
            UnlockStatusKey.SHIZUKU_UNLOCKED -> "تم إيقاظ الهاتف وفتح القفل بنجاح عبر Shizuku."
            UnlockStatusKey.SWIPE_UNLOCKED -> "تم إيقاظ الشاشة وفتح القفل بالسحب."
            UnlockStatusKey.PIN_MISSING -> "الشاشة مستيقظة ولكن الهاتف مقفل برمز مرور. أدخل رمز PIN اختيارياً في إعدادات SkyPilot لفتحه تلقائياً."
            UnlockStatusKey.SHIZUKU_PIN_UNLOCKED -> "تم فتح قفل الهاتف تلقائياً بأمان."
            UnlockStatusKey.A11Y_PIN_UNLOCKED -> "تم فتح قفل الهاتف بنجاح."
            UnlockStatusKey.FAILED -> "تعذّر إكمال فتح القفل تلقائياً؛ تحقّق من رمز PIN أو شاشة القفل."
        }
        "fr" -> when (key) {
            UnlockStatusKey.ALREADY_UNLOCKED -> "L'écran est déjà allumé et déverrouillé."
            UnlockStatusKey.SHIZUKU_UNLOCKED -> "Écran réveillé et déverrouillé via Shizuku."
            UnlockStatusKey.SWIPE_UNLOCKED -> "Écran réveillé et déverrouillé par balayage."
            UnlockStatusKey.PIN_MISSING -> "Écran réveillé mais verrouillé par code. Ajoutez votre PIN dans les réglages SkyPilot pour le déverrouillage automatique."
            UnlockStatusKey.SHIZUKU_PIN_UNLOCKED -> "Téléphone déverrouillé automatiquement en toute sécurité."
            UnlockStatusKey.A11Y_PIN_UNLOCKED -> "Téléphone déverrouillé avec succès."
            UnlockStatusKey.FAILED -> "Impossible de déverrouiller automatiquement ; vérifiez le PIN ou l'écran de verrouillage."
        }
        else -> when (key) {
            UnlockStatusKey.ALREADY_UNLOCKED -> "Screen is awake and phone is already unlocked."
            UnlockStatusKey.SHIZUKU_UNLOCKED -> "Phone woken and unlocked via Shizuku."
            UnlockStatusKey.SWIPE_UNLOCKED -> "Screen woken and unlocked by swipe."
            UnlockStatusKey.PIN_MISSING -> "Screen is awake, but the phone is locked. Optionally save your PIN in SkyPilot settings for automatic unlock."
            UnlockStatusKey.SHIZUKU_PIN_UNLOCKED -> "Phone unlocked automatically and securely."
            UnlockStatusKey.A11Y_PIN_UNLOCKED -> "Phone unlocked successfully."
            UnlockStatusKey.FAILED -> "Could not complete automatic unlock; verify your PIN or lock screen."
        }
    }

    // ---- Flight Deck: display-time cleanup & localisation of persisted mission data ----

    const val OUTCOME_DONE = "done"
    const val OUTCOME_ENDED = "ended"
    const val OUTCOME_ERROR = "error"

    /** Markers of the semantic routine hint that older builds appended to the visible prompt. */
    private val ROUTINE_HINT_MARKERS = listOf(
        "Saved semantic routine hint",
        "semantic routine hint",
        "مسار روتين محفوظ",
        "كمرجع دلالي",
        "Indice de routine"
    )

    /**
     * Strips the model-only routine hint (English or legacy Arabic, closed or truncated) from a prompt
     * so history, log and captions only ever show what the user actually asked.
     */
    fun cleanMissionPrompt(raw: String): String {
        var out = raw
        for (marker in ROUTINE_HINT_MARKERS) {
            val markerAt = out.indexOf(marker, ignoreCase = true)
            if (markerAt < 0) continue
            val bracketAt = out.lastIndexOf('[', markerAt)
            out = if (bracketAt >= 0) out.substring(0, bracketAt) else out.substring(0, markerAt)
        }
        return out.trim()
    }

    private val ARABIC_DIACRITICS = Regex("[\\u064B-\\u0652\\u0670]")

    private fun normalizeOutcome(label: String): String =
        label.trim().lowercase(Locale.ROOT).replace(ARABIC_DIACRITICS, "")

    /** Every outcome text any build has persisted, mapped to its language-neutral key. */
    private val OUTCOME_LITERALS: Map<String, String> by lazy {
        listOf(
            "Completed" to OUTCOME_DONE, "Done" to OUTCOME_DONE, "Success" to OUTCOME_DONE,
            "أُنجزت" to OUTCOME_DONE, "مكتملة" to OUTCOME_DONE, "اكتملت" to OUTCOME_DONE, "ناجحة" to OUTCOME_DONE,
            "Terminée" to OUTCOME_DONE, "Réussie" to OUTCOME_DONE, "Accomplie" to OUTCOME_DONE,
            "Session ended" to OUTCOME_ENDED, "انتهت الجلسة" to OUTCOME_ENDED, "Session terminée" to OUTCOME_ENDED,
            "Stopped on error" to OUTCOME_ERROR, "Stopped" to OUTCOME_ERROR,
            "توقفت بسبب خطأ" to OUTCOME_ERROR, "توقّفت بسبب خطأ" to OUTCOME_ERROR, "متوقفة" to OUTCOME_ERROR,
            "Arrêtée sur erreur" to OUTCOME_ERROR, "Interrompue" to OUTCOME_ERROR
        ).associate { (text, key) -> normalizeOutcome(text) to key }
    }

    /** Maps a persisted outcome label (any language, any build) to [OUTCOME_DONE] / [OUTCOME_ENDED] / [OUTCOME_ERROR]. */
    fun outcomeKeyFor(label: String, success: Boolean): String {
        val norm = normalizeOutcome(label)
        OUTCOME_LITERALS[norm]?.let { return it }
        for (s in listOf(ENGLISH, ARABIC, FRENCH)) {
            when (norm) {
                normalizeOutcome(s.missionDoneOutcome) -> return OUTCOME_DONE
                normalizeOutcome(s.missionEndedOutcome) -> return OUTCOME_ENDED
                normalizeOutcome(s.missionErrorOutcome) -> return OUTCOME_ERROR
            }
        }
        return if (success) OUTCOME_DONE else OUTCOME_ERROR
    }

    /** Outcome text in the current UI language, whatever language the record was saved in. */
    fun localizedOutcome(record: MissionRecord, langCode: String): String {
        val key = record.outcomeKey.ifBlank { outcomeKeyFor(record.outcomeLabel, record.success) }
        val s = forCode(langCode)
        return when (key) {
            OUTCOME_DONE -> s.missionDoneOutcome
            OUTCOME_ENDED -> s.missionEndedOutcome
            OUTCOME_ERROR -> s.missionErrorOutcome
            else -> record.outcomeLabel
        }
    }

    private const val ARG_PROBE = "ARGPROBE7Q"

    /**
     * Step label in the current UI language. The stored label was rendered in whatever language was active
     * at record time, so we recover its argument (via [MissionStepSummary.targetLabel] or by matching the
     * stored text against each language template) and re-render it.
     */
    fun localizedStepLabel(step: MissionStepSummary, langCode: String): String {
        val tool = step.toolName.trim()
        if (tool.isEmpty()) return step.arabicLabel
        val stored = step.arabicLabel.trim()
        if (step.targetLabel.isNotBlank()) {
            return stepSummaryLabel(tool, step.targetLabel.trim().take(24), langCode)
        }
        if (stored.isEmpty()) return stepSummaryLabel(tool, "", langCode)
        for (source in listOf("en", "ar", "fr")) {
            if (stored == stepSummaryLabel(tool, "", source)) return stepSummaryLabel(tool, "", langCode)
            val template = stepSummaryLabel(tool, ARG_PROBE, source)
            val probeAt = template.indexOf(ARG_PROBE)
            if (probeAt < 0) continue
            val prefix = template.substring(0, probeAt)
            val suffix = template.substring(probeAt + ARG_PROBE.length)
            if (stored.length > prefix.length + suffix.length &&
                stored.startsWith(prefix) && stored.endsWith(suffix)
            ) {
                val arg = stored.substring(prefix.length, stored.length - suffix.length)
                return stepSummaryLabel(tool, arg, langCode)
            }
        }
        return stepSummaryLabel(tool, "", langCode)
    }

    /** "1 step" / "خطوتان" / "3 étapes": grammatical step counts for mission meta lines. */
    fun stepsMeta(count: Int, code: String): String = when (resolveEffectiveCode(code)) {
        "ar" -> when {
            count == 1 -> "خطوة واحدة"
            count == 2 -> "خطوتان"
            count in 3..10 -> "$count خطوات"
            else -> "$count خطوة"
        }
        "fr" -> if (count <= 1) "$count étape" else "$count étapes"
        else -> if (count == 1) "1 step" else "$count steps"
    }

    val ENGLISH = UiStrings(
        langCode = "en",
        isRtl = false,
        navPilot = "Pilot",
        navMissions = "Missions",
        navAuthority = "Authority",
        topTitlePilot = "SkyPilot",
        topTitleMissions = "Missions & Live Log",
        topTitleAuthority = "Authority & Settings",
        statusShizukuActive = "Shizuku Active",
        statusAccessibilityReady = "Accessibility Ready",
        statusSetupRequired = "Setup Required",
        selectModelDesc = "Select Gemini Model",
        clearLogsDesc = "Clear Log",
        logsCleared = "Log cleared.",
        setupAddKey = "Add your Gemini API key to begin",
        setupAddKeyCta = "Add Key",
        setupEnableA11y = "Enable Accessibility Service for screen control",
        setupEnableA11yCta = "Enable Now",
        setupAllowMic = "Allow Microphone for live voice commands",
        setupAllowMicCta = "Grant",
        orbStart = "Launch",
        orbStop = "Stop",
        orbStartDesc = "Start SkyPilot live session",
        orbStopDesc = "Stop SkyPilot live session",
        liveTag = "LIVE",
        taintGuardBadge = "Injection Guard",
        thinkingPrefix = "Thinking",
        livePlanTitle = "Live Execution Plan",
        liveCaptionTitle = "Live Caption",
        logsCountFmt = "Logs (%d)",
        lastMissionFmt = "Last mission (%d steps)",
        saveAsRoutineDesc = "Save as Routine",
        replayDesc = "Replay Mission",
        qmSeeScreenTitle = "Inspect Screen",
        qmSeeScreenPrompt = "Inspect my screen right now and briefly tell me what is shown.",
        qmNotificationsTitle = "Notifications",
        qmNotificationsPrompt = "Read my latest important notifications and summarize them briefly.",
        qmStatusTitle = "Phone Status",
        qmStatusPrompt = "Tell me my phone's battery level, audio volume, and connectivity status.",
        qmWhatsAppTitle = "Open WhatsApp",
        qmWhatsAppPrompt = "Open WhatsApp right now.",
        micLabel = "Mic",
        mutedLabel = "Muted",
        screenStreamFmt = "Vision (%d)",
        stepsCountFmt = "Steps: %d",
        inputPlaceholder = "Type an instant command for your phone...",
        duplexPlaceholder = "Duplex 1 runs on live voice & vision directly...",
        sendDesc = "Send Command",
        filterMissionCards = "Mission Cards",
        filterRoutines = "Routines",
        filterAllLogs = "Full Log",
        filterToolsOnly = "Tools",
        emptyMissionsTitle = "No missions recorded yet",
        emptyMissionsSubtitle = "Every command you run appears here as a Mission Card with encrypted step thumbnails and one-tap Routine saving.",
        emptyRoutinesTitle = "No saved routines yet",
        emptyRoutinesSubtitle = "From Mission Cards, tap \"Save as Routine\" to turn any frequent task into a one-tap shortcut.",
        emptyLogsTitle = "Log is empty",
        emptyLogsSubtitle = "Start a session from Pilot to see every command, tap, and reply with exact timestamps.",
        replayBtn = "Replay",
        saveRoutineBtn = "Save Routine",
        routineSavedMsg = "Mission saved as an instant Routine.",
        routineDeletedMsg = "Routine deleted.",
        copiedMsg = "Copied to clipboard.",
        copyDesc = "Copy",
        deleteDesc = "Delete",
        runRoutineDesc = "Run Routine",
        roleUser = "You",
        roleModel = "SkyPilot",
        roleTool = "Tool Action",
        roleAlert = "Alert",
        roleSystem = "System",
        modelSheetTitle = "Choose Gemini Live Model",
        modelSheetStopHint = "Stop the active session to apply changes on the next launch.",
        modelThinkingHint = "Thinking Level (Ultra-Fast recommended for guaranteed tool execution):",
        modelSelectedFmt = "Selected %s",
        thinkingSelectedFmt = "Thinking level: %s",
        trustDialPrefix = "Trust Dial",
        trustShortRead = "Read",
        trustShortInteractive = "Confirm",
        trustShortAuto = "Auto",
        trustShortFull = "Full",
        biometricRequiredDesc = "Protected by biometrics",
        shizukuFastActive = "Fast Shizuku Active (UserService)",
        shizukuConnected = "Shizuku Connected (uid=2000)",
        testShizukuBtn = "Test Shizuku",
        shizukuTapToGrant = "Shizuku is running — tap to grant SkyPilot full privilege.",
        shizukuAutoDoctorStopped = "Authority Doctor: Shizuku is stopped (running smoothly via Accessibility). Tap to enable.",
        biometricTitle = "Confirm Trust Level Upgrade",
        biometricSubtitleFmt = "Switching to \"%s\" grants SkyPilot broader device authority",
        biometricSuccessFmt = "Verified! Trust Dial set to: %s",
        biometricCancelled = "Trust level upgrade cancelled.",
        trustUpdatedFmt = "Trust Dial set to: %s",
        grpPermissions = "Permissions & Default Assistant",
        permA11yTitle = "Accessibility Service",
        permA11ySub = "Screen vision, composite capture, tapping, and typing",
        permShizukuTitle = "Shizuku Elevated Bridge",
        permShizukuGrantedSub = "Active — ADB Shell & instant touch injection without Root",
        permShizukuRunningSub = "Shizuku is running! Tap to authorize SkyPilot",
        permShizukuStoppedSub = "Start Shizuku via Wireless Debugging for full power",
        permRuntimeTitle = "Mic, Contacts & Calendar",
        permRuntimeSub = "Voice commands, calls, WhatsApp lookup, and events",
        permNotifTitle = "Notifications & Direct Reply",
        permNotifSub = "Read WhatsApp/SMS notifications with prompt-injection guard",
        permOverlayTitle = "Fallback Floating Overlay",
        permOverlaySub = "Backup overlay if Accessibility Service is paused",
        permBatteryTitle = "Ignore Battery Optimization",
        permBatterySub = "Keep live sessions active without background killing",
        btnEnabled = "Active",
        btnEnable = "Enable",
        btnDefaultAssistant = "Set SkyPilot as Default Digital Assistant",
        grpMemory = "Encrypted Persistent Memory",
        memoryHint = "Save nicknames and preferences (e.g., Mom -> +1555...) — automatically recalled on every session.",
        memoryKeyLabel = "Key / Nickname",
        memoryValLabel = "Value / Phone",
        memorySaveBtn = "Save to Memory",
        memorySavedMsg = "Saved encrypted to persistent memory.",
        memoryDeletedFmt = "Removed \"%s\" from memory.",
        learnedTitle = "Learned from your tasks",
        learnedFmt = "It knows the way for %d tasks and does them faster next time. Nothing you typed or sent is kept.",
        learnedForget = "Forget",
        grpApiKey = "Gemini API Key (Keystore AES-256)",
        apiKeyLabel = "Gemini API Key",
        apiKeySaveBtn = "Save Key",
        apiKeySavedMsg = "Gemini API key saved encrypted in Android Keystore.",
        grpPin = "Local Encrypted Unlock PIN",
        pinHint = "Stored encrypted strictly on-device. Never sent to Gemini or any external server.",
        pinLabelSaved = "Change PIN (currently saved)",
        pinLabelOptional = "Unlock PIN (optional)",
        pinSaveBtn = "Save PIN",
        pinClearBtn = "Clear",
        pinTestBtn = "Test Unlock",
        pinSavedMsg = "Unlock PIN saved encrypted on-device.",
        pinClearedMsg = "Unlock PIN removed from device.",
        grpAppearance = "Language, Appearance & Presence",
        uiLanguageLabel = "Interface Language:",
        themeModeLabel = "Theme Mode:",
        themeDark = "Dark",
        themeLight = "Light",
        themeSystem = "System",
        swDynamicColorTitle = "Material You Dynamic Colors",
        swDynamicColorSub = "Adapt cockpit accents to your phone wallpaper",
        swEdgeGlowTitle = "Edge Glow Aura",
        swEdgeGlowSub = "Flicker-free glowing perimeter around screen while active",
        swAimReticleTitle = "Pre-Tap Aim Reticle",
        swAimReticleSub = "Show target ring & swipe trail right before touching",
        swVolComboTitle = "Volume Up + Down Shortcut",
        swVolComboSub = "Press both volume keys together anywhere to toggle SkyPilot",
        grpVoicePrivacy = "Voice, Vision & Privacy",
        voicePresetLabel = "Voice Preset:",
        spokenLangLabel = "Preferred Spoken Language:",
        swPrivacyBlurTitle = "Auto-Redact Passwords & OTPs",
        swPrivacyBlurSub = "Mask sensitive fields before sending frames to Gemini",
        swLiveStreamTitle = "Adaptive Screen Streaming",
        swLiveStreamSub = "Push frames automatically on real screen changes",
        swSomTitle = "Set-of-Marks Numbering",
        swSomSub = "Draw element IDs & 0..1000 coordinate grid",
        swTurnTakingTitle = "Echo-Guard Turn Taking",
        swTurnTakingSub = "Mute mic while SkyPilot speaks on speakerphone",
        swFloatingHudTitle = "Expandable Dynamic Island HUD",
        swFloatingHudSub = "Show status, live plan & emergency stop over all apps",
        swPreferShizukuTitle = "Prefer Shizuku Fast Injection",
        swPreferShizukuSub = "Use persistent Shizuku UserService when available",
        swProactiveVideoTitle = "Proactive Video (Gemini 4 Live)",
        swProactiveVideoSub = "Alert you proactively on important screen changes",
        swGoogleSearchTitle = "Live Google Search Grounding",
        swGoogleSearchSub = "Enable live web search if available on your API key",
        customPromptLabel = "Extra custom instructions for the agent (optional)",
        hudTapToOpen = "Tap to open SkyPilot cockpit",
        hudOpenAppBtn = "Open SkyPilot",
        hudMuteDesc = "Mute Microphone",
        hudVisionDesc = "Toggle Screen Vision",
        hudStopDesc = "Stop Session",
        confirmHint = "Hold \"Confirm\" (0.6s) or say \"Yes / No\"",
        confirmCancelBtn = "Cancel",
        confirmHoldBtn = "Hold to Confirm",
        waitingConfirmBanner = "Waiting for your confirmation...",
        notifTitle = "SkyPilot — Live Phone Pilot",
        notifStopAction = "Stop",
        notifActiveFmt = "Active • %s",
        notifConnectingFmt = "Connecting to %s...",
        errMissingKey = "Please enter your Gemini API key in Authority settings first.",
        errMissingMic = "Please grant Microphone permission first.",
        errMicInit = "Failed to initialize microphone.",
        sessionConnectedLog = "Connected and ready — speak or send a command.",
        sessionStartedLogFmt = "Session started with %s (Thinking: %s • Trust: %s)",
        thinkingCommandBanner = "Thinking about your command...",
        duplexTextOnlyLog = "Gemini Live Duplex 1 works via live voice & vision directly; speak aloud or switch to Gemini Live 1 for text commands.",
        visionEnabledLog = "Adaptive screen vision enabled.",
        visionDisabledLog = "Automatic screen streaming paused.",
        listeningBanner = "Listening & watching screen",
        speakingBanner = "Speaking to you...",
        listeningToYouBanner = "Listening to you...",
        thinkingBanner = "Thinking...",
        connectionErrorBanner = "Connection error",
        reconnectingAttemptFmt = "Reconnecting (%d/3)...",
        dailyLimitFmt = "Today's free use of %s is finished. It is back in %s hours. To go on now, change the key or the model in Settings.",
        missionDoneOutcome = "Completed",
        missionEndedOutcome = "Session ended",
        missionErrorOutcome = "Stopped on error",
        sharedDocReceivedFmt = "Received file for analysis: %s",
        shizukuGrantedToast = "Full Shizuku authority enabled!",
        shizukuDeniedToast = "Shizuku permission denied.",
        shizukuNotActiveToast = "Shizuku is not active. Start it via Wireless Debugging and tap again.",
        shizukuAlreadyGrantedToast = "Shizuku permission is already active!",
        shizukuTestOkFmt = "Shizuku OK: %s",
        shizukuTestFailFmt = "Shizuku test failed (%d): %s",
        micPermissionNeededToast = "Please accept Microphone permission first.",
        typingProtectedText = "Typing protected text",
        callPausedBanner = "Paused during phone call",
        networkOfflineBanner = "No internet — waiting for network...",
        networkRestoredLog = "Network restored — resuming connection...",
        notifMuteAction = "Mute",
        notifUnmuteAction = "Unmute",
        notifVisionOnAction = "Vision On",
        notifVisionOffAction = "Vision Off",
        searchMissionsHint = "Search missions, routines, or logs...",
        clearMissionsBtn = "Clear All",
        clearMissionsConfirm = "Clear all recorded missions?",
        missionsClearedMsg = "Mission history cleared.",
        exportMissionDesc = "Share Mission",
        deleteMissionDesc = "Delete Mission",
        setupChecklistTitle = "Setup Readiness",
        setupStepDone = "Ready",
        setupStepPending = "Required",
        tileActiveSub = "Active now",
        tileIdleSub = "Tap to launch",
        widgetActiveStatus = "Session Active",
        needSetupLaunchToast = "Please finish setup (API key & Mic) here first."
    )

    val ARABIC = UiStrings(
        langCode = "ar",
        isRtl = true,
        navPilot = "الطيّار",
        navMissions = "المهام",
        navAuthority = "السلطة",
        topTitlePilot = "SkyPilot",
        topTitleMissions = "المهام والسجل الحي",
        topTitleAuthority = "السلطة والإعدادات",
        statusShizukuActive = "Shizuku نشط",
        statusAccessibilityReady = "خدمة الوصول نشطة",
        statusSetupRequired = "يلزم استكمال الصلاحيات",
        selectModelDesc = "اختيار النموذج",
        clearLogsDesc = "مسح السجل",
        logsCleared = "تم مسح السجل.",
        setupAddKey = "أضف مفتاح Gemini API للبدء",
        setupAddKeyCta = "إضافة المفتاح",
        setupEnableA11y = "فعّل خدمة الوصول للتحكم بالشاشة",
        setupEnableA11yCta = "تفعيل الآن",
        setupAllowMic = "اسمح بالميكروفون للأوامر الصوتية",
        setupAllowMicCta = "منح الإذن",
        orbStart = "انطلاق",
        orbStop = "إيقاف",
        orbStartDesc = "تشغيل جلسة SkyPilot الحية",
        orbStopDesc = "إيقاف جلسة SkyPilot الحية",
        liveTag = "مباشر",
        taintGuardBadge = "حماية الحقن",
        thinkingPrefix = "تفكير",
        livePlanTitle = "خطة التنفيذ الحية",
        liveCaptionTitle = "البث النصي المباشر",
        logsCountFmt = "السجل (%d)",
        lastMissionFmt = "آخر مهمة (%d خطوات)",
        saveAsRoutineDesc = "احفظها روتيناً",
        replayDesc = "إعادة تشغيل",
        qmSeeScreenTitle = "افحص الشاشة",
        qmSeeScreenPrompt = "افحص الشاشة الآن وأخبرني باختصار ما الظاهر أمامي.",
        qmNotificationsTitle = "اقرأ الإشعارات",
        qmNotificationsPrompt = "اقرأ آخر الإشعارات المهمة على هاتفي ولخّصها باختصار.",
        qmStatusTitle = "حالة الهاتف",
        qmStatusPrompt = "أخبرني بحالة البطارية والصوت والاتصال على هاتفي.",
        qmWhatsAppTitle = "افتح واتساب",
        qmWhatsAppPrompt = "افتح تطبيق واتساب الآن.",
        micLabel = "الميكروفون",
        mutedLabel = "مكتوم",
        screenStreamFmt = "بث الشاشة (%d)",
        stepsCountFmt = "الخطوات: %d",
        inputPlaceholder = "اكتب أمراً فورياً للهاتف...",
        duplexPlaceholder = "Duplex 1 يعمل بالصوت الحي مباشرة...",
        sendDesc = "إرسال الأمر",
        filterMissionCards = "بطاقات المهام",
        filterRoutines = "الروتينات",
        filterAllLogs = "السجل الكامل",
        filterToolsOnly = "الأدوات",
        emptyMissionsTitle = "لا توجد مهام مسجّلة بعد",
        emptyMissionsSubtitle = "كل أمر تنفّذه سيظهر هنا كبطاقة متكاملة بخطواتها وصورها المصغّرة، ويمكنك حفظها كروتين بلمسة واحدة.",
        emptyRoutinesTitle = "لا توجد روتينات محفوظة بعد",
        emptyRoutinesSubtitle = "من «بطاقات المهام» اضغط «احفظها روتيناً» لتحويل أي مهمة متكررة إلى زر فوري.",
        emptyLogsTitle = "السجل فارغ حالياً",
        emptyLogsSubtitle = "ابدأ جلسة من شاشة الطيّار وستظهر هنا كل الأوامر واللمسات والردود.",
        replayBtn = "إعادة تشغيل",
        saveRoutineBtn = "احفظها روتيناً",
        routineSavedMsg = "تم حفظ المهمة كروتين جاهز للتشغيل الفوري.",
        routineDeletedMsg = "تم حذف الروتين.",
        copiedMsg = "تم نسخ النص إلى الحافظة.",
        copyDesc = "نسخ",
        deleteDesc = "حذف",
        runRoutineDesc = "تشغيل الروتين",
        roleUser = "أنت",
        roleModel = "SkyPilot",
        roleTool = "تنفيذ أداة",
        roleAlert = "تنبيه",
        roleSystem = "النظام",
        modelSheetTitle = "اختيار نموذج Gemini Live",
        modelSheetStopHint = "أوقف الجلسة الحالية لتطبيق التبديل على الجلسة القادمة.",
        modelThinkingHint = "مستوى التفكير (يُوصى بـ «سريع جداً» لضمان تنفيذ الأدوات):",
        modelSelectedFmt = "تم اختيار %s",
        thinkingSelectedFmt = "مستوى التفكير: %s",
        trustDialPrefix = "قرص الثقة",
        trustShortRead = "قراءة",
        trustShortInteractive = "تفاعلي",
        trustShortAuto = "ذاتي",
        trustShortFull = "كامل",
        biometricRequiredDesc = "محمي بالبصمة",
        shizukuFastActive = "Shizuku سريع نشط (UserService)",
        shizukuConnected = "Shizuku متصل وجاهز (uid=2000)",
        testShizukuBtn = "اختبار Shizuku",
        shizukuTapToGrant = "Shizuku يعمل — اضغط لمنح الإذن والانتقال للسلطة القصوى.",
        shizukuAutoDoctorStopped = "فاحص الصلاحيات: Shizuku متوقف (يعمل التطبيق حالياً عبر خدمة الوصول). اضغط لتفعيله.",
        biometricTitle = "تأكيد رفع مستوى قرص الثقة",
        biometricSubtitleFmt = "الانتقال إلى «%s» يمنح SkyPilot صلاحية أوسع",
        biometricSuccessFmt = "تم توثيق هويتك وضبط الثقة إلى: %s",
        biometricCancelled = "تم إلغاء رفع مستوى الثقة.",
        trustUpdatedFmt = "تم ضبط قرص الثقة إلى: %s",
        grpPermissions = "الصلاحيات والمساعد الافتراضي",
        permA11yTitle = "خدمة الوصول (Accessibility)",
        permA11ySub = "رؤية الشاشة، الالتقاط المركّب، النقر، والكتابة",
        permShizukuTitle = "جسر Shizuku للسلطة القصوى",
        permShizukuGrantedSub = "مفعّل — صلاحية Shell وحقن لمس فوري بلا Root",
        permShizukuRunningSub = "Shizuku يعمل! اضغط لمنح الإذن لـ SkyPilot",
        permShizukuStoppedSub = "شغّل Shizuku عبر Wireless Debugging للسلطة القصوى",
        permRuntimeTitle = "الميكروفون وجهات الاتصال والتقويم",
        permRuntimeSub = "الأوامر الصوتية والاتصال وواتساب والمواعيد",
        permNotifTitle = "قراءة الإشعارات والرد الفوري",
        permNotifSub = "قراءة رسائل واتساب والرد عليها مع حماية الحقن",
        permOverlayTitle = "الشريط العائم الاحتياطي (Overlay)",
        permOverlaySub = "احتياطي عند توقف خدمة الوصول",
        permBatteryTitle = "تجاهل تحسين البطارية",
        permBatterySub = "إبقاء الجلسة الحية نشطة دون إغلاق تلقائي",
        btnEnabled = "مفعّل",
        btnEnable = "تفعيل",
        btnDefaultAssistant = "تعيين SkyPilot كالمساعد الرقمي الافتراضي",
        grpMemory = "الذاكرة الدائمة المشفّرة (تُحقن تلقائياً)",
        memoryHint = "احفظ ألقاب جهات اتصالك وتفضيلاتك (مثل: ماما ← 0612345678) ليتذكرها SkyPilot في كل جلسة.",
        memoryKeyLabel = "اللقب / المفتاح",
        memoryValLabel = "القيمة / الرقم",
        memorySaveBtn = "حفظ في الذاكرة",
        memorySavedMsg = "تم حفظ المعلومة مشفّرة في الذاكرة الدائمة.",
        memoryDeletedFmt = "تم مسح «%s» من الذاكرة.",
        learnedTitle = "تعلّمه من مهامك",
        learnedFmt = "يعرف طريق %d من المهام، فينجزها أسرع في المرة القادمة. لا يحفظ ما كتبته أو أرسلته.",
        learnedForget = "انسَ",
        grpApiKey = "مفتاح Gemini API (تشفير Keystore)",
        apiKeyLabel = "Gemini API Key",
        apiKeySaveBtn = "حفظ المفتاح",
        apiKeySavedMsg = "تم حفظ مفتاح Gemini مشفّراً داخل Android Keystore.",
        grpPin = "فتح قفل الهاتف محلياً",
        pinHint = "يُخزَّن رمز PIN مشفّراً على جهازك فقط ولا يُرسل أبداً إلى Gemini أو أي خادم خارجي.",
        pinLabelSaved = "تغيير رمز PIN (محفوظ حالياً)",
        pinLabelOptional = "رمز PIN (اختياري)",
        pinSaveBtn = "حفظ PIN",
        pinClearBtn = "مسح",
        pinTestBtn = "اختبار الفتح",
        pinSavedMsg = "تم حفظ رمز PIN مشفّراً محلياً.",
        pinClearedMsg = "تم مسح رمز PIN من الجهاز.",
        grpAppearance = "اللغة والمظهر والحضور البصري",
        uiLanguageLabel = "لغة الواجهة:",
        themeModeLabel = "المظهر:",
        themeDark = "داكن",
        themeLight = "فاتح",
        themeSystem = "حسب النظام",
        swDynamicColorTitle = "ألوان Material You الديناميكية",
        swDynamicColorSub = "مواءمة ألوان التطبيق مع خلفية هاتفك",
        swEdgeGlowTitle = "توهج حواف الشاشة (Edge Glow)",
        swEdgeGlowSub = "هالة حواف حية فوق التطبيقات بلا وميض",
        swAimReticleTitle = "دائرة التصويب قبل النقر (Aim Reticle)",
        swAimReticleSub = "إظهار دائرة تصويب ومسار سحب قبل اللمس",
        swVolComboTitle = "اختصار زرَي الصوت معاً",
        swVolComboSub = "ضغط رفع+خفض الصوت معاً لتشغيل/إيقاف SkyPilot",
        grpVoicePrivacy = "الصوت والرؤية والخصوصية",
        voicePresetLabel = "نبرة الصوت:",
        spokenLangLabel = "اللغة المفضلة للمحادثة:",
        swPrivacyBlurTitle = "تمويه كلمات المرور ورموز OTP تلقائياً",
        swPrivacyBlurSub = "إخفاء الحقول السرية من الصور قبل إرسالها إلى Gemini",
        swLiveStreamTitle = "بث الشاشة الذكي",
        swLiveStreamSub = "إرسال الإطارات عند تغيّر الشاشة الفعلي فقط",
        swSomTitle = "ترقيم العناصر (Set-of-Marks)",
        swSomSub = "رسم أرقام العناصر وإحداثيات 0..1000 بدقة أعلى",
        swTurnTakingTitle = "وضع التناوب لمنع الصدى",
        swTurnTakingSub = "كتم الميكروفون أثناء كلام الوكيل على السماعة الخارجية",
        swFloatingHudTitle = "الجزيرة العائمة القابلة للتمدد",
        swFloatingHudSub = "عرض الحالة والخطة وزر الإيقاف فوق أي تطبيق",
        swPreferShizukuTitle = "تفضيل Shizuku للّمس والأوامر",
        swPreferShizukuSub = "استخدام UserService السريع عند توفر Shizuku",
        swProactiveVideoTitle = "الفيديو الاستباقي (Gemini 4 Live)",
        swProactiveVideoSub = "ينبّهك تلقائياً عند تغير مهم على الشاشة",
        swGoogleSearchTitle = "البحث المباشر عبر Google",
        swGoogleSearchSub = "استعمال بحث الويب إن كانت الحصة متاحة على مفتاحك",
        customPromptLabel = "تعليمات مخصصة إضافية للوكيل (اختياري)",
        hudTapToOpen = "اضغط لفتح SkyPilot",
        hudOpenAppBtn = "فتح SkyPilot",
        hudMuteDesc = "كتم الميكروفون",
        hudVisionDesc = "تبديل بث الشاشة",
        hudStopDesc = "إيقاف الجلسة",
        confirmHint = "اضغط مطوّلاً على «تأكيد» (0.6 ث) أو قل «نعم / لا»",
        confirmCancelBtn = "إلغاء",
        confirmHoldBtn = "اضغط مطوّلاً للتأكيد",
        waitingConfirmBanner = "بانتظار تأكيدك...",
        notifTitle = "SkyPilot — طيّار الهاتف الحي",
        notifStopAction = "إيقاف",
        notifActiveFmt = "نشط • %s",
        notifConnectingFmt = "جارٍ الاتصال بـ %s...",
        errMissingKey = "يرجى إدخال مفتاح Gemini API أولاً من الإعدادات.",
        errMissingMic = "يرجى منح صلاحية الميكروفون أولاً.",
        errMicInit = "تعذر تهيئة الميكروفون.",
        sessionConnectedLog = "متصل وجاهز — تحدّث أو أرسل أمراً.",
        sessionStartedLogFmt = "بدء الجلسة مع %s (تفكير: %s • ثقة: %s)",
        thinkingCommandBanner = "يفكّر في أمرك...",
        duplexTextOnlyLog = "نموذج Gemini Live Duplex 1 يعمل بالصوت والفيديو المباشر فقط؛ تحدّث مباشرة أو بدّل إلى Gemini Live 1 للأوامر النصية.",
        visionEnabledLog = "تم تفعيل بث الشاشة الذكي.",
        visionDisabledLog = "تم إيقاف بث الشاشة التلقائي.",
        listeningBanner = "يستمع ويرى الشاشة",
        speakingBanner = "يتحدث إليك...",
        listeningToYouBanner = "يستمع إليك...",
        thinkingBanner = "يفكّر...",
        connectionErrorBanner = "خطأ في الاتصال",
        reconnectingAttemptFmt = "إعادة الاتصال (%d/3)...",
        dailyLimitFmt = "انتهى الاستعمال المجاني اليوم من %s. يعود بعد %s ساعة. لتكمل الآن، غيّر المفتاح أو النموذج في الإعدادات.",
        missionDoneOutcome = "أُنجزت",
        missionEndedOutcome = "انتهت الجلسة",
        missionErrorOutcome = "توقفت بسبب خطأ",
        sharedDocReceivedFmt = "تم استلام ملف للتحليل: %s",
        shizukuGrantedToast = "تم تفعيل سلطة Shizuku الكاملة!",
        shizukuDeniedToast = "تم رفض صلاحية Shizuku.",
        shizukuNotActiveToast = "تطبيق Shizuku غير نشط حالياً. شغّله عبر Wireless Debugging ثم اضغط مجدداً.",
        shizukuAlreadyGrantedToast = "صلاحية Shizuku مفعّلة بالفعل!",
        shizukuTestOkFmt = "Shizuku يعمل بنجاح: %s",
        shizukuTestFailFmt = "فشل اختبار Shizuku (%d): %s",
        micPermissionNeededToast = "يرجى قبول صلاحية الميكروفون أولاً.",
        typingProtectedText = "كتابة نص محمي",
        callPausedBanner = "تم إيقاف الجلسة مؤقتاً أثناء المكالمة",
        networkOfflineBanner = "لا يوجد اتصال بالإنترنت — بانتظار عودة الشبكة...",
        networkRestoredLog = "عادت الشبكة — جارٍ استئناف الاتصال...",
        notifMuteAction = "كتم",
        notifUnmuteAction = "إلغاء الكتم",
        notifVisionOnAction = "تشغيل الرؤية",
        notifVisionOffAction = "إيقاف الرؤية",
        searchMissionsHint = "ابحث في المهام والروتينات والسجل...",
        clearMissionsBtn = "مسح الكل",
        clearMissionsConfirm = "هل تريد مسح جميع المهام المسجّلة؟",
        missionsClearedMsg = "تم مسح سجل المهام.",
        exportMissionDesc = "مشاركة المهمة",
        deleteMissionDesc = "حذف المهمة",
        setupChecklistTitle = "جاهزية التشغيل",
        setupStepDone = "مكتمل",
        setupStepPending = "مطلوب",
        tileActiveSub = "نشط الآن",
        tileIdleSub = "اضغط للتشغيل",
        widgetActiveStatus = "جلسة نشطة",
        needSetupLaunchToast = "يرجى إكمال الإعداد (مفتاح API والميكروفون) من هنا أولاً."
    )

    val FRENCH = UiStrings(
        langCode = "fr",
        isRtl = false,
        navPilot = "Pilote",
        navMissions = "Missions",
        navAuthority = "Autorité",
        topTitlePilot = "SkyPilot",
        topTitleMissions = "Missions & Journal",
        topTitleAuthority = "Autorité & Réglages",
        statusShizukuActive = "Shizuku actif",
        statusAccessibilityReady = "Accessibilité prête",
        statusSetupRequired = "Configuration requise",
        selectModelDesc = "Choisir le modèle",
        clearLogsDesc = "Effacer le journal",
        logsCleared = "Journal effacé.",
        setupAddKey = "Ajoutez votre clé Gemini API pour commencer",
        setupAddKeyCta = "Ajouter clé",
        setupEnableA11y = "Activez l'Accessibilité pour contrôler l'écran",
        setupEnableA11yCta = "Activer",
        setupAllowMic = "Autorisez le micro pour les commandes vocales",
        setupAllowMicCta = "Autoriser",
        orbStart = "Lancer",
        orbStop = "Arrêter",
        orbStartDesc = "Démarrer la session SkyPilot",
        orbStopDesc = "Arrêter la session SkyPilot",
        liveTag = "DIRECT",
        taintGuardBadge = "Anti-injection",
        thinkingPrefix = "Réflexion",
        livePlanTitle = "Plan d'exécution en direct",
        liveCaptionTitle = "Sous-titres en direct",
        logsCountFmt = "Journal (%d)",
        lastMissionFmt = "Dernière mission (%d étapes)",
        saveAsRoutineDesc = "Enregistrer en routine",
        replayDesc = "Rejouer",
        qmSeeScreenTitle = "Analyser l'écran",
        qmSeeScreenPrompt = "Analyse mon écran maintenant et décris brièvement ce qui s'affiche.",
        qmNotificationsTitle = "Notifications",
        qmNotificationsPrompt = "Lis mes dernières notifications importantes et résume-les brièvement.",
        qmStatusTitle = "État du téléphone",
        qmStatusPrompt = "Indique-moi la batterie, le volume et la connectivité du téléphone.",
        qmWhatsAppTitle = "Ouvrir WhatsApp",
        qmWhatsAppPrompt = "Ouvre WhatsApp maintenant.",
        micLabel = "Micro",
        mutedLabel = "Muet",
        screenStreamFmt = "Vision (%d)",
        stepsCountFmt = "Étapes : %d",
        inputPlaceholder = "Écrivez une commande instantanée...",
        duplexPlaceholder = "Duplex 1 fonctionne directement à la voix...",
        sendDesc = "Envoyer",
        filterMissionCards = "Missions",
        filterRoutines = "Routines",
        filterAllLogs = "Journal complet",
        filterToolsOnly = "Outils",
        emptyMissionsTitle = "Aucune mission enregistrée",
        emptyMissionsSubtitle = "Chaque commande apparaît ici avec ses miniatures chiffrées et un bouton pour la sauvegarder en routine.",
        emptyRoutinesTitle = "Aucune routine enregistrée",
        emptyRoutinesSubtitle = "Depuis « Missions », appuyez sur « Enregistrer routine » pour créer un raccourci instantané.",
        emptyLogsTitle = "Le journal est vide",
        emptyLogsSubtitle = "Lancez une session depuis Pilote pour suivre chaque action horodatée.",
        replayBtn = "Rejouer",
        saveRoutineBtn = "Enregistrer routine",
        routineSavedMsg = "Mission enregistrée comme routine instantanée.",
        routineDeletedMsg = "Routine supprimée.",
        copiedMsg = "Copié dans le presse-papiers.",
        copyDesc = "Copier",
        deleteDesc = "Supprimer",
        runRoutineDesc = "Exécuter routine",
        roleUser = "Vous",
        roleModel = "SkyPilot",
        roleTool = "Outil",
        roleAlert = "Alerte",
        roleSystem = "Système",
        modelSheetTitle = "Modèle Gemini Live",
        modelSheetStopHint = "Arrêtez la session en cours pour appliquer le changement.",
        modelThinkingHint = "Niveau de réflexion (Ultra-rapide recommandé pour les outils) :",
        modelSelectedFmt = "%s sélectionné",
        thinkingSelectedFmt = "Réflexion : %s",
        trustDialPrefix = "Cadran de confiance",
        trustShortRead = "Lecture",
        trustShortInteractive = "Confirmé",
        trustShortAuto = "Auto",
        trustShortFull = "Total",
        biometricRequiredDesc = "Protégé par biométrie",
        shizukuFastActive = "Shizuku rapide actif (UserService)",
        shizukuConnected = "Shizuku connecté (uid=2000)",
        testShizukuBtn = "Tester Shizuku",
        shizukuTapToGrant = "Shizuku est actif — appuyez pour autoriser SkyPilot.",
        shizukuAutoDoctorStopped = "Diagnostic : Shizuku arrêté (fonctionnement via Accessibilité). Appuyez pour activer.",
        biometricTitle = "Confirmer l'élévation du niveau",
        biometricSubtitleFmt = "Passer à « %s » accorde un contrôle plus étendu",
        biometricSuccessFmt = "Identité vérifiée ! Niveau : %s",
        biometricCancelled = "Changement de niveau annulé.",
        trustUpdatedFmt = "Niveau de confiance : %s",
        grpPermissions = "Autorisations & Assistant par défaut",
        permA11yTitle = "Service d'accessibilité",
        permA11ySub = "Vision, capture composite, gestes et saisie",
        permShizukuTitle = "Pont privilégié Shizuku",
        permShizukuGrantedSub = "Actif — Shell ADB et injection tactile sans Root",
        permShizukuRunningSub = "Shizuku fonctionne ! Appuyez pour autoriser SkyPilot",
        permShizukuStoppedSub = "Démarrez Shizuku via débogage sans fil",
        permRuntimeTitle = "Micro, Contacts & Agenda",
        permRuntimeSub = "Voix, appels, recherche WhatsApp et événements",
        permNotifTitle = "Notifications & Réponse directe",
        permNotifSub = "Lecture des messages avec garde anti-injection",
        permOverlayTitle = "Superposition de secours",
        permOverlaySub = "Utilisée si le service d'accessibilité est suspendu",
        permBatteryTitle = "Ignorer l'optimisation batterie",
        permBatterySub = "Maintient la session active en arrière-plan",
        btnEnabled = "Actif",
        btnEnable = "Activer",
        btnDefaultAssistant = "Définir SkyPilot comme Assistant par défaut",
        grpMemory = "Mémoire persistante chiffrée",
        memoryHint = "Enregistrez vos surnoms et préférences (ex. Maman -> +1555...) — rappelés à chaque session.",
        memoryKeyLabel = "Clé / Surnom",
        memoryValLabel = "Valeur / Numéro",
        memorySaveBtn = "Enregistrer",
        memorySavedMsg = "Enregistré de manière chiffrée en mémoire.",
        memoryDeletedFmt = "« %s » supprimé de la mémoire.",
        learnedTitle = "Appris de vos tâches",
        learnedFmt = "Il connaît le chemin de %d tâches et les fera plus vite. Rien de ce que vous avez écrit ou envoyé n'est gardé.",
        learnedForget = "Oublier",
        grpApiKey = "Clé Gemini API (Keystore AES-256)",
        apiKeyLabel = "Clé Gemini API",
        apiKeySaveBtn = "Enregistrer la clé",
        apiKeySavedMsg = "Clé Gemini chiffrée dans Android Keystore.",
        grpPin = "Code PIN local chiffré",
        pinHint = "Stocké chiffré uniquement sur l'appareil. Jamais envoyé à Gemini.",
        pinLabelSaved = "Changer le PIN (enregistré)",
        pinLabelOptional = "Code PIN (optionnel)",
        pinSaveBtn = "Enregistrer PIN",
        pinClearBtn = "Effacer",
        pinTestBtn = "Tester",
        pinSavedMsg = "Code PIN enregistré chiffré localement.",
        pinClearedMsg = "Code PIN supprimé de l'appareil.",
        grpAppearance = "Langue, Apparence & Présence",
        uiLanguageLabel = "Langue de l'interface :",
        themeModeLabel = "Thème :",
        themeDark = "Sombre",
        themeLight = "Clair",
        themeSystem = "Système",
        swDynamicColorTitle = "Couleurs dynamiques Material You",
        swDynamicColorSub = "Adapte la palette au fond d'écran",
        swEdgeGlowTitle = "Halo lumineux des bords (Edge Glow)",
        swEdgeGlowSub = "Bordure lumineuse sans scintillement pendant la session",
        swAimReticleTitle = "Viseur avant appui (Aim Reticle)",
        swAimReticleSub = "Affiche un cercle de visée avant chaque clic",
        swVolComboTitle = "Raccourci Volume + et - ensemble",
        swVolComboSub = "Appuyez sur les deux touches volume pour lancer/arrêter",
        grpVoicePrivacy = "Voix, Vision & Confidentialité",
        voicePresetLabel = "Voix :",
        spokenLangLabel = "Langue parlée préférée :",
        swPrivacyBlurTitle = "Masquage auto mots de passe & OTP",
        swPrivacyBlurSub = "Floute les champs sensibles avant l'envoi à Gemini",
        swLiveStreamTitle = "Diffusion écran adaptative",
        swLiveStreamSub = "Envoie une image uniquement lors d'un vrai changement",
        swSomTitle = "Numérotation Set-of-Marks",
        swSomSub = "Dessine les numéros d'éléments et la grille 0..1000",
        swTurnTakingTitle = "Alternance anti-écho",
        swTurnTakingSub = "Coupe le micro quand SkyPilot parle au haut-parleur",
        swFloatingHudTitle = "Îlot flottant extensible",
        swFloatingHudSub = "Affiche l'état, le plan et l'arrêt d'urgence partout",
        swPreferShizukuTitle = "Préférer l'injection rapide Shizuku",
        swPreferShizukuSub = "Utilise le UserService Shizuku lorsqu'il est actif",
        swProactiveVideoTitle = "Vidéo proactive (Gemini 4 Live)",
        swProactiveVideoSub = "Alerte automatiquement sur les changements importants",
        swGoogleSearchTitle = "Recherche Google en direct",
        swGoogleSearchSub = "Active la recherche web si disponible sur votre clé",
        customPromptLabel = "Instructions personnalisées pour l'agent (optionnel)",
        hudTapToOpen = "Appuyez pour ouvrir SkyPilot",
        hudOpenAppBtn = "Ouvrir SkyPilot",
        hudMuteDesc = "Couper le micro",
        hudVisionDesc = "Basculer la vision",
        hudStopDesc = "Arrêter la session",
        confirmHint = "Maintenez « Confirmer » (0,6 s) ou dites « Oui / Non »",
        confirmCancelBtn = "Annuler",
        confirmHoldBtn = "Maintenir pour confirmer",
        waitingConfirmBanner = "En attente de confirmation...",
        notifTitle = "SkyPilot — Pilote Téléphone",
        notifStopAction = "Arrêter",
        notifActiveFmt = "Actif • %s",
        notifConnectingFmt = "Connexion à %s...",
        errMissingKey = "Veuillez saisir votre clé Gemini API dans Autorité.",
        errMissingMic = "Veuillez accorder l'accès au microphone.",
        errMicInit = "Impossible d'initialiser le microphone.",
        sessionConnectedLog = "Connecté et prêt — parlez ou envoyez une commande.",
        sessionStartedLogFmt = "Session lancée avec %s (Réflexion : %s • Confiance : %s)",
        thinkingCommandBanner = "Analyse de votre commande...",
        duplexTextOnlyLog = "Gemini Live Duplex 1 fonctionne à la voix uniquement ; parlez ou passez à Gemini Live 1 pour le texte.",
        visionEnabledLog = "Vision adaptative activée.",
        visionDisabledLog = "Diffusion d'écran en pause.",
        listeningBanner = "Écoute et observe l'écran",
        speakingBanner = "Vous parle...",
        listeningToYouBanner = "Vous écoute...",
        thinkingBanner = "Réfléchit...",
        connectionErrorBanner = "Erreur de connexion",
        reconnectingAttemptFmt = "Reconnexion (%d/3)...",
        dailyLimitFmt = "L'usage gratuit de %s est épuisé pour aujourd'hui. Il revient dans %s h. Pour continuer maintenant, changez la clé ou le modèle dans les réglages.",
        missionDoneOutcome = "Terminée",
        missionEndedOutcome = "Session terminée",
        missionErrorOutcome = "Arrêtée sur erreur",
        sharedDocReceivedFmt = "Fichier reçu pour analyse : %s",
        shizukuGrantedToast = "Autorité Shizuku activée !",
        shizukuDeniedToast = "Autorisation Shizuku refusée.",
        shizukuNotActiveToast = "Shizuku est inactif. Démarrez-le via débogage sans fil puis réessayez.",
        shizukuAlreadyGrantedToast = "L'autorisation Shizuku est déjà active !",
        shizukuTestOkFmt = "Shizuku OK : %s",
        shizukuTestFailFmt = "Échec test Shizuku (%d) : %s",
        micPermissionNeededToast = "Veuillez d'abord autoriser le microphone.",
        typingProtectedText = "Saisie de texte protégé",
        callPausedBanner = "En pause pendant l'appel",
        networkOfflineBanner = "Hors ligne — en attente du réseau...",
        networkRestoredLog = "Réseau rétabli — reprise de la connexion...",
        notifMuteAction = "Muet",
        notifUnmuteAction = "Réactiver micro",
        notifVisionOnAction = "Vision active",
        notifVisionOffAction = "Vision désactivée",
        searchMissionsHint = "Rechercher missions, routines ou journal...",
        clearMissionsBtn = "Tout effacer",
        clearMissionsConfirm = "Effacer tout l'historique des missions ?",
        missionsClearedMsg = "Historique des missions effacé.",
        exportMissionDesc = "Partager la mission",
        deleteMissionDesc = "Supprimer la mission",
        setupChecklistTitle = "Préparation",
        setupStepDone = "Prêt",
        setupStepPending = "Requis",
        tileActiveSub = "Actif",
        tileIdleSub = "Appuyer pour lancer",
        widgetActiveStatus = "Session active",
        needSetupLaunchToast = "Veuillez terminer la configuration (clé API et micro) ici d'abord."
    )
}

val LocalStrings = staticCompositionLocalOf { AppStrings.ENGLISH }
