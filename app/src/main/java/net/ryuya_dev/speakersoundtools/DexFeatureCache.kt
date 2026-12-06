package net.ryuya_dev.speakersoundtools

import android.content.SharedPreferences
import android.util.Log
import org.luckypray.dexkit.DexKitBridge
import java.io.File

/**
 * 機能ごとに DexKit で Dolby UI のシンボルを解決し、APK の指紋＋モジュール版ごとに永続キャッシュする。
 */
internal object DexFeatureCache {
    private const val TAG = "SpeakerSoundTools"
    private const val SCHEMA = 1
    internal const val FEATURE_SPEAKER_TOGGLE = "dolby_speaker_toggle"
    internal const val FEATURE_ADVANCED_PROFILES = "dolby_advanced_profiles"

    /** スピーカー手動切替フック用シンボル群。 */
    data class SpeakerToggleSymbols(
        val providerClass: String,
        val providerMethod: String,
        val settingsClass: String,
        val settingsMethod: String,
        val audioRepoClass: String,
        val audioContextField: String,
        val setAlwaysActiveMethod: String,
        val setMotoAudioMethod: String,
        val audioConstsClass: String,
    )

    /** モノラルスピーカー詳細プロファイル解放フック用シンボル群。 */
    data class AdvancedProfileSymbols(
        val persistentSettingsClass: String,
        val disableMonoMethod: String,
        val devDebugMethod: String,
        val presetsClass: String,
        val onDebugModeChangedMethod: String,
        val deviceRepoClass: String,
        val deviceClass: String,
        val defaultActiveProfileMethod: String,
    )

    internal fun buildFingerprint(apkPath: String, moduleVersion: Int = BuildConfig.VERSION_CODE): String {
        val file = File(apkPath)
        return "s$SCHEMA:v$moduleVersion:${file.length()}:${file.lastModified()}"
    }

    /** スピーカー手動切替機能のシンボルをキャッシュまたは機能別 DexKit で解決する。 */
    fun resolveSpeakerToggle(
        apkPath: String?,
        prefs: SharedPreferences,
    ): SpeakerToggleSymbols {
        val fallback = SpeakerToggleSymbols(
            providerClass = "$DOLBY_UI.core.preference.PreferenceProvider",
            providerMethod = "getDolbyAlwaysOnForLoudspeaker",
            settingsClass = "$DOLBY_UI.DsDolbySettings",
            settingsMethod = "isDolbyAlwaysActiveFeatureEnabled",
            audioRepoClass = "$DOLBY_UI.core.repository.AudioRepository",
            audioContextField = "context",
            setAlwaysActiveMethod = "setDolbyAlwaysActiveForInternalSpeakers",
            setMotoAudioMethod = "setMotoAudioEnabled",
            audioConstsClass = "$DOLBY_UI.audio.AudioConsts",
        )
        if (apkPath.isNullOrBlank()) return fallback
        val cached = readOrScan(apkPath, prefs, FEATURE_SPEAKER_TOGGLE) { bridge ->
            scanSpeakerToggle(bridge, fallback)
        } ?: return fallback
        return SpeakerToggleSymbols(
            providerClass = cached["providerClass"] ?: fallback.providerClass,
            providerMethod = cached["providerMethod"] ?: fallback.providerMethod,
            settingsClass = cached["settingsClass"] ?: fallback.settingsClass,
            settingsMethod = cached["settingsMethod"] ?: fallback.settingsMethod,
            audioRepoClass = cached["audioRepoClass"] ?: fallback.audioRepoClass,
            audioContextField = cached["audioContextField"] ?: fallback.audioContextField,
            setAlwaysActiveMethod = cached["setAlwaysActiveMethod"] ?: fallback.setAlwaysActiveMethod,
            setMotoAudioMethod = cached["setMotoAudioMethod"] ?: fallback.setMotoAudioMethod,
            audioConstsClass = cached["audioConstsClass"] ?: fallback.audioConstsClass,
        )
    }

