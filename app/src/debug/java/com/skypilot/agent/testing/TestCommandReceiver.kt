package com.skypilot.agent.testing

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Base64
import android.util.Log
import com.skypilot.agent.config.LiveModel
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.mcp.ComputerAccessService
import com.skypilot.agent.service.SkyPilotForegroundService

/**
 * Lets the phone tests give a task or end the session without tapping on fixed places of the screen:
 * `am broadcast -n com.skypilot.agent/.testing.TestCommandReceiver --es say 'open the calculator'` or `--ez stop true`
 */
class TestCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        if (intent.hasExtra("benchmark")) Benchmark.prepare(app, intent)
        intent.getStringExtra("model")?.let { SecurePrefs(app).model = LiveModel.valueOf(it) }
        if (intent.getBooleanExtra("token", false)) Log.i("SkyPilotTest", "token=${ComputerAccessService.token(SecurePrefs(app))}")
        if (intent.hasExtra("computer")) {
            if (intent.getBooleanExtra("computer", false)) ComputerAccessService.start(app) else ComputerAccessService.stop(app)
        }
        intent.getStringExtra("say")?.let { SkyPilotForegroundService.sendText(context, it) }
        if (intent.getBooleanExtra("stop", false)) SkyPilotForegroundService.stop(context)
        // These take longer than a receiver may; the accessibility service keeps the app alive meanwhile.
        if (intent.getBooleanExtra("probe", false)) Thread { BidiProbe.run(app) }.start()
        intent.getStringExtra("speak")?.let { script ->
            val style = String(Base64.decode(intent.getStringExtra("style").orEmpty(), Base64.DEFAULT))
            val voice = intent.getStringExtra("voice") ?: "Achird"
            Thread { SpeechMaker.run(app, String(Base64.decode(script, Base64.DEFAULT)), style, voice) }.start()
        }
    }
}
