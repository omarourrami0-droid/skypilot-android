package com.skypilot.agent.control

import com.skypilot.agent.accessibility.UiTreeExtractor
import com.skypilot.agent.config.TrustLevel
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.i18n.AutomationStrings
import org.json.JSONObject

/**
 * Code-enforced security policy engine (never relies solely on LLM prompt instructions):
 * - Enforces TrustLevel (READ_ONLY / INTERACTIVE / AUTONOMOUS / FULL_AUTHORITY)
 * - Blocks destructive shell commands & requires confirmation for ANY non-allowlisted shell command
 * - Protects banking, payment, 2FA authenticators, password managers, crypto wallets, and user-excluded apps
 *   across ALL visible windows (defeating split-screen / PiP spoofing)
 * - Multi-language Risky-Button Floor with NFKC + invisible-char + Cyrillic/Greek homoglyph folding
 * - Tracks untrusted external content taint (notifications, browser, shared documents, clipboard, open_url)
 *   to defend against indirect Prompt Injection attacks
 */
object SafetyGuard {

    enum class DecisionType { ALLOW, REQUIRE_CONFIRMATION, BLOCK }

    data class PolicyDecision(
        val decision: DecisionType,
        val titleArabic: String = "",
        val summaryArabic: String = "",
        val reason: String = "",
        /** Irreversible or money-moving: the HUD requires a physical 1.0s hold (voice disabled). */
        val destructive: Boolean = false
    )

    private val hardBlockedShellPatterns = listOf(
        Regex("""\brm\s+-[a-zA-Z]*r[a-zA-Z]*f?\b"""),
        Regex("""\brm\s+-[a-zA-Z]*f[a-zA-Z]*r\b"""),
        Regex("""\bmkfs\b"""),
        Regex("""\bdd\s+if=.*of=/dev/"""),
        Regex("""\bmaster_clear\b"""),
        Regex("""\bfactory_reset\b"""),
        Regex("""\bformat\s+/data\b"""),
        Regex("""\bwipe\s+data\b"""),
        Regex("""\bpm\s+uninstall\b"""),
        Regex("""\bpm\s+clear\b"""),
        Regex("""\bcmd\s+package\s+uninstall\b"""),
        Regex("""\breboot\b"""),
        Regex("""\bpoweroff\b"""),
        Regex("""\bsvc\s+power\s+shutdown\b"""),
        Regex("""\bsettings\s+delete\b"""),
        Regex("""\bsettings\b.*\b(?:put|delete|reset)\b.*\b(?:enabled_accessibility_services|accessibility_enabled)\b"""),
        Regex("""\bpm\s+(?:disable|disable-user|suspend)\b"""),
        Regex("""\bcmd\s+lock_settings\b"""),
        Regex("""\bcontent\s+delete\b"""),
        Regex("""(?:^|[;&|\n`()])\s*(?:/[^\s;&|`()]*/)?su(?:\s|$|[;&|`()])"""),
        Regex("""\b(?:eval|base64\s+-d)\b"""),
        Regex("""(?:curl|wget)[^\n]*\|\s*(?:ba|da|z|a)?sh\b""")
    )

    private val writeShellPatterns = listOf(
        Regex("""\bsettings\s+put\b"""),
        Regex("""\binput\s+"""),
        Regex("""\bam\s+(force-stop|kill|broadcast|start|instrument)\b"""),
        Regex("""\bpm\s+(disable|enable|grant|revoke|hide|install)\b"""),
        Regex("""\bcmd\s+"""),
        Regex("""\bsvc\s+"""),
        Regex("""\bappops\s+set\b"""),
        Regex("""\brm\s+"""),
        Regex("""\bmv\s+"""),
        Regex(""">"""),
        Regex("""\bcp\s+"""),
        Regex("""\bime\s+set\b"""),
        Regex("""\bwm\s+"""),
        Regex("""\bmonkey\s+"""),
        Regex("""\bcontent\s+(?:insert|update)\b""")
    )

