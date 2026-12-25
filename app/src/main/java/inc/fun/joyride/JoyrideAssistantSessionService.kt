package inc.`fun`.joyride

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

/**
 * Handles system assistant invocations (Home long-press, Power button, swipe from corner).
 * Launches Joyride into MainActivity so it can reuse the standard MediaProjection permission
 * flow and start the active AI provider session.
 */
class JoyrideAssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = JoyrideAssistantSession(this)
}

private class JoyrideAssistantSession(context: Context) : VoiceInteractionSession(context) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val launch = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_ASSIST
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startAssistantActivity(launch)
        hide()
    }
}
