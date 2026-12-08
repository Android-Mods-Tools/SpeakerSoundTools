package net.ryuya_dev.speakersoundtools

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

internal const val DOLBY_UI = "com.motorola.dolby.dolbyui"
internal const val CONFIG = "speaker-dolby"
// 既存のスピーカー個別抑制からのアップグレード互換のため設定キーを維持する。
internal const val ALLOW_SPEAKER_TOGGLE = "speaker_off"
internal const val SHOW_ADVANCED_PROFILES = "show_advanced_profiles"
internal const val SHOW_ADVANCED_PROFILES_DEFAULT = true
private const val DAX_SERVICE = "com.dolby.daxservice"
private const val TAG = "SpeakerSoundTools"

/**
 * Dolby Atmos UI に対してスピーカー切替と詳細プロファイル保持フックを導入する Xposed モジュール。
 */
class DaxHook : XposedModule() {
    /** ホストプロセスの APK・DE 領域情報。ホットリロード時も引き継ぐ。 */
    private data class HostEnv(
        val sourceDir: String?,
        val splitSourceDirs: List<String>,
        val hostVersionCode: Long,
        val deviceProtectedDataDir: String?,
        val dataDir: String?,
    )

    private var uiLoader: ClassLoader? = null
    private var uiEnv: HostEnv? = null
    private val hookLock = Any()
    private val activeHandles = mutableListOf<HookHandle>()
    private val sessionCounter = AtomicLong(0L)
    private var pendingHealthCheck: ScheduledFuture<*>? = null
    private val healthScheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "SpeakerSoundTools-Health").apply { isDaemon = true }
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.isFirstPackage && param.packageName == DOLBY_UI &&
            Application.getProcessName() == DOLBY_UI
        ) {
            runCatching { DexFeatureCache.configureModule(moduleApplicationInfo) }
            val appInfo = param.applicationInfo
            val env = HostEnv(
                sourceDir = appInfo.sourceDir,
                splitSourceDirs = appInfo.splitSourceDirs?.filterNotNull().orEmpty(),
                hostVersionCode = resolveHostVersionCode(appInfo),
                deviceProtectedDataDir = appInfo.deviceProtectedDataDir,
                dataDir = appInfo.dataDir,
            )
            install(param.classLoader, env)
        }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val loader = uiLoader ?: return Application.getProcessName() == DAX_SERVICE
        val env = uiEnv
        val cancelTimer = Runnable { cancelPendingHealthTimer() }
        param.setSavedInstanceState(
            arrayOf<Any?>(
                loader,
                env?.sourceDir,
                env?.splitSourceDirs?.toTypedArray(),
                env?.hostVersionCode,
                env?.deviceProtectedDataDir,
                env?.dataDir,
                cancelTimer,
            ),
        )
        return true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        if (Application.getProcessName() == DAX_SERVICE) {
            val legacyState = param.savedInstanceState as? Array<*>
            param.oldHookHandles.forEach { it.unhook() }
            val releaseSuppression = legacyState?.getOrNull(2) as? Runnable
            if (releaseSuppression != null) Handler(Looper.getMainLooper()).post(releaseSuppression)
            return
        }
        runCatching { DexFeatureCache.configureModule(moduleApplicationInfo) }
        val state = param.savedInstanceState
        val stateArray = state as? Array<*>
        // 旧インスタンスで待機中の markHealthy タイマーを確実にキャンセルする。
        (stateArray?.getOrNull(6) as? Runnable)?.run()
        val loader = when (state) {
            is Array<*> -> state.getOrNull(0) as? ClassLoader
            is ClassLoader -> state
            else -> null
        } ?: return
        val sourceDir = stateArray?.getOrNull(1) as? String
        val splits = (stateArray?.getOrNull(2) as? Array<*>)?.mapNotNull { it as? String }.orEmpty()
        val hostVersionCode = (stateArray?.getOrNull(3) as? Long) ?: 0L
        val deDataDir = stateArray?.getOrNull(4) as? String
        val dataDir = stateArray?.getOrNull(5) as? String
        val env = HostEnv(sourceDir, splits, hostVersionCode, deDataDir, dataDir)
        if (install(loader, env)) {
            param.oldHookHandles.forEach { it.unhook() }
        }
    }

    private fun install(loader: ClassLoader, env: HostEnv): Boolean {
        cancelPendingHealthTimer()
        val sessionId = sessionCounter.incrementAndGet()

        val guardRemotePrefs = runCatching { getRemotePreferences(CrashGuard.PREFS_NAME) }.getOrNull()
        val resetEpoch = CrashGuard.readResetEpoch(guardRemotePrefs)
        val storageDir = CrashGuard.hostStorageDir(env.deviceProtectedDataDir, env.dataDir)
        val guardFile = storageDir?.let { File(it, CrashGuard.STATE_FILE_NAME) }
        val cacheFile = storageDir?.let { File(it, DexFeatureCache.CACHE_FILE_NAME) }
        val guard = guardFile?.let {
            CrashGuard(
                stateFile = it,
                moduleVersion = BuildConfig.VERSION_CODE,
                hostVersionCode = env.hostVersionCode,
            )
        }

        if (guard != null) {
            val enterResult = guard.enter(resetEpoch)
            if (!enterResult.allowed) {
                Log.w(TAG, "CrashGuard active; skipping hooks until next version or manual reset")
                reportGuardStatusAsync(enterResult.state)
                return false
            }
        }

        val preferences = runCatching { getRemotePreferences(CONFIG) }.getOrElse { error ->
            Log.w(TAG, "Could not open remote preferences", error)
            return false
        }
        val dexRemotePrefs = runCatching { getRemotePreferences(DexFeatureCache.PREFS_NAME) }.getOrNull()

        val target = env.sourceDir?.takeIf { it.isNotBlank() }?.let { source ->
            DexFeatureCache.ApkTarget(
                sourceDir = source,
                splitSourceDirs = env.splitSourceDirs,
                hostVersionCode = env.hostVersionCode,
            )
        }
        val fingerprint = target?.let { DexFeatureCache.buildFingerprint(it) }
        val cachedFeatures = if (fingerprint != null) {
            DexFeatureCache.readCachedFeatures(cacheFile, dexRemotePrefs, fingerprint)
        } else {
            null
        }

        uiLoader = loader
        uiEnv = env

        val initialFeatures = cachedFeatures ?: DexFeatureCache.defaultFeatures()
        val installedNow = applyHooks(loader, preferences, initialFeatures)
        if (installedNow) {
            scheduleHealthCheck(sessionId, guard, resetEpoch)
            Log.i(
                TAG,
                "Dolby speaker toggle hook ready build=${BuildConfig.VERSION_CODE} cached=${cachedFeatures != null}",
            )
        }

        // キャッシュミス時はメインスレッドをブロックせずバックグラウンドで 1 回のみ DexKit 解析を行う。
        if (cachedFeatures == null && target != null && fingerprint != null) {
            DexFeatureCache.resolveAllInBackground(target, cacheFile, fingerprint) { resolved ->
                if (sessionCounter.get() != sessionId) return@resolveAllInBackground
                val symbolsDiffer = resolved.speakerToggle != initialFeatures.speakerToggle ||
                    resolved.advancedProfiles != initialFeatures.advancedProfiles
                if (!installedNow || symbolsDiffer) {
                    Handler(Looper.getMainLooper()).post {
                        if (sessionCounter.get() != sessionId) return@post
                        if (applyHooks(loader, preferences, resolved)) {
                            scheduleHealthCheck(sessionId, guard, resetEpoch)
                            Log.i(TAG, "Dolby hooks applied from background DexKit resolution")
                        }
                    }
                }
            }
        }
        return installedNow
    }

    private fun applyHooks(
        loader: ClassLoader,
        preferences: SharedPreferences,
        features: DexFeatureCache.ResolvedFeatures,
    ): Boolean {
        val newHandles = mutableListOf<HookHandle>()
        return runCatching {
            val symbols = features.speakerToggle
            val provider = loader.loadClass(symbols.providerClass)
            val settings = loader.loadClass(symbols.settingsClass)
            val audio = loader.loadClass(symbols.audioRepoClass)
            val audioContext = audio.getDeclaredField(symbols.audioContextField).apply { isAccessible = true }
            val bookkeeping = loader.loadClass(symbols.audioConstsClass)
            val settingsFile = bookkeeping.getField("SHARED_PREFERENCES_AUDIO").get(null) as String
            val previousState = bookkeeping.getField("KEY_DOLBY_ACTIVE_MODE_PREVIOUS_STATE").get(null) as String
            fun manualMode() = preferences.getBoolean(ALLOW_SPEAKER_TOGGLE, false)
            fun discardAutomaticSnapshot(context: Context) {
                val metadata = context.getSharedPreferences(settingsFile, Context.MODE_PRIVATE)
                if (metadata.contains(previousState)) metadata.edit().remove(previousState).apply()
            }

            for (guardMethod in listOf(
                provider.getDeclaredMethod(symbols.providerMethod),
                settings.getDeclaredMethod(symbols.settingsMethod, Context::class.java),
            )) {
                check(guardMethod.returnType == Boolean::class.javaPrimitiveType)
                newHandles += hook(guardMethod).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    if (manualMode()) false else chain.proceed()
                }
            }
            newHandles += hook(
                audio.getDeclaredMethod(
                    symbols.setAlwaysActiveMethod,
                    Context::class.java,
                    Boolean::class.javaPrimitiveType,
                ),
            ).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                if (manualMode() && chain.getArg(1) == false) {
                    discardAutomaticSnapshot(chain.getArg(0) as Context)
                }
                chain.proceed()
            }
            newHandles += hook(audio.getDeclaredMethod(symbols.setMotoAudioMethod, Boolean::class.javaPrimitiveType))
                .setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    val result = chain.proceed()
                    if (result == true && manualMode()) {
                        (audioContext.get(chain.thisObject) as? Context)?.let(::discardAutomaticSnapshot)
                    }
                    result
                }

            newHandles += installProfileHooks(loader, features.advancedProfiles) {
                preferences.getBoolean(SHOW_ADVANCED_PROFILES, SHOW_ADVANCED_PROFILES_DEFAULT)
            }

            val previousHandles = synchronized(hookLock) {
                val old = activeHandles.toList()
                activeHandles.clear()
                activeHandles.addAll(newHandles)
                old
            }
            previousHandles.forEach { handle -> runCatching { handle.unhook() } }
            true
        }.getOrElse { error ->
            newHandles.forEach { handle -> runCatching { handle.unhook() } }
            Log.w(TAG, "Unsupported Dolby settings screen", error)
            false
        }
    }

    private fun installProfileHooks(
        loader: ClassLoader,
        symbols: DexFeatureCache.AdvancedProfileSymbols,
        showProfiles: () -> Boolean,
    ): List<HookHandle> {
        val handles = mutableListOf<HookHandle>()
        runCatching {
            val settings = loader.loadClass(symbols.persistentSettingsClass)
            val blockMonoProfiles = settings.getDeclaredMethod(symbols.disableMonoMethod, Context::class.java)
            val debugMode = settings.getDeclaredMethod(symbols.devDebugMethod, Context::class.java)
            val presets = loader.loadClass(symbols.presetsClass)
            val updateEditButtons = presets.getDeclaredMethod(symbols.onDebugModeChangedMethod, Boolean::class.javaPrimitiveType)
            val deviceRepository = loader.loadClass(symbols.deviceRepoClass)
            val device = loader.loadClass(symbols.deviceClass)
            val restoreProfile = deviceRepository.getDeclaredMethod(symbols.defaultActiveProfileMethod, device)
            val restoringProfile = ThreadLocal<Boolean>()

            handles += hook(blockMonoProfiles).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                if (showProfiles()) false else chain.proceed()
            }
            handles += hook(updateEditButtons).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                if (showProfiles() && chain.getArg(0) == false) {
                    chain.proceed(arrayOf<Any?>(true))
                } else {
                    chain.proceed()
                }
            }
            handles += hook(debugMode).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                if (restoringProfile.get() == true) true else chain.proceed()
            }
            handles += hook(restoreProfile).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                // 標準のデバッグフラグを利用してルート初期化時にカスタム選択を維持する。
                if (!showProfiles() || restoringProfile.get() == true) {
                    chain.proceed()
                } else {
                    restoringProfile.set(true)
                    try {
                        chain.proceed()
                    } finally {
                        restoringProfile.remove()
                    }
                }
            }
            Log.i(TAG, "Dolby advanced profile hooks ready")
        }.onFailure { error ->
            handles.forEach { handle -> runCatching { handle.unhook() } }
            handles.clear()
            Log.w(TAG, "Unsupported Dolby profile settings", error)
        }
        return handles
    }

    /** 起動安定確認のため一定時間経過後にバックグラウンドで markHealthy() を実行する。 */
    private fun scheduleHealthCheck(sessionId: Long, guard: CrashGuard?, resetEpoch: Long) {
        if (guard == null) return
        synchronized(hookLock) {
            pendingHealthCheck?.cancel(false)
            pendingHealthCheck = healthScheduler.schedule({
                if (sessionCounter.get() != sessionId) return@schedule
                val healthyState = guard.markHealthy(resetEpoch)
                reportGuardStatusNow(healthyState)
                Log.i(TAG, "CrashGuard marked healthy after ${HEALTHY_DELAY_SECONDS}s stability window")
            }, HEALTHY_DELAY_SECONDS, TimeUnit.SECONDS)
        }
    }

    private fun cancelPendingHealthTimer() {
        synchronized(hookLock) {
            pendingHealthCheck?.cancel(false)
            pendingHealthCheck = null
        }
    }

    private fun reportGuardStatusAsync(state: CrashGuard.State) {
        healthScheduler.execute {
            reportGuardStatusNow(state)
        }
    }

    private fun reportGuardStatusNow(state: CrashGuard.State) {
        // onPackageReady 直後は Application 未生成のため、短時間待機して Context を取得する。
        var app = currentHostApplication()
        var attempts = 0
        while (app == null && attempts < REPORT_CONTEXT_MAX_RETRIES) {
            attempts++
            try {
                Thread.sleep(REPORT_CONTEXT_RETRY_MS)
            } catch (_: InterruptedException) {
                return
            }
            app = currentHostApplication()
        }
        if (app != null) {
            GuardStatusProvider.reportFromHost(app, state)
        }
    }

    private fun resolveHostVersionCode(appInfo: ApplicationInfo): Long {
        val fromPm = runCatching {
            currentHostApplication()?.packageManager
                ?.getPackageInfo(DOLBY_UI, PackageManager.PackageInfoFlags.of(0L))
                ?.longVersionCode
        }.getOrNull()
        if (fromPm != null && fromPm > 0L) return fromPm

        val fromField = runCatching {
            ApplicationInfo::class.java.getField("longVersionCode").getLong(appInfo)
        }.getOrNull()
        if (fromField != null && fromField > 0L) return fromField

        return 0L
    }

    private fun currentHostApplication(): Application? = runCatching {
        val activityThread = Class.forName("android.app.ActivityThread")
        activityThread.getMethod("currentApplication").invoke(null) as? Application
    }.getOrNull()

    private companion object {
        const val HEALTHY_DELAY_SECONDS = 20L
        const val REPORT_CONTEXT_RETRY_MS = 250L
        const val REPORT_CONTEXT_MAX_RETRIES = 20
    }
}
