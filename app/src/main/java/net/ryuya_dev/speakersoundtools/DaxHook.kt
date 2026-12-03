package net.ryuya_dev.speakersoundtools

import android.app.Application
import android.app.Service
import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.Spatializer
import android.media.audiofx.AudioEffect
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.Executor

internal const val DAX_PACKAGE = "com.dolby.daxservice"
internal const val CONFIG = "speaker-dolby"
internal const val SPEAKER_OFF = "speaker_off"
private const val TAG = "SpeakerSoundTools"
private val MEDIA = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
private val DAP_UUID = UUID.fromString("9d4921da-8225-4f29-aefa-39537a04bcaa")

class DaxHook : XposedModule() {
    private var daxLoader: ClassLoader? = null
    private var currentService: Service? = null
    @Volatile private var controller: DaxController? = null

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.isFirstPackage && param.packageName == DAX_PACKAGE &&
            Application.getProcessName() == DAX_PACKAGE) {
            install(param.classLoader)
        }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val loader = daxLoader ?: return false
        param.setSavedInstanceState(arrayOf(loader, currentService, Runnable { closeController() }))
        return true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        val saved = param.savedInstanceState as? Array<*> ?: return
        val loader = saved.getOrNull(0) as? ClassLoader ?: return
        if (install(loader)) {
            param.oldHookHandles.forEach { it.unhook() }
            val service = saved.getOrNull(1) as? Service
            val stopOld = saved.getOrNull(2) as? Runnable
            Handler(Looper.getMainLooper()).post {
                stopOld?.run()
                if (service != null) attach(service, loader)
            }
        }
    }

    private fun install(loader: ClassLoader): Boolean {
        val handles = mutableListOf<HookHandle>()
        return runCatching {
            val dax = loader.loadClass("$DAX_PACKAGE.DaxService")
            val effect = loader.loadClass("$DAX_PACKAGE.DolbyAudioEffect")
            val helper = loader.loadClass("$DAX_PACKAGE.dolbyprovider.DolbyAudioEffectHelper")
            check(AudioEffect::class.java.isAssignableFrom(effect))
            check(effect.getField("EFFECT_TYPE_DOLBY_AUDIO_PROCESSING").get(null) == DAP_UUID)
            val session = effect.getDeclaredField("mSessionId").apply { isAccessible = true }

            fun after(method: Method, action: (Any?) -> Unit) {
                handles += hook(method).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    val result = chain.proceed()
                    runCatching { action(chain.thisObject) }
                        .onFailure { Log.w(TAG, "Callback failed: ${method.name}", it) }
                    result
                }
            }

            after(dax.getDeclaredMethod("onCreate")) { attach(it as Service, loader) }
            handles += hook(dax.getDeclaredMethod("onDestroy"))
                .setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    if (chain.thisObject === currentService) closeController()
                    chain.proceed()
                }
            after(dax.getDeclaredMethod("checkAndInitDolbyInstance")) { controller?.effectChanged() }
            after(helper.getDeclaredMethod("setActiveOutputDevice", Context::class.java, Int::class.javaPrimitiveType)) {
                controller?.routeChanged()
            }
            // If DAX changes its spatial profile during playback, check the speaker again.
            after(helper.getDeclaredMethod("setSpatializerAudioState", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)) {
                controller?.routeChanged()
            }
            after(helper.getDeclaredMethod("setSpatializerAudioState", effect)) { controller?.routeChanged() }

            handles += hook(AudioEffect::class.java.getMethod("setEnabled", Boolean::class.javaPrimitiveType))
                .setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                    val current = controller ?: return@intercept chain.proceed()
                    val target = chain.thisObject as? AudioEffect ?: return@intercept chain.proceed()
                    if (!effect.isInstance(target) || session.getInt(target) != 0) return@intercept chain.proceed()
                    val requested = chain.getArg(0) as Boolean
                    current.noteHandle(target)
                    if (!requested || !current.forceOff) return@intercept chain.proceed()
                    val result = chain.proceed(arrayOf(false))
                    if (result == AudioEffect.SUCCESS) current.noteSuppressed()
                    result
                }
            // setDsOn calls AudioEffect.setEnabled(); deoptimize so a ROM cannot inline past the hook.
            deoptimize(effect.getDeclaredMethod("setDsOn", Boolean::class.javaPrimitiveType))
            daxLoader = loader
            Log.i(TAG, "DAX hook ready")
            true
        }.getOrElse {
            handles.forEach { handle -> runCatching { handle.unhook() } }
            Log.w(TAG, "Unsupported DAX service", it)
            false
        }
    }

    private fun attach(service: Service, loader: ClassLoader) {
        if (currentService === service) return
        closeController()
        val effect = loader.loadClass("$DAX_PACKAGE.DolbyAudioEffect")
        val member = service.javaClass.getDeclaredField("mDolbyAudio").apply { isAccessible = true }
        val getDsOn = effect.getMethod("getDsOn")
        val getProfile = effect.getMethod("getProfile")
        val preferences = getRemotePreferences(CONFIG)
        val newController = DaxController(service, preferences, {
            member.get(service) as? AudioEffect
        }, { getDsOn.invoke(it) as Boolean }, { getProfile.invoke(it) as Int })
        currentService = service
        controller = newController
        newController.start()
    }

    private fun closeController() {
        val old = controller
        controller = null
        currentService = null
        old?.stop()
    }
}

