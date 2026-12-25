package net.ryuya_dev.speakersoundtools

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import io.github.libxposed.service.XposedService
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Properties
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.luckypray.dexkit.DexKitBridge

/** 停止を要求したワーカーはロックを持たずに待ち、割り込み状態を呼び出し元へ引き継ぐ。 */
internal fun ExecutorService.awaitStopped(timeoutMs: Long): Boolean {
    if (isTerminated) return true
    return try {
        awaitTermination(timeoutMs, TimeUnit.MILLISECONDS) && isTerminated
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }
}

/**
 * 機能ごとに DexKit で Dolby UI のシンボルを解決し、APK 指紋・OS・版ごとに永続キャッシュする。
 * ホストプロセスでは RemotePreferences への書き込みを行わず、ホスト自身の DE ストレージファイルへ
 * 原子書込（fd.sync）する。キャッシュミス時のスキャンはバックグラウンドで 1 回のみ実行する。
 */
internal object DexFeatureCache {
    private const val TAG = "SpeakerSoundTools"
    internal const val SCHEMA = 2
    internal const val PREFS_NAME = "speaker_sound_dex_cache"
    internal const val CACHE_FILE_NAME = "dex_feature_cache.properties"
    internal const val FEATURE_SPEAKER_TOGGLE = "dolby_speaker_toggle"
    internal const val FEATURE_ADVANCED_PROFILES = "dolby_advanced_profiles"

    private const val KEY_FINGERPRINT = "dexkit:fp"
    private const val KEY_SPEAKER_DATA = "dexkit:$FEATURE_SPEAKER_TOGGLE:data"
    private const val KEY_PROFILES_DATA = "dexkit:$FEATURE_ADVANCED_PROFILES:data"

    internal val speakerKeys = setOf(
        "providerClass", "providerMethod", "settingsClass", "settingsMethod", "audioRepoClass",
        "audioContextField", "setAlwaysActiveMethod", "setMotoAudioMethod", "audioConstsClass",
    )
    internal val profileKeys = setOf(
        "persistentSettingsClass", "disableMonoMethod", "devDebugMethod", "presetsClass",
        "onDebugModeChangedMethod", "deviceRepoClass", "deviceClass", "defaultActiveProfileMethod",
    )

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

    /** 解決対象のホスト APK 情報。 */
    internal data class ApkTarget(
        val sourceDir: String,
        val splitSourceDirs: List<String> = emptyList(),
        val hostVersionCode: Long = 0L,
    ) {
        /** ベース APK と全 split APK の正規化パス一覧。 */
        fun allApkPaths(): List<String> =
            (listOf(sourceDir) + splitSourceDirs)
                .filter { it.isNotBlank() }
                .distinct()
                .sorted()
    }

    /** 2 機能分の解決済みシンボル束。 */
    internal data class ResolvedFeatures(
        val speakerToggle: SpeakerToggleSymbols,
        val advancedProfiles: AdvancedProfileSymbols,
        val fromCache: Boolean,
    )

    /** ネイティブライブラリ探索結果の読み込み種別。 */
    internal sealed class NativeLoadCandidate {
        data class AbsolutePath(val path: String) : NativeLoadCandidate()
        data class LibraryName(val name: String) : NativeLoadCandidate()
    }

    /** 1 回の DexKitBridge 生成を遅延実行し、複数機能のスキャンで共有するラッパー。 */
    internal class LazyBridge(
        private val apkPath: String,
        private val factory: (String) -> DexKitBridge = { path -> DexKitBridge.create(path) },
    ) : Closeable {
        private var instance: DexKitBridge? = null

        /** 初回呼び出し時にのみ DexKitBridge を生成して返す。 */
        fun obtain(): DexKitBridge {
            instance?.let { return it }
            val created = factory(apkPath)
            try {
                created.setThreadNum(2)
            } catch (error: Throwable) {
                runCatching { created.close() }
                throw error
            }
            instance = created
            return created
        }

        override fun close() {
            val current = instance
            instance = null
            if (current != null) {
                runCatching { current.close() }
            }
        }
    }