    /** Strict read-only shell allowlist (zero shell metacharacters) allowed without confirmation. */
    private val safeReadOnlyShellRegex = Regex(
        """^(?:getprop(?:\s+[a-zA-Z0-9._-]+)?|id|whoami|uname(?:\s+-[a-z]+)?|date|uptime|dumpsys\s+(?:battery|wifi|audio|display|connectivity)|pm\s+list\s+packages(?:\s+-[a-z0-9]+)?|settings\s+get\s+(?:system|secure|global)\s+[a-zA-Z0-9._-]+)$"""
    )

    private val shellMetaCharsRegex = Regex("""[;&|`$\n\r<>\\'"()]""")

    val sensitiveFinancialPackages = setOf(
        "com.cih.cihmobile",
        "ma.attijariwafa.attijarimobile",
        "com.bmce.direct",
        "ma.gbp.pocketbank",
        "com.paypal.android.p2pmobile",
        "com.google.android.apps.walletnfcrel",
        "com.binance.dev",
        "ma.cdm.mobile",
        "com.baridbank.mobile",
        "com.wafacash.jibimobile",
        "com.inwi.inwimoney",
        "com.orange.orangemoney.ma",
        "com.samsung.android.spay",
        "com.samsung.android.samsungpass",
        "ma.cashplus.mobile",
        "ma.sgmb.mobile",
        "ma.creditagricole.cam",
        "com.wise.android",
        "com.revolut.revolut",
        "com.coinbase.android",
        "io.metamask",
        "com.wallet.crypto.trustapp",
        "com.venmo",
        "com.squareup.cash",
        "com.chase.sig.android"
    )

    val sensitiveAuthAndVaultPackages = setOf(
        "com.google.android.apps.authenticator2",
        "com.authy.authy",
        "com.azure.authenticator",
        "com.microsoft.azureauthenticator",
        "com.beemdevelopment.aegis",
        "com.twofasapp",
        "com.x8bit.bitwarden",
        "com.onepassword.android",
        "com.agilebits.onepassword",
        "proton.android.pass",
        "keepass2android.keepass2android",
        "com.kunzisoft.keepass.free",
        "com.kunzisoft.keepass.libre",
        "com.lastpass.lpandroid",
        "com.dashlane"
    )

    private val vaultHeuristicKeywords = listOf(
        "authenticator", "keepass", "bitwarden", "1password", "protonpass", "passkey", "2fas"
    )

    private val financialHeuristicKeywords = listOf("bank", "banque", "banco", "banca", "wallet", "sparkasse", "paypal")

    val protectedSystemSecurityPackages = setOf(
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "moe.shizuku.privileged.api"
    )

    private val readOnlyTools = setOf(
        "see_screen", "read_screen_text", "device_status", "list_apps",
        "search_contacts", "resolve_contact", "read_notifications",
        "zoom", "recall_notes", "list_automations", "wait_seconds", "update_plan", "report_result", "show_me", "use_skill", "read_document"
    )

    private val externalOutboxTools = setOf(
        "whatsapp_send", "send_sms", "reply_notification", "make_call", "share_screenshot"
    )

    private val untrustedSourceTools = setOf(
        "read_notifications", "read_document", "read_file", "open_url"
    )

    private val browserPackages = setOf(
        "com.android.chrome", "com.sec.android.app.sbrowser",
        "org.mozilla.firefox", "com.brave.browser", "com.microsoft.emmx",
        "com.opera.browser", "com.duckduckgo.mobile.android"
    )

    private val screenReturningTools = setOf(
        "see_screen", "read_screen_text", "tap", "tap_element", "tap_text", "tap_sequence", "double_tap",
        "long_press", "swipe", "set_slider", "scroll", "press_key", "wait_seconds"
    )