private class DaxController(
    context: Context,
    private val preferences: SharedPreferences,
    private val primaryEffect: () -> AudioEffect?,
    private val daxEnabled: (AudioEffect) -> Boolean,
    private val profile: (AudioEffect) -> Int,
) {
    private val audio = checkNotNull(context.getSystemService(AudioManager::class.java))
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executor { main.post(it) }
    private val spatial = runCatching { SpeakerSpatializer(audio.spatializer) }
        .onFailure { Log.w(TAG, "Speaker spatializer unavailable", it) }.getOrNull()
    @Volatile var forceOff = false
        private set
    @Volatile private var lastHandle = WeakReference<AudioEffect>(null)
    @Volatile private var dapSuppressed = false
    private var attemptsLeft = 0
    private var lastReport: String? = null
    private val retry = Runnable { reconcile() }
    private val changed = Runnable {
        attemptsLeft = 3
        reconcile()
    }
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == SPEAKER_OFF) routeChanged()
    }
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = routeChanged()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = routeChanged()
    }
    private val mode = AudioManager.OnModeChangedListener { routeChanged() }
    private var registeredRoute: Pair<Method, Any>? = null

    fun start() {
        preferences.registerOnSharedPreferenceChangeListener(prefListener)
        audio.registerAudioDeviceCallback(devices, main)
        audio.addOnModeChangedListener(executor, mode)
        runCatching { registerMediaRoute() }
            .onFailure { Log.w(TAG, "Using Dolby's route callbacks", it) }
        routeChanged()
    }

    fun stop() {
        main.removeCallbacks(changed)
        main.removeCallbacks(retry)
        runCatching { preferences.unregisterOnSharedPreferenceChangeListener(prefListener) }
        runCatching { audio.unregisterAudioDeviceCallback(devices) }
        runCatching { audio.removeOnModeChangedListener(mode) }
        registeredRoute?.let { (remove, listener) -> runCatching { remove.invoke(audio, listener) } }
        registeredRoute = null
        forceOff = false
        runCatching { releaseOverrides() }.onFailure { Log.w(TAG, "Restore during DAX shutdown failed", it) }
    }

    private fun registerMediaRoute() {
        val listenerType = Class.forName("android.media.AudioManager\$OnDevicesForAttributesChangedListener")
        val listener = Proxy.newProxyInstance(listenerType.classLoader, arrayOf(listenerType)) { proxy, method, args ->
            when (method.name) {
                "onDevicesForAttributesChanged" -> { routeChanged(); null }
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "SpeakerSoundTools media route"
                else -> null
            }
        }
        val remove = AudioManager::class.java.getMethod("removeOnDevicesForAttributesChangedListener", listenerType)
        AudioManager::class.java.getMethod(
            "addOnDevicesForAttributesChangedListener", AudioAttributes::class.java, Executor::class.java, listenerType
        ).invoke(audio, MEDIA, executor, listener)
        registeredRoute = remove to listener
    }

    fun noteHandle(effect: AudioEffect) {
        if (lastHandle.get() !== effect) lastHandle = WeakReference(effect)
    }

    fun noteSuppressed() {
        dapSuppressed = true
    }

    fun routeChanged() {
        main.removeCallbacks(changed)
        main.post(changed)
    }

    fun effectChanged() = routeChanged()

    private fun effectWithControl(): AudioEffect? =
        sequenceOf(primaryEffect(), lastHandle.get()).firstOrNull {
            it != null && runCatching { it.hasControl() }.getOrDefault(false)
        }

    private fun reconcile() {
        main.removeCallbacks(retry)
        val off = runCatching {
            preferences.getBoolean(SPEAKER_OFF, false) && audio.mode == AudioManager.MODE_NORMAL &&
                audio.getAudioDevicesForAttributes(MEDIA).let { devices ->
                    devices.isNotEmpty() && devices.all { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                }
        }.getOrDefault(false)
        forceOff = off
        val ready = runCatching {
            if (off) {
                val effect = effectWithControl()
                val dapReady = effect != null && (!effect.enabled || effect.setEnabled(false).let {
                    if (it == AudioEffect.SUCCESS) noteSuppressed()
                    it == AudioEffect.SUCCESS && !effect.enabled
                })
                spatial?.disable()
                dapReady
            } else {
                releaseOverrides()
            }
        }.onFailure { Log.w(TAG, "Could not apply speaker rule", it) }.getOrDefault(false)
        val report = if (off) {
            if (ready) "Speaker DAP off" else "Speaker DAP awaiting effect control"
        } else {
            if (ready) "Dolby follows DAX settings" else "Waiting to restore DAX settings"
        }
        if (lastReport != report) {
            Log.i(TAG, report)
            lastReport = report
        }
        if (!ready && attemptsLeft-- > 0) main.postDelayed(retry, 200L)
    }

    private fun releaseOverrides(): Boolean {
        if (!dapSuppressed && spatial?.hasOverride() != true) return true
        val effect = effectWithControl() ?: return false
        val enabled = daxEnabled(effect)
        if (dapSuppressed && enabled && !effect.enabled) {
            if (effect.setEnabled(true) != AudioEffect.SUCCESS || !effect.enabled) return false
        }
        dapSuppressed = false
        spatial?.restore(enabled && profile(effect) == 4)
        return true
    }
}

private class SpeakerSpatializer(private val spatializer: Spatializer) {
    private val type = Spatializer::class.java
    private val attributes = Class.forName("android.media.AudioDeviceAttributes")
    private val deviceType = attributes.getMethod("getType")
    private val compatible = type.getMethod("getCompatibleAudioDevices")
    private val remove = type.getMethod("removeCompatibleAudioDevice", attributes)
    private val add = type.getMethod("addCompatibleAudioDevice", attributes)
    private val removed = linkedSetOf<Any>()

    fun hasOverride(): Boolean = removed.isNotEmpty()

    fun disable() {
        if (spatializer.immersiveAudioLevel == Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE) return
        val devices = (compatible.invoke(spatializer) as? List<*>).orEmpty()
        for (device in devices.filterNotNull()) {
            if (!attributes.isInstance(device) || deviceType.invoke(device) != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) continue
            removed += device
            remove.invoke(spatializer, device)
        }
    }

    fun restore(wantsSpatial: Boolean) {
        if (wantsSpatial) removed.forEach { add.invoke(spatializer, it) }
        removed.clear()
    }
}
