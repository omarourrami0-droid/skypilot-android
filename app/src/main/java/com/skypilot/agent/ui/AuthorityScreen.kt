package com.skypilot.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skypilot.agent.config.AiProvider
import com.skypilot.agent.config.LockType
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.i18n.AppLanguage
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.i18n.FlightDeckStrings
import com.skypilot.agent.i18n.LocalStrings
import com.skypilot.agent.live.SessionUiState
import com.skypilot.agent.security.SecureHttpClient
import com.skypilot.agent.ui.components.GroupedDivider
import com.skypilot.agent.ui.components.SegmentItem
import com.skypilot.agent.ui.components.SettingsSection
import com.skypilot.agent.ui.components.SlidingSegmentedControl
import com.skypilot.agent.ui.components.ToggleRow
import com.skypilot.agent.ui.components.orFallback

/**
 * Flight Deck Authority & Settings screen:
 * - Inset-grouped surface-1 sections with 1dp hairlines only (zero card-in-card cages).
 * - Sliding segmented controls for Autonomy, Language (4-part), and Theme (3-part).
 * - Collapsible System Readiness group (quiet "✓ On" status vs. tonal "Enable" CTA).
 * - Duplicate top-bar language cycler removed.
 */
@Composable
fun AuthorityScreen(
    uiState: SessionUiState,
    prefs: SecurePrefs,
    actions: SkyPilotActions,
    onFeedback: (String) -> Unit
) {
    var keyProviderTab by remember { mutableStateOf(prefs.model.provider) }
    // Security H4: NEVER pre-fill decrypted API keys into Compose TextFields!
    var apiKeyInput by remember(keyProviderTab) { mutableStateOf("") }
    var hasProviderKeySaved by remember(keyProviderTab) { mutableStateOf(prefs.apiKeyFor(keyProviderTab).isNotBlank()) }
    var openRouterModelInput by remember { mutableStateOf(prefs.openRouterModelId) }
    var localBaseUrlInput by remember { mutableStateOf(prefs.customBaseUrl) }
    var localModelInput by remember { mutableStateOf(prefs.customModelId) }
    var openaiVoice by remember { mutableStateOf(prefs.openaiVoiceName) }

    var lockType by remember { mutableStateOf(prefs.lockType) }
    var credentialInput by remember(lockType) { mutableStateOf("") }
    var patternDots by remember(lockType) { mutableStateOf<List<Int>>(emptyList()) }
    var hasCredSaved by remember { mutableStateOf(prefs.unlockCredential.isNotBlank()) }

    var sendMemoryToCloud by remember { mutableStateOf(prefs.sendMemoryNotesToCloud) }
    var spokenStopWord by remember { mutableStateOf(prefs.spokenStopWordEnabled) }
    var instantCommands by remember { mutableStateOf(prefs.instantCommandsEnabled) }

    var memKey by remember { mutableStateOf("") }
    var memValue by remember { mutableStateOf("") }
    var uiLang by remember { mutableStateOf(prefs.uiLanguage) }
    var voice by remember { mutableStateOf(prefs.voiceName) }
    var language by remember { mutableStateOf(prefs.languageCode) }
    var themeMode by remember { mutableStateOf(prefs.themeMode) }
    var dynamicColor by remember { mutableStateOf(prefs.dynamicColorEnabled) }
    var turnTaking by remember { mutableStateOf(prefs.turnTakingMode) }
    var liveStream by remember { mutableStateOf(prefs.liveScreenStream) }
    var somOverlay by remember { mutableStateOf(prefs.setOfMarksOverlay) }
    var privacyBlur by remember { mutableStateOf(prefs.privacyBlurEnabled) }
    var edgeGlow by remember { mutableStateOf(prefs.edgeGlowEnabled) }
    var aimReticle by remember { mutableStateOf(prefs.aimReticleEnabled) }
    var volCombo by remember { mutableStateOf(prefs.volumeComboTriggerEnabled) }
    var proactiveVideo by remember { mutableStateOf(prefs.proactiveVideo) }
    var googleSearch by remember { mutableStateOf(prefs.googleSearchEnabled) }
    var preferShizuku by remember { mutableStateOf(prefs.preferShizuku) }
    var floatingHud by remember { mutableStateOf(prefs.floatingHudEnabled) }
    var customPrompt by remember { mutableStateOf(prefs.customInstructions) }

    val scheme = MaterialTheme.colorScheme
    val str = LocalStrings.current
    val fd = remember(str.langCode) { FlightDeckStrings.forCode(str.langCode) }
    val haptics = rememberCockpitHaptics()

    LaunchedEffect(str.langCode, prefs.uiLanguage) {
        uiLang = prefs.uiLanguage
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.background)
            .statusBarsPadding()
            .imePadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // Top bar title (no duplicate language cycler)
            Text(
                text = str.navAuthority,
                style = MaterialTheme.typography.headlineLarge,
                color = scheme.onBackground,
                modifier = Modifier.padding(start = 4.dp, top = 12.dp)
            )

            // 1. Autonomy (decoupled from System Readiness)
            AutonomySection(
                currentTrust = uiState.trustLevel,
                onSelectTrust = { lvl -> actions.onSelectTrustLevel(lvl, onFeedback) }
            )

            // 2. Collapsible System Readiness
            ReadinessSection(
                permissions = uiState.permissions,
                actions = actions,
                onFeedback = onFeedback
            )

            // 3. Appearance (4-part Language + 3-part Theme + Material You)
            SettingsSection(title = fd.appearanceTitle) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    val langCodes = listOf(
                        AppLanguage.ENGLISH.code,
                        AppLanguage.ARABIC.code,
                        AppLanguage.FRENCH.code,
                        AppLanguage.SYSTEM.code
                    )
                    val selectedLangIdx = langCodes
                        .indexOfFirst { it.equals(uiLang, ignoreCase = true) }
                        .coerceAtLeast(0)

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = str.uiLanguageLabel.trimEnd(':', '：', ' '),
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant
                        )
                        SlidingSegmentedControl(
                            items = listOf(
                                SegmentItem(fd.langEnglish),
                                SegmentItem(fd.langArabic),
                                SegmentItem(fd.langFrench),
                                SegmentItem(fd.langAuto)
                            ),
                            selectedIndex = selectedLangIdx,
                            onSelect = { idx ->
                                val code = langCodes.getOrNull(idx) ?: return@SlidingSegmentedControl
                                uiLang = code
                                prefs.uiLanguage = code
                                actions.onLanguageChanged()
                            },
                            compactWhenCrowded = true
                        )
                    }

                    val themeIds = listOf("dark", "light", "system")
                    val selectedThemeIdx = themeIds.indexOf(themeMode).coerceAtLeast(0)

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = str.themeModeLabel.trimEnd(':', '：', ' '),
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant
                        )
                        SlidingSegmentedControl(
                            items = listOf(
                                SegmentItem(str.themeDark),
                                SegmentItem(str.themeLight),
                                SegmentItem(str.themeSystem)
                            ),
                            selectedIndex = selectedThemeIdx,
                            onSelect = { idx ->
                                val mode = themeIds.getOrNull(idx) ?: return@SlidingSegmentedControl
                                themeMode = mode
                                prefs.themeMode = mode
                                actions.onThemeChanged()
                            }
                        )
                    }
                }
                GroupedDivider()
                ToggleRow(
                    title = str.swDynamicColorTitle,
                    subtitle = str.swDynamicColorSub,
                    checked = dynamicColor,
                    onCheckedChange = {
                        dynamicColor = it
                        prefs.dynamicColorEnabled = it
                        actions.onThemeChanged()
                    }
                )
            }

            // 4. Overlay & Presence
            SettingsSection(title = fd.presenceTitle) {
                ToggleRow(
                    title = str.swFloatingHudTitle,
                    subtitle = str.swFloatingHudSub,
                    checked = floatingHud,
                    onCheckedChange = { floatingHud = it; prefs.floatingHudEnabled = it }
                )
                GroupedDivider()
                ToggleRow(
                    title = str.swEdgeGlowTitle,
                    subtitle = str.swEdgeGlowSub,
                    checked = edgeGlow,
                    onCheckedChange = { edgeGlow = it; prefs.edgeGlowEnabled = it }
                )
                GroupedDivider()
                ToggleRow(
                    title = str.swAimReticleTitle,
                    subtitle = str.swAimReticleSub,
                    checked = aimReticle,
                    onCheckedChange = { aimReticle = it; prefs.aimReticleEnabled = it }
                )
                GroupedDivider()
                ToggleRow(
                    title = str.swVolComboTitle,
                    subtitle = str.swVolComboSub,
                    checked = volCombo,
                    onCheckedChange = { volCombo = it; prefs.volumeComboTriggerEnabled = it }
                )
            }

            // 5. Voice, Vision & Privacy
            SettingsSection(title = str.grpVoicePrivacy) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    val voices = listOf("Kore", "Fola", "Aoede", "Puck", "Charon", "Fenrir", "Zephyr")
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = str.voicePresetLabel.trimEnd(':', '：', ' '),
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            voices.forEach { v ->
                                TonalSelectionPill(
                                    label = v,
                                    selected = voice == v,
                                    onClick = {
                                        haptics.segmentTick()
                                        voice = v
                                        prefs.voiceName = v
                                    }
                                )
                            }
                        }
                    }

                    val langs = listOf(
                        "en-US" to "English",
                        "ar-MA" to "العربية/دارجة",
                        "ar-XA" to "العربية",
                        "fr-FR" to "Français",
                        "auto" to fd.langAuto
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = str.spokenLangLabel.trimEnd(':', '：', ' '),
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            langs.forEach { (code, title) ->
                                TonalSelectionPill(
                                    label = title,
                                    selected = language == code,
                                    onClick = {
                                        haptics.segmentTick()
                                        language = code
                                        prefs.languageCode = code
                                    }
                                )
                            }
                        }
                    }
                }

                GroupedDivider()
                ToggleRow(str.swPrivacyBlurTitle, str.swPrivacyBlurSub, privacyBlur, onCheckedChange = {
                    privacyBlur = it; prefs.privacyBlurEnabled = it
                })
                GroupedDivider()
                ToggleRow(str.swLiveStreamTitle, str.swLiveStreamSub, liveStream, onCheckedChange = {
                    liveStream = it; prefs.liveScreenStream = it
                })
                GroupedDivider()
                ToggleRow(str.swSomTitle, str.swSomSub, somOverlay, onCheckedChange = {
                    somOverlay = it; prefs.setOfMarksOverlay = it
                })
                GroupedDivider()
                ToggleRow(str.swTurnTakingTitle, str.swTurnTakingSub, turnTaking, onCheckedChange = {
                    turnTaking = it; prefs.turnTakingMode = it
                })
                GroupedDivider()
                ToggleRow(str.swPreferShizukuTitle, str.swPreferShizukuSub, preferShizuku, onCheckedChange = {
                    preferShizuku = it; prefs.preferShizuku = it
                })
                GroupedDivider()
                ToggleRow(str.swProactiveVideoTitle, str.swProactiveVideoSub, proactiveVideo, onCheckedChange = {
                    proactiveVideo = it; prefs.proactiveVideo = it
                })
                GroupedDivider()
                ToggleRow(str.swGoogleSearchTitle, str.swGoogleSearchSub, googleSearch, onCheckedChange = {
                    googleSearch = it; prefs.googleSearchEnabled = it
                })
                GroupedDivider()
                val effLang = AppStrings.resolveEffectiveCode(str.langCode)
                ToggleRow(
                    title = when (effLang) {
                        "ar" -> "كلمة الإيقاف الصوتية الفورية"
                        "fr" -> "Mot d'arrêt vocal instantané"
                        else -> "Spoken Stop-Word Kill Switch"
                    },
                    subtitle = when (effLang) {
                        "ar" -> "قول «توقف» أو «حبس» أو \"Stop\" يُسكت الوكيل ويوقف التنفيذ فوراً"
                        "fr" -> "Dire « Stop » ou « Arrête » coupe immédiatement la voix et l'action"
                        else -> "Saying \"Stop\", \"Cancel\", or \"توقف\" immediately halts active speech/actions"
                    },
                    checked = spokenStopWord,
                    onCheckedChange = { spokenStopWord = it; prefs.spokenStopWordEnabled = it }
                )
                GroupedDivider()
                ToggleRow(
                    title = when (effLang) {
                        "ar" -> "الأوامر المحلية الفورية (0ms)"
                        "fr" -> "Commandes locales instantanées (0ms)"
                        else -> "0ms Local Instant Commands"
                    },
                    subtitle = when (effLang) {
                        "ar" -> "ينفّذ الأوامر البسيطة (رجوع، الواي فاي، المصباح، البطارية) محلياً دون انتظار السحابة"
                        "fr" -> "Exécute les actions simples (retour, Wi-Fi, lampe, batterie) localement"
                        else -> "Executes simple commands (back, home, Wi-Fi, flashlight, battery) locally at 0ms"
                    },
                    checked = instantCommands,
                    onCheckedChange = { instantCommands = it; prefs.instantCommandsEnabled = it }
                )
                GroupedDivider()
                ToggleRow(
                    title = when (effLang) {
                        "ar" -> "تضمين الذاكرة الشخصية في السياق"
                        "fr" -> "Inclure les notes mémoire dans le contexte IA"
                        else -> "Include Memory Notes in AI Context"
                    },
                    subtitle = when (effLang) {
                        "ar" -> "أوقفه إذا أردت إبقاء ملاحظاتك المحلية غير مرسلة لمزوّد الذكاء الاصطناعي"
                        "fr" -> "Désactivez pour garder vos notes strictement locales"
                        else -> "Turn off to keep encrypted personal notes strictly offline"
                    },
                    checked = sendMemoryToCloud,
                    onCheckedChange = { sendMemoryToCloud = it; prefs.sendMemoryNotesToCloud = it }
                )
                GroupedDivider()
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = str.customPromptLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    TonalInputField(
                        value = customPrompt,
                        onValueChange = {
                            customPrompt = it
                            prefs.customInstructions = it
                        },
                        placeholder = str.customPromptLabel,
                        singleLine = false
                    )
                }
            }

            // 6. Multi-Provider Encrypted API Keys Vault (StrongBox / TEE Keystore — write-only field)
            val effLangVault = AppStrings.resolveEffectiveCode(str.langCode)
            SettingsSection(
                title = when (effLangVault) {
                    "ar" -> "مفاتيح مزوّدي الذكاء الاصطناعي (مشفّرة محلياً)"
                    "fr" -> "Clés API Multi-Fournisseurs (Chiffrées)"
                    else -> "Multi-Provider AI Keys (Hardware-Encrypted)"
                }
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val providers = AiProvider.entries
                    val selectedProvIdx = providers.indexOf(keyProviderTab).coerceAtLeast(0)
                    SlidingSegmentedControl(
                        items = providers.map { p ->
                            val short = when (p) {
                                AiProvider.GEMINI -> "Gemini"
                                AiProvider.OPENAI -> "OpenAI"
                                AiProvider.ANTHROPIC -> "Claude"
                                AiProvider.OPENROUTER -> "Router"
                                AiProvider.LOCAL_COMPAT -> "Local"
                            }
                            SegmentItem(label = short)
                        },
                        selectedIndex = selectedProvIdx,
                        onSelect = { idx ->
                            val chosen = providers.getOrNull(idx) ?: return@SlidingSegmentedControl
                            keyProviderTab = chosen
                            apiKeyInput = ""
                            hasProviderKeySaved = prefs.apiKeyFor(chosen).isNotBlank()
                        },
                        compactWhenCrowded = true
                    )

                    val keyPlaceholder = if (hasProviderKeySaved) {
                        "${keyProviderTab.displayName} •••••••• (Saved)"
                    } else if (keyProviderTab == AiProvider.LOCAL_COMPAT) {
                        "API Key (optional for local Ollama / LM Studio)"
                    } else {
                        "${keyProviderTab.displayName} API Key"
                    }

                    TonalInputField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        placeholder = keyPlaceholder,
                        visualTransformation = PasswordVisualTransformation()
                    )

                    if (keyProviderTab == AiProvider.OPENAI) {
                        val oaVoices = listOf("marin", "cedar", "alloy", "ash", "coral", "sage", "verse")
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            oaVoices.forEach { v ->
                                TonalSelectionPill(
                                    label = v,
                                    selected = openaiVoice == v,
                                    onClick = {
                                        haptics.segmentTick()
                                        openaiVoice = v
                                        prefs.openaiVoiceName = v
                                    }
                                )
                            }
                        }
                    } else if (keyProviderTab == AiProvider.OPENROUTER) {
                        TonalInputField(
                            value = openRouterModelInput,
                            onValueChange = {
                                openRouterModelInput = it
                                prefs.openRouterModelId = it
                            },
                            placeholder = SecurePrefs.DEFAULT_OPENROUTER_MODEL
                        )
                    } else if (keyProviderTab == AiProvider.LOCAL_COMPAT) {
                        val (urlOk, urlMsg) = SecureHttpClient.validateEndpointUrl(localBaseUrlInput)
                        TonalInputField(
                            value = localBaseUrlInput,
                            onValueChange = {
                                localBaseUrlInput = it
                                prefs.customBaseUrl = it
                                actions.onSettingsChanged()
                            },
                            placeholder = SecurePrefs.DEFAULT_LOCAL_BASE_URL
                        )
                        if (!urlOk) {
                            Text(text = urlMsg, style = MaterialTheme.typography.bodySmall, color = scheme.error)
                        }
                        TonalInputField(
                            value = localModelInput,
                            onValueChange = {
                                localModelInput = it
                                prefs.customModelId = it
                            },
                            placeholder = SecurePrefs.DEFAULT_LOCAL_MODEL
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val saveKeyInteraction = remember { MutableInteractionSource() }
                        Button(
                            onClick = {
                                val trimmed = apiKeyInput.trim()
                                if (trimmed.isNotEmpty()) {
                                    haptics.confirm()
                                    prefs.setApiKeyFor(keyProviderTab, trimmed)
                                    apiKeyInput = ""
                                    hasProviderKeySaved = true
                                    actions.onSettingsChanged()
                                    onFeedback("${keyProviderTab.displayName}: ${str.apiKeySavedMsg}")
                                }
                            },
                            interactionSource = saveKeyInteraction,
                            modifier = Modifier
                                .sizeIn(minHeight = 48.dp)
                                .cockpitPressScale(saveKeyInteraction)
                        ) {
                            Text(str.apiKeySaveBtn, style = MaterialTheme.typography.labelLarge)
                        }
                        if (hasProviderKeySaved) {
                            TextButton(
                                onClick = {
                                    haptics.reject()
                                    prefs.setApiKeyFor(keyProviderTab, "")
                                    apiKeyInput = ""
                                    hasProviderKeySaved = false
                                    actions.onSettingsChanged()
                                    onFeedback("${keyProviderTab.displayName} key cleared")
                                },
                                modifier = Modifier.sizeIn(minHeight = 48.dp)
                            ) {
                                Text(str.pinClearBtn, color = scheme.error, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }

            // 7. Universal Lock Screen Unlock (Swipe / PIN / Password / 3x3 Pattern — Biometric-gated)
            SettingsSection(title = str.grpPin) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = str.pinHint,
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant
                    )
                    val lockOptions = listOf(LockType.SWIPE, LockType.PIN, LockType.PASSWORD, LockType.PATTERN)
                    val selectedLockIdx = lockOptions.indexOf(lockType).coerceAtLeast(0)
                    SlidingSegmentedControl(
                        items = listOf(
                            SegmentItem(if (effLangVault == "ar") "سحب" else if (effLangVault == "fr") "Glisser" else "Swipe"),
                            SegmentItem("PIN"),
                            SegmentItem(if (effLangVault == "ar") "كلمة سر" else if (effLangVault == "fr") "Mot de passe" else "Password"),
                            SegmentItem(if (effLangVault == "ar") "نمط 3×3" else if (effLangVault == "fr") "Schéma" else "Pattern")
                        ),
                        selectedIndex = selectedLockIdx,
                        onSelect = { idx ->
                            val chosen = lockOptions.getOrNull(idx) ?: return@SlidingSegmentedControl
                            lockType = chosen
                            prefs.lockType = chosen
                            credentialInput = ""
                            patternDots = emptyList()
                        },
                        compactWhenCrowded = true
                    )

                    when (lockType) {
                        LockType.PIN -> {
                            TonalInputField(
                                value = credentialInput,
                                onValueChange = { credentialInput = it.filter { ch -> ch.isDigit() } },
                                placeholder = if (hasCredSaved) str.pinLabelSaved else str.pinLabelOptional,
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
                            )
                        }
                        LockType.PASSWORD -> {
                            TonalInputField(
                                value = credentialInput,
                                onValueChange = { credentialInput = it },
                                placeholder = if (hasCredSaved) str.pinLabelSaved else "Lock Screen Password",
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                            )
                        }
                        LockType.PATTERN -> {
                            PatternLockPad(
                                dots = patternDots,
                                onDotsChanged = { patternDots = it },
                                clearLabel = str.pinClearBtn,
                                hintLabel = if (hasCredSaved) str.pinLabelSaved else "Draw 3×3 pattern (min 4 dots)"
                            )
                        }
                        else -> Unit
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (lockType != LockType.SWIPE && lockType != LockType.NONE) {
                            val savePinInteraction = remember { MutableInteractionSource() }
                            Button(
                                onClick = {
                                    val valueToStore = when (lockType) {
                                        LockType.PATTERN -> if (patternDots.size >= 4) patternDots.joinToString("-") else ""
                                        else -> credentialInput.trim()
                                    }
                                    if (valueToStore.isNotBlank()) {
                                        actions.onAuthenticateSensitiveAction(
                                            reason = str.grpPin,
                                            onApproved = {
                                                haptics.confirm()
                                                prefs.lockType = lockType
                                                prefs.unlockCredential = valueToStore
                                                credentialInput = ""
                                                patternDots = emptyList()
                                                hasCredSaved = true
                                                onFeedback(str.pinSavedMsg)
                                            },
                                            onDenied = onFeedback
                                        )
                                    }
                                },
                                interactionSource = savePinInteraction,
                                modifier = Modifier
                                    .sizeIn(minHeight = 48.dp)
                                    .cockpitPressScale(savePinInteraction)
                            ) {
                                Text(str.pinSaveBtn, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        val testPinInteraction = remember { MutableInteractionSource() }
                        FilledTonalButton(
                            onClick = {
                                haptics.tap()
                                actions.onTestUnlockNow(onFeedback)
                            },
                            interactionSource = testPinInteraction,
                            modifier = Modifier
                                .sizeIn(minHeight = 48.dp)
                                .cockpitPressScale(testPinInteraction)
                        ) {
                            Text(str.pinTestBtn, style = MaterialTheme.typography.labelLarge)
                        }
                        if (hasCredSaved) {
                            TextButton(
                                onClick = {
                                    actions.onAuthenticateSensitiveAction(
                                        reason = str.pinClearBtn,
                                        onApproved = {
                                            haptics.reject()
                                            prefs.unlockCredential = ""
                                            credentialInput = ""
                                            patternDots = emptyList()
                                            hasCredSaved = false
                                            onFeedback(str.pinClearedMsg)
                                        },
                                        onDenied = onFeedback
                                    )
                                },
                                modifier = Modifier.sizeIn(minHeight = 48.dp)
                            ) {
                                Text(str.pinClearBtn, color = scheme.error, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }

            // 8. Encrypted Persistent Memory
            SettingsSection(title = str.grpMemory) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = str.memoryHint,
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        TonalInputField(
                            value = memKey,
                            onValueChange = { memKey = it },
                            placeholder = str.memoryKeyLabel,
                            modifier = Modifier.weight(1f)
                        )
                        TonalInputField(
                            value = memValue,
                            onValueChange = { memValue = it },
                            placeholder = str.memoryValLabel,
                            modifier = Modifier.weight(1.2f)
                        )
                    }
                    val saveMemInteraction = remember { MutableInteractionSource() }
                    FilledTonalButton(
                        onClick = {
                            if (memKey.isNotBlank() && memValue.isNotBlank()) {
                                haptics.confirm()
                                actions.onSaveMemoryNote(memKey.trim(), memValue.trim())
                                memKey = ""
                                memValue = ""
                                onFeedback(str.memorySavedMsg)
                            }
                        },
                        interactionSource = saveMemInteraction,
                        modifier = Modifier
                            .sizeIn(minHeight = 48.dp)
                            .cockpitPressScale(saveMemInteraction)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(str.memorySaveBtn, style = MaterialTheme.typography.labelLarge)
                    }
                }

                if (uiState.memoryNotes.isNotEmpty()) {
                    uiState.memoryNotes.entries.forEach { (k, v) ->
                        GroupedDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = k,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = scheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = v,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = scheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = {
                                    haptics.reject()
                                    actions.onDeleteMemoryNote(k)
                                    onFeedback(String.format(str.memoryDeletedFmt, k))
                                },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = str.deleteDesc,
                                    tint = scheme.error,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun TonalSelectionPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val semantic = LocalCockpitColors.current
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (selected) scheme.primaryContainer
                else semantic.surface2.orFallback(scheme.surfaceContainer)
            )
            .cockpitPressScale(interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

@Composable
private fun TonalInputField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default
) {
    val semantic = LocalCockpitColors.current
    val scheme = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (singleLine) 48.dp else 88.dp)
            .clip(shape)
            .background(semantic.surface2.orFallback(scheme.surfaceContainer))
            .then(if (focused) Modifier.border(1.dp, scheme.primary, shape) else Modifier)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                maxLines = if (singleLine) 1 else 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            maxLines = if (singleLine) 1 else 4,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
            cursorBrush = SolidColor(scheme.primary),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused }
        )
    }
}
