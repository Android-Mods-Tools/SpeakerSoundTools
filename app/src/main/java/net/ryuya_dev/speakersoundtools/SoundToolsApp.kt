package net.ryuya_dev.speakersoundtools

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.MutableLiveData
import com.google.android.material.color.DynamicColors
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.Executors

class SoundToolsApp : Application() {
    internal data class State(val connected: Boolean, val enabled: Boolean, val saving: Boolean = false, val failed: Boolean = false)

    internal val state = MutableLiveData(State(false, false))
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var service: XposedService? = null

    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)
        XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(bound: XposedService) {
                main.post {
                    service = bound
                    state.value = State(false, false, saving = true)
                    worker.execute {
                        val options = runCatching { bound.getRemotePreferences(CONFIG) }
                        val result = options.mapCatching { it.getBoolean(ALLOW_SPEAKER_TOGGLE, false) }
                        main.post {
                            if (service === bound) state.value = State(result.isSuccess, result.getOrDefault(false), failed = result.isFailure)
                        }
                    }
                }
            }

            override fun onServiceDied(dead: XposedService) {
                main.post {
                    if (service === dead) {
                        service = null
                        state.value = State(false, false)
                    }
                }
            }
        })
    }

    internal fun setEnabled(enabled: Boolean) {
        val bound = service ?: return
        val previous = state.value ?: return
        if (!previous.connected || previous.saving) return
        state.value = previous.copy(enabled = enabled, saving = true, failed = false)
        worker.execute {
            val saved = runCatching {
                bound.getRemotePreferences(CONFIG).edit().putBoolean(ALLOW_SPEAKER_TOGGLE, enabled).commit()
            }.getOrDefault(false)
            main.post {
                if (service === bound) state.value = State(true, if (saved) enabled else previous.enabled, failed = !saved)
            }
        }
    }
}
