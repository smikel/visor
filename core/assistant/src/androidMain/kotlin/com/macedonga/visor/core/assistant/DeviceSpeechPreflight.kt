package com.macedonga.visor.core.assistant

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.SpeechRecognizer

/** A single idle, audio-free OS recognition client; never shares an active recogniser between turns. */
internal object DeviceSpeechPreflight {
    private val main = Handler(Looper.getMainLooper())
    private var instance: OfflineSpeechGate<SpeechRecognizer>? = null

    fun warm(context: Context, tag: String, current: () -> Boolean) {
        main.post {
            if (Build.VERSION.SDK_INT >= 33 && current()) gate(context).warm(tag)
        }
    }

    /** Called on main, only for strict-local glasses input on Android 13+. */
    fun take(context: Context, tag: String, consumer: (SpeechRecognizer?, String?) -> Unit): () -> Unit =
        gate(context).take(tag, consumer)

    private fun gate(context: Context): OfflineSpeechGate<SpeechRecognizer> {
        instance?.let { return it }
        val app = context.applicationContext
        val result = OfflineSpeechGate<SpeechRecognizer>(
            open = { runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(app) }.getOrNull() },
            probe = { r, tag, finish ->
                r.checkRecognitionSupport(recognizeIntent(tag), app.mainExecutor, object : RecognitionSupportCallback {
                    override fun onSupportResult(result: RecognitionSupport) = finish(result.installedOnDeviceLanguages)
                    override fun onError(error: Int) = finish(null)
                })
            },
            destroy = { runCatching { it.destroy() }; Unit },
            after = { ms, block ->
                val timer = Runnable(block)
                main.postDelayed(timer, ms)
                val cancel: () -> Unit = { main.removeCallbacks(timer) }
                cancel
            },
        )
        instance = result
        // Lifetime is that of the application. Trim never interrupts an already-delivered active session.
        app.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onConfigurationChanged(c: Configuration) { result.trim() }
            override fun onTrimMemory(level: Int) { result.trim() }
            override fun onLowMemory() { result.trim() }
        })
        return result
    }
}
