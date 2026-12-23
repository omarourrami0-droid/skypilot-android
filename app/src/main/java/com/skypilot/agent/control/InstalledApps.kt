package com.skypilot.agent.control

import android.content.Context
import android.content.Intent
import java.io.File
import java.util.Locale

/** Launchable apps with their names. Reading a name opens that app's resources, which takes seconds for a full phone. */
object InstalledApps {
    data class App(val packageName: String, val label: String)

    private data class Version(val packageName: String, val sourceDir: String, val language: String)

    private val labels = HashMap<Version, String>()
    private var restored = false

    /** Kept between starts of the app: otherwise the first "open ..." after every restart waits about ten seconds. */
    private fun file(context: Context) = File(context.cacheDir, "app-names.tsv")

    private fun restore(context: Context) {
        if (restored) return
        restored = true
        file(context).takeIf { it.isFile }?.forEachLine { line ->
            val p = line.split('\t')
            if (p.size == 4) labels[Version(p[0], p[1], p[2])] = p[3]
        }
    }

    /** Names are read once per installed version: an update changes the APK path and a language change the key. */
    @Synchronized
    fun launchable(context: Context): List<App> {
        restore(context)
        val pm = context.packageManager
        val language = Locale.getDefault().toLanguageTag()
        val found = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .distinctBy { it.activityInfo.packageName }
        val current = found.associateBy {
            Version(it.activityInfo.packageName, it.activityInfo.applicationInfo.sourceDir, language)
        }
        labels.keys.retainAll(current.keys)
        val known = labels.size
        val apps = current.map { (version, info) ->
            App(version.packageName, labels.getOrPut(version) { info.loadLabel(pm).toString().replace(Regex("\\s+"), " ").trim() })
        }
        if (labels.size != known) {
            file(context).writeText(labels.entries.joinToString("\n") { (v, name) -> "${v.packageName}\t${v.sourceDir}\t${v.language}\t$name" })
        }
        return apps
    }
}