    @Volatile private var moduleNativeLibDir: String? = null
    @Volatile private var moduleSourceDir: String? = null
    @Volatile private var nativeLoaded = false

    private val scanLock = Any()
    private val pendingScans = mutableMapOf<String, (ResolvedFeatures) -> Unit>()
    private var backgroundScanner: ThreadPoolExecutor? = null
    private var scannerRetired = false

    private fun obtainBackgroundScannerLocked(): ThreadPoolExecutor {
        check(!scannerRetired)
        backgroundScanner?.takeUnless { it.isShutdown }?.let { return it }
        return ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, LinkedBlockingQueue()) { runnable ->
            Thread(runnable, "SpeakerSoundTools-DexKit").apply { isDaemon = true }
        }.apply {
            allowCoreThreadTimeOut(true)
            backgroundScanner = this
        }
    }

    /** 退避に失敗したときは同じワーカーの終了を再確認できるよう参照を残す。 */
    internal fun shutdownBackgroundScanner(timeoutMs: Long = 1_000L): Boolean {
        val executor = synchronized(scanLock) {
            scannerRetired = true
            pendingScans.clear()
            backgroundScanner ?: return true
        }
        executor.shutdownNow()
        if (!executor.awaitStopped(timeoutMs)) return false
        synchronized(scanLock) {
            if (backgroundScanner === executor) backgroundScanner = null
        }
        return true
    }

    /** 同じクラスローダーを共有する単体テストで次世代の初期状態を再現する。 */
    internal fun resetBackgroundScannerForTest() = synchronized(scanLock) {
        check(backgroundScanner == null)
        scannerRetired = false
    }

    internal fun obtainBackgroundScannerForTest(): ThreadPoolExecutor =
        synchronized(scanLock) { obtainBackgroundScannerLocked() }

    internal fun currentBackgroundScannerForTest(): ThreadPoolExecutor? =
        synchronized(scanLock) { backgroundScanner }

    /** モジュール自身の ApplicationInfo からネイティブライブラリ探索元を設定する。 */
    internal fun configureModule(moduleInfo: ApplicationInfo?) {
        if (moduleInfo == null) return
        moduleNativeLibDir = moduleInfo.nativeLibraryDir
        moduleSourceDir = moduleInfo.sourceDir
    }

    /** スピーカー切替の既定シンボルを返す。 */
    internal fun defaultSpeakerToggle(): SpeakerToggleSymbols = SpeakerToggleSymbols(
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

    /** 詳細プロファイル解放の既定シンボルを返す。 */
    internal fun defaultAdvancedProfiles(): AdvancedProfileSymbols = AdvancedProfileSymbols(
        persistentSettingsClass = "$DOLBY_UI.DsPersistentSettings",
        disableMonoMethod = "disableProfilesForMonoSpeakers",
        devDebugMethod = "isDevDebugModeActive",
        presetsClass = "$DOLBY_UI.ui.settings.MotoFragProfilePresets",
        onDebugModeChangedMethod = "onDebugModeChanged",
        deviceRepoClass = "$DOLBY_UI.core.repository.DeviceSettingsRepository",
        deviceClass = "$DOLBY_UI.data.Device",
        defaultActiveProfileMethod = "getDefaultActiveProfile",
    )

    /** 既定シンボル束を返す。 */
    internal fun defaultFeatures(): ResolvedFeatures = ResolvedFeatures(
        speakerToggle = defaultSpeakerToggle(),
        advancedProfiles = defaultAdvancedProfiles(),
        fromCache = false,
    )

    /**
     * スキーマ版・モジュール版・OS ビルド指紋・SDK レベル・ホスト APK 版・
     * 全 APK（ベース＋split）のパス/サイズ/更新時刻を含むキャッシュ指紋を生成する。
     */
    internal fun buildFingerprint(
        target: ApkTarget,
        moduleVersion: Int = BuildConfig.VERSION_CODE,
        osFingerprint: String = safeBuildFingerprint(),
        sdkInt: Int = safeSdkInt(),
    ): String {
        val apkEntries = target.allApkPaths().joinToString(";") { path ->
            val file = File(path)
            "$path:${file.length()}:${file.lastModified()}"
        }
        return "s$SCHEMA|mv$moduleVersion|sdk$sdkInt|os$osFingerprint|hv${target.hostVersionCode}|apks=$apkEntries"
    }

    /**
     * moduleApplicationInfo ベースの 3 段ロード候補を構築する。
     * 1. 展開済みの nativeLibraryDir/libdexkit.so
     * 2. ZipFile(sourceDir) 内の STORED エントリ sourceDir!/lib/$abi/libdexkit.so
     * 3. 標準の System.loadLibrary("dexkit")
     */
    internal fun resolveNativeLoadCandidates(
        nativeLibraryDir: String?,
        sourceDir: String?,
        supportedAbis: List<String>,
    ): List<NativeLoadCandidate> {
        val candidates = mutableListOf<NativeLoadCandidate>()
        if (!nativeLibraryDir.isNullOrBlank()) {
            val extracted = File(nativeLibraryDir, "libdexkit.so")
            if (extracted.isFile) {
                candidates += NativeLoadCandidate.AbsolutePath(extracted.absolutePath)
            }
        }
        if (!sourceDir.isNullOrBlank()) {
            val apkFile = File(sourceDir)
            if (apkFile.isFile) {
                runCatching {
                    ZipFile(apkFile).use { zip ->
                        for (abi in supportedAbis) {
                            if (abi.isBlank()) continue
                            val entryPath = "lib/$abi/libdexkit.so"
                            val entry = zip.getEntry(entryPath)
                            if (entry != null && entry.method == ZipEntry.STORED && entry.size > 0L) {
                                candidates += NativeLoadCandidate.AbsolutePath("${apkFile.absolutePath}!/$entryPath")
                            }
                        }
                    }
                }
            }
        }
        candidates += NativeLoadCandidate.LibraryName("dexkit")
        return candidates
    }

    /** 3 段フォールバックで libdexkit.so をロードする。失敗時は次回再試行できるよう状態を固定しない。 */
    @Synchronized
    internal fun ensureNativeLoaded(
        nativeLibraryDir: String? = moduleNativeLibDir,
        sourceDir: String? = moduleSourceDir,
        supportedAbis: List<String> = safeSupportedAbis(),
        absoluteLoader: (String) -> Unit = { path -> System.load(path) },
        libraryLoader: (String) -> Unit = { name -> System.loadLibrary(name) },
    ) {
        if (nativeLoaded) return
        val candidates = resolveNativeLoadCandidates(nativeLibraryDir, sourceDir, supportedAbis)
        var lastError: Throwable? = null
        for (candidate in candidates) {
            val loaded = runCatching {
                when (candidate) {
                    is NativeLoadCandidate.AbsolutePath -> absoluteLoader(candidate.path)
                    is NativeLoadCandidate.LibraryName -> libraryLoader(candidate.name)
                }
            }.onFailure { error ->
                lastError = error
            }.isSuccess
            if (loaded) {
                nativeLoaded = true
                return
            }
        }
        throw lastError ?: UnsatisfiedLinkError("Unable to load libdexkit.so")
    }

    /**
     * ホスト側同期パス: DE ストレージファイルまたは読み取り専用 RemotePreferences からキャッシュを読む。
     * キャッシュミス時は null を返し、メインスレッドで DexKit を起動しない。
     */
    internal fun readCachedFeatures(
        cacheFile: File?,
        remotePrefs: SharedPreferences?,
        fingerprint: String,
    ): ResolvedFeatures? {
        if (cacheFile != null) {
            readBundleFromFile(cacheFile, fingerprint)?.let { return it }
        }
        if (remotePrefs != null) {
            readBundleFromPrefs(remotePrefs, fingerprint)?.let { return it }
        }
        return null
    }

    /**
     * キャッシュミス時にバックグラウンドスレッドで 1 回の LazyBridge 生成により 2 機能をまとめて解析し、
     * ホスト DE ストレージファイルへ原子書込（fd.sync）したうえでコールバックを通知する。
     */
    internal fun resolveAllInBackground(
        target: ApkTarget,
        cacheFile: File?,
        fingerprint: String = buildFingerprint(target),
        ignoreCache: Boolean = false,
        scan: (ApkTarget) -> ScanMaps? = ::scanAllWithLazyBridge,
        onResolved: (ResolvedFeatures) -> Unit,
    ) {
        synchronized(scanLock) {
            if (scannerRetired) return
            // 同じ APK の解析中にセッションが再構築された場合は、最新の通知先にだけ結果を渡す。
            if (pendingScans.put(fingerprint, onResolved) != null) return
            try {
                val executor = obtainBackgroundScannerLocked()
                executor.execute {
                    val features = runCatching {
                        resolveInWorker(target, cacheFile, fingerprint, ignoreCache, scan)
                    }.onFailure { logWarn("DexKit worker failed", it) }.getOrNull()
                    val notify = synchronized(scanLock) {
                        if (scannerRetired || backgroundScanner !== executor) return@execute
                        pendingScans.remove(fingerprint)
                    }
                    if (features != null && !Thread.currentThread().isInterrupted) notify?.invoke(features)
                }
            } catch (error: Throwable) {
                pendingScans.remove(fingerprint)
                logWarn("Could not schedule DexKit scan", error)
            }
        }
    }

    private fun resolveInWorker(
        target: ApkTarget,
        cacheFile: File?,
        fingerprint: String,
        ignoreCache: Boolean,
        scan: (ApkTarget) -> ScanMaps?,
    ): ResolvedFeatures? {
        // フックに失敗したキャッシュは再利用しない。
        if (!ignoreCache && cacheFile != null) readBundleFromFile(cacheFile, fingerprint)?.let { return it }
        if (Thread.currentThread().isInterrupted) return null
        val scanned = scan(target) ?: return null
        if (Thread.currentThread().isInterrupted) return null
        if (cacheFile != null) {
            writeBundleToFile(cacheFile, fingerprint, scanned.speakerMap, scanned.profileMap)
        }
        logInfo("DexKit resolved 2 features in background for hv=${target.hostVersionCode}")
        return toResolvedFeatures(scanned.speakerMap, scanned.profileMap, fromCache = false)
    }

    /**
     * モジュールアプリ側（SoundToolsApp）から対象 Dolby UI を事前スキャンし、
     * RemotePreferences へ同期 commit() でキャッシュを書き込む。
     */
    internal fun warmupFromApp(context: Context, service: XposedService, isCurrent: () -> Boolean): Boolean {
        if (!isCurrent()) return false
        configureModule(context.applicationInfo)
        val pkgInfo = runCatching {
            context.packageManager.getPackageInfo(DOLBY_UI, PackageManager.PackageInfoFlags.of(0L))
        }.getOrNull() ?: return false
        val appInfo = pkgInfo.applicationInfo ?: return false
        val sourceDir = appInfo.sourceDir ?: return false
        val target = ApkTarget(
            sourceDir = sourceDir,
            splitSourceDirs = appInfo.splitSourceDirs?.filterNotNull().orEmpty(),
            hostVersionCode = pkgInfo.longVersionCode,
        )
        val fingerprint = buildFingerprint(target)
        val prefs = runCatching { service.getRemotePreferences(PREFS_NAME) }.getOrNull() ?: return false
        if (readBundleFromPrefs(prefs, fingerprint) != null) return true

        if (Thread.currentThread().isInterrupted || !isCurrent()) return false
        val scanned = scanAllWithLazyBridge(target) ?: return false
        if (Thread.currentThread().isInterrupted || !isCurrent()) return false
        val committed = runCatching {
            prefs.edit()
                .putString(KEY_FINGERPRINT, fingerprint)
                .putString(KEY_SPEAKER_DATA, encodeMap(scanned.speakerMap))
                .putString(KEY_PROFILES_DATA, encodeMap(scanned.profileMap))
                .commit()
        }.getOrDefault(false)
        if (committed) {
            logInfo("DexKit warmup committed for hv=${target.hostVersionCode}")
        } else {
            logWarn("DexKit warmup commit failed for hv=${target.hostVersionCode}", null)
        }
        return committed
    }

    internal fun encodeMap(values: Map<String, String>): String =
        values.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}=${it.value}" }

    internal fun decodeMap(raw: String?, requiredKeys: Set<String>): Map<String, String>? {
        if (raw.isNullOrBlank()) return null
        val out = LinkedHashMap<String, String>()
        for (line in raw.lineSequence()) {
            val idx = line.indexOf('=')
            if (idx <= 0) return null
            val key = line.substring(0, idx)
            val value = line.substring(idx + 1)
            if (value.isBlank() || out.put(key, value) != null) return null
        }
        return out.takeIf { it.keys.containsAll(requiredKeys) }
    }

    internal fun readBundleFromFile(file: File, expectedFingerprint: String): ResolvedFeatures? {
        if (!file.isFile || !file.canRead()) return null
        return runCatching {
            val props = Properties()
            FileInputStream(file).use { props.load(it) }
            if (props.getProperty(KEY_FINGERPRINT) != expectedFingerprint) return null
            val speakerMap = decodeMap(props.getProperty(KEY_SPEAKER_DATA), speakerKeys) ?: return null
            val profileMap = decodeMap(props.getProperty(KEY_PROFILES_DATA), profileKeys) ?: return null
            toResolvedFeatures(speakerMap, profileMap, fromCache = true)
        }.onFailure { error ->
            logWarn("DexKit cache read failed: ${file.path}", error)
        }.getOrNull()
    }

    internal fun writeBundleToFile(
        file: File,
        fingerprint: String,
        speakerMap: Map<String, String>,
        profileMap: Map<String, String>,
    ): Boolean = runCatching {
        val parent = file.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
            logWarn("DexKit cache failed to create dir: ${parent.path}", null)
            return false
        }
        val props = Properties().apply {
            setProperty(KEY_FINGERPRINT, fingerprint)
            setProperty(KEY_SPEAKER_DATA, encodeMap(speakerMap))
            setProperty(KEY_PROFILES_DATA, encodeMap(profileMap))
        }
        val temp = File(parent, "${file.name}.tmp")
        FileOutputStream(temp).use { out ->
            props.store(out, "SpeakerSoundTools DexFeatureCache")
            out.flush()
            out.fd.sync()
        }
        if (!temp.renameTo(file)) {
            temp.delete()
            logWarn("DexKit cache atomic rename failed: ${file.path}", null)
            return false
        }
        true
    }.getOrElse { error ->
        logWarn("DexKit cache write failed: ${file.path}", error)
        false
    }

    internal fun readBundleFromPrefs(prefs: SharedPreferences, expectedFingerprint: String): ResolvedFeatures? =
        runCatching {
            if (prefs.getString(KEY_FINGERPRINT, null) != expectedFingerprint) return null
            val speakerMap = decodeMap(prefs.getString(KEY_SPEAKER_DATA, null), speakerKeys) ?: return null
            val profileMap = decodeMap(prefs.getString(KEY_PROFILES_DATA, null), profileKeys) ?: return null
            toResolvedFeatures(speakerMap, profileMap, fromCache = true)
        }.getOrNull()

    internal data class ScanMaps(
        val speakerMap: Map<String, String>,
        val profileMap: Map<String, String>,
    )

    internal fun scanAllWithLazyBridge(target: ApkTarget): ScanMaps? {
        if (target.sourceDir.isBlank()) return null
        return runCatching {
            ensureNativeLoaded()
            LazyBridge(target.sourceDir).use { lazyBridge ->
                val bridge = lazyBridge.obtain()
                if (Thread.currentThread().isInterrupted) return null
                val speakerMap = scanSpeakerToggle(bridge, defaultSpeakerToggle())
                if (Thread.currentThread().isInterrupted) return null
                val profileMap = scanAdvancedProfiles(bridge, defaultAdvancedProfiles())
                ScanMaps(speakerMap, profileMap)
            }
        }.onFailure { error ->
            logWarn("DexKit scan failed: ${error.javaClass.simpleName}", error)
        }.getOrNull()
    }

    internal fun toResolvedFeatures(
        speakerMap: Map<String, String>,
        profileMap: Map<String, String>,
        fromCache: Boolean,
    ): ResolvedFeatures {
        val speakerFallback = defaultSpeakerToggle()
        val profileFallback = defaultAdvancedProfiles()
        return ResolvedFeatures(
            speakerToggle = SpeakerToggleSymbols(
                providerClass = speakerMap["providerClass"] ?: speakerFallback.providerClass,
                providerMethod = speakerMap["providerMethod"] ?: speakerFallback.providerMethod,
                settingsClass = speakerMap["settingsClass"] ?: speakerFallback.settingsClass,
                settingsMethod = speakerMap["settingsMethod"] ?: speakerFallback.settingsMethod,
                audioRepoClass = speakerMap["audioRepoClass"] ?: speakerFallback.audioRepoClass,
                audioContextField = speakerMap["audioContextField"] ?: speakerFallback.audioContextField,
                setAlwaysActiveMethod = speakerMap["setAlwaysActiveMethod"] ?: speakerFallback.setAlwaysActiveMethod,
                setMotoAudioMethod = speakerMap["setMotoAudioMethod"] ?: speakerFallback.setMotoAudioMethod,
                audioConstsClass = speakerMap["audioConstsClass"] ?: speakerFallback.audioConstsClass,
            ),
            advancedProfiles = AdvancedProfileSymbols(
                persistentSettingsClass = profileMap["persistentSettingsClass"] ?: profileFallback.persistentSettingsClass,
                disableMonoMethod = profileMap["disableMonoMethod"] ?: profileFallback.disableMonoMethod,
                devDebugMethod = profileMap["devDebugMethod"] ?: profileFallback.devDebugMethod,
                presetsClass = profileMap["presetsClass"] ?: profileFallback.presetsClass,
                onDebugModeChangedMethod = profileMap["onDebugModeChangedMethod"] ?: profileFallback.onDebugModeChangedMethod,
                deviceRepoClass = profileMap["deviceRepoClass"] ?: profileFallback.deviceRepoClass,
                deviceClass = profileMap["deviceClass"] ?: profileFallback.deviceClass,
                defaultActiveProfileMethod = profileMap["defaultActiveProfileMethod"] ?: profileFallback.defaultActiveProfileMethod,
            ),
            fromCache = fromCache,
        )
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

    /** テスト用にロード済みフラグをリセットする。 */
    internal fun resetNativeLoadedForTest() {
        nativeLoaded = false
    }

    private fun safeBuildFingerprint(): String =
        runCatching { Build.FINGERPRINT ?: "" }.getOrDefault("")

    private fun safeSdkInt(): Int =
        runCatching { Build.VERSION.SDK_INT }.getOrDefault(0)

    private fun safeSupportedAbis(): List<String> =
        runCatching { Build.SUPPORTED_ABIS?.toList().orEmpty() }.getOrDefault(emptyList())

    private fun logInfo(message: String) {
        runCatching { Log.i(TAG, message) }
    }

    private fun logWarn(message: String, error: Throwable?) {
        runCatching {
            if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
        }
    }
}
