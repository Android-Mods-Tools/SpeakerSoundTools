package net.ryuya_dev.speakersoundtools

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.ryuya.xposedkit.AutoDeoptSession
import dev.ryuya.xposedkit.HookTransaction
import dev.ryuya.xposedkit.HotReloadGate
import dev.ryuya.xposedkit.PendingOldHooks
import dev.ryuya.xposedkit.ProcessGuards
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.io.File
import java.lang.reflect.Method
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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

    internal var processNameProvider: () -> String? = { runCatching { Application.getProcessName() }.getOrNull() }
    internal var isolatedProcessProvider: () -> Boolean = {
        runCatching { ProcessGuards.isIsolatedProcess() }.getOrDefault(false)
    }
    internal var remotePreferencesProvider: (String) -> SharedPreferences = { name -> getRemotePreferences(name) }
    internal var mainThreadPoster: (Runnable) -> Unit = { task -> Handler(Looper.getMainLooper()).post(task) }

    private val hotReloadGate = HotReloadGate { error -> logWarn("HotReloadGate retire action failed", error) }
    private val lifecycleRegistered = AtomicBoolean(false)
    private val resourcesRetired = AtomicBoolean(false)
    private val pendingOldHooks = PendingOldHooks { error -> logWarn("Failed to unhook previous generation hook", error) }
    private var uiLoader: ClassLoader? = null
    private var uiEnv: HostEnv? = null
    private val hookLock = Any()
    private var activeHandles = emptyList<HookHandle>()
    private var attachHookHandle: HookHandle? = null
    private val sessionCounter = AtomicLong(0L)
    @Volatile
    private var deoptSession: AutoDeoptSession? = null
    private var pendingHealthCheck: ScheduledFuture<*>? = null
    private var healthScheduler: ScheduledThreadPoolExecutor? = null
    private var schedulerShutdown = false

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.packageName != DOLBY_UI) return
        val eligible = ProcessGuards.isEligibleAppProcess(
            packageName = param.packageName,
            processName = processNameProvider(),
            isFirstPackage = param.isFirstPackage,
            requireMainProcess = true,
            isolated = isolatedProcessProvider(),
        )
        if (!eligible) return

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

    private fun ensureLifecycleTracking() {
        if (!lifecycleRegistered.compareAndSet(false, true)) return
        hotReloadGate.track()
        hotReloadGate.addRetireAction { retireResources() }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val (loader, env) = synchronized(hookLock) { uiLoader to uiEnv }
        if (loader == null) {
            if (processNameProvider() != DAX_SERVICE) return false
            retireResources()
            return true
        }
        return hotReloadGate.tryRetire {
            param.setSavedInstanceState(
                arrayOf<Any?>(
                    loader,
                    env?.sourceDir,
                    env?.splitSourceDirs?.toTypedArray(),
                    env?.hostVersionCode,
                    env?.deviceProtectedDataDir,
                    env?.dataDir,
                    Runnable { retireResources() },
                ),
            )
        }
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        pendingOldHooks.track(param.oldHookHandles)
        pendingOldHooks.unhookAfter {
            val state = param.savedInstanceState
            val stateArray = state as? Array<*>
            if (processNameProvider() == DAX_SERVICE) {
                pendingOldHooks.unhookAll()
                val releaseSuppression = stateArray?.getOrNull(2) as? Runnable
                if (releaseSuppression != null) mainThreadPoster(releaseSuppression)
                return
            }
            runCatching { DexFeatureCache.configureModule(moduleApplicationInfo) }
            // 退避時に自ら停止しない旧バージョンのセッションにも対応する。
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
            install(loader, env)
        }
    }

    private fun install(loader: ClassLoader, env: HostEnv): Boolean = synchronized(hookLock) {
        if (hotReloadGate.isRetired || schedulerShutdown) return false
        ensureLifecycleTracking()
        val sessionId = invalidateSession()
        uiLoader = loader
        uiEnv = env

        val guardRemotePrefs = runCatching { remotePreferencesProvider(CrashGuard.PREFS_NAME) }.getOrNull()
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

        fun startHooks() = installHooks(loader, env, cacheFile, sessionId, guard, resetEpoch)
        if (guard == null) return startHooks()

        val currentPid = CrashGuard.safeMyPid()
        val enterResult = guard.enter(resetEpoch, pid = currentPid)
        val existingApp = currentHostApplication()
        if (existingApp != null) {
            val result = guard.reconcilePreviousExit(existingApp, currentPid, resetEpoch)
            if (result.state.blocked) {
                blockHooks(result.state, existingApp)
                return false
            }
            return startHooks()
        }

        val state = enterResult.state
        val canRollBack = state.provisionalStrikeAdded && state.pendingExitPid > 0
        if (!enterResult.allowed && !canRollBack) {
            blockHooks(state)
            return false
        }

        // 暫定ブロック時に限り、終了理由が分かるまでフック導入と状態報告を保留する。
        val installed = enterResult.allowed && startHooks()
        if (state.pendingExitPid > 0) {
            val registered = hookApplicationAttachOnce(sessionId) { context ->
                val result = guard.reconcilePreviousExit(context, currentPid, resetEpoch)
                if (result.newlyBlocked || (!enterResult.allowed && result.state.blocked)) {
                    blockHooks(result.state, context)
                } else if (!enterResult.allowed) {
                    startHooks()
                    reportGuardStatusAsync(result.state, context)
                }
            }
            if (!registered && !enterResult.allowed) blockHooks(state)
        }
        installed
    }

    /** ホストの初期化が終わってから一度だけ終了履歴を照合する。登録と解除は hookLock 内で行う。 */
    private fun hookApplicationAttachOnce(sessionId: Long, onAttached: (Context) -> Unit): Boolean =
        runCatching {
            val handled = AtomicBoolean(false)
            val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
            attachHookHandle = hook(attach).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                hotReloadGate.invoke(chain) {
                    val result = chain.proceed()
                    if (handled.compareAndSet(false, true)) {
                        synchronized(hookLock) {
                            if (sessionCounter.get() == sessionId) {
                                unhookAttach()
                                val context = (chain.thisObject as? Context) ?: (chain.getArg(0) as? Context)
                                if (context != null) onAttached(context)
                            }
                        }
                    }
                    result
                }
            }
            true
        }.getOrElse { error ->
            logWarn("Could not hook Application.attach for CrashGuard", error)
            false
        }

    private fun unhookAttach() {
        runCatching { attachHookHandle?.unhook() }
        attachHookHandle = null
    }

    private fun invalidateSession(): Long = synchronized(hookLock) {
        val sessionId = sessionCounter.incrementAndGet()
        runCatching { deoptSession?.retire() }.onFailure { logWarn("Could not retire deoptimization", it) }
        deoptSession = null
        unhookAttach()
        runCatching { pendingHealthCheck?.cancel(false) }.onFailure { logWarn("Could not cancel health check", it) }
        pendingHealthCheck = null
        sessionId
    }

    /** 保存した互換用の停止処理からも呼ばれるため、世代ごとに一度だけ解放する。 */
    private fun retireResources() {
        if (!resourcesRetired.compareAndSet(false, true)) return
        invalidateSession()
        shutdownHealthScheduler()
        DexFeatureCache.shutdownBackgroundScanner()
        pendingOldHooks.unhookAll()
    }

    /** 遅れて届いた解析結果やタイマーによる再導入・上書きを防ぐ。 */
    private fun blockHooks(state: CrashGuard.State, context: Context? = null) {
        invalidateSession()
        activeHandles.forEach { handle -> runCatching { handle.unhook() } }
        activeHandles = emptyList()
        logWarn("CrashGuard active; skipping hooks until next version or manual reset")
        reportGuardStatusAsync(state, context)
    }

    private fun installHooks(
        loader: ClassLoader,
        env: HostEnv,
        cacheFile: File?,
        sessionId: Long,
        guard: CrashGuard?,
        resetEpoch: Long,
    ): Boolean {
        val preferences = runCatching { remotePreferencesProvider(CONFIG) }.getOrElse { error ->
            logWarn("Could not open remote preferences", error)
            return false
        }
        val dexRemotePrefs = runCatching { remotePreferencesProvider(DexFeatureCache.PREFS_NAME) }.getOrNull()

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

        val initialFeatures = cachedFeatures ?: DexFeatureCache.defaultFeatures()
        val installedNow = applyHooks(loader, preferences, initialFeatures, sessionId)
        if (installedNow) {
            scheduleHealthCheck(sessionId, guard, resetEpoch)
            logInfo(
                "Dolby speaker toggle hook ready build=${BuildConfig.VERSION_CODE} cached=${cachedFeatures != null}",
            )
        }

        // キャッシュミス時はメインスレッドをブロックせずバックグラウンドで 1 回のみ DexKit 解析を行う。
        if (!hotReloadGate.isRetired && cachedFeatures == null && target != null && fingerprint != null) {
            DexFeatureCache.resolveAllInBackground(target, cacheFile, fingerprint) { resolved ->
                if (hotReloadGate.isRetired || sessionCounter.get() != sessionId) return@resolveAllInBackground
                val symbolsDiffer = resolved.speakerToggle != initialFeatures.speakerToggle ||
                    resolved.advancedProfiles != initialFeatures.advancedProfiles
                if (!installedNow || symbolsDiffer) {
                    mainThreadPoster(Runnable {
                        synchronized(hookLock) {
                            if (hotReloadGate.isRetired || sessionCounter.get() != sessionId) return@Runnable
                            if (applyHooks(loader, preferences, resolved, sessionId)) {
                                scheduleHealthCheck(sessionId, guard, resetEpoch)
                                logInfo("Dolby hooks applied from background DexKit resolution")
                            }
                        }
                    })
                }
            }
        }
        return installedNow
    }

    private fun applyHooks(
        loader: ClassLoader,
        preferences: SharedPreferences,
        features: DexFeatureCache.ResolvedFeatures,
        sessionId: Long,
    ): Boolean {
        val tx = HookTransaction { error -> logWarn("Hook rollback failed", error) }
        try {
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
                tx.addHook(
                    hook(guardMethod).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                        hotReloadGate.invoke(chain) {
                            if (manualMode()) false else chain.proceed()
                        }
                    },
                )
            }
            val setAlwaysActive = audio.getDeclaredMethod(
                symbols.setAlwaysActiveMethod,
                Context::class.java,
                Boolean::class.javaPrimitiveType,
            )
            tx.addHook(
                hook(setAlwaysActive).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    hotReloadGate.invoke(chain) {
                        if (manualMode() && chain.getArg(1) == false) {
                            discardAutomaticSnapshot(chain.getArg(0) as Context)
                        }
                        chain.proceed()
                    }
                },
            )
            val setMotoAudio = audio.getDeclaredMethod(symbols.setMotoAudioMethod, Boolean::class.javaPrimitiveType)
            tx.addHook(
                hook(setMotoAudio).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    hotReloadGate.invoke(chain) {
                        val result = chain.proceed()
                        if (result == true && manualMode()) {
                            (audioContext.get(chain.thisObject) as? Context)?.let(::discardAutomaticSnapshot)
                        }
                        result
                    }
                },
            )

            installProfileHooks(loader, features.advancedProfiles) {
                preferences.getBoolean(SHOW_ADVANCED_PROFILES, SHOW_ADVANCED_PROFILES_DEFAULT)
            }.forEach { tx.addHook(it) }

            synchronized(hookLock) {
                if (sessionCounter.get() != sessionId || hotReloadGate.isRetired) return false
                val newHandles = tx.commit()
                val previousHandles = activeHandles
                activeHandles = newHandles
                previousHandles.forEach { handle -> runCatching { handle.unhook() } }
                pendingOldHooks.unhookAll()
                startDeoptSession(loader, sessionId, newHandles)
            }
            return true
        } catch (error: Throwable) {
            logWarn("Unsupported Dolby settings screen", error)
            return false
        } finally {
            tx.rollback()
        }
    }

    private fun startDeoptSession(loader: ClassLoader, sessionId: Long, newHandles: List<HookHandle>) {
        runCatching {
            deoptSession?.retire()
            // 登録済みのハンドルから集め、詳細プロファイルの登録失敗時に解除したメソッドは含めない。
            val hookedMethods = newHandles.mapNotNull { it.executable as? Method }
            val session = AutoDeoptSession(
                module = this,
                loader = loader,
                moduleInfo = runCatching { moduleApplicationInfo }.getOrNull(),
                moduleVersion = BuildConfig.VERSION_CODE,
                feature = "dolby_ui",
                logTag = TAG,
            )
            session.recordAll(hookedMethods)
            session.deoptimizeClassesSync(*hookedMethods.map { it.declaringClass }.distinct().toTypedArray())
            deoptSession = session
            scheduleDeoptWhenContextReady(sessionId, session)
        }.onFailure { error ->
            // 最適化解除に失敗しても、登録済みのフックは維持する。
            deoptSession = null
            logWarn("Could not start Dolby UI deoptimization", error)
        }
    }

    /** 呼び出し元の解析は、ホストの Application を取得でき次第、専用スレッドで開始する。 */
    private fun scheduleDeoptWhenContextReady(sessionId: Long, session: AutoDeoptSession) {
        // 同じ世代でも DexKit の解析結果でフックが差し替わることがある。
        fun isCurrent() = !hotReloadGate.isRetired && sessionCounter.get() == sessionId && deoptSession === session
        if (!isCurrent()) return
        currentHostApplication()?.let { app ->
            session.scheduleCallGraph(app)
            return
        }
        executeOnHealthScheduler {
            val app = retryHostApplication(::isCurrent) ?: return@executeOnHealthScheduler
            if (isCurrent()) session.scheduleCallGraph(app)
        }
    }

    private fun installProfileHooks(
        loader: ClassLoader,
        symbols: DexFeatureCache.AdvancedProfileSymbols,
        showProfiles: () -> Boolean,
    ): List<HookHandle> {
        val profileTx = HookTransaction { error -> logWarn("Profile hook rollback failed", error) }
        try {
            val settings = loader.loadClass(symbols.persistentSettingsClass)
            val blockMonoProfiles = settings.getDeclaredMethod(symbols.disableMonoMethod, Context::class.java)
            val debugMode = settings.getDeclaredMethod(symbols.devDebugMethod, Context::class.java)
            val presets = loader.loadClass(symbols.presetsClass)
            val updateEditButtons = presets.getDeclaredMethod(symbols.onDebugModeChangedMethod, Boolean::class.javaPrimitiveType)
            val deviceRepository = loader.loadClass(symbols.deviceRepoClass)
            val device = loader.loadClass(symbols.deviceClass)
            val restoreProfile = deviceRepository.getDeclaredMethod(symbols.defaultActiveProfileMethod, device)
            val restoringProfile = ThreadLocal<Boolean>()

            profileTx.addHook(
                hook(blockMonoProfiles).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    hotReloadGate.invoke(chain) {
                        if (showProfiles()) false else chain.proceed()
                    }
                },
            )
            profileTx.addHook(
                hook(updateEditButtons).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    hotReloadGate.invoke(chain) {
                        if (showProfiles() && chain.getArg(0) == false) {
                            chain.proceed(arrayOf<Any?>(true))
                        } else {
                            chain.proceed()
                        }
                    }
                },
            )
            profileTx.addHook(
                hook(debugMode).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    hotReloadGate.invoke(chain) {
                        if (restoringProfile.get() == true) true else chain.proceed()
                    }
                },
            )
            profileTx.addHook(
                hook(restoreProfile).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    hotReloadGate.invoke(chain) {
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
                },
            )
            logInfo("Dolby advanced profile hooks ready")
            return profileTx.commit()
        } catch (error: Throwable) {
            logWarn("Unsupported Dolby profile settings", error)
            return emptyList()
        } finally {
            profileTx.rollback()
        }
    }

    private fun obtainHealthSchedulerLocked(): ScheduledThreadPoolExecutor? {
        if (schedulerShutdown || hotReloadGate.isRetired) return null
        healthScheduler?.takeUnless { it.isShutdown }?.let { return it }
        return ScheduledThreadPoolExecutor(1) { runnable ->
            Thread(runnable, "SpeakerSoundTools-Health").apply { isDaemon = true }
        }.apply {
            setKeepAliveTime(30L, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
            removeOnCancelPolicy = true
            executeExistingDelayedTasksAfterShutdownPolicy = false
            continueExistingPeriodicTasksAfterShutdownPolicy = false
            healthScheduler = this
        }
    }

    private fun shutdownHealthScheduler() {
        val scheduler = synchronized(hookLock) {
            schedulerShutdown = true
            val current = healthScheduler
            healthScheduler = null
            current
        }
        runCatching { scheduler?.shutdownNow() }
    }

    private fun executeOnHealthScheduler(task: () -> Unit) {
        val scheduler = synchronized(hookLock) { obtainHealthSchedulerLocked() } ?: return
        runCatching {
            scheduler.execute {
                if (!hotReloadGate.isRetired) task()
            }
        }.onFailure { logWarn("Could not submit health scheduler task", it) }
    }

    /** 起動安定確認のため一定時間経過後にバックグラウンドで markHealthy() を実行する。 */
    private fun scheduleHealthCheck(sessionId: Long, guard: CrashGuard?, resetEpoch: Long) {
        if (guard == null) return
        synchronized(hookLock) {
            if (sessionCounter.get() != sessionId) return
            val scheduler = obtainHealthSchedulerLocked() ?: return
            pendingHealthCheck?.cancel(false)
            pendingHealthCheck = runCatching {
                scheduler.schedule({
                    val healthyState = synchronized(hookLock) {
                        if (hotReloadGate.isRetired || sessionCounter.get() != sessionId) return@schedule
                        guard.markHealthy(resetEpoch)
                    }
                    reportGuardStatusNow(healthyState)
                    logInfo("CrashGuard marked healthy after ${HEALTHY_DELAY_SECONDS}s stability window")
                }, HEALTHY_DELAY_SECONDS, TimeUnit.SECONDS)
            }.onFailure { logWarn("Could not schedule health check", it) }.getOrNull()
        }
    }

    private fun reportGuardStatusAsync(state: CrashGuard.State, knownContext: Context? = null) {
        executeOnHealthScheduler {
            reportGuardStatusNow(state, knownContext)
        }
    }

    private fun reportGuardStatusNow(state: CrashGuard.State, knownContext: Context? = null) {
        if (hotReloadGate.isRetired) return
        val app = knownContext ?: currentHostApplication() ?: retryHostApplication { !hotReloadGate.isRetired } ?: return
        if (!hotReloadGate.isRetired) GuardStatusProvider.reportFromHost(app, state)
    }

    /** onPackageReady 直後に未生成の Application をバックグラウンドで短時間だけ待つ。 */
    private inline fun retryHostApplication(isCurrent: () -> Boolean): Application? {
        repeat(REPORT_CONTEXT_MAX_RETRIES) {
            if (!isCurrent()) return null
            try {
                Thread.sleep(REPORT_CONTEXT_RETRY_MS)
            } catch (_: InterruptedException) {
                return null
            }
            if (!isCurrent()) return null
            currentHostApplication()?.let { return it }
        }
        return null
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

    internal fun ensureHealthSchedulerForTest(): ScheduledThreadPoolExecutor? =
        synchronized(hookLock) { obtainHealthSchedulerLocked() }

    internal fun currentHealthSchedulerForTest(): ScheduledThreadPoolExecutor? =
        synchronized(hookLock) { healthScheduler }

    internal fun hotReloadGateForTest(): HotReloadGate = hotReloadGate

    internal fun seedLoadedStateForTest(loader: ClassLoader) {
        synchronized(hookLock) {
            ensureLifecycleTracking()
            uiLoader = loader
        }
    }

    private fun logInfo(message: String) {
        runCatching { Log.i(TAG, message) }
    }

    private fun logWarn(message: String, error: Throwable? = null) {
        runCatching {
            if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
        }
    }

    private companion object {
        const val HEALTHY_DELAY_SECONDS = 20L
        const val REPORT_CONTEXT_RETRY_MS = 250L
        const val REPORT_CONTEXT_MAX_RETRIES = 20
    }
}
