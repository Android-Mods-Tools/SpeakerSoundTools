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
    internal data class State(
        val connected: Boolean = false,
        val allowSpeakerToggle: Boolean = false,
        val showAdvancedProfiles: Boolean = SHOW_ADVANCED_PROFILES_DEFAULT,
        val crashGuardBlocked: Boolean = false,
        val saving: Boolean = false,
        val failed: Boolean = false,
    )

    internal val state = MutableLiveData(State())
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
                    state.value = State(saving = true)
                    worker.execute {
                        val result = runCatching {
                            val options = bound.getRemotePreferences(CONFIG)
                            val guardBlocked = runCatching {
                                CrashGuard(bound.getRemotePreferences(CrashGuard.PREFS_NAME)).isBlocked()
                            }.getOrDefault(false)
                            State(
                                connected = true,
                                allowSpeakerToggle = options.getBoolean(ALLOW_SPEAKER_TOGGLE, false),
                                showAdvancedProfiles = options.getBoolean(SHOW_ADVANCED_PROFILES, SHOW_ADVANCED_PROFILES_DEFAULT),
                                crashGuardBlocked = guardBlocked,
                            )
                        }
                        main.post {
                            if (service === bound) state.value = result.getOrElse { State(failed = true) }
                        }
                    }
                }
            }

            override fun onServiceDied(dead: XposedService) {
                main.post {
                    if (service === dead) {
                        service = null
                        state.value = State()
                    }
                }
            }
        })
    }

    internal fun setSpeakerToggle(enabled: Boolean) {
        update(ALLOW_SPEAKER_TOGGLE, enabled) { it.copy(allowSpeakerToggle = enabled) }
    }

    internal fun setAdvancedProfiles(enabled: Boolean) {
        update(SHOW_ADVANCED_PROFILES, enabled) { it.copy(showAdvancedProfiles = enabled) }
    }

    /** RemotePreferences 上のクラッシュ保護状態を解除する。 */
    internal fun resetCrashGuard(onResult: (Boolean) -> Unit) {
        val bound = service
        if (bound == null) {
            onResult(false)
            return
        }
        worker.execute {
            val resetOk = runCatching {
                CrashGuard(bound.getRemotePreferences(CrashGuard.PREFS_NAME)).reset()
            }.getOrDefault(false)
            main.post {
                if (service === bound && resetOk) {
                    val current = state.value ?: State(connected = true)
                    state.value = current.copy(crashGuardBlocked = false, failed = false)
                }
                onResult(resetOk)
            }
        }
    }

    private fun update(key: String, enabled: Boolean, change: (State) -> State) {
        val bound = service ?: return
        val previous = state.value ?: return
        if (!previous.connected || previous.saving) return
        val pending = change(previous)
        state.value = pending.copy(saving = true, failed = false)
        worker.execute {
            val saved = runCatching {
                bound.getRemotePreferences(CONFIG).edit().putBoolean(key, enabled).commit()
            }.getOrDefault(false)
            main.post {
                if (service === bound) {
                    state.value = if (saved) pending.copy(failed = false) else previous.copy(failed = true)
                }
            }
        }
    }
}
