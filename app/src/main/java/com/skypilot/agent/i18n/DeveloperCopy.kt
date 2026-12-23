package com.skypilot.agent.i18n

/** Texts for the skills page and for using the phone from a computer. */
data class DeveloperCopy(
    val skills: String, val skillsSub: String, val skillsInfo: String, val addSkill: String, val delete: String, val badSkill: String,
    val computer: String, val computerSub: String, val computerToggle: Pair<String, String>, val step1: String, val step2: String,
    val copy: String, val copied: String, val renew: String, val limits: String, val running: String, val turnOff: String,
    val mission: String, val source: String
) {
    companion object {
        fun forCode(code: String): DeveloperCopy = when (AppStrings.resolveEffectiveCode(code)) {
            "ar" -> ARABIC
            "fr" -> FRENCH
            else -> ENGLISH
        }

        private val ENGLISH = DeveloperCopy(
            skills = "Skills", skillsSub = "What SkyPilot knows about your apps",
            skillsInfo = "A skill is a short text that explains how an app works. SkyPilot reads it when it uses that app. Read a new one before you switch it on.",
            addSkill = "Add from a file", delete = "Delete", badSkill = "This file is not a skill. It needs a name, a description and a text.",
            computer = "Use from a computer", computerSub = "For Claude Code, Cursor and other AI programs",
            computerToggle = "Let a computer use this phone" to "Only over a cable or your own adb connection. Sending and calling still wait for your yes here.",
            step1 = "1. On the computer, connect the phone with adb:", step2 = "2. Add SkyPilot to your AI program, for example Claude Code:",
            copy = "Copy", copied = "Copied", renew = "New token",
            limits = "It can look and touch. It cannot read notifications, contacts or the clipboard, unlock the phone, or see banking and password apps.",
            running = "A computer can use this phone", turnOff = "Turn off", mission = "Used from a computer", source = "another AI program"
        )

        private val FRENCH = DeveloperCopy(
            skills = "Compétences", skillsSub = "Ce que SkyPilot sait de vos applis",
            skillsInfo = "Une compétence est un court texte qui explique une appli. SkyPilot le lit quand il utilise cette appli. Lisez-le avant de l’activer.",
            addSkill = "Ajouter un fichier", delete = "Supprimer", badSkill = "Ce fichier n’est pas une compétence. Il faut un nom, une description et un texte.",
            computer = "Utiliser depuis un ordinateur", computerSub = "Pour Claude Code, Cursor et d’autres programmes d’IA",
            computerToggle = "Autoriser un ordinateur" to "Seulement par câble ou par votre connexion adb. Les envois et les appels attendent toujours votre accord ici.",
            step1 = "1. Sur l’ordinateur, reliez le téléphone avec adb :", step2 = "2. Ajoutez SkyPilot à votre programme d’IA, par exemple Claude Code :",
            copy = "Copier", copied = "Copié", renew = "Nouveau jeton",
            limits = "Il peut regarder et toucher. Il ne peut pas lire les notifications, les contacts ou le presse-papiers, déverrouiller le téléphone, ni voir les applis bancaires et de mots de passe.",
            running = "Un ordinateur peut utiliser ce téléphone", turnOff = "Désactiver", mission = "Utilisé depuis un ordinateur", source = "un autre programme d’IA"
        )

        private val ARABIC = DeveloperCopy(
            skills = "المهارات", skillsSub = "ما يعرفه SkyPilot عن تطبيقاتك",
            skillsInfo = "المهارة نص قصير يشرح كيف يعمل تطبيق ما. يقرؤه SkyPilot عندما يستعمل ذلك التطبيق. اقرأ المهارة الجديدة قبل تشغيلها.",
            addSkill = "أضف من ملف", delete = "احذف", badSkill = "هذا الملف ليس مهارة. يجب أن يحتوي اسماً ووصفاً ونصاً.",
            computer = "الاستعمال من الحاسوب", computerSub = "لبرامج الذكاء مثل Claude Code وCursor",
            computerToggle = "اسمح لحاسوب باستعمال هذا الهاتف" to "بالكابل أو باتصال adb الخاص بك فقط. الإرسال والاتصال ينتظران موافقتك هنا دائماً.",
            step1 = "1. صِل الهاتف بالحاسوب بواسطة adb:", step2 = "2. أضف SkyPilot إلى برنامجك، مثلاً Claude Code:",
            copy = "انسخ", copied = "نُسخ", renew = "رمز جديد",
            limits = "يستطيع النظر واللمس. لا يستطيع قراءة الإشعارات أو جهات الاتصال أو الحافظة، ولا فتح القفل، ولا رؤية تطبيقات البنوك وكلمات السر.",
            running = "يمكن لحاسوب استعمال هذا الهاتف", turnOff = "أوقف", mission = "استُعمل من الحاسوب", source = "برنامج ذكاء آخر"
        )
    }
}