    private val selfSettingsProtectTools = setOf(
        "tap", "tap_element", "tap_text", "tap_sequence", "double_tap", "long_press", "swipe", "set_slider", "scroll", "type_text", "press_key"
    )

    private val protectedSelfPackages = setOf(
        "com.skypilot.agent",
        "moe.shizuku.privileged.api"
    )

    /**
     * Multi-language risky button floor (evaluated after NFKC + invisible char stripping + homoglyph folding).
     * Prevents indirect prompt injection from bypassing SafetyGuard by tapping "Send", "Pay", "Delete", "Allow", etc.
     */
    private val riskyButtonAsciiRegex = Regex(
        """\b(?:pay|paying|payment|transfer|wire|checkout|purchase|buy|order\s+now|(?:place|confirm|complete|submit)\s+(?:your\s+|my\s+|the\s+)?order|send|submit|publish|post|delete|erase|remove|uninstall|wipe|factory\s+reset|allow|grant|authorize|approve|install|confirm\s+payment|confirm\s+transfer|payer|(?:passer|confirmer|valider)\s+(?:la\s+|ma\s+)?commande|(?:realizar|confirmar|tramitar|hacer)\s+(?:el\s+|tu\s+)?pedido|zahlungspflichtig\s+bestellen|jetzt\s+(?:kaufen|bestellen)|virement|envoyer|supprimer|desinstaller|autoriser|acheter|pagar|transferir|enviar|eliminar|borrar|bezahlen|loschen)\b"""
    )
    private val riskyButtonArabicRegex = Regex(
        """(?:دفع|ادفع|تحويل\s*مالي|تحويل\s*المبلغ|حواله|ارسال|ارسل|سيفط|صيفط|شراء|اشتر|(?:تاكيد|اتمام|ارسال)\s*الطلب|اطلب\s*الان(?!\p{L})|提交订单|确认订单|确认下单|立即下单|立即购买|立即支付|确认支付|去支付|确认付款|حذف|احذف|امسح|ازاله|الغاء\s*التثبيت|سماح|اسمح|موافقه\s*علي\s*الدفع|تثبيت)"""
    )
    private val opensEditorRegex = Regex("""^(?:new|create|create a|create new|write|write a|compose) (?:post|toot|tweet|note)$|^(?:nouvelle publication|nouveau post|منشور جديد)$""")
    private val backsOutButtonRegex = Regex(
        """^(?:cancel|no|not now|close|back|dismiss|deny|don't allow|never mind|annuler|non|fermer|refuser|الغاء|لا|اغلاق|رفض|رجوع)$"""
    )

    @Volatile
    private var untrustedTaintSource: String? = null

    fun markUntrustedRead(source: String) {
        untrustedTaintSource = source
    }

    fun clearUntrustedTaint() {
        untrustedTaintSource = null
    }

    fun isUntrustedTaintActive(): Boolean = untrustedTaintSource != null

    fun currentTaintSource(): String? = untrustedTaintSource

    /** The list covers known apps; the keywords cover the thousands of banks it cannot name. */
    fun isSensitiveFinancialPackage(pkg: String): Boolean {
        val low = pkg.lowercase()
        return low in sensitiveFinancialPackages || financialHeuristicKeywords.any { low.contains(it) }
    }

    fun isAuthOrVaultPackage(pkg: String, customProtected: Set<String> = emptySet()): Boolean {
        val low = pkg.lowercase()
        if (low.isEmpty()) return false
        if (low in sensitiveAuthAndVaultPackages) return true
        if (low in customProtected) return true
        return vaultHeuristicKeywords.any { low.contains(it) }
    }

    /** True when screen frames and accessibility text must be suppressed from cloud AI upload. */
    fun isPrivacyShieldedPackage(pkg: String, customProtected: Set<String> = emptySet()): Boolean {
        val low = pkg.lowercase()
        return low == "com.skypilot.agent" ||
            isSensitiveFinancialPackage(low) ||
            isAuthOrVaultPackage(low, customProtected)
    }

