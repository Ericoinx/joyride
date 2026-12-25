package inc.`fun`.joyride

import android.service.voice.VoiceInteractionService

/**
 * Registers Joyride as a selectable Default Digital Assistant app in Android Settings.
 * Once chosen by the user, long-pressing Home / Power / corner swipe triggers
 * [JoyrideAssistantSessionService].
 */
class JoyrideAssistantService : VoiceInteractionService()
