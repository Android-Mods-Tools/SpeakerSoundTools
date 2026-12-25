package net.ryuya_dev.speakersoundtools

import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
import android.app.ApplicationExitInfo as ExitInfo
import android.content.SharedPreferences
import net.ryuya_dev.speakersoundtools.CrashGuard.ExitRecord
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
        var commitSucceeds = true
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
                return commitSucceeds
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

    private fun newGuard() = CrashGuard(
        stateFile = tempFolder.newFile(),
        moduleVersion = 15,
        hostVersionCode = 1001L,
        osFingerprint = "moto/test",
    )

    private val benignExits = listOf(
        ExitInfo.REASON_EXIT_SELF,
        ExitInfo.REASON_LOW_MEMORY,
        ExitInfo.REASON_USER_REQUESTED,
        ExitInfo.REASON_USER_STOPPED,
        ExitInfo.REASON_DEPENDENCY_DIED,
        ExitInfo.REASON_PERMISSION_CHANGE,
        ExitInfo.REASON_PACKAGE_STATE_CHANGE,
        ExitInfo.REASON_PACKAGE_UPDATED,
        ExitInfo.REASON_OTHER,
        ExitInfo.REASON_FREEZER,
        ExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
        ExitInfo.REASON_ANR,
    ).map { ExitRecord(1, it, IMPORTANCE_CACHED, 1L) }

    private val crashExits = listOf(
        ExitRecord(1, ExitInfo.REASON_CRASH, IMPORTANCE_CACHED, 1L),
        ExitRecord(1, ExitInfo.REASON_CRASH_NATIVE, IMPORTANCE_CACHED, 1L),
        ExitRecord(1, ExitInfo.REASON_ANR, IMPORTANCE_FOREGROUND, 1L),
        ExitRecord(1, ExitInfo.REASON_ANR, IMPORTANCE_FOREGROUND_SERVICE, 1L),
    )

    @Test
    fun exitReasonsAreMutuallyExclusiveAndUnknownReasonsStayUnclassified() {
        for (record in benignExits + crashExits) {
            assertEquals(record.toString(), record in crashExits, CrashGuard.isCrashExit(record))
            assertEquals(record.toString(), record in benignExits, CrashGuard.isBenignExit(record))
        }
        val anr = ExitRecord(1, ExitInfo.REASON_ANR, 0, 1L)
        assertTrue(CrashGuard.isCrashExit(anr.copy(importance = 1)))
        assertTrue(CrashGuard.isBenignExit(anr.copy(importance = IMPORTANCE_FOREGROUND_SERVICE + 1)))
        for (reason in listOf(
            ExitInfo.REASON_ANR, ExitInfo.REASON_SIGNALED, ExitInfo.REASON_INITIALIZATION_FAILURE, ExitInfo.REASON_UNKNOWN,
        )) {
            assertFalse(CrashGuard.isCrashExit(anr.copy(reason = reason)))
            assertFalse(CrashGuard.isBenignExit(anr.copy(reason = reason)))
        }
    }

    @Test
    fun consecutiveBenignExitsUndoEveryProvisionalStrike() {
        val guard = newGuard()
        guard.enter(nowMs = 1_000L, pid = 1)
        for ((index, record) in benignExits.withIndex()) {
            val pid = index + 2
            val now = pid * 1_000L
            val entered = guard.enter(nowMs = now, pid = pid)
            assertTrue(entered.allowed)
            assertEquals(1, entered.state.strikes)
            val previousExit = record.copy(pid = pid - 1, timestampMs = now - 1)
            val result = guard.reconcilePreviousExit(listOf(previousExit), currentPid = pid, nowMs = now)
            assertEquals(previousExit, result.matchedRecord)
            assertEquals(0, result.state.strikes)
            assertEquals(0L, result.state.lastStrikeAtMs)
            assertTrue(result.state.inProgress)
            assertFalse(guard.isBlocked())
        }
    }

    @Test
    fun strikeWindowIncludesExactlyTenMinutesAndRejectsClockReversal() {
        assertEquals(600_000L, CrashGuard.STRIKE_WINDOW_MS)
        assertFalse(CrashGuard.isOutsideStrikeWindow(0L, 900_000L))
        assertFalse(CrashGuard.isOutsideStrikeWindow(900_000L, 0L))
        for ((elapsed, expected) in listOf(599_999L to 2, 600_000L to 2, 600_001L to 0, -1L to 0)) {
            val guard = newGuard()
            guard.enter(nowMs = 1_000L, pid = 1)
            guard.enter(nowMs = 2_000L, pid = 2)
            val state = guard.enter(nowMs = 2_000L + elapsed, pid = 3).state
            assertEquals("elapsed=$elapsed", expected, state.strikes)
            assertEquals(expected > 0, state.provisionalStrikeAdded)
        }
    }

    @Test
    fun healthyStartsDoNotExtendStrikeWindow() {
        val guard = newGuard()
        guard.enter(nowMs = 1_000L, pid = 1)
        guard.enter(nowMs = 2_000L, pid = 2)
        guard.reconcilePreviousExit(emptyList(), 2, nowMs = 2_000L)
        assertEquals(1, guard.markHealthy(nowMs = 22_000L).strikes)
        guard.enter(nowMs = 582_001L, pid = 3)
        assertEquals(1, guard.markHealthy(nowMs = 602_000L).strikes)
        val expired = guard.markHealthy(nowMs = 602_001L)
        assertEquals(0, expired.strikes)
        assertEquals(0L, expired.lastStrikeAtMs)
    }

    @Test
    fun benignThirdExitRestoresTwoStrikesAndKeepsCurrentStartUnderObservation() {
        val guard = newGuard()
        guard.enter(nowMs = 1_000L, pid = 1)
        for (pid in 2..3) {
            val now = pid * 1_000L
            guard.enter(nowMs = now, pid = pid)
            val crash = crashExits.first().copy(pid = pid - 1, timestampMs = now - 1)
            assertEquals(pid - 1, guard.reconcilePreviousExit(listOf(crash), pid, nowMs = now).state.strikes)
        }
        val blocked = guard.enter(nowMs = 4_000L, pid = 4)
        assertFalse(blocked.allowed)
        assertTrue(blocked.state.blocked)
        val benign = ExitRecord(3, ExitInfo.REASON_OTHER, IMPORTANCE_CACHED, 3_500L)
        val result = guard.reconcilePreviousExit(listOf(benign), 4, nowMs = 4_000L)
        assertTrue(result.rolledBackBlock)
        assertFalse(result.state.blocked)
        assertEquals(2, result.state.strikes)
        assertEquals(3_000L, result.state.lastStrikeAtMs)
        assertTrue(result.state.inProgress)
        assertFalse(guard.enter(nowMs = 5_000L, pid = 5).allowed)
        val crash = crashExits.first().copy(pid = 4, timestampMs = 4_500L)
        val confirmed = guard.reconcilePreviousExit(listOf(crash), 5, nowMs = 5_000L)
        assertTrue(confirmed.state.blocked)
        assertEquals(3, confirmed.state.strikes)
        assertTrue(guard.markHealthy(nowMs = 900_000L).blocked)
        assertFalse(guard.enter(nowMs = 950_000L, pid = 6).allowed)
    }

    @Test
    fun threeCrashesOrForegroundAnrsBlockBeforeAndAfterHealthyCheck() {
        for (record in crashExits) {
            for (afterHealthy in listOf(false, true)) {
                val guard = newGuard()
                guard.enter(nowMs = 60_000L, pid = 1)
                for (pid in 1..3) {
                    val start = pid * 60_000L
                    if (afterHealthy) {
                        val healthy = guard.markHealthy(nowMs = start + 20_000L)
                        assertFalse(healthy.inProgress)
                        assertEquals(pid, healthy.lastPid)
                        assertEquals(start, healthy.lastAttemptAtMs)
                        assertEquals(pid - 1, healthy.strikes)
                        if (pid > 1) assertEquals(start - 30_000L, healthy.lastExitTimestamp)
                    }
                    val next = start + 60_000L
                    val entered = guard.enter(nowMs = next, pid = pid + 1)
                    assertEquals(afterHealthy || pid < 3, entered.allowed)
                    val crash = record.copy(pid = pid, timestampMs = start + if (afterHealthy) 30_000L else 100L)
                    val result = guard.reconcilePreviousExit(listOf(crash), pid + 1, nowMs = next)
                    assertEquals(record.toString(), pid, result.state.strikes)
                    assertEquals(pid == 3, result.state.blocked)
                    assertEquals(pid < 3, result.state.inProgress)
                    assertEquals(afterHealthy && pid == 3, result.newlyBlocked)
                }
            }
        }
    }

    @Test
    fun provisionalBlockSurvivesInterruptedAttachAndCanStillBeRolledBack() {
        val guard = newGuard()
        for (pid in 1..4) guard.enter(nowMs = pid * 1_000L, pid = pid)
        val retry = guard.enter(nowMs = 5_000L, pid = 5)
        assertFalse(retry.allowed)
        assertEquals(3, retry.state.pendingExitPid)
        assertTrue(retry.state.provisionalStrikeAdded)
        assertEquals(2, retry.state.previousStrikes)
        assertEquals(3_000L, retry.state.previousStrikeAtMs)
        val benign = ExitRecord(3, ExitInfo.REASON_FREEZER, IMPORTANCE_CACHED, 3_900L)
        val result = guard.reconcilePreviousExit(listOf(benign), 5, nowMs = 5_000L)
        assertTrue(result.rolledBackBlock)
        assertEquals(5, result.state.lastPid)
        assertEquals(5_000L, result.state.lastAttemptAtMs)
        assertEquals(2, result.state.strikes)
        assertEquals(3_000L, result.state.lastStrikeAtMs)
        assertEquals(0, result.state.pendingExitPid)
        assertFalse(result.state.provisionalStrikeAdded)
        assertEquals(0, result.state.previousStrikes)
        assertEquals(0L, result.state.previousStrikeAtMs)
    }

    @Test
    fun missingOrAmbiguousHistoryOnlyPreservesExistingStrikes() {
        val guard = newGuard()
        for (pid in 1..3) guard.enter(nowMs = pid * 1_000L, pid = pid)
        val provisional = guard.enter(nowMs = 4_000L, pid = 4).state
        val healthy = provisional.copy(strikes = 2, blocked = false, inProgress = true, provisionalStrikeAdded = false)
        val unknown = ExitRecord(3, ExitInfo.REASON_SIGNALED, IMPORTANCE_FOREGROUND, 3_900L)
        for (records in listOf(emptyList(), listOf(unknown))) {
            val confirmed = CrashGuard.evaluateReconcile(provisional, records, nowMs = 4_000L)
            assertTrue(confirmed.state.blocked)
            assertEquals(3, confirmed.state.strikes)
            assertEquals(0, confirmed.state.pendingExitPid)
            assertFalse(confirmed.state.provisionalStrikeAdded)
            val unchanged = CrashGuard.evaluateReconcile(healthy, records, nowMs = 4_000L)
            assertFalse(unchanged.state.blocked)
            assertEquals(2, unchanged.state.strikes)
        }
    }

    @Test
    fun reconciliationOnlyConsumesLatestUnseenExitForPreviousPidAndMatchingEnvironment() {
        val guard = newGuard()
        guard.enter(nowMs = 1_000L, pid = 1)
        assertEquals(0, guard.enter(nowMs = 1_100L, pid = 1).state.pendingExitPid)
        val state = guard.enter(nowMs = 2_000L, pid = 2).state.copy(lastExitTimestamp = 1_200L)
        val newest = benignExits.first().copy(timestampMs = 1_900L)
        val crash = crashExits.first().copy(timestampMs = 1_800L)
        val records = listOf(newest, crash.copy(pid = 2, timestampMs = 1_999L), crash)
        assertEquals(state, CrashGuard.evaluateReconcile(state, records, currentPid = 1).state)
        assertEquals(state, CrashGuard.evaluateReconcile(state, records, moduleVersion = 16).state)
        assertEquals(state, CrashGuard.evaluateReconcile(state, records, hostVersionCode = 42L).state)
        assertEquals(state, CrashGuard.evaluateReconcile(state, records, osFingerprint = "other").state)
        assertEquals(state, CrashGuard.evaluateReconcile(state, records, resetEpoch = 10L).state)
        val result = CrashGuard.evaluateReconcile(state, records, currentPid = 2)
        assertEquals(newest, result.matchedRecord)
        assertEquals(1_900L, result.state.lastExitTimestamp)
        assertNull(CrashGuard.evaluateReconcile(result.state, records).matchedRecord)
        assertNull(CrashGuard.evaluateReconcile(result.state.copy(pendingExitPid = 1), records).matchedRecord)
    }

    @Test
    fun postHealthyCrashMustItselfBeWithinWindow() {
        val guard = newGuard()
        guard.enter(nowMs = 1_000L, pid = 1)
        guard.markHealthy(nowMs = 21_000L)
        val state = guard.enter(nowMs = 800_000L, pid = 2).state
        for ((timestamp, expected) in listOf(199_999L to 0, 200_000L to 1, 800_001L to 0)) {
            val crash = crashExits.first().copy(timestampMs = timestamp)
            val result = CrashGuard.evaluateReconcile(state, listOf(crash), currentPid = 2, nowMs = 800_000L)
            assertEquals(expected, result.state.strikes)
            assertEquals(if (timestamp <= 800_000L) timestamp else 0L, result.state.lastExitTimestamp)
        }
    }

    @Test
    fun legacyPropertiesRetainBlocksAndCountIncompleteStartsWithoutTimestamps() {
        val file = tempFolder.newFile(CrashGuard.STATE_FILE_NAME)
        val guard = CrashGuard(file, 14, 1001L, "moto/test", clock = { 900_000L })
        val legacy = "moduleVersion=14\nhostVersionCode=1001\nosFingerprint=moto/test\nresetEpoch=10\n"
        file.writeText(legacy + "strikes=3\ninProgress=false\nblocked=true\n")
        assertEquals(
            CrashGuard.State(14, 1001L, "moto/test", 3, false, true, 10L),
            CrashGuard.readState(file),
        )
        assertFalse(guard.enter(10L, pid = 1).allowed)
        file.writeText(legacy + "strikes=2\ninProgress=true\nblocked=false\n")
        val blocked = guard.enter(10L, pid = 2)
        assertFalse(blocked.allowed)
        assertEquals(3, blocked.state.strikes)
        assertFalse(blocked.state.provisionalStrikeAdded)
        assertEquals(900_000L, blocked.state.lastAttemptAtMs)
        assertEquals(blocked.state, CrashGuard.readState(file))
        assertTrue(CrashGuard(file, 15, 1001L, "moto/test").enter(10L, pid = 3).allowed)
    }

    @Test
    fun failedWriteCannotUndoThirdStrikeOrOverruleBenignEvidence() {
        for (benign in listOf(false, true)) {
            val file = File(tempFolder.newFolder(), CrashGuard.STATE_FILE_NAME)
            val guard = CrashGuard(file, 19, 42L, "moto/test")
            for (pid in 1..3) guard.enter(nowMs = pid * 1_000L, pid = pid)
            // 一時ファイルの場所にディレクトリを作り、権限に依存せず書き込みを失敗させる。
            assertTrue(File(file.parentFile, "${file.name}.tmp").mkdir())
            val entry = guard.enter(nowMs = 4_000L, pid = 4)
            assertFalse(entry.persisted)
            assertFalse(entry.allowed)
            assertEquals(2, CrashGuard.readState(file).strikes)
            assertTrue(guard.isBlocked())
            val exit = if (benign) benignExits.first() else crashExits.first()
            val result = guard.reconcilePreviousExit(listOf(exit.copy(pid = 3, timestampMs = 3_900L)), 4, nowMs = 4_000L)
            assertEquals(benign, result.rolledBackBlock)
            assertEquals(!benign, result.state.blocked)
            assertEquals(!benign, guard.isBlocked())
            assertEquals(!benign, guard.markHealthy(nowMs = 30_000L).blocked)
            assertEquals(benign, guard.enter(nowMs = 31_000L, pid = 4).allowed)
        }
    }

    @Test
    fun sameProcessDoesNotAddStrikesButReusedPidWithDifferentStartDoes() {
        val guard = newGuard()
        val first = guard.enter(nowMs = 1_000L, pid = 11, processStartElapsedMs = 50L)
        repeat(4) {
            val again = guard.enter(nowMs = 2_000L, pid = 11, processStartElapsedMs = 50L)
            assertEquals(first, again)
        }
        val reused = guard.enter(nowMs = 3_000L, pid = 11, processStartElapsedMs = 2_500L)
        assertEquals(1, reused.state.strikes)
        assertEquals(0, reused.state.pendingExitPid)
        val pending = guard.enter(nowMs = 4_000L, pid = 12, processStartElapsedMs = 3_500L)
        assertEquals(pending, guard.enter(nowMs = 4_100L, pid = 12, processStartElapsedMs = 3_500L))
        assertEquals(11, pending.state.pendingExitPid)
    }

    @Test
    fun exitHistoryExcludesRecordsBeforePreviousStartAndAfterCurrentStart() {
        val guard = newGuard()
        guard.enter(nowMs = 1_000L, pid = 1)
        guard.markHealthy(nowMs = 1_500L)
        val entry = guard.enter(nowMs = 2_000L, pid = 2)
        assertEquals(1_000L, entry.state.pendingExitAttemptAtMs)
        val outside = listOf(999L, 2_001L).map { crashExits.first().copy(timestampMs = it) }
        val result = CrashGuard.evaluateReconcile(entry.state, outside, currentPid = 2, nowMs = 4_000L)
        assertNull(result.matchedRecord)
        assertEquals(0, result.state.strikes)
        assertEquals(0L, result.state.pendingExitAttemptAtMs)
        for (boundary in listOf(1_000L, 2_000L)) {
            val valid = crashExits.first().copy(timestampMs = boundary)
            val matched = CrashGuard.evaluateReconcile(entry.state, outside + valid, currentPid = 2, nowMs = 4_000L)
            assertEquals(valid, matched.matchedRecord)
            assertEquals(1, matched.state.strikes)
        }
    }

    @Test
    fun olderEpochAndUnknownHostVersionPreserveConfirmedBlockWithoutWriting() {
        val file = File(tempFolder.newFolder(), CrashGuard.STATE_FILE_NAME)
        val blocked = CrashGuard.State(19, 42L, "moto/test", CrashGuard.MAX_STRIKES, false, true, 100L)
        assertTrue(CrashGuard.writeState(file, blocked))
        val guard = CrashGuard(file, 19, 0L, "moto/test")
        val obstacle = File(file.parentFile, "${file.name}.tmp")
        assertTrue(obstacle.mkdir())
        for (epoch in listOf(99L, 0L, 100L)) {
            val entry = guard.enter(epoch, pid = 7) { error("確定ブロックの履歴取得は不要です") }
            assertTrue(entry.persisted)
            assertEquals(blocked, entry.state)
            assertFalse(entry.allowed)
            assertTrue(guard.isBlocked(epoch))
        }
        assertTrue(obstacle.delete())
        assertTrue(guard.enter(101L, pid = 7).allowed)
        assertEquals(101L, CrashGuard.readState(file).resetEpoch)
    }

    @Test
    fun staleEpochDoesNotRestartStrikeCounter() {
        val guard = newGuard()
        guard.enter(resetEpoch = 500L, nowMs = 1_000L, pid = 1)
        for (pid in 2..4) {
            val entry = guard.enter(resetEpoch = 300L, nowMs = pid * 1_000L, pid = pid)
            assertEquals(500L, entry.state.resetEpoch)
            assertEquals(pid - 1, entry.state.strikes)
            assertEquals(pid < 4, entry.allowed)
        }
    }

    @Test
    fun publicHostVersionFillsUnknownVersionWithoutLosingBlock() {
        val file = tempFolder.newFile()
        val blocked = CrashGuard.State(19, 0L, "moto/test", CrashGuard.MAX_STRIKES, false, true)
        assertTrue(CrashGuard.writeState(file, blocked))
        assertTrue(CrashGuard.isEffectivelyBlocked(blocked, 19, 42L, "moto/test"))
        val guard = CrashGuard(file, 19, 0L, "moto/test")
        assertFalse(guard.enter(pid = 7).allowed)
        val result = guard.reconcilePreviousExit(emptyList(), 7, resolvedHostVersion = 42L)
        assertTrue(result.state.blocked)
        assertEquals(42L, CrashGuard.readState(file).hostVersionCode)
        assertTrue(guard.enter(pid = 7, resolvedHostVersion = 43L).allowed)
    }

    @Test
    fun immediateReconciliationOnlyReadsHistoryForPendingPidAndWritesFinalDecision() {
        val file = tempFolder.newFile()
        val guard = CrashGuard(file, 19, 42L, "moto/test")
        guard.enter(nowMs = 1_000L, pid = 1) { error("初回は終了履歴を取得しません") }
        val result = guard.enter(nowMs = 2_000L, pid = 2) { pid ->
            assertEquals(1, pid)
            assertEquals(1, CrashGuard.readState(file).lastPid)
            listOf(benignExits.first().copy(timestampMs = 1_900L))
        }
        assertTrue(result.persisted)
        assertEquals(0, result.state.strikes)
        assertEquals(0, result.state.pendingExitPid)
        assertEquals(result.state, CrashGuard.readState(file))
    }

    @Test
    fun failedRemoteCommitDoesNotAdvanceConfirmedEpochEvenIfCacheChanged() {
        val prefs = MemoryPrefs()
        prefs.data[CrashGuard.KEY_RESET_EPOCH] = 10L
        val session = CrashGuard.ResetEpochSession()
        prefs.commitSucceeds = false
        assertNull(session.commit(prefs, reportedEpoch = 20L, nowMs = 15L))
        assertEquals(21L, CrashGuard.readResetEpoch(prefs))
        assertEquals(10L, session.read(prefs))
        prefs.commitSucceeds = true
        assertEquals(22L, session.commit(prefs, reportedEpoch = 20L, nowMs = 15L))
        assertEquals(22L, session.read(prefs))
    }

    @Test
    fun incompleteOrInconsistentReportsDoNotReplacePersistedBlock() {
        val prefs = MemoryPrefs()
        val valid = mapOf(
            GuardStatusProvider.KEY_MODULE_VERSION to BuildConfig.VERSION_CODE,
            GuardStatusProvider.KEY_HOST_VERSION_CODE to 42L,
            GuardStatusProvider.KEY_OS_FINGERPRINT to "moto/test",
            GuardStatusProvider.KEY_STRIKES to CrashGuard.MAX_STRIKES,
            GuardStatusProvider.KEY_IN_PROGRESS to false,
            GuardStatusProvider.KEY_BLOCKED to true,
            GuardStatusProvider.KEY_RESET_EPOCH to 7L,
        )
        val blocked = checkNotNull(GuardStatusProvider.decodeReport(valid::get))
        assertTrue(GuardStatusStore.saveToPrefs(prefs, blocked))
        for (key in valid.keys) {
            assertNull(key, GuardStatusProvider.decodeReport((valid - key)::get))
            assertNull(key, GuardStatusProvider.decodeReport((valid + (key to " "))::get))
        }
        for (bad in listOf(
            GuardStatusProvider.KEY_MODULE_VERSION to 0,
            GuardStatusProvider.KEY_MODULE_VERSION to BuildConfig.VERSION_CODE - 1,
            GuardStatusProvider.KEY_HOST_VERSION_CODE to -1L,
            GuardStatusProvider.KEY_STRIKES to -1,
            GuardStatusProvider.KEY_STRIKES to CrashGuard.MAX_STRIKES + 1,
            GuardStatusProvider.KEY_STRIKES to 1,
            GuardStatusProvider.KEY_IN_PROGRESS to true,
            GuardStatusProvider.KEY_BLOCKED to false,
            GuardStatusProvider.KEY_RESET_EPOCH to -1L,
        )) assertNull(GuardStatusProvider.decodeReport((valid + bad)::get))
        assertFalse(GuardStatusStore.saveToPrefs(prefs, blocked.copy(resetEpoch = 6L, blocked = false, strikes = 0)))
        assertEquals(1, prefs.commitCount)
        assertEquals(blocked, GuardStatusStore.readFromPrefs(prefs))
    }

    @Test
    fun savingAndDisconnectingPreserveNewGuardReportAndLastSavedSwitches() {
        assertFalse(SoundToolsApp.State().optionsLoaded)
        val saved = SoundToolsApp.State(
            connected = true, optionsLoaded = true, allowSpeakerToggle = true, showAdvancedProfiles = false,
        )
        val pending = saved.withOption(ALLOW_SPEAKER_TOGGLE, false).copy(saving = true, crashGuardBlocked = true)
        val disconnected = pending.disconnected(saved)
        assertEquals(saved.copy(connected = false, crashGuardBlocked = true), disconnected)
        val failed = pending.finishSave(ALLOW_SPEAKER_TOGGLE, saved, success = false)
        assertEquals(saved.copy(crashGuardBlocked = true, failed = true), failed)
        val completed = pending.finishSave(ALLOW_SPEAKER_TOGGLE, saved.copy(allowSpeakerToggle = false), success = true)
        assertTrue(completed.crashGuardBlocked)
        assertFalse(completed.allowSpeakerToggle)
        assertFalse(completed.showAdvancedProfiles)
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
        val speakerMap = DexFeatureCache.speakerKeys.associateWith { it } + mapOf(
            "providerClass" to "com.motorola.dolby.dolbyui.CustomProvider",
            "providerMethod" to "customAlwaysOn",
        )
        val profileMap = DexFeatureCache.profileKeys.associateWith { it } + mapOf(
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
    fun partialAndBlankDexSymbolsAreCacheMissesForBothSources() {
        val file = tempFolder.newFile()
        val speaker = DexFeatureCache.speakerKeys.associateWith { it }
        val profiles = DexFeatureCache.profileKeys.associateWith { it }
        fun verifyMiss(first: Map<String, String>, second: Map<String, String>) {
            assertTrue(DexFeatureCache.writeBundleToFile(file, "fp", first, second))
            assertNull(DexFeatureCache.readBundleFromFile(file, "fp"))
            val prefs = ReadOnlyRemotePrefs(mapOf(
                "dexkit:fp" to "fp",
                "dexkit:${DexFeatureCache.FEATURE_SPEAKER_TOGGLE}:data" to DexFeatureCache.encodeMap(first),
                "dexkit:${DexFeatureCache.FEATURE_ADVANCED_PROFILES}:data" to DexFeatureCache.encodeMap(second),
            ))
            assertNull(DexFeatureCache.readBundleFromPrefs(prefs, "fp"))
        }
        verifyMiss(speaker - "providerMethod", profiles)
        verifyMiss(speaker + ("settingsClass" to " "), profiles)
        verifyMiss(speaker, profiles - "deviceClass")
        verifyMiss(speaker, profiles + ("devDebugMethod" to ""))
    }

    @Test
    fun dexFeatureMapRoundTripsCleanly() {
        val original = DexFeatureCache.speakerKeys.associateWith { it } + ("providerClass" to "a.b.C")
        val encoded = DexFeatureCache.encodeMap(original)
        assertEquals(original, DexFeatureCache.decodeMap(encoded, DexFeatureCache.speakerKeys))
    }
}
