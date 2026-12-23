package com.skypilot.agent.i18n

/** Plain titles and explanations for the settings an ordinary user meets. Pairs are title to explanation. */
data class SettingsCopy(
    val bar: Pair<String, String>,
    val glow: Pair<String, String>,
    val aim: Pair<String, String>,
    val volume: Pair<String, String>,
    val pointerSpeed: String,
    val barSizes: List<String>,
    val film: Pair<String, String>,
    val speeds: List<String>,
    val hideSecrets: Pair<String, String>,
    val watch: Pair<String, String>,
    val turns: Pair<String, String>,
    val stopWord: Pair<String, String>,
    val memory: Pair<String, String>,
    val touch: Pair<String, String>,
    val mic: Pair<String, String>,
    val notifications: Pair<String, String>,
    val overlay: Pair<String, String>,
    val battery: Pair<String, String>,
    val shizuku: Pair<String, String>,
    val changeModel: String,
    val yourKeys: String,
    val local: String,
    val on: String,
    val turnOn: String,
    val savedKey: String
) {
    companion object {
        fun forCode(code: String): SettingsCopy = when (AppStrings.resolveEffectiveCode(code)) {
            "ar" -> ARABIC
            "fr" -> FRENCH
            else -> ENGLISH
        }

        private val ENGLISH = SettingsCopy(
            bar = "Floating bar" to "Shows the current step and a Stop button over other apps.",
            glow = "Coloured edge" to "A line around the screen while SkyPilot is in control.",
            aim = "Show the pointer" to "SkyPilot’s pointer flies to each button and presses it in front of you.",
            barSizes = listOf("Hidden", "Small", "Full"),
            film = "Film every task" to "Keeps a video of each task on this phone only. Banking and password apps are never filmed.",
            pointerSpeed = "Pointer speed", speeds = listOf("Calm", "Normal", "Fast"),
            volume = "Volume keys shortcut" to "Press both volume keys together to start or stop.",
            hideSecrets = "Hide passwords and codes" to "Covers these fields before a picture is sent.",
            watch = "Watch the screen during a session" to "Sends a new picture when the screen changes. Off, it looks only when it needs to.",
            turns = "Mute the microphone while it talks" to "Prevents it from hearing itself on the speaker.",
            stopWord = "Stop when I say “Stop”" to "Also “Cancel”, “توقف” and “Arrête”.",
            memory = "Use my notes" to "Sends the notes below with each request so it knows your preferences.",
            touch = "Use the screen" to "See, tap and type in your apps",
            mic = "Microphone, contacts, calendar" to "Hear you, find people, add events",
            notifications = "Notifications" to "Read them and reply when you ask",
            overlay = "Show over other apps" to "The floating bar and confirmation card",
            battery = "Run without battery limits" to "Needed for scheduled tasks",
            shizuku = "Shizuku" to "Optional. Gives system-level control without root.",
            changeModel = "Change model", yourKeys = "Your keys", local = "Local", on = "On", turnOn = "Turn on",
            savedKey = "Saved. Paste a new key to replace it."
        )

        private val ARABIC = SettingsCopy(
            bar = "الشريط العائم" to "يعرض الخطوة الحالية وزر الإيقاف فوق التطبيقات الأخرى.",
            glow = "إطار ملوّن" to "خط حول الشاشة ما دام SkyPilot يتحكم فيها.",
            aim = "أظهر المؤشر" to "يطير مؤشر SkyPilot إلى كل زر ويضغطه أمامك.",
            barSizes = listOf("مخفي", "صغير", "كامل"),
            film = "سجّل كل مهمة بالفيديو" to "يحفظ فيديو لكل مهمة على هذا الهاتف فقط. لا يصوّر تطبيقات البنوك وكلمات السر.",
            pointerSpeed = "سرعة المؤشر", speeds = listOf("هادئ", "عادي", "سريع"),
            volume = "اختصار زرّي الصوت" to "اضغطهما معاً للبدء أو الإيقاف.",
            hideSecrets = "أخفِ كلمات السر والرموز" to "يغطي هذه الحقول قبل إرسال أي صورة.",
            watch = "تابع الشاشة أثناء الجلسة" to "يرسل صورة جديدة عند تغيّر الشاشة. عند إيقافه ينظر فقط عند الحاجة.",
            turns = "أغلق الميكروفون أثناء كلامه" to "حتى لا يسمع نفسه من السماعة.",
            stopWord = "توقّف عندما أقول «توقف»" to "وأيضاً «حبس» و«Stop» و«Cancel».",
            memory = "استعمل ملاحظاتي" to "يرسل الملاحظات أدناه مع كل طلب ليعرف ما تفضّله.",
            touch = "استعمال الشاشة" to "يرى ويضغط ويكتب في تطبيقاتك",
            mic = "الميكروفون وجهات الاتصال والتقويم" to "يسمعك ويجد الأشخاص ويضيف المواعيد",
            notifications = "الإشعارات" to "يقرؤها ويرد عليها عندما تطلب",
            overlay = "الظهور فوق التطبيقات" to "الشريط العائم وبطاقة الموافقة",
            battery = "العمل دون قيود البطارية" to "ضروري للمهام المجدولة",
            shizuku = "Shizuku" to "اختياري. يمنح تحكماً أعمق في النظام دون روت.",
            changeModel = "غيّر النموذج", yourKeys = "مفاتيحك", local = "محلي", on = "مفعّل", turnOn = "فعّل",
            savedKey = "محفوظ. الصق مفتاحاً جديداً لاستبداله."
        )

        private val FRENCH = SettingsCopy(
            bar = "Barre flottante" to "Affiche l’étape en cours et un bouton Arrêter au-dessus des applis.",
            glow = "Bord coloré" to "Un trait autour de l’écran tant que SkyPilot a la main.",
            aim = "Montrer le pointeur" to "Le pointeur de SkyPilot vole jusqu’à chaque bouton et appuie devant vous.",
            barSizes = listOf("Masquée", "Petite", "Entière"),
            film = "Filmer chaque tâche" to "Garde une vidéo de chaque tâche sur ce téléphone uniquement. Les applis bancaires et de mots de passe ne sont pas filmées.",
            pointerSpeed = "Vitesse du pointeur", speeds = listOf("Calme", "Normale", "Rapide"),
            volume = "Raccourci touches de volume" to "Appuyez sur les deux touches pour démarrer ou arrêter.",
            hideSecrets = "Masquer mots de passe et codes" to "Couvre ces champs avant l’envoi d’une image.",
            watch = "Suivre l’écran pendant une session" to "Envoie une image quand l’écran change. Sinon, il ne regarde qu’au besoin.",
            turns = "Couper le micro quand il parle" to "Évite qu’il s’entende sur le haut-parleur.",
            stopWord = "S’arrêter quand je dis « Stop »" to "Aussi « Arrête », « Cancel » et « توقف ».",
            memory = "Utiliser mes notes" to "Envoie les notes ci-dessous avec chaque demande.",
            touch = "Utiliser l’écran" to "Voir, toucher et écrire dans vos applis",
            mic = "Micro, contacts, agenda" to "Vous entendre, trouver des personnes, ajouter des rendez-vous",
            notifications = "Notifications" to "Les lire et répondre à votre demande",
            overlay = "S’afficher au-dessus des applis" to "La barre flottante et la carte de confirmation",
            battery = "Sans limite de batterie" to "Nécessaire aux tâches programmées",
            shizuku = "Shizuku" to "Facultatif. Contrôle système plus poussé, sans root.",
            changeModel = "Changer de modèle", yourKeys = "Vos clés", local = "Local", on = "Activé", turnOn = "Activer",
            savedKey = "Enregistrée. Collez une nouvelle clé pour la remplacer."
        )
    }
}
