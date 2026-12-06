package net.ryuya_dev.speakersoundtools

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam

internal const val DOLBY_UI = "com.motorola.dolby.dolbyui"
internal const val CONFIG = "speaker-dolby"
// 既存のスピーカー個別抑制からのアップグレード互換のため設定キーを維持する。
internal const val ALLOW_SPEAKER_TOGGLE = "speaker_off"
internal const val SHOW_ADVANCED_PROFILES = "show_advanced_profiles"
internal const val SHOW_ADVANCED_PROFILES_DEFAULT = true
private const val DAX_SERVICE = "com.dolby.daxservice"
private const val TAG = "SpeakerSoundTools"

class DaxHook : XposedModule() {
    private var uiLoader: ClassLoader? = null
    private var uiApkPath: String? = null

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.isFirstPackage && param.packageName == DOLBY_UI &&
            Application.getProcessName() == DOLBY_UI
        ) {
            install(param.classLoader, param.applicationInfo.sourceDir)
        }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val loader = uiLoader ?: return Application.getProcessName() == DAX_SERVICE
        param.setSavedInstanceState(arrayOf<Any?>(loader, uiApkPath))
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
        val state = param.savedInstanceState
        val loader = when (state) {
            is Array<*> -> state.getOrNull(0) as? ClassLoader
            is ClassLoader -> state
            else -> null
        } ?: return
        val apkPath = (state as? Array<*>)?.getOrNull(1) as? String
        if (install(loader, apkPath)) param.oldHookHandles.forEach { it.unhook() }
    }

    private fun install(loader: ClassLoader, apkPath: String?): Boolean {
        val guardPrefs = runCatching { getRemotePreferences(CrashGuard.PREFS_NAME) }.getOrNull()
        val guard = guardPrefs?.let { CrashGuard(it) }
        if (guard != null && !guard.enter()) {
            Log.w(TAG, "CrashGuard active; skipping hooks until next module version")
            return false
        }
        val handles = mutableListOf<HookHandle>()
        return runCatching {
            val preferences = getRemotePreferences(CONFIG)
            val symbols = DexFeatureCache.resolveSpeakerToggle(apkPath, preferences)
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
                handles += hook(guardMethod).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    if (manualMode()) false else chain.proceed()
                }
            }
            handles += hook(audio.getDeclaredMethod(symbols.setAlwaysActiveMethod, Context::class.java, Boolean::class.javaPrimitiveType))
                .setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    if (manualMode() && chain.getArg(1) == false) {
                        discardAutomaticSnapshot(chain.getArg(0) as Context)
                    }
                    chain.proceed()
                }
            handles += hook(audio.getDeclaredMethod(symbols.setMotoAudioMethod, Boolean::class.javaPrimitiveType))
                .setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    val result = chain.proceed()
                    if (result == true && manualMode()) {
                        (audioContext.get(chain.thisObject) as? Context)?.let(::discardAutomaticSnapshot)
                    }
                    result
                }
            installProfileHooks(loader, apkPath, preferences) {
                preferences.getBoolean(SHOW_ADVANCED_PROFILES, SHOW_ADVANCED_PROFILES_DEFAULT)
            }
            uiLoader = loader
            uiApkPath = apkPath
            guard?.markHealthy()
            Log.i(TAG, "Dolby speaker toggle hook ready build=${BuildConfig.VERSION_CODE}")
            true
        }.getOrElse {
            handles.forEach { handle -> runCatching { handle.unhook() } }
            Log.w(TAG, "Unsupported Dolby settings screen", it)
            false
        }
    }

    private fun installProfileHooks(
        loader: ClassLoader,
        apkPath: String?,
        preferences: android.content.SharedPreferences,
        showProfiles: () -> Boolean,
    ) {
        val handles = mutableListOf<HookHandle>()
        runCatching {
            val symbols = DexFeatureCache.resolveAdvancedProfiles(apkPath, preferences)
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
        }.onFailure {
            handles.forEach { handle -> runCatching { handle.unhook() } }
            Log.w(TAG, "Unsupported Dolby profile settings", it)
        }
    }
}
