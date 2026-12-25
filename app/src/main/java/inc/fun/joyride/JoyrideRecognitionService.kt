package inc.`fun`.joyride

import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * Minimal RecognitionService referenced by voice_interaction_service.xml.
 * Ensures compatibility with OEMs (including Samsung One UI) that require a
 * recognitionService attribute to list an app in Default digital assistant apps.
 */
class JoyrideRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        listener?.error(SpeechRecognizer.ERROR_CLIENT)
    }

    override fun onCancel(listener: Callback?) = Unit

    override fun onStopListening(listener: Callback?) = Unit
}