    fun validateShellCommand(command: String): String? {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return "Empty command."
        val lower = UiTreeExtractor.sanitizeUntrustedUiText(trimmed).lowercase()
        for (pattern in hardBlockedShellPatterns) {
            if (pattern.containsMatchIn(lower)) {
                return "Blocked destructive command for device safety: $trimmed"
            }
        }
        return null
    }

    fun isWriteShellCommand(command: String): Boolean {
        val lower = UiTreeExtractor.sanitizeUntrustedUiText(command).trim().lowercase()
        if (shellMetaCharsRegex.containsMatchIn(lower)) return true
        if (writeShellPatterns.any { it.containsMatchIn(lower) }) return true
        return !safeReadOnlyShellRegex.matches(lower)
    }

    fun checkSensitiveAppBlock(packageName: String, fullAuthorityMode: Boolean): String? {
        if (fullAuthorityMode) return null
        if (isSensitiveFinancialPackage(packageName) || isAuthOrVaultPackage(packageName)) {
            return "Safe mode paused interaction inside protected financial/vault app ($packageName). Raise Trust Dial in Settings if you want confirmed AI control here."
        }
        return null
    }

    /**
     * Evaluates the specific UI target being tapped (label, resource-id, package) against:
     * 1. System security/permission dialogs (PermissionController, PackageInstaller, Shizuku)
     * 2. Multi-language risky button labels ("Send", "Pay", "Delete", "Allow", "إرسال", "ادفع", "حذف"...)
     *    after NFKC + invisible-char + Cyrillic/Greek homoglyph folding.
     */
    fun evaluateTapTarget(
        targetLabel: String,
        targetResId: String,
        targetPackage: String,
        trustLevel: TrustLevel,
        langCode: String = "en"
    ): PolicyDecision {
        val effLang = AppStrings.resolveEffectiveCode(langCode)
        val pkg = targetPackage.lowercase()
        val foldedLabel = UiTreeExtractor.foldConfusables(targetLabel).replace('_', ' ')
        val foldedCombined = UiTreeExtractor.foldConfusables("$targetLabel $targetResId").replace('_', ' ')

        if (foldedLabel.isNotEmpty() && backsOutButtonRegex.matches(foldedLabel)) {
            return PolicyDecision(DecisionType.ALLOW)
        }

        if (pkg in protectedSystemSecurityPackages) {
            val (t, s) = when (effLang) {
                "ar" -> "تأكيد إجراء أمني في النظام" to "النقر على «${targetLabel.take(40)}» داخل $targetPackage"
                "fr" -> "Action de sécurité système" to "Appuyer sur « ${targetLabel.take(40)} » dans $targetPackage"
                else -> "System Security Action" to "Tap \"${targetLabel.take(40)}\" inside $targetPackage"
            }
            return PolicyDecision(
                DecisionType.REQUIRE_CONFIRMATION,
                titleArabic = t,
                summaryArabic = s,
                reason = "System permission/installer dialogs always require explicit user confirmation.",
                destructive = true
            )
        }

        // "New post" only opens an empty page to write on. Sending what is written there is still asked for.
        val opensEditor = opensEditorRegex.matches(UiTreeExtractor.foldConfusables(targetLabel).trim())
        val isRiskyLabel = !opensEditor && (riskyButtonAsciiRegex.containsMatchIn(foldedCombined) ||
            riskyButtonArabicRegex.containsMatchIn(foldedCombined))
        if (isRiskyLabel && (trustLevel != TrustLevel.FULL_AUTHORITY || isUntrustedTaintActive())) {
            val (t, s) = when (effLang) {
                "ar" -> "تأكيد نقرة حساسة" to "النقر على «${targetLabel.ifBlank { targetResId }.take(48)}»"
                "fr" -> "Confirmer appui sensible" to "Appuyer sur « ${targetLabel.ifBlank { targetResId }.take(48)} »"
                else -> "Confirm Sensitive Button" to "Tap \"${targetLabel.ifBlank { targetResId }.take(48)}\""
            }
            return PolicyDecision(
                DecisionType.REQUIRE_CONFIRMATION,
                titleArabic = t,
                summaryArabic = s,
                reason = "Risky button label requires explicit confirmation (homoglyph-checked safety floor).",
                destructive = true
            )
        }

        return PolicyDecision(DecisionType.ALLOW)
    }