    /** 詳細プロファイル解放機能のシンボルをキャッシュまたは機能別 DexKit で解決する。 */
    fun resolveAdvancedProfiles(
        apkPath: String?,
        prefs: SharedPreferences,
    ): AdvancedProfileSymbols {
        val fallback = AdvancedProfileSymbols(
            persistentSettingsClass = "$DOLBY_UI.DsPersistentSettings",
            disableMonoMethod = "disableProfilesForMonoSpeakers",
            devDebugMethod = "isDevDebugModeActive",
            presetsClass = "$DOLBY_UI.ui.settings.MotoFragProfilePresets",
            onDebugModeChangedMethod = "onDebugModeChanged",
            deviceRepoClass = "$DOLBY_UI.core.repository.DeviceSettingsRepository",
            deviceClass = "$DOLBY_UI.data.Device",
            defaultActiveProfileMethod = "getDefaultActiveProfile",
        )
        if (apkPath.isNullOrBlank()) return fallback
        val cached = readOrScan(apkPath, prefs, FEATURE_ADVANCED_PROFILES) { bridge ->
            scanAdvancedProfiles(bridge, fallback)
        } ?: return fallback
        return AdvancedProfileSymbols(
            persistentSettingsClass = cached["persistentSettingsClass"] ?: fallback.persistentSettingsClass,
            disableMonoMethod = cached["disableMonoMethod"] ?: fallback.disableMonoMethod,
            devDebugMethod = cached["devDebugMethod"] ?: fallback.devDebugMethod,
            presetsClass = cached["presetsClass"] ?: fallback.presetsClass,
            onDebugModeChangedMethod = cached["onDebugModeChangedMethod"] ?: fallback.onDebugModeChangedMethod,
            deviceRepoClass = cached["deviceRepoClass"] ?: fallback.deviceRepoClass,
            deviceClass = cached["deviceClass"] ?: fallback.deviceClass,
            defaultActiveProfileMethod = cached["defaultActiveProfileMethod"] ?: fallback.defaultActiveProfileMethod,
        )
    }

