package net.ryuya_dev.speakersoundtools

import android.app.Application
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import androidx.lifecycle.MutableLiveData
import com.google.android.material.color.DynamicColors
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** 設定画面、Vector 接続、DexKit の事前解析とクラッシュ保護の解除を管理する。 */
class SoundToolsApp : Application() {
    internal data class State(
        val connected: Boolean = false,
        val optionsLoaded: Boolean = false,
        val allowSpeakerToggle: Boolean = false,
        val showAdvancedProfiles: Boolean = SHOW_ADVANCED_PROFILES_DEFAULT,
        val crashGuardBlocked: Boolean = false,
        val saving: Boolean = false,
        val failed: Boolean = false,
    ) {
        fun withOption(key: String, enabled: Boolean): State = when (key) {
            ALLOW_SPEAKER_TOGGLE -> copy(allowSpeakerToggle = enabled)
            SHOW_ADVANCED_PROFILES -> copy(showAdvancedProfiles = enabled)
            else -> error("未対応の設定です")
        }

        fun finishSave(key: String, saved: State, success: Boolean): State {
            val confirmed = if (key == ALLOW_SPEAKER_TOGGLE) saved.allowSpeakerToggle else saved.showAdvancedProfiles
            return withOption(key, confirmed).copy(saving = false, failed = !success)
        }

        fun disconnected(saved: State): State = copy(
            connected = false,
            optionsLoaded = saved.optionsLoaded,
            allowSpeakerToggle = saved.allowSpeakerToggle,
            showAdvancedProfiles = saved.showAdvancedProfiles,
            saving = false,
            failed = false,
        )
    }

    private class Connection(val service: XposedService) {
        val resetEpoch = CrashGuard.ResetEpochSession()
    }

    internal val state = MutableLiveData(State())
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val warmupWorker = ThreadPoolExecutor(
        1, 1, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(),
    ) { runnable ->
        Thread(runnable, "SpeakerSoundTools-Warmup").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }
    private var warmup: Future<*>? = null
    @Volatile private var connection: Connection? = null
    private var savedOptions = State()

    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)
        XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(bound: XposedService) {
                main.post {
                    if (connection?.service === bound && state.value?.connected == true) return@post
                    cancelWarmup()
                    val current = Connection(bound)
                    connection = current
                    state.value = (state.value ?: savedOptions).disconnected(savedOptions).copy(saving = true)
                    worker.execute { loadOptions(current) }
                }
            }

            override fun onServiceDied(dead: XposedService) {
                main.post {
                    if (connection?.service === dead) {
                        connection = null
                        cancelWarmup()
                        state.value = (state.value ?: savedOptions).disconnected(savedOptions)
                    }
                }
            }
        })
    }

    private fun loadOptions(current: Connection) {
        val loaded = runCatching {
            val options = current.service.getRemotePreferences(CONFIG)
            State(
                connected = true,
                optionsLoaded = true,
                allowSpeakerToggle = options.getBoolean(ALLOW_SPEAKER_TOGGLE, false),
                showAdvancedProfiles = options.getBoolean(SHOW_ADVANCED_PROFILES, SHOW_ADVANCED_PROFILES_DEFAULT),
                crashGuardBlocked = evaluateGuardBlocked(current),
            )
        }.getOrNull()
        main.post {
            if (connection !== current) return@post
            if (loaded == null) {
                state.value = (state.value ?: savedOptions).copy(saving = false, failed = true)
                return@post
            }
            savedOptions = loaded
            state.value = loaded
            if (warmup?.isDone == false) return@post
            warmup = warmupWorker.submit {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                runCatching {
                    DexFeatureCache.warmupFromApp(this@SoundToolsApp, current.service) { connection === current }
                }.onFailure { Log.w("SpeakerSoundTools", "DexKit warmup failed", it) }
            }
        }
    }

    private fun cancelWarmup() {
        warmup?.cancel(true)
        warmup = null
        warmupWorker.purge()
    }

    internal fun setSpeakerToggle(enabled: Boolean) = update(ALLOW_SPEAKER_TOGGLE, enabled)

    internal fun setAdvancedProfiles(enabled: Boolean) = update(SHOW_ADVANCED_PROFILES, enabled)

    /** プロバイダーからの通知はメインスレッドで現在の接続に引き渡す。 */
    internal fun onGuardStatusReported() {
        main.post { refreshGuardStatus() }
    }

    internal fun refreshGuardStatus() {
        val bound = connection ?: return
        worker.execute {
            val guardBlocked = evaluateGuardBlocked(bound)
            main.post {
                if (connection !== bound) return@post
                val current = state.value ?: return@post
                if (current.connected && current.crashGuardBlocked != guardBlocked) {
                    state.value = current.copy(crashGuardBlocked = guardBlocked)
                }
            }
        }
    }

    /** 保存成功を確認してからローカルの表示とホストの解除条件を同期する。 */
    internal fun resetCrashGuard(onResult: (Boolean) -> Unit) {
        val bound = connection
        if (bound == null || state.value?.connected != true) {
            onResult(false)
            return
        }
        worker.execute {
            val nextEpoch = runCatching {
                bound.resetEpoch.commit(
                    bound.service.getRemotePreferences(CrashGuard.PREFS_NAME),
                    GuardStatusStore.readReportedState(this).resetEpoch,
                )
            }.getOrNull()
            if (nextEpoch != null) GuardStatusStore.recordManualReset(this, nextEpoch)
            main.post {
                if (connection === bound && nextEpoch != null) {
                    state.value = state.value?.copy(crashGuardBlocked = false, failed = false)
                }
                onResult(nextEpoch != null)
            }
        }
    }

    private fun evaluateGuardBlocked(bound: Connection): Boolean {
        val remoteResetEpoch = runCatching {
            bound.resetEpoch.read(bound.service.getRemotePreferences(CrashGuard.PREFS_NAME))
        }.getOrDefault(0L)
        val dolbyVersionCode = runCatching {
            packageManager.getPackageInfo(DOLBY_UI, PackageManager.PackageInfoFlags.of(0L)).longVersionCode
        }.getOrDefault(0L)
        return GuardStatusStore.isCurrentlyBlocked(this, remoteResetEpoch, dolbyVersionCode)
    }

    private fun update(key: String, enabled: Boolean) {
        val bound = connection ?: return
        val previous = state.value ?: return
        if (!previous.connected || previous.saving) return
        state.value = previous.withOption(key, enabled).copy(saving = true, failed = false)
        worker.execute {
            val saved = runCatching {
                bound.service.getRemotePreferences(CONFIG).edit().putBoolean(key, enabled).commit()
            }.getOrDefault(false)
            main.post {
                if (connection !== bound) return@post
                val latest = state.value ?: return@post
                if (saved) savedOptions = savedOptions.withOption(key, enabled)
                state.value = latest.finishSave(key, savedOptions, saved)
            }
        }
    }
}