    /**
     * Evaluates every tool call against TrustLevel, banking/2FA/vault protection across ALL visible windows,
     * self-tampering guard, destructive shell filter, and indirect Prompt Injection taint tracking.
     */
    fun evaluateTool(
        toolName: String,
        args: JSONObject,
        trustLevel: TrustLevel,
        foregroundPackage: String,
        langCode: String = "en",
        visiblePackages: Set<String> = emptySet(),
        customProtectedPackages: Set<String> = emptySet()
    ): PolicyDecision {
        val allVisible = buildSet {
            foregroundPackage.trim().lowercase().takeIf { it.isNotEmpty() }?.let { add(it) }
            visiblePackages.forEach { p -> p.trim().lowercase().takeIf { it.isNotEmpty() }?.let { add(it) } }
        }
        val effLang = AppStrings.resolveEffectiveCode(langCode)

        // 0. Mark untrusted taint BEFORE readOnlyTools branch (fixes C5 where open_url missed taint!)
        if (toolName in untrustedSourceTools) {
            markUntrustedRead(toolName)
        }
        val visibleBrowser = allVisible.firstOrNull { it in browserPackages }
        if (toolName in screenReturningTools && visibleBrowser != null) {
            markUntrustedRead("browser:$visibleBrowser")
        }

        // 1. Always allow pure read/planning tools
        if (toolName in readOnlyTools) {
            return PolicyDecision(DecisionType.ALLOW)
        }

        // 2. Hard block destructive shell commands regardless of trust level
        if (toolName == "run_shell") {
            val cmd = args.optString("command").trim()
            validateShellCommand(cmd)?.let {
                return PolicyDecision(DecisionType.BLOCK, reason = it)
            }
        }

        // 3. Enforce READ_ONLY TrustLevel strictly in code
        if (trustLevel == TrustLevel.READ_ONLY) {
            return PolicyDecision(
                DecisionType.BLOCK,
                reason = "Trust Dial is set to READ_ONLY. No touch, message, call, or system action is permitted."
            )
        }

        // 4. Prevent the AI agent from tapping inside SkyPilot's own UI or force-stopping SkyPilot/Shizuku
        val leavesOwnScreen = toolName == "press_key" && args.optString("key").lowercase() in setOf("home", "recents", "notifications", "quick_settings")
        if ("com.skypilot.agent" in allVisible && toolName in selfSettingsProtectTools && !leavesOwnScreen) {
            return PolicyDecision(
                DecisionType.BLOCK,
                reason = "Self-protection: SkyPilot cannot tap or input inside its own settings or security controls."
            )
        }
        if (toolName == "force_stop_app") {
            val targetPkg = args.optString("package_name").trim().lowercase()
            if (targetPkg in protectedSelfPackages) {
                return PolicyDecision(
                    DecisionType.BLOCK,
                    reason = "Self-protection: SkyPilot cannot force-stop $targetPkg."
                )
            }
        }

        // 5. Financial, banking, 2FA authenticator, password manager & user-excluded app protection across ALL visible windows
        val protectedVisible = allVisible.firstOrNull {
            isSensitiveFinancialPackage(it) || isAuthOrVaultPackage(it, customProtectedPackages)
        }
        if (protectedVisible != null) {
            return if (trustLevel == TrustLevel.FULL_AUTHORITY) {
                val (t, s) = when (effLang) {
                    "ar" -> "إجراء داخل تطبيق مالي/حساس" to "الأداة: $toolName داخل $protectedVisible"
                    "fr" -> "Action dans une app sensible" to "Outil : $toolName dans $protectedVisible"
                    else -> "Action Inside Protected App" to "Tool: $toolName inside $protectedVisible"
                }
                PolicyDecision(
                    DecisionType.REQUIRE_CONFIRMATION,
                    titleArabic = t,
                    summaryArabic = s,
                    reason = "Financial, 2FA, and password-vault actions always require explicit human confirmation.",
                    destructive = true
                )
            } else {
                PolicyDecision(
                    DecisionType.BLOCK,
                    reason = "Protected financial/vault app ($protectedVisible). Raise Trust Dial or perform manually."
                )
            }
        }

        // 5b. Reading clipboard can exfiltrate copied passwords/OTPs — mark taint & require confirmation when not FULL_AUTHORITY or tainted
        if (toolName == "device_control" && args.optString("action").equals("get_clipboard", ignoreCase = true)) {
            markUntrustedRead("clipboard")
            if (trustLevel != TrustLevel.FULL_AUTHORITY) {
                val (t, s) = when (effLang) {
                    "ar" -> "قراءة الحافظة" to "السماح للوكيل بقراءة النص المنسوخ في الحافظة؟"
                    "fr" -> "Lire le presse-papiers" to "Autoriser l'agent à lire le contenu du presse-papiers ?"
                    else -> "Read Clipboard" to "Allow the agent to read the current clipboard text?"
                }
                return PolicyDecision(
                    DecisionType.REQUIRE_CONFIRMATION,
                    titleArabic = t,
                    summaryArabic = s,
                    reason = "Clipboard may contain passwords or OTPs."
                )
            }
        }

        // 5c. Guard sensitive settings pages (accessibility / developer / app info / notifications)
        if (toolName == "open_settings_page") {
            val page = args.optString("page").trim().lowercase()
            if (page in setOf("accessibility", "developer", "apps", "notifications") &&
                (trustLevel != TrustLevel.FULL_AUTHORITY || isUntrustedTaintActive())
            ) {
                val (t, s) = when (effLang) {
                    "ar" -> "فتح إعدادات حساسة" to "فتح صفحة الإعدادات: $page"
                    "fr" -> "Ouvrir paramètres sensibles" to "Page paramètres : $page"
                    else -> "Open Sensitive Settings" to "Settings page: $page"
                }
                return PolicyDecision(
                    DecisionType.REQUIRE_CONFIRMATION,
                    titleArabic = t,
                    summaryArabic = s,
                    reason = "Sensitive OS settings require confirmation."
                )
            }
        }

        // 5d. An automation keeps acting after this conversation ends, so the owner approves each one at every trust level
        if (toolName == "create_automation") {
            val s = AutomationStrings.forCode(effLang)
            return PolicyDecision(
                DecisionType.REQUIRE_CONFIRMATION,
                titleArabic = s.confirmTitle,
                summaryArabic = args.optString(RESOLVED_SUMMARY).ifBlank { args.optString("prompt") },
                reason = "Automations run without the owner present."
            )
        }

        // 6. External communication (WhatsApp, SMS, notification reply, calls, sharing screenshots)
        if (toolName in externalOutboxTools) {
            val mustConfirm = (trustLevel != TrustLevel.FULL_AUTHORITY) || isUntrustedTaintActive()
            if (mustConfirm) {
                val (title, summary) = describeSensitiveAction(toolName, args, effLang)
                val taintNote = if (isUntrustedTaintActive()) {
                    when (effLang) {
                        "ar" -> "\n⚠ تنبيه حماية: تبع هذا الأمر قراءة محتوى خارجي (${untrustedTaintSource})."
                        "fr" -> "\n⚠ Alerte sécurité : déclenché après lecture de contenu externe (${untrustedTaintSource})."
                        else -> "\n⚠ Security Guard: triggered after reading external untrusted content (${untrustedTaintSource})."
                    }
                } else ""
                return PolicyDecision(
                    DecisionType.REQUIRE_CONFIRMATION,
                    titleArabic = title,
                    summaryArabic = summary + taintNote,
                    reason = "External outbound action requires user confirmation."
                )
            }
        }

        // 7. Shell commands: ONLY pure allowlisted read-only commands pass silently; everything else confirms!
        if (toolName == "run_shell") {
            val cmd = args.optString("command").trim()
            val isWriteOrComplex = isWriteShellCommand(cmd)
            if (isWriteOrComplex && (trustLevel != TrustLevel.FULL_AUTHORITY || isUntrustedTaintActive() || shellMetaCharsRegex.containsMatchIn(cmd))) {
                val (t, s) = when (effLang) {
                    "ar" -> "تأكيد أمر نظام (Shizuku)" to "الأمر: ${cmd.take(140)}"
                    "fr" -> "Confirmer commande système (Shizuku)" to "Commande : ${cmd.take(140)}"
                    else -> "Confirm System Command (Shizuku)" to "Command: ${cmd.take(140)}"
                }
                return PolicyDecision(
                    DecisionType.REQUIRE_CONFIRMATION,
                    titleArabic = t,
                    summaryArabic = s,
                    reason = "Privileged shell command requires physical confirmation.",
                    destructive = true
                )
            }
        }

        if (toolName == "force_stop_app") {
            val pkg = args.optString("package_name")
            if (trustLevel == TrustLevel.INTERACTIVE || isUntrustedTaintActive()) {
                val (t, s) = when (effLang) {
                    "ar" -> "إيقاف قسري لتطبيق" to "إيقاف التطبيق: $pkg"
                    "fr" -> "Forcer l'arrêt d'une application" to "Application : $pkg"
                    else -> "Force-Stop Application" to "Package: $pkg"
                }
                return PolicyDecision(
                    DecisionType.REQUIRE_CONFIRMATION,
                    titleArabic = t,
                    summaryArabic = s,
                    reason = "Force-stopping an app requires confirmation.",
                    destructive = true
                )
            }
        }

        // 8. Outbound deep-link checks in open_url
        if (toolName == "open_url") {
            val url = args.optString("url").lowercase()
            if (url.startsWith("tel:") || url.startsWith("smsto:") || url.startsWith("sms:") ||
                url.contains("wa.me/") || url.contains("api.whatsapp.com")
            ) {
                if (trustLevel != TrustLevel.FULL_AUTHORITY || isUntrustedTaintActive()) {
                    val t = when (effLang) {
                        "ar" -> "فتح رابط اتصال/مراسلة"
                        "fr" -> "Ouvrir lien d'appel/message"
                        else -> "Open Call/Message Link"
                    }
                    return PolicyDecision(
                        DecisionType.REQUIRE_CONFIRMATION,
                        titleArabic = t,
                        summaryArabic = args.optString("url").take(140),
                        reason = "Outbound communication deep-link requires confirmation."
                    )
                }
            }
        }

        return PolicyDecision(DecisionType.ALLOW)
    }

