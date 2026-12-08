package net.ryuya_dev.speakersoundtools

import android.content.SharedPreferences
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** SpeakerSoundTools の CrashGuard・GuardStatusProvider・DexFeatureCache を検証する単体テスト。 */
class CrashGuardAndDexFeatureTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    /** 書き込み可能かつ commit 回数を検証できるメモリ上の SharedPreferences。 */
    private class MemoryPrefs : SharedPreferences {
        val data = LinkedHashMap<String, Any?>()
        var commitCount = 0
        var applyCount = 0

        override fun getAll(): MutableMap<String, *> = data
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private var cleared = false
            override fun putString(key: String?, value: String?) = apply { pending[key!!] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = apply { pending[key!!] = value }
            override fun putLong(key: String?, value: Long) = apply { pending[key!!] = value }
            override fun putFloat(key: String?, value: Float) = apply { pending[key!!] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { pending[key!!] = value }
            override fun remove(key: String?) = apply { pending[key!!] = null }
            override fun clear() = apply { cleared = true }
            override fun commit(): Boolean {
                commitCount++
                flush()
                return true
            }

            override fun apply() {
                applyCount++
                flush()
            }

            private fun flush() {
                if (cleared) data.clear()
                for ((k, v) in pending) {
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    /** libxposed API 102 ホスト側の読み取り専用 RemotePreferences を再現するモック。 */
    private class ReadOnlyRemotePrefs(private val backing: Map<String, Any?>) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(backing)
        override fun getString(key: String?, defValue: String?): String? = backing[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = backing[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = backing[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = backing[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = backing[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = backing.containsKey(key)
        override fun edit(): SharedPreferences.Editor {
            throw UnsupportedOperationException("RemotePreferences is read-only in host process")
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    @Test
    fun crashGuardBlocksAfterThreeIncompleteStartsAndAutoResetsOnModuleHostOrOsChange() {
        val stateFile = File(tempFolder.newFolder("de_host"), CrashGuard.STATE_FILE_NAME)
        val v1 = CrashGuard(
            stateFile = stateFile,
            moduleVersion = 12,
            hostVersionCode = 1001L,
            osFingerprint = "moto/fp1",
        )
        assertTrue(v1.enter().allowed)
        assertTrue(v1.enter().allowed)
        assertTrue(v1.enter().allowed)
        val blockedResult = v1.enter()
        assertFalse(blockedResult.allowed)
        assertTrue(blockedResult.state.blocked)
        assertTrue(v1.isBlocked())

        // モジュール更新で自動解除
        val moduleUpgraded = CrashGuard(
            stateFile = stateFile,
            moduleVersion = 13,
            hostVersionCode = 1001L,
            osFingerprint = "moto/fp1",
        )
        assertFalse(moduleUpgraded.isBlocked())
        assertTrue(moduleUpgraded.enter().allowed)

        // 再度ブロック状態にする
        val hostGuard = CrashGuard(
            stateFile = stateFile,
            moduleVersion = 13,
            hostVersionCode = 1001L,
            osFingerprint = "moto/fp1",
        )
        assertTrue(hostGuard.enter().allowed)
        assertTrue(hostGuard.enter().allowed)
        assertFalse(hostGuard.enter().allowed)
        assertTrue(hostGuard.isBlocked())

        // ホスト APK の longVersionCode 更新で自動解除
        val hostUpgraded = CrashGuard(
            stateFile = stateFile,
            moduleVersion = 13,
            hostVersionCode = 1002L,
            osFingerprint = "moto/fp1",
        )
        assertFalse(hostUpgraded.isBlocked())
        assertTrue(hostUpgraded.enter().allowed)

        // 再度ブロック状態にする
        assertTrue(hostUpgraded.enter().allowed)
        assertTrue(hostUpgraded.enter().allowed)
        assertFalse(hostUpgraded.enter().allowed)
        assertTrue(hostUpgraded.isBlocked())

        // OS Build.FINGERPRINT 更新で自動解除
        val osUpgraded = CrashGuard(
            stateFile = stateFile,
            moduleVersion = 13,
            hostVersionCode = 1002L,
            osFingerprint = "moto/fp2",
        )
        assertFalse(osUpgraded.isBlocked())
        assertTrue(osUpgraded.enter().allowed)
        osUpgraded.markHealthy()
        assertFalse(osUpgraded.isBlocked())
        assertTrue(osUpgraded.enter().allowed)
    }

    @Test
    fun crashGuardWorksWithReadOnlyRemotePrefsAndManualResetEpoch() {
        val stateFile = File(tempFolder.newFolder("de_host_ro"), CrashGuard.STATE_FILE_NAME)
        val appSideRemotePrefs = MemoryPrefs()

        fun hostReadOnlyPrefs() = ReadOnlyRemotePrefs(appSideRemotePrefs.data.toMap())

        val guard = CrashGuard(
            stateFile = stateFile,
            moduleVersion = 12,
            hostVersionCode = 2000L,
            osFingerprint = "moto/fp-ro",
        )
        // ホストは読み取り専用 RemotePreferences から resetEpoch のみ読み取り、例外を起こさずに動作する。
        repeat(3) {
            val epoch = CrashGuard.readResetEpoch(hostReadOnlyPrefs())
            assertTrue(guard.enter(epoch).allowed)
        }
        val blocked = guard.enter(CrashGuard.readResetEpoch(hostReadOnlyPrefs()))
        assertFalse(blocked.allowed)
        assertTrue(guard.isBlocked(CrashGuard.readResetEpoch(hostReadOnlyPrefs())))

        // GUI リセットは RemotePreferences の resetEpoch のみを同期 commit() する。
        val newEpoch = CrashGuard.bumpResetEpoch(appSideRemotePrefs, nowMs = 5_000L)
        assertNotNull(newEpoch)
        assertEquals(1, appSideRemotePrefs.commitCount)
        assertEquals(0, appSideRemotePrefs.applyCount)

        // ホスト側では新エポックによりブロックが解除され、以降の未完了起動も正しく記録される。
        val epochAfterReset = CrashGuard.readResetEpoch(hostReadOnlyPrefs())
        assertEquals(newEpoch, epochAfterReset)
        assertFalse(guard.isBlocked(epochAfterReset))
        assertTrue(guard.enter(epochAfterReset).allowed)
        // 解除直後の初回クラッシュが消えず、さらに 2 回の未完了起動後に再ブロックされることを確認。
        assertTrue(guard.enter(epochAfterReset).allowed)
        assertTrue(guard.enter(epochAfterReset).allowed)
        assertFalse(guard.enter(epochAfterReset).allowed)
    }

    @Test
    fun guardStatusProviderAuthorizesOnlySelfAndDolbyAppId() {
        assertTrue(GuardStatusProvider.isAuthorizedUid(callingUid = 10200, myUid = 10200, allowedPackageUid = 10300))
        assertTrue(GuardStatusProvider.isAuthorizedUid(callingUid = 10300, myUid = 10200, allowedPackageUid = 10300))
        // 複数ユーザー空間でも同一 appId なら許可
        assertTrue(GuardStatusProvider.isAuthorizedUid(callingUid = 110300, myUid = 10200, allowedPackageUid = 10300))
        // 無関係パッケージや取得不可時は拒否
        assertFalse(GuardStatusProvider.isAuthorizedUid(callingUid = 10400, myUid = 10200, allowedPackageUid = 10300))
        assertFalse(GuardStatusProvider.isAuthorizedUid(callingUid = 10300, myUid = 10200, allowedPackageUid = null))
    }

    @Test
    fun guardStatusStoreReflectsBlockAndAutoClearsOnVersionOrEpochChange() {
        val prefs = MemoryPrefs()
        val blocked = CrashGuard.State(
            moduleVersion = 12,
            hostVersionCode = 500L,
            osFingerprint = "moto/a",
            strikes = CrashGuard.MAX_STRIKES,
            inProgress = false,
            blocked = true,
            resetEpoch = 10L,
        )
        assertTrue(GuardStatusStore.saveToPrefs(prefs, blocked))
        val loaded = GuardStatusStore.readFromPrefs(prefs)
        assertTrue(
            CrashGuard.isEffectivelyBlocked(
                state = loaded,
                moduleVersion = 12,
                hostVersionCode = 500L,
                osFingerprint = "moto/a",
                resetEpoch = 10L,
            ),
        )
        assertFalse(
            CrashGuard.isEffectivelyBlocked(
                state = loaded,
                moduleVersion = 13,
                hostVersionCode = 500L,
                osFingerprint = "moto/a",
                resetEpoch = 10L,
            ),
        )
        assertFalse(
            CrashGuard.isEffectivelyBlocked(
                state = loaded,
                moduleVersion = 12,
                hostVersionCode = 501L,
                osFingerprint = "moto/a",
                resetEpoch = 10L,
            ),
        )
        assertFalse(
            CrashGuard.isEffectivelyBlocked(
                state = loaded,
                moduleVersion = 12,
                hostVersionCode = 500L,
                osFingerprint = "moto/a",
                resetEpoch = 11L,
            ),
        )
    }

    @Test
    fun dexFeatureFingerprintIncludesSchemaVersionsOsSdkAndSplitApks() {
        val baseApk = tempFolder.newFile("base.apk").apply { writeBytes(ByteArray(128) { 1 }) }
        val splitA = tempFolder.newFile("split_config.arm64_v8a.apk").apply { writeBytes(ByteArray(64) { 2 }) }
        val splitB = tempFolder.newFile("split_config.ja.apk").apply { writeBytes(ByteArray(32) { 3 }) }

        val target = DexFeatureCache.ApkTarget(
            sourceDir = baseApk.absolutePath,
            splitSourceDirs = listOf(splitB.absolutePath, splitA.absolutePath),
            hostVersionCode = 9001L,
        )
        val fp1 = DexFeatureCache.buildFingerprint(
            target = target,
            moduleVersion = 12,
            osFingerprint = "moto/os1",
            sdkInt = 36,
        )
        assertTrue(fp1.contains("s${DexFeatureCache.SCHEMA}"))
        assertTrue(fp1.contains("mv12"))
        assertTrue(fp1.contains("sdk36"))
        assertTrue(fp1.contains("osmoto/os1"))
        assertTrue(fp1.contains("hv9001"))
        assertTrue(fp1.contains(baseApk.absolutePath))
        assertTrue(fp1.contains(splitA.absolutePath))
        assertTrue(fp1.contains(splitB.absolutePath))

        // split 順序が違っても正規化されて同一指紋になる
        val reordered = target.copy(splitSourceDirs = listOf(splitA.absolutePath, splitB.absolutePath))
        assertEquals(
            fp1,
            DexFeatureCache.buildFingerprint(reordered, moduleVersion = 12, osFingerprint = "moto/os1", sdkInt = 36),
        )

        // いずれかの要素が変われば指紋が変化する
        assertNotEquals(
            fp1,
            DexFeatureCache.buildFingerprint(target.copy(hostVersionCode = 9002L), 12, "moto/os1", 36),
        )
        assertNotEquals(
            fp1,
            DexFeatureCache.buildFingerprint(target, 13, "moto/os1", 36),
        )
        assertNotEquals(
            fp1,
            DexFeatureCache.buildFingerprint(target, 12, "moto/os2", 36),
        )
        assertNotEquals(
            fp1,
            DexFeatureCache.buildFingerprint(target, 12, "moto/os1", 37),
        )
    }

    @Test
    fun dexKitNativeLoadUsesThreeStageFallbackAndSkipsDeflatedZipEntries() {
        val libDir = tempFolder.newFolder("native_libs")
        val extractedSo = File(libDir, "libdexkit.so").apply { writeBytes(byteArrayOf(0x7F, 'E'.code.toByte())) }

        // STORED の arm64-v8a と DEFLATED の armeabi-v7a を含む模擬 APK を作成
        val apkFile = tempFolder.newFile("module.apk")
        ZipOutputStream(FileOutputStream(apkFile)).use { zip ->
            val storedBytes = byteArrayOf(1, 2, 3, 4)
            val storedEntry = ZipEntry("lib/arm64-v8a/libdexkit.so").apply {
                method = ZipEntry.STORED
                size = storedBytes.size.toLong()
                compressedSize = storedBytes.size.toLong()
                crc = CRC32().apply { update(storedBytes) }.value
            }
            zip.putNextEntry(storedEntry)
            zip.write(storedBytes)
            zip.closeEntry()

            val deflatedEntry = ZipEntry("lib/armeabi-v7a/libdexkit.so").apply {
                method = ZipEntry.DEFLATED
            }
            zip.putNextEntry(deflatedEntry)
            zip.write(byteArrayOf(5, 6, 7, 8))
            zip.closeEntry()
        }

        val candidates = DexFeatureCache.resolveNativeLoadCandidates(
            nativeLibraryDir = libDir.absolutePath,
            sourceDir = apkFile.absolutePath,
            supportedAbis = listOf("arm64-v8a", "armeabi-v7a"),
        )
        assertEquals(3, candidates.size)
        assertEquals(DexFeatureCache.NativeLoadCandidate.AbsolutePath(extractedSo.absolutePath), candidates[0])
        assertEquals(
            DexFeatureCache.NativeLoadCandidate.AbsolutePath("${apkFile.absolutePath}!/lib/arm64-v8a/libdexkit.so"),
            candidates[1],
        )
        assertEquals(DexFeatureCache.NativeLoadCandidate.LibraryName("dexkit"), candidates[2])

        // 1・2 段目が失敗したときに 3 段目へフォールバックすることを検証
        DexFeatureCache.resetNativeLoadedForTest()
        val attempts = mutableListOf<String>()
        DexFeatureCache.ensureNativeLoaded(
            nativeLibraryDir = libDir.absolutePath,
            sourceDir = apkFile.absolutePath,
            supportedAbis = listOf("arm64-v8a"),
            absoluteLoader = { path ->
                attempts += "load:$path"
                throw UnsatisfiedLinkError("simulated fail")
            },
            libraryLoader = { name ->
                attempts += "loadLibrary:$name"
            },
        )
        assertEquals(3, attempts.size)
        assertEquals("loadLibrary:dexkit", attempts.last())

        // 全段失敗時は nativeLoaded が固定されず再試行可能であることを検証
        DexFeatureCache.resetNativeLoadedForTest()
        try {
            DexFeatureCache.ensureNativeLoaded(
                nativeLibraryDir = null,
                sourceDir = null,
                supportedAbis = emptyList(),
                libraryLoader = { throw UnsatisfiedLinkError("still missing") },
            )
            fail("Expected UnsatisfiedLinkError")
        } catch (_: UnsatisfiedLinkError) {
            // 期待通り
        }
        var retried = false
        DexFeatureCache.ensureNativeLoaded(
            nativeLibraryDir = null,
            sourceDir = null,
            supportedAbis = emptyList(),
            libraryLoader = { retried = true },
        )
        assertTrue(retried)
    }

    @Test
    fun dexFeatureCacheReadsFromHostFileAndReadOnlyRemotePrefsWithoutMutating() {
        val cacheFile = File(tempFolder.newFolder("dex_cache"), DexFeatureCache.CACHE_FILE_NAME)
        val fp = "s2|mv12|sdk36|osfp|hv100|apks=base.apk:10:20"
        val speakerMap = mapOf(
            "providerClass" to "com.motorola.dolby.dolbyui.CustomProvider",
            "providerMethod" to "customAlwaysOn",
        )
        val profileMap = mapOf(
            "persistentSettingsClass" to "com.motorola.dolby.dolbyui.CustomSettings",
            "disableMonoMethod" to "customDisableMono",
        )

        // DE ファイル保存・読込の往復確認
        assertTrue(DexFeatureCache.writeBundleToFile(cacheFile, fp, speakerMap, profileMap))
        val fromFile = DexFeatureCache.readCachedFeatures(
            cacheFile = cacheFile,
            remotePrefs = ReadOnlyRemotePrefs(emptyMap()),
            fingerprint = fp,
        )
        assertNotNull(fromFile)
        assertTrue(fromFile!!.fromCache)
        assertEquals("com.motorola.dolby.dolbyui.CustomProvider", fromFile.speakerToggle.providerClass)
        assertEquals("customDisableMono", fromFile.advancedProfiles.disableMonoMethod)

        // DE ファイル不一致時は読み取り専用 RemotePreferences から安全にフォールバック取得できる
        val remotePrefs = ReadOnlyRemotePrefs(
            mapOf(
                "dexkit:fp" to fp,
                "dexkit:${DexFeatureCache.FEATURE_SPEAKER_TOGGLE}:data" to DexFeatureCache.encodeMap(speakerMap),
                "dexkit:${DexFeatureCache.FEATURE_ADVANCED_PROFILES}:data" to DexFeatureCache.encodeMap(profileMap),
            ),
        )
        val missingFile = File(cacheFile.parentFile, "nonexistent.properties")
        val fromRemote = DexFeatureCache.readCachedFeatures(
            cacheFile = missingFile,
            remotePrefs = remotePrefs,
            fingerprint = fp,
        )
        assertNotNull(fromRemote)
        assertEquals("customAlwaysOn", fromRemote!!.speakerToggle.providerMethod)

        // 指紋不一致ならキャッシュミス (null) を返す
        assertNull(DexFeatureCache.readCachedFeatures(cacheFile, remotePrefs, "different-fp"))
    }

    @Test
    fun dexFeatureMapRoundTripsCleanly() {
        val original = mapOf("providerClass" to "a.b.C", "providerMethod" to "m")
        val encoded = DexFeatureCache.encodeMap(original)
        assertEquals(original, DexFeatureCache.decodeMap(encoded))
    }
}
