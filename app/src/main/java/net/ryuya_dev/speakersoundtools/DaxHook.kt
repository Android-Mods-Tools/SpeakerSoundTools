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
// Retain the existing switch value when upgrading from speaker-only suppression.
internal const val ALLOW_SPEAKER_TOGGLE = "speaker_off"
internal const val SHOW_ADVANCED_PROFILES = "show_advanced_profiles"
internal const val SHOW_ADVANCED_PROFILES_DEFAULT = true
private const val DAX_SERVICE = "com.dolby.daxservice"
private const val TAG = "SpeakerSoundTools"

class DaxHook : XposedModule() {
    private var uiLoader: ClassLoader? = null

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.isFirstPackage && param.packageName == DOLBY_UI &&
            Application.getProcessName() == DOLBY_UI
        ) {
            install(param.classLoader)
        }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val loader = uiLoader ?: return Application.getProcessName() == DAX_SERVICE
        param.setSavedInstanceState(loader)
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
        val loader = param.savedInstanceState as? ClassLoader ?: return
        if (install(loader)) param.oldHookHandles.forEach { it.unhook() }
    }

    private fun install(loader: ClassLoader): Boolean {
        val handles = mutableListOf<HookHandle>()
        return runCatching {
            val preferences = getRemotePreferences(CONFIG)
            val provider = loader.loadClass("$DOLBY_UI.core.preference.PreferenceProvider")
            val settings = loader.loadClass("$DOLBY_UI.DsDolbySettings")
            val audio = loader.loadClass("$DOLBY_UI.core.repository.AudioRepository")
            val audioContext = audio.getDeclaredField("context").apply { isAccessible = true }
            val bookkeeping = loader.loadClass("$DOLBY_UI.audio.AudioConsts")
            val settingsFile = bookkeeping.getField("SHARED_PREFERENCES_AUDIO").get(null) as String
            val previousState = bookkeeping.getField("KEY_DOLBY_ACTIVE_MODE_PREVIOUS_STATE").get(null) as String
            fun manualMode() = preferences.getBoolean(ALLOW_SPEAKER_TOGGLE, false)
            fun discardAutomaticSnapshot(context: Context) {
                val metadata = context.getSharedPreferences(settingsFile, Context.MODE_PRIVATE)
                if (metadata.contains(previousState)) metadata.edit().remove(previousState).apply()
            }

            for (guard in listOf(
                provider.getDeclaredMethod("getDolbyAlwaysOnForLoudspeaker"),
                settings.getDeclaredMethod("isDolbyAlwaysActiveFeatureEnabled", Context::class.java),
            )) {
                check(guard.returnType == Boolean::class.javaPrimitiveType)
                handles += hook(guard).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    if (manualMode()) false else chain.proceed()
                }
            }
            handles += hook(audio.getDeclaredMethod("setDolbyAlwaysActiveForInternalSpeakers", Context::class.java, Boolean::class.javaPrimitiveType))
                .setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    if (manualMode() && chain.getArg(1) == false) {
                        discardAutomaticSnapshot(chain.getArg(0) as Context)
                    }
                    chain.proceed()
                }
            handles += hook(audio.getDeclaredMethod("setMotoAudioEnabled", Boolean::class.javaPrimitiveType))
                .setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    val result = chain.proceed()
                    if (result == true && manualMode()) {
                        (audioContext.get(chain.thisObject) as? Context)?.let(::discardAutomaticSnapshot)
                    }
                    result
                }
            installProfileHooks(loader) {
                preferences.getBoolean(SHOW_ADVANCED_PROFILES, SHOW_ADVANCED_PROFILES_DEFAULT)
            }
            uiLoader = loader
            Log.i(TAG, "Dolby speaker toggle hook ready")
            true
        }.getOrElse {
            handles.forEach { handle -> runCatching { handle.unhook() } }
            Log.w(TAG, "Unsupported Dolby settings screen", it)
            false
        }
    }

    private fun installProfileHooks(loader: ClassLoader, showProfiles: () -> Boolean) {
        val handles = mutableListOf<HookHandle>()
        runCatching {
            val settings = loader.loadClass("$DOLBY_UI.DsPersistentSettings")
            val blockMonoProfiles = settings.getDeclaredMethod("disableProfilesForMonoSpeakers", Context::class.java)
            val debugMode = settings.getDeclaredMethod("isDevDebugModeActive", Context::class.java)
            val presets = loader.loadClass("$DOLBY_UI.ui.settings.MotoFragProfilePresets")
            val updateEditButtons = presets.getDeclaredMethod("onDebugModeChanged", Boolean::class.javaPrimitiveType)
            val deviceRepository = loader.loadClass("$DOLBY_UI.core.repository.DeviceSettingsRepository")
            val device = loader.loadClass("$DOLBY_UI.data.Device")
            val restoreProfile = deviceRepository.getDeclaredMethod("getDefaultActiveProfile", device)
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
                // The stock debug flag keeps Custom selected during route initialization.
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