    /**
     * Pressing Enter in a chat box sends the message, so it needs the same approval as the Send button. Search and address
     * fields only look something up and stay free.
     */
    fun evaluateSubmit(
        fieldLabel: String,
        fieldResId: String,
        fieldPackage: String,
        trustLevel: TrustLevel,
        langCode: String = "en"
    ): PolicyDecision {
        val field = UiTreeExtractor.foldConfusables("$fieldLabel ${fieldResId.substringAfterLast('/')}").replace('_', ' ')
        val lookup = lookupFieldRegex.containsMatchIn(field)
        if ((lookup || trustLevel == TrustLevel.FULL_AUTHORITY) && !(isUntrustedTaintActive() && !lookup)) {
            return PolicyDecision(DecisionType.ALLOW)
        }
        val (t, s) = when (AppStrings.resolveEffectiveCode(langCode)) {
            "ar" -> "تأكيد الإرسال" to "إرسال النص المكتوب في $fieldPackage"
            "fr" -> "Confirmer l'envoi" to "Envoyer le texte saisi dans $fieldPackage"
            else -> "Confirm Submit" to "Submit the typed text in $fieldPackage"
        }
        return PolicyDecision(
            DecisionType.REQUIRE_CONFIRMATION,
            titleArabic = t,
            summaryArabic = s,
            reason = "Submitting this field may send a message."
        )
    }