    internal fun encodeMap(values: Map<String, String>): String =
        values.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}=${it.value}" }

    internal fun decodeMap(raw: String?): Map<String, String>? {
        if (raw.isNullOrBlank()) return null
        val out = LinkedHashMap<String, String>()
        for (line in raw.lineSequence()) {
            val idx = line.indexOf('=')
            if (idx <= 0) continue
            out[line.substring(0, idx)] = line.substring(idx + 1)
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private fun readOrScan(
        apkPath: String,
        prefs: SharedPreferences,
        feature: String,
        scanner: (DexKitBridge) -> Map<String, String>,
    ): Map<String, String>? {
        val fpKey = "dexkit:$feature:fp"
        val dataKey = "dexkit:$feature:data"
        val fp = buildFingerprint(apkPath)
        if (prefs.getString(fpKey, null) == fp) {
            decodeMap(prefs.getString(dataKey, null))?.let { return it }
        }
        return runCatching {
            System.loadLibrary("dexkit")
            DexKitBridge.create(apkPath).use { bridge ->
                val resolved = scanner(bridge)
                prefs.edit()
                    .putString(fpKey, fp)
                    .putString(dataKey, encodeMap(resolved))
                    .apply()
                Log.i(TAG, "DexKit resolved feature=$feature entries=${resolved.size}")
                resolved
            }
        }.onFailure {
            Log.w(TAG, "DexKit scan fallback for feature=$feature: ${it.javaClass.simpleName}")
        }.getOrNull()
    }

    private fun scanSpeakerToggle(
        bridge: DexKitBridge,
        fallback: SpeakerToggleSymbols,
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val providerMethod = bridge.findMethod {
            searchPackages(DOLBY_UI)
            matcher {
                name = fallback.providerMethod
                returnType = "boolean"
                paramCount = 0
            }
        }.singleOrNull()
        out["providerClass"] = providerMethod?.declaredClassName ?: fallback.providerClass
        out["providerMethod"] = providerMethod?.name ?: fallback.providerMethod

        val settingsMethod = bridge.findMethod {
            searchPackages(DOLBY_UI)
            matcher {
                name = fallback.settingsMethod
                returnType = "boolean"
                paramTypes("android.content.Context")
            }
        }.singleOrNull()
        out["settingsClass"] = settingsMethod?.declaredClassName ?: fallback.settingsClass
        out["settingsMethod"] = settingsMethod?.name ?: fallback.settingsMethod

        val setAlwaysActive = bridge.findMethod {
            searchPackages(DOLBY_UI)
            matcher {
                name = fallback.setAlwaysActiveMethod
                paramTypes("android.content.Context", "boolean")
            }
        }.singleOrNull()
        val setMotoAudio = bridge.findMethod {
            searchPackages(DOLBY_UI)
            matcher {
                name = fallback.setMotoAudioMethod
                paramTypes("boolean")
            }
        }.singleOrNull()
        out["audioRepoClass"] = setAlwaysActive?.declaredClassName
            ?: setMotoAudio?.declaredClassName
            ?: fallback.audioRepoClass
        out["setAlwaysActiveMethod"] = setAlwaysActive?.name ?: fallback.setAlwaysActiveMethod
        out["setMotoAudioMethod"] = setMotoAudio?.name ?: fallback.setMotoAudioMethod
        out["audioContextField"] = fallback.audioContextField

        val constsClass = bridge.findClass {
            searchPackages(DOLBY_UI)
            matcher {
                fields {
                    add { name = "SHARED_PREFERENCES_AUDIO"; type = "java.lang.String" }
                    add { name = "KEY_DOLBY_ACTIVE_MODE_PREVIOUS_STATE"; type = "java.lang.String" }
                }
            }
        }.singleOrNull()
        out["audioConstsClass"] = constsClass?.name ?: fallback.audioConstsClass
        return out
    }

    private fun scanAdvancedProfiles(
        bridge: DexKitBridge,
        fallback: AdvancedProfileSymbols,
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val disableMono = bridge.findMethod {
            searchPackages(DOLBY_UI)
            matcher {
                name = fallback.disableMonoMethod
                returnType = "boolean"
                paramTypes("android.content.Context")
            }
        }.singleOrNull()
        val devDebug = bridge.findMethod {
            searchPackages(DOLBY_UI)
            matcher {
                name = fallback.devDebugMethod
                returnType = "boolean"
                paramTypes("android.content.Context")
            }
        }.singleOrNull()
        out["persistentSettingsClass"] = disableMono?.declaredClassName
            ?: devDebug?.declaredClassName
            ?: fallback.persistentSettingsClass
        out["disableMonoMethod"] = disableMono?.name ?: fallback.disableMonoMethod
        out["devDebugMethod"] = devDebug?.name ?: fallback.devDebugMethod

        val onDebugChanged = bridge.findMethod {
            searchPackages(DOLBY_UI)
            matcher {
                name = fallback.onDebugModeChangedMethod
                paramTypes("boolean")
            }
        }.singleOrNull()
        out["presetsClass"] = onDebugChanged?.declaredClassName ?: fallback.presetsClass
        out["onDebugModeChangedMethod"] = onDebugChanged?.name ?: fallback.onDebugModeChangedMethod

        val defaultProfile = bridge.findMethod {
            searchPackages(DOLBY_UI)
            matcher {
                name = fallback.defaultActiveProfileMethod
                paramCount = 1
            }
        }.singleOrNull()
        out["deviceRepoClass"] = defaultProfile?.declaredClassName ?: fallback.deviceRepoClass
        out["deviceClass"] = defaultProfile?.paramTypeNames?.firstOrNull() ?: fallback.deviceClass
        out["defaultActiveProfileMethod"] = defaultProfile?.name ?: fallback.defaultActiveProfileMethod
        return out
    }
}
