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
import dev.ryuya.xposedkit.CancelHandle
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
    private val mainHandler = lazy { Handler(Looper.getMainLooper()) }
    internal var mainThreadPoster: (Runnable) -> Unit = { task ->
        hotReloadGate.runOrBypass({}) { mainHandler.value.post(task) }
    }
    internal var dexScan: (DexFeatureCache.ApkTarget) -> DexFeatureCache.ScanMaps? = DexFeatureCache::scanAllWithLazyBridge

    private val hotReloadGate = HotReloadGate { error -> logWarn("HotReloadGate retire action failed", error) }
    private val pendingOldHooks = PendingOldHooks { error -> logWarn("Failed to unhook previous generation hook", error) }
    private val hookLock = Any()
    @Volatile private var uiLoader: ClassLoader? = null
    private var uiEnv: HostEnv? = null
    private var guardFile: File? = null
    private var crashGuard: CrashGuard? = null
    private var activeHandles = emptyList<HookHandle>()
    private var attachHookHandle: HookHandle? = null
    private val sessionCounter = AtomicLong(0L)
    private var deoptSession: AutoDeoptSession? = null
    private var deoptRegistration: CancelHandle? = null
    private var resetWatch: ResetWatch? = null
    private var pendingHealthCheck: ScheduledFuture<*>? = null
    private var pendingApplicationRetry: ScheduledFuture<*>? = null
    private var healthScheduler: ScheduledThreadPoolExecutor? = null
    private var schedulerShutdown = false
    @Volatile private var hostApplication: Application? = null
    private val currentApplicationMethod: Method? by lazy {
        runCatching { Class.forName("android.app.ActivityThread").getMethod("currentApplication") }.getOrNull()
    }

    init {
        hotReloadGate.track()
        hotReloadGate.addRequiredRetireAction { DexFeatureCache.shutdownBackgroundScanner(RETIRE_TIMEOUT_MS) }
        hotReloadGate.addRequiredRetireAction { shutdownHealthScheduler() }
        hotReloadGate.addRequiredRetireAction { synchronized(hookLock) { stopWatchingReset() } }
        hotReloadGate.addRequiredRetireAction {
            // 専用ハンドラーに残っている旧世代の処理もすべて取り消す。
            if (mainHandler.isInitialized()) mainHandler.value.removeCallbacksAndMessages(null)
            true
        }
    }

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
            hostVersionCode = runCatching {
                ApplicationInfo::class.java.getField("longVersionCode").getLong(appInfo)
            }.getOrDefault(0L),
            deviceProtectedDataDir = appInfo.deviceProtectedDataDir,
            dataDir = appInfo.dataDir,
        )
        install(param.classLoader, env)
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        if (uiLoader == null && processNameProvider() != DAX_SERVICE) return false
        fun saveHostState() {
            val loader = uiLoader ?: return
            val env = uiEnv
            param.setSavedInstanceState(
                arrayOf<Any>(
                    loader,
                    env?.sourceDir.orEmpty(),
                    env?.splitSourceDirs.orEmpty().toTypedArray(),
                    env?.hostVersionCode ?: 0L,
                    env?.deviceProtectedDataDir.orEmpty(),
                    env?.dataDir.orEmpty(),
                ),
            )
        }
        // 退避の再試行時はゲートが保存処理を省略するため、新しい要求にも状態を渡す。
        if (hotReloadGate.isRetired) saveHostState()
        return hotReloadGate.tryRetire { saveHostState() }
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
            // 旧版の停止処理が失敗しても新世代の初期化を続ける。
            (stateArray?.getOrNull(6) as? Runnable)?.let { cleanup ->
                runCatching { cleanup.run() }.onFailure { logWarn("Legacy cleanup failed", it) }
            }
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
            install(loader, HostEnv(sourceDir, splits, hostVersionCode, deDataDir, dataDir))
        }
    }

    private fun install(loader: ClassLoader, env: HostEnv) {
        hotReloadGate.runOrBypass({}) {
            synchronized(hookLock) { installLocked(loader, env, currentHostApplication()) }
        }
    }

    private fun installLocked(loader: ClassLoader, original: HostEnv, app: Application?, minimumEpoch: Long = 0L) {
        if (hotReloadGate.isRetired || schedulerShutdown || !stopWatchingReset()) return
        val sessionId = invalidateSession()
        val env = if (app == null) original else completeEnvironment(original, app)
        uiLoader = loader
        uiEnv = env
        hostApplication = app
        val file = CrashGuard.hostStateFile(env.deviceProtectedDataDir, env.dataDir)
        if (file == null && app == null) {
            // 旧形式の復元では保護状態の保存先が分かるまで導入を保留する。
            awaitApplication(sessionId) { installLocked(loader, env, it, minimumEpoch) }
            return
        }
        if (file != guardFile) {
            guardFile = file
            crashGuard = file?.let { CrashGuard(it, hostVersionCode = env.hostVersionCode) }
        }
        val guard = crashGuard
        val guardPrefs = runCatching { remotePreferencesProvider(CrashGuard.PREFS_NAME) }.getOrNull()
        val epoch = maxOf(minimumEpoch, CrashGuard.readResetEpoch(guardPrefs))
        val pid = CrashGuard.safeMyPid()
        val entry = guard?.enter(
            resetEpoch = epoch,
            pid = pid,
            resolvedHostVersion = env.hostVersionCode,
            exitRecords = app?.let { context -> { target -> CrashGuard.collectExitRecords(context, target) } },
        )
        val cacheFile = file?.parentFile?.let { File(it, DexFeatureCache.CACHE_FILE_NAME) }
        fun startHooks(environment: HostEnv) {
            installHooks(loader, environment, cacheFile, sessionId, guard, epoch)
        }
        if (entry != null && !entry.allowed) {
            blockHooks(sessionId, entry.state, guardPrefs)
        } else {
            startHooks(env)
        }
        if (sessionCounter.get() != sessionId) return
        if (app != null) {
            if (entry != null) reportGuardStatusAsync(sessionId, entry.state, app)
            return
        }

        awaitApplication(sessionId) { attached ->
            val completed = completeEnvironment(env, attached)
            val confirmed = completed.hostVersionCode
            val previousVersion = entry?.state?.hostVersionCode ?: 0L
            val changedHost = previousVersion > 0L && confirmed > 0L && confirmed != previousVersion
            if (changedHost || CrashGuard.hostStateFile(completed.deviceProtectedDataDir, completed.dataDir) != file) {
                installLocked(loader, completed, attached, epoch)
                return@awaitApplication
            }
            uiEnv = completed
            if (guard == null || entry == null) return@awaitApplication
            val target = entry.state.pendingExitPid
            val records = if (target > 0 && target != pid) CrashGuard.collectExitRecords(attached, target) else emptyList()
            val result = guard.reconcilePreviousExit(records, pid, epoch, resolvedHostVersion = confirmed)
            when {
                result.newlyBlocked -> blockHooks(invalidateSession(), result.state, guardPrefs)
                result.state.blocked && resetWatch == null -> {
                    val prefs = guardPrefs ?: runCatching { remotePreferencesProvider(CrashGuard.PREFS_NAME) }.getOrNull()
                    blockHooks(sessionId, result.state, prefs)
                }
                !entry.allowed && result.rolledBackBlock && stopWatchingReset() -> startHooks(completed)
                entry.allowed && env.sourceDir.isNullOrBlank() && !completed.sourceDir.isNullOrBlank() ->
                    startHooks(completed)
            }
            reportGuardStatusAsync(sessionCounter.get(), result.state, attached)
        }
    }

    /** 旧形式の復元や起動直後に欠けていたパスと版を、ホスト自身の公開情報から補う。 */
    private fun completeEnvironment(env: HostEnv, app: Application): HostEnv {
        val info = runCatching { app.applicationInfo }.getOrNull()
        val version = runCatching {
            app.packageManager.getPackageInfo(DOLBY_UI, PackageManager.PackageInfoFlags.of(0L)).longVersionCode
        }.getOrNull()
        return HostEnv(
            sourceDir = info?.sourceDir?.takeIf { it.isNotBlank() } ?: env.sourceDir,
            splitSourceDirs = if (info != null) info.splitSourceDirs?.filterNotNull().orEmpty() else env.splitSourceDirs,
            hostVersionCode = version?.takeIf { it > 0L } ?: env.hostVersionCode,
            deviceProtectedDataDir = info?.deviceProtectedDataDir?.takeIf { it.isNotBlank() } ?: env.deviceProtectedDataDir,
            dataDir = info?.dataDir?.takeIf { it.isNotBlank() } ?: env.dataDir,
        )
    }

    private fun runIfCurrent(sessionId: Long, action: () -> Unit) {
        hotReloadGate.runOrBypass({}) {
            synchronized(hookLock) {
                if (sessionCounter.get() == sessionId) action()
            }
        }
    }

    /** 終了履歴の照合、状態報告、最適化解除に同一の Application を使う。 */
    private fun awaitApplication(sessionId: Long, onReady: (Application) -> Unit) {
        fun accept(app: Application) = runIfCurrent(sessionId) {
            if (hostApplication != null) return@runIfCurrent
            hostApplication = app
            cancelApplicationWait()
            val waitingSession = deoptSession
            onReady(app)
            if (waitingSession != null && waitingSession === deoptSession) scheduleDeopt(waitingSession, app)
        }
        runCatching {
            val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
            attachHookHandle = hook(attach).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                hotReloadGate.invoke(chain) {
                    val result = chain.proceed()
                    (chain.thisObject as? Application)?.let(::accept)
                    result
                }
            }
        }.onFailure { logWarn("Could not hook Application.attach", it) }

        // 登録前に attach が済んだ場合も、待機中に他のタスクを妨げない。
        fun retry(remaining: Int) {
            val scheduler = obtainHealthSchedulerLocked() ?: return
            pendingApplicationRetry = scheduler.schedule({
                if (hotReloadGate.isRetired || sessionCounter.get() != sessionId) return@schedule
                val app = currentHostApplication()
                if (app != null) {
                    mainThreadPoster(Runnable { accept(app) })
                } else if (remaining > 1) {
                    runIfCurrent(sessionId) { if (hostApplication == null) retry(remaining - 1) }
                }
            }, REPORT_CONTEXT_RETRY_MS, TimeUnit.MILLISECONDS)
        }
        retry(REPORT_CONTEXT_MAX_RETRIES)
    }

    private fun cancelApplicationWait() {
        pendingApplicationRetry?.cancel(false)
        pendingApplicationRetry = null
        runCatching { attachHookHandle?.unhook() }
        attachHookHandle = null
    }

    private fun invalidateSession(): Long {
        val sessionId = sessionCounter.incrementAndGet()
        stopDeopt()
        cancelApplicationWait()
        pendingHealthCheck?.cancel(false)
        pendingHealthCheck = null
        return sessionId
    }

    private class ResetWatch(
        val prefs: SharedPreferences,
        val listener: SharedPreferences.OnSharedPreferenceChangeListener,
    )

    private fun stopWatchingReset(): Boolean {
        val watch = resetWatch ?: return true
        return runCatching {
            watch.prefs.unregisterOnSharedPreferenceChangeListener(watch.listener)
            resetWatch = null
            true
        }.getOrElse {
            logWarn("Could not unregister reset listener", it)
            false
        }
    }

    /** ブロック中だけリセットを監視し、通知時にも世代、環境、エポックを再確認する。 */
    private fun blockHooks(sessionId: Long, state: CrashGuard.State, prefs: SharedPreferences?) {
        activeHandles.forEach { handle -> runCatching { handle.unhook() } }
        activeHandles = emptyList()
        logWarn("CrashGuard active; skipping hooks until next version or manual reset")
        if (prefs == null) return
        fun checkReset() {
            if (hotReloadGate.isRetired || sessionCounter.get() != sessionId) return
            if (CrashGuard.readResetEpoch(prefs) <= state.resetEpoch) return
            mainThreadPoster(Runnable {
                runIfCurrent(sessionId) {
                    if (resetWatch?.prefs !== prefs) return@runIfCurrent
                    val loader = uiLoader ?: return@runIfCurrent
                    val env = uiEnv ?: return@runIfCurrent
                    val epoch = CrashGuard.readResetEpoch(prefs)
                    if (epoch > state.resetEpoch) installLocked(loader, env, currentHostApplication(), epoch)
                }
            })
        }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == CrashGuard.KEY_RESET_EPOCH) {
                hotReloadGate.runOrBypass({}) {
                    runCatching { checkReset() }.onFailure { logWarn("Could not handle crash guard reset", it) }
                }
            }
        }
        runCatching {
            prefs.registerOnSharedPreferenceChangeListener(listener)
            resetWatch = ResetWatch(prefs, listener)
            // 初回の読み出しからリスナー登録までに届いた変更も取り込む。
            checkReset()
        }.onFailure { logWarn("Could not watch crash guard reset", it) }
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

        if (cachedFeatures != null && applyHooks(loader, preferences, cachedFeatures, sessionId)) {
            scheduleHealthCheck(sessionId, guard, resetEpoch)
            return true
        }
        val defaults = DexFeatureCache.defaultFeatures()
        val installedNow = applyHooks(loader, preferences, defaults, sessionId)
        if (installedNow) scheduleHealthCheck(sessionId, guard, resetEpoch)

        // 既定値で導入できた場合も、解決に失敗したキャッシュを読み直さず一度だけ解析する。
        if (target != null && fingerprint != null) {
            DexFeatureCache.resolveAllInBackground(
                target, cacheFile, fingerprint, ignoreCache = true, scan = dexScan,
            ) { resolved ->
                if (hotReloadGate.isRetired || sessionCounter.get() != sessionId) return@resolveAllInBackground
                if (installedNow && resolved == defaults) return@resolveAllInBackground
                mainThreadPoster(Runnable {
                    runIfCurrent(sessionId) {
                        if (applyHooks(loader, preferences, resolved, sessionId)) {
                            scheduleHealthCheck(sessionId, guard, resetEpoch)
                            logInfo("Dolby hooks applied from background DexKit resolution")
                        }
                    }
                })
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

            val profiles = installProfileHooks(loader, features.advancedProfiles) {
                preferences.getBoolean(SHOW_ADVANCED_PROFILES, SHOW_ADVANCED_PROFILES_DEFAULT)
            }
            if (features.fromCache && profiles.isEmpty()) return false
            profiles.forEach { tx.addHook(it) }

            synchronized(hookLock) {
                if (sessionCounter.get() != sessionId || hotReloadGate.isRetired) return false
                val newHandles = tx.commit()
                val previousHandles = activeHandles
                activeHandles = newHandles
                previousHandles.forEach { handle -> runCatching { handle.unhook() } }
                pendingOldHooks.unhookAll()
                startDeoptSession(loader, newHandles)
            }
            return true
        } catch (error: Throwable) {
            logWarn("Unsupported Dolby settings screen", error)
            return false
        } finally {
            tx.rollback()
        }
    }

    private fun stopDeopt() {
        val session = deoptSession ?: return
        // 差し替え時には待たず、未終了の解析だけをゲートの必須退避対象に残す。
        if (session.awaitRetire(0L)) deoptRegistration?.cancel()
        deoptSession = null
        deoptRegistration = null
    }

    private fun startDeoptSession(loader: ClassLoader, newHandles: List<HookHandle>) {
        runCatching {
            stopDeopt()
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
            deoptRegistration = hotReloadGate.addRequiredRetireAction(session.asRetireHandle(RETIRE_TIMEOUT_MS))
            deoptSession = session
            hostApplication?.let { scheduleDeopt(session, it) }
        }.onFailure { error ->
            logWarn("Could not start Dolby UI deoptimization", error)
        }
    }

    private fun scheduleDeopt(session: AutoDeoptSession, app: Application) {
        runCatching { session.scheduleCallGraph(app) }.onFailure { logWarn("Could not schedule deoptimization", it) }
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

    private fun shutdownHealthScheduler(): Boolean {
        val scheduler = synchronized(hookLock) {
            if (!schedulerShutdown) {
                schedulerShutdown = true
                invalidateSession()
                pendingOldHooks.unhookAll()
            }
            healthScheduler ?: return true
        }
        scheduler.shutdownNow()
        if (!scheduler.awaitStopped(RETIRE_TIMEOUT_MS)) return false
        synchronized(hookLock) {
            if (healthScheduler === scheduler) healthScheduler = null
        }
        return true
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
                    var healthyState: CrashGuard.State? = null
                    runIfCurrent(sessionId) { healthyState = guard.markHealthy(resetEpoch) }
                    val confirmed = healthyState ?: return@schedule
                    hostApplication?.let { reportGuardStatusNow(sessionId, confirmed, it) }
                    logInfo("CrashGuard marked healthy after ${HEALTHY_DELAY_SECONDS}s stability window")
                }, HEALTHY_DELAY_SECONDS, TimeUnit.SECONDS)
            }.onFailure { logWarn("Could not schedule health check", it) }.getOrNull()
        }
    }

    private fun reportGuardStatusAsync(sessionId: Long, state: CrashGuard.State, app: Application) {
        executeOnHealthScheduler { reportGuardStatusNow(sessionId, state, app) }
    }

    private fun reportGuardStatusNow(sessionId: Long, state: CrashGuard.State, app: Application) {
        if (!hotReloadGate.isRetired && sessionCounter.get() == sessionId) {
            GuardStatusProvider.reportFromHost(app, state)
        }
    }

    private fun currentHostApplication(): Application? =
        hostApplication ?: runCatching { currentApplicationMethod?.invoke(null) as? Application }.getOrNull()

    internal fun ensureHealthSchedulerForTest(): ScheduledThreadPoolExecutor? =
        synchronized(hookLock) { obtainHealthSchedulerLocked() }

    internal fun currentHealthSchedulerForTest(): ScheduledThreadPoolExecutor? =
        synchronized(hookLock) { healthScheduler }

    internal fun hotReloadGateForTest(): HotReloadGate = hotReloadGate

    internal fun seedLoadedStateForTest(loader: ClassLoader) {
        synchronized(hookLock) {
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
        const val RETIRE_TIMEOUT_MS = 1_000L
        const val HEALTHY_DELAY_SECONDS = 20L
        const val REPORT_CONTEXT_RETRY_MS = 250L
        const val REPORT_CONTEXT_MAX_RETRIES = 20
    }
}