    private val lookupFieldRegex =
        Regex("""\b(?:search|query|find|filter|url|address|omnibox|location|recherche|rechercher|buscar|suche)\w*|بحث|ابحث|العنوان""")

    /** Argument the executor adds after looking up who a message really goes to; never read from the model. */
    const val RESOLVED_SUMMARY = "_resolved"

    private fun recipientOf(args: JSONObject, name: String): String =
        args.optString(RESOLVED_SUMMARY).ifBlank { args.optString(name) }

    private fun describeSensitiveAction(toolName: String, args: JSONObject, effLang: String): Pair<String, String> = when (effLang) {
        "ar" -> when (toolName) {
            "whatsapp_send" -> "تأكيد إرسال رسالة واتساب" to "المستلم: ${recipientOf(args, "recipient")}\nالنص: ${args.optString("message").take(160)}"
            "send_sms" -> "تأكيد إرسال رسالة SMS" to "الرقم: ${recipientOf(args, "number")}\nالنص: ${args.optString("message").take(160)}"
            "reply_notification" -> "تأكيد الرد على إشعار" to "المستلم: ${recipientOf(args, "key")}\nالرد: ${args.optString("reply_text").take(160)}"
            "make_call" -> "تأكيد إجراء مكالمة" to "الاتصال بـ: ${recipientOf(args, "target")}"
            "share_screenshot" -> "تأكيد مشاركة لقطة شاشة" to "الهدف: ${args.optString("target_app", "قائمة المشاركة")}"
            else -> "تأكيد إجراء حساس" to "$toolName: ${args.toString().take(120)}"
        }
        "fr" -> when (toolName) {
            "whatsapp_send" -> "Confirmer message WhatsApp" to "Destinataire : ${recipientOf(args, "recipient")}\nMessage : ${args.optString("message").take(160)}"
            "send_sms" -> "Confirmer envoi SMS" to "Numéro : ${recipientOf(args, "number")}\nMessage : ${args.optString("message").take(160)}"
            "reply_notification" -> "Confirmer réponse notification" to "Destinataire : ${recipientOf(args, "key")}\nRéponse : ${args.optString("reply_text").take(160)}"
            "make_call" -> "Confirmer appel téléphonique" to "Appeler : ${recipientOf(args, "target")}"
            "share_screenshot" -> "Confirmer partage capture" to "Cible : ${args.optString("target_app", "Menu de partage")}"
            else -> "Confirmer action sensible" to "$toolName: ${args.toString().take(120)}"
        }
        else -> when (toolName) {
            "whatsapp_send" -> "Confirm WhatsApp Message" to "To: ${recipientOf(args, "recipient")}\nText: ${args.optString("message").take(160)}"
            "send_sms" -> "Confirm SMS Message" to "To: ${recipientOf(args, "number")}\nText: ${args.optString("message").take(160)}"
            "reply_notification" -> "Confirm Notification Reply" to "To: ${recipientOf(args, "key")}\nReply: ${args.optString("reply_text").take(160)}"
            "make_call" -> "Confirm Phone Call" to "Call: ${recipientOf(args, "target")}"
            "share_screenshot" -> "Confirm Screenshot Share" to "Target: ${args.optString("target_app", "Share sheet")}"
            else -> "Confirm Sensitive Action" to "$toolName: ${args.toString().take(120)}"
        }
    }
}
