package com.skypilot.agent.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.skypilot.agent.config.SecurePrefs
import kotlin.concurrent.thread

/** Fires due time automations, and restores alarms after a reboot, an app update or a clock change. */
class AutomationReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val result = goAsync()
        // Keystore decryption is too slow for the main thread.
        thread(name = "automation-receiver") {
            try {
                if (intent.action == ACTION_FIRE) {
                    fire(app, intent.data?.schemeSpecificPart.orEmpty(), intent.getIntExtra(EXTRA_ATTEMPT, 0))
                }
                else AutomationScheduler.syncAll(app)
            } catch (t: Throwable) {
                Log.e(TAG, "Automation broadcast failed: ${t.message}")
            } finally {
                result.finish()
            }
        }
    }

    private fun fire(context: Context, id: String, attempt: Int) {
        val store = AutomationStore(SecurePrefs(context))
        val automation = store.load().firstOrNull { it.id == id } ?: return
        val trigger = automation.trigger as? AutomationTrigger.AtTime ?: return
        if (attempt > 0) {
            // The scheduled run already did the bookkeeping; a one-time automation is disabled by now.
            AutomationRunner.run(context, automation, attempt)
            return
        }
        if (!automation.enabled) return
        val updated = automation.copy(lastRunAtMs = System.currentTimeMillis(), enabled = !trigger.once)
        store.update(id) { updated }
        AutomationScheduler.sync(context, updated)
        AutomationRunner.run(context, automation)
    }

    companion object {
        private const val TAG = "SkyPilotAutomation"
        const val ACTION_FIRE = "com.skypilot.agent.AUTOMATION_FIRE"
        const val EXTRA_ATTEMPT = "attempt"
    }
}
