package com.skypilot.agent.i18n

import com.skypilot.agent.config.TrustLevel

/** One ready-made request on the home screen. */
data class Suggestion(val text: String, val kind: Kind) {
    enum class Kind { MESSAGES, MEDIA, SCHEDULE }
}

/**
 * Words of the redesigned screens. Rules: say what happens in plain language, name the action on every button, never
 * name internals (accessibility tree, Shizuku, set-of-marks) outside Advanced.
 */
data class DeckCopy(
    val navHome: String,
    val navActivity: String,
    val navSettings: String,
    val question: String,
    val composerHint: String,
    val composerRunningHint: String,
    val talk: String,
    val suggestions: List<Suggestion>,
    val setupLeft: (Int) -> String,
    val trustChip: Map<TrustLevel, String>,
    val trustShort: Map<TrustLevel, String>,
    val trustExplained: Map<TrustLevel, String>,
    val listening: String,
    val stepOf: (Int, Int) -> String,
    val step: (Int) -> String,
    val seesThis: String,
    val takeOver: String,
    val stop: String,
    val yourTurn: String,
    val yourTurnSub: String,
    val carryOn: String,
    val waitingForYou: String,
    val micOn: String,
    val micOff: String,
    val dontDo: String,
    val doIt: String,
    val send: String,
    val dontSend: String,
    val comingUp: String,
    val saved: String,
    val today: String,
    val yesterday: String,
    val earlier: String,
    val emptyActivity: String,
    val emptyActivitySub: String,
    val notFinished: String,
    val notConfirmed: String,
    val youStopped: (Int) -> String,
    val doAgain: String,
    val shareFilm: String,
    val doDaily: String,
    val scheduled: (String) -> String,
    val technicalLog: String,
    val more: String,
    val askMeBefore: String,
    val phoneAccess: String,
    val phoneAccessAll: String,
    val phoneAccessMissing: (Int) -> String,
    val voiceLanguage: String,
    val aiModel: String,
    val keyMissing: String,
    val onScreen: String,
    val onScreenSub: String,
    val privacy: String,
    val privacySub: String,
    val lookLanguage: String,
    val advanced: String,
    val advancedSub: String,
    val back: String,
    val testKey: String,
    val testingKey: String,
    val keyWorks: String,
    val keyRejected: String,
    val keyNoNetwork: String,
    val keyOther: (Int) -> String,
    val welcomeTitle: String,
    val welcomeBody: String,
    val privacyTitle: String,
    val privacyBody: (String) -> String,
    val agree: String,
    val keyTitle: String,
    val keyBody: String,
    val getKey: String,
    val keyField: String,
    val saveAndTest: String,
    val touchTitle: String,
    val touchBody: String,
    val touchBlocked: String,
    val openAppInfo: String,
    val micTitle: String,
    val micBody: String,
    val batteryTitle: String,
    val batteryBody: String,
    val allow: String,
    val later: String,
    val next: String,
    val readyTitle: String,
    val readyBody: String,
    val start: String
) {
    companion object {
        fun forCode(code: String): DeckCopy = when (AppStrings.resolveEffectiveCode(code)) {
            "ar" -> ARABIC
            "fr" -> FRENCH
            else -> ENGLISH
        }

        private val ENGLISH = DeckCopy(
            navHome = "Home", navActivity = "Activity", navSettings = "Settings",
            question = "What should your phone do?",
            composerHint = "Say it or type it",
            composerRunningHint = "Add an instruction",
            talk = "Talk to SkyPilot",
            suggestions = listOf(
                Suggestion("Read my new notifications", Suggestion.Kind.MESSAGES),
                Suggestion("Play relaxing music on YouTube", Suggestion.Kind.MEDIA),
                Suggestion("Every weekday at 8:00, tell me what I missed", Suggestion.Kind.SCHEDULE)
            ),
            setupLeft = { "Finish setup, $it left" },
            trustChip = mapOf(
                TrustLevel.READ_ONLY to "Only looks", TrustLevel.INTERACTIVE to "Asks before sending",
                TrustLevel.AUTONOMOUS to "Asks when it matters", TrustLevel.FULL_AUTHORITY to "Rarely asks"
            ),
            trustShort = mapOf(
                TrustLevel.READ_ONLY to "Only look", TrustLevel.INTERACTIVE to "Sending",
                TrustLevel.AUTONOMOUS to "Sensitive", TrustLevel.FULL_AUTHORITY to "Rarely"
            ),
            trustExplained = mapOf(
                TrustLevel.READ_ONLY to "It looks and answers, but never touches anything.",
                TrustLevel.INTERACTIVE to "It asks before messages, calls and system changes.",
                TrustLevel.AUTONOMOUS to "It works alone and asks before sensitive actions and in banking apps.",
                TrustLevel.FULL_AUTHORITY to "It can send messages and call without asking. It still asks in banking apps and before deleting."
            ),
            listening = "I’m listening",
            stepOf = { a, b -> "Step $a of $b" }, step = { "Step $it" },
            seesThis = "What SkyPilot sees",
            takeOver = "Take over", stop = "Stop",
            yourTurn = "The phone is yours",
            yourTurnSub = "Do your part, then let SkyPilot carry on from there.",
            carryOn = "Carry on",
            waitingForYou = "Waiting for you",
            micOn = "Microphone on", micOff = "Microphone off",
            dontDo = "Don’t do it", doIt = "Do it", send = "Send", dontSend = "Don’t send",
            comingUp = "Coming up", saved = "Saved", today = "Today", yesterday = "Yesterday", earlier = "Earlier",
            emptyActivity = "Nothing here yet",
            emptyActivitySub = "Everything SkyPilot does appears here with its result.",
            notFinished = "Not finished", notConfirmed = "Result not confirmed",
            youStopped = { "You stopped it after $it steps" },
            shareFilm = "Share the video", doAgain = "Do it again", doDaily = "Do it daily",
            scheduled = { "Scheduled: $it" },
            technicalLog = "Technical log", more = "More",
            askMeBefore = "Ask me before",
            phoneAccess = "Phone access", phoneAccessAll = "Everything is on",
            phoneAccessMissing = { if (it == 1) "1 thing is off" else "$it things are off" },
            voiceLanguage = "Voice", aiModel = "AI model", keyMissing = "Add a key to start",
            onScreen = "On-screen display", onScreenSub = "Floating bar, highlights, volume shortcut",
            privacy = "Privacy and memory", privacySub = "What is hidden, what it remembers",
            lookLanguage = "Look and language",
            advanced = "Advanced", advancedSub = "Unlocking, developer options",
            back = "Back",
            testKey = "Test key", testingKey = "Testing…", keyWorks = "The key works.",
            keyRejected = "This key was refused. Copy it again from the provider’s page.",
            keyNoNetwork = "Could not reach the provider. Check your connection.",
            keyOther = { "The provider answered with error $it. Try again in a minute." },
            welcomeTitle = "Tell your phone what to do",
            welcomeBody = "Say it or type it. SkyPilot opens the apps, taps and types for you, and you can stop it at any moment.",
            privacyTitle = "What leaves your phone",
            privacyBody = { "While it works, SkyPilot sends your voice and pictures of the screen to $it. Banking apps, authenticators and password managers are not captured. Keys and unlock codes stay encrypted on this phone." },
            agree = "I agree",
            keyTitle = "Connect an AI",
            keyBody = "SkyPilot uses your own key. Google gives one for free, and no card is needed.",
            getKey = "Get a free Gemini key",
            keyField = "Paste your key",
            saveAndTest = "Save and test",
            touchTitle = "Let it use the screen",
            touchBody = "Turn on SkyPilot in Android’s accessibility settings. That is how it sees, taps and types.",
            touchBlocked = "Greyed out? Android blocks this for apps installed outside a store. Open the app’s info page, tap the three dots, choose “Allow restricted settings”, then come back.",
            openAppInfo = "Open app info",
            micTitle = "Let it hear you",
            micBody = "The microphone is used only while a session is open. You can also type.",
            batteryTitle = "Keep scheduled tasks alive",
            batteryBody = "Without this, Android may close SkyPilot before a scheduled task starts.",
            allow = "Allow", later = "Not now", next = "Next",
            readyTitle = "Ready",
            readyBody = "Try something small first. You will see each step, and Stop is always one tap away.",
            start = "Start"
        )

        private val ARABIC = DeckCopy(
            navHome = "الرئيسية", navActivity = "النشاط", navSettings = "الإعدادات",
            question = "ماذا يفعل هاتفك الآن؟",
            composerHint = "قل ما تريد أو اكتبه",
            composerRunningHint = "أضف تعليمات",
            talk = "تحدّث إلى SkyPilot",
            suggestions = listOf(
                Suggestion("اقرأ إشعاراتي الجديدة", Suggestion.Kind.MESSAGES),
                Suggestion("شغّل موسيقى هادئة على يوتيوب", Suggestion.Kind.MEDIA),
                Suggestion("كل يوم عمل على الساعة 8:00 أخبرني بما فاتني", Suggestion.Kind.SCHEDULE)
            ),
            setupLeft = { "أكمل الإعداد، بقي $it" },
            trustChip = mapOf(
                TrustLevel.READ_ONLY to "ينظر فقط", TrustLevel.INTERACTIVE to "يسألك قبل الإرسال",
                TrustLevel.AUTONOMOUS to "يسألك عند الحاجة", TrustLevel.FULL_AUTHORITY to "نادراً ما يسألك"
            ),
            trustShort = mapOf(
                TrustLevel.READ_ONLY to "ينظر فقط", TrustLevel.INTERACTIVE to "الإرسال",
                TrustLevel.AUTONOMOUS to "الحسّاس", TrustLevel.FULL_AUTHORITY to "نادراً"
            ),
            trustExplained = mapOf(
                TrustLevel.READ_ONLY to "ينظر ويجيب، ولا يلمس شيئاً.",
                TrustLevel.INTERACTIVE to "يسألك قبل الرسائل والمكالمات وتغيير إعدادات النظام.",
                TrustLevel.AUTONOMOUS to "يعمل وحده، ويسألك قبل الإجراءات الحسّاسة وفي تطبيقات البنوك.",
                TrustLevel.FULL_AUTHORITY to "قد يرسل رسالة أو يتصل دون أن يسألك. يسألك فقط في تطبيقات البنوك وقبل الحذف."
            ),
            listening = "أسمعك",
            stepOf = { a, b -> "الخطوة $a من $b" }, step = { "الخطوة $it" },
            seesThis = "ما يراه SkyPilot",
            takeOver = "تولَّ التحكم", stop = "أوقف",
            yourTurn = "الهاتف بين يديك",
            yourTurnSub = "أنجز ما تريد، ثم دع SkyPilot يكمل من حيث وصلت.",
            carryOn = "أكمل",
            waitingForYou = "ينتظرك",
            micOn = "الميكروفون يعمل", micOff = "الميكروفون مغلق",
            dontDo = "لا تفعل", doIt = "نفّذ", send = "أرسل", dontSend = "لا ترسل",
            comingUp = "القادم", saved = "المحفوظ", today = "اليوم", yesterday = "أمس", earlier = "سابقاً",
            emptyActivity = "لا شيء هنا بعد",
            emptyActivitySub = "كل ما يفعله SkyPilot يظهر هنا مع نتيجته.",
            notFinished = "لم تكتمل", notConfirmed = "النتيجة غير مؤكدة",
            youStopped = { "أوقفتها بعد $it خطوات" },
            shareFilm = "شارك الفيديو", doAgain = "كرّرها", doDaily = "كل يوم",
            scheduled = { "جُدولت: $it" },
            technicalLog = "السجل التقني", more = "المزيد",
            askMeBefore = "اسألني قبل",
            phoneAccess = "أذونات الهاتف", phoneAccessAll = "كل شيء مفعّل",
            phoneAccessMissing = { if (it == 1) "إذن واحد غير مفعّل" else "أذونات غير مفعّلة: $it" },
            voiceLanguage = "الصوت", aiModel = "نموذج الذكاء الاصطناعي", keyMissing = "أضف مفتاحاً للبدء",
            onScreen = "ما يظهر على الشاشة", onScreenSub = "الشريط العائم والتمييز وزر الصوت",
            privacy = "الخصوصية والذاكرة", privacySub = "ما يُخفى وما يتذكّره",
            lookLanguage = "المظهر واللغة",
            advanced = "خيارات متقدمة", advancedSub = "فتح القفل وخيارات المطوّرين",
            back = "رجوع",
            testKey = "اختبر المفتاح", testingKey = "جارٍ الاختبار…", keyWorks = "المفتاح يعمل.",
            keyRejected = "رُفض هذا المفتاح. انسخه من جديد من صفحة المزوّد.",
            keyNoNetwork = "تعذّر الوصول إلى المزوّد. تحقق من الاتصال.",
            keyOther = { "أجاب المزوّد بالخطأ $it. حاول بعد دقيقة." },
            welcomeTitle = "قل لهاتفك ماذا يفعل",
            welcomeBody = "تكلّم أو اكتب. يفتح SkyPilot التطبيقات ويضغط ويكتب بدلاً منك، وتوقفه في أي لحظة.",
            privacyTitle = "ما الذي يغادر هاتفك",
            privacyBody = { "أثناء العمل يرسل SkyPilot صوتك وصور الشاشة إلى $it. لا يصوّر تطبيقات البنوك ورموز التحقق وكلمات السر. وتبقى المفاتيح ورموز فتح القفل مشفّرة على هذا الهاتف." },
            agree = "أوافق",
            keyTitle = "اربط الذكاء الاصطناعي",
            keyBody = "يستعمل SkyPilot مفتاحك الخاص. تعطيك Google مفتاحاً مجانياً دون بطاقة بنكية.",
            getKey = "احصل على مفتاح Gemini مجاني",
            keyField = "الصق المفتاح",
            saveAndTest = "احفظ واختبر",
            touchTitle = "اسمح له باستعمال الشاشة",
            touchBody = "فعّل SkyPilot في إعدادات إمكانية الوصول. هكذا يرى ويضغط ويكتب.",
            touchBlocked = "الخيار باهت؟ يمنعه أندرويد للتطبيقات المثبّتة من خارج المتجر. افتح صفحة معلومات التطبيق، واضغط النقاط الثلاث، واختر «السماح بالإعدادات المقيّدة»، ثم عُد.",
            openAppInfo = "افتح معلومات التطبيق",
            micTitle = "اسمح له بسماعك",
            micBody = "يعمل الميكروفون فقط أثناء جلسة مفتوحة. ويمكنك الكتابة أيضاً.",
            batteryTitle = "حافظ على المهام المجدولة",
            batteryBody = "بدون هذا قد يغلق أندرويد SkyPilot قبل موعد المهمة.",
            allow = "اسمح", later = "ليس الآن", next = "التالي",
            readyTitle = "جاهز",
            readyBody = "ابدأ بشيء بسيط. سترى كل خطوة، وزر الإيقاف أمامك دائماً.",
            start = "ابدأ"
        )

        private val FRENCH = DeckCopy(
            navHome = "Accueil", navActivity = "Activité", navSettings = "Réglages",
            question = "Que doit faire votre téléphone ?",
            composerHint = "Dites-le ou écrivez-le",
            composerRunningHint = "Ajouter une consigne",
            talk = "Parler à SkyPilot",
            suggestions = listOf(
                Suggestion("Lis mes nouvelles notifications", Suggestion.Kind.MESSAGES),
                Suggestion("Mets une musique calme sur YouTube", Suggestion.Kind.MEDIA),
                Suggestion("Chaque jour ouvré à 8:00, dis-moi ce que j’ai manqué", Suggestion.Kind.SCHEDULE)
            ),
            setupLeft = { "Terminer la configuration, reste $it" },
            trustChip = mapOf(
                TrustLevel.READ_ONLY to "Regarde seulement", TrustLevel.INTERACTIVE to "Demande avant d’envoyer",
                TrustLevel.AUTONOMOUS to "Demande si besoin", TrustLevel.FULL_AUTHORITY to "Demande rarement"
            ),
            trustShort = mapOf(
                TrustLevel.READ_ONLY to "Regarder", TrustLevel.INTERACTIVE to "Envois",
                TrustLevel.AUTONOMOUS to "Sensible", TrustLevel.FULL_AUTHORITY to "Rarement"
            ),
            trustExplained = mapOf(
                TrustLevel.READ_ONLY to "Il regarde et répond, sans toucher à rien.",
                TrustLevel.INTERACTIVE to "Il demande avant les messages, les appels et les réglages système.",
                TrustLevel.AUTONOMOUS to "Il travaille seul et demande avant les actions sensibles et dans les applis bancaires.",
                TrustLevel.FULL_AUTHORITY to "Il peut envoyer un message ou appeler sans demander. Il demande encore dans les applis bancaires et avant de supprimer."
            ),
            listening = "Je vous écoute",
            stepOf = { a, b -> "Étape $a sur $b" }, step = { "Étape $it" },
            seesThis = "Ce que voit SkyPilot",
            takeOver = "Prendre la main", stop = "Arrêter",
            yourTurn = "À vous la main",
            yourTurnSub = "Faites votre part, puis laissez SkyPilot continuer.",
            carryOn = "Continuer",
            waitingForYou = "Il vous attend",
            micOn = "Micro activé", micOff = "Micro coupé",
            dontDo = "Ne pas le faire", doIt = "Le faire", send = "Envoyer", dontSend = "Ne pas envoyer",
            comingUp = "À venir", saved = "Enregistré", today = "Aujourd’hui", yesterday = "Hier", earlier = "Plus tôt",
            emptyActivity = "Rien pour l’instant",
            emptyActivitySub = "Tout ce que fait SkyPilot apparaît ici avec son résultat.",
            notFinished = "Non terminé", notConfirmed = "Résultat non confirmé",
            youStopped = { "Arrêté par vous après $it étapes" },
            shareFilm = "Partager la vidéo", doAgain = "Recommencer", doDaily = "Chaque jour",
            scheduled = { "Programmé : $it" },
            technicalLog = "Journal technique", more = "Plus",
            askMeBefore = "Me demander avant",
            phoneAccess = "Accès au téléphone", phoneAccessAll = "Tout est activé",
            phoneAccessMissing = { if (it == 1) "1 accès désactivé" else "$it accès désactivés" },
            voiceLanguage = "Voix", aiModel = "Modèle d’IA", keyMissing = "Ajoutez une clé pour commencer",
            onScreen = "Affichage à l’écran", onScreenSub = "Barre flottante, repères, raccourci volume",
            privacy = "Vie privée et mémoire", privacySub = "Ce qui est masqué, ce qu’il retient",
            lookLanguage = "Apparence et langue",
            advanced = "Avancé", advancedSub = "Déverrouillage, options développeur",
            back = "Retour",
            testKey = "Tester la clé", testingKey = "Test en cours…", keyWorks = "La clé fonctionne.",
            keyRejected = "Clé refusée. Copiez-la de nouveau depuis la page du fournisseur.",
            keyNoNetwork = "Fournisseur injoignable. Vérifiez votre connexion.",
            keyOther = { "Le fournisseur a répondu avec l’erreur $it. Réessayez dans une minute." },
            welcomeTitle = "Dites à votre téléphone quoi faire",
            welcomeBody = "Parlez ou écrivez. SkyPilot ouvre les applis, touche et tape à votre place, et vous pouvez l’arrêter à tout moment.",
            privacyTitle = "Ce qui quitte votre téléphone",
            privacyBody = { "Pendant une tâche, SkyPilot envoie votre voix et des images de l’écran à $it. Les applis bancaires, d’authentification et de mots de passe ne sont pas capturées. Clés et codes restent chiffrés sur ce téléphone." },
            agree = "J’accepte",
            keyTitle = "Connecter une IA",
            keyBody = "SkyPilot utilise votre propre clé. Google en offre une gratuitement, sans carte bancaire.",
            getKey = "Obtenir une clé Gemini gratuite",
            keyField = "Collez votre clé",
            saveAndTest = "Enregistrer et tester",
            touchTitle = "Le laisser utiliser l’écran",
            touchBody = "Activez SkyPilot dans les réglages d’accessibilité. C’est ainsi qu’il voit, touche et écrit.",
            touchBlocked = "Option grisée ? Android la bloque pour les applis installées hors magasin. Ouvrez la page d’infos de l’appli, touchez les trois points, choisissez « Autoriser les paramètres restreints », puis revenez.",
            openAppInfo = "Ouvrir les infos de l’appli",
            micTitle = "Le laisser vous entendre",
            micBody = "Le micro ne sert que pendant une session ouverte. Vous pouvez aussi écrire.",
            batteryTitle = "Garder les tâches programmées",
            batteryBody = "Sans cela, Android peut fermer SkyPilot avant l’heure prévue.",
            allow = "Autoriser", later = "Plus tard", next = "Suivant",
            readyTitle = "C’est prêt",
            readyBody = "Commencez par une petite tâche. Vous verrez chaque étape, et Arrêter reste à portée de main.",
            start = "Commencer"
        )
    }
}

fun DeckCopy.describe(result: com.skypilot.agent.config.KeyTester.Result): String = when (result) {
    com.skypilot.agent.config.KeyTester.Result.Works -> keyWorks
    com.skypilot.agent.config.KeyTester.Result.Rejected -> keyRejected
    com.skypilot.agent.config.KeyTester.Result.NoNetwork -> keyNoNetwork
    is com.skypilot.agent.config.KeyTester.Result.Other -> keyOther(result.httpCode)
}

/** Button words of the confirmation card, named after the action: yes to no. */
fun DeckCopy.verbs(toolName: String): Pair<String, String> = when (toolName) {
    "whatsapp_send", "send_sms", "reply_notification" -> send to dontSend
    else -> doIt to dontDo
}
