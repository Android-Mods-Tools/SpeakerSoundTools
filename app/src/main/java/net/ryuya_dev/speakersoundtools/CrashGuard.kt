package net.ryuya_dev.speakersoundtools

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Process
import android.util.Log
import dev.ryuya.xposedkit.CrashGuardPolicy
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Properties

/**
 * 連続クラッシュ発生時にフックを自動抑止するホスト側ファイルベースのクラッシュガード。
 * ストライク上限と判定時間は [CrashGuardPolicy] の共通定数を使う。
 * 正常終了時の暫定加算を取り消し、起動完了後のクラッシュも検出できるよう、
 * [ApplicationExitInfo] と前回の起動記録を照合する処理を独自に重ねている。
 * モジュール版・ホスト APK 版・OS ビルド指紋の変化、または GUI リセットエポック更新で自動復帰する。
 * ホストプロセス自身の DE ストレージ配下の専用サブディレクトリに同期書込（fd.sync）を行う。
 */
internal class CrashGuard(
    private val stateFile: File,
    private val moduleVersion: Int = BuildConfig.VERSION_CODE,
    private val hostVersionCode: Long = 0L,
    private val osFingerprint: String = safeBuildFingerprint(),
    private val warnLogger: (String, Throwable?) -> Unit = ::defaultWarnLog,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** 終了履歴のうち、前回の起動との照合に必要な情報。 */
    internal data class ExitRecord(
        val pid: Int,
        val reason: Int,
        val importance: Int,
        val timestampMs: Long,
    )

    /** 永続化されるクラッシュ保護状態。 */
    internal data class State(
        val moduleVersion: Int = 0,
        val hostVersionCode: Long = 0L,
        val osFingerprint: String = "",
        val strikes: Int = 0,
        val inProgress: Boolean = false,
        val blocked: Boolean = false,
        val resetEpoch: Long = 0L,
        val lastPid: Int = 0,
        val lastAttemptAtMs: Long = 0L,
        val lastExitTimestamp: Long = 0L,
        val lastStrikeAtMs: Long = 0L,
        val pendingExitPid: Int = 0,
        val provisionalStrikeAdded: Boolean = false,
        val previousStrikes: Int = 0,
        val previousStrikeAtMs: Long = 0L,
    )

    /** 起動試行の判定結果。 */
    internal data class EnterResult(
        val allowed: Boolean,
        val state: State,
    )

    /** 終了理由の照合結果。ブロックの解除と新規発生を区別する。 */
    internal data class ReconcileResult(
        val state: State,
        val matchedRecord: ExitRecord? = null,
        val rolledBackBlock: Boolean = false,
        val newlyBlocked: Boolean = false,
    )

    /** 起動時の記録を行い、許容回数内であれば allowed=true を返す。 */
    @Synchronized
    fun enter(
        resetEpoch: Long = 0L,
        nowMs: Long = clock(),
        pid: Int = safeMyPid(),
    ): EnterResult {
        val current = readState(stateFile, warnLogger)
        val (allowed, next) = evaluateEnter(
            current = current,
            moduleVersion = moduleVersion,
            hostVersionCode = hostVersionCode,
            osFingerprint = osFingerprint,
            resetEpoch = resetEpoch,
            nowMs = nowMs,
            pid = pid,
        )
        writeState(stateFile, next, warnLogger)
        return EnterResult(allowed = allowed, state = next)
    }

    /** ホストのコンテキストを取得できた時点で前回の終了理由を確認する。 */
    fun reconcilePreviousExit(
        context: Context,
        currentPid: Int = safeMyPid(),
        resetEpoch: Long = 0L,
        nowMs: Long = clock(),
    ): ReconcileResult = reconcilePreviousExit(collectExitRecords(context), currentPid, resetEpoch, nowMs)

    @Synchronized
    fun reconcilePreviousExit(
        exitRecords: List<ExitRecord>,
        currentPid: Int = safeMyPid(),
        resetEpoch: Long = 0L,
        nowMs: Long = clock(),
    ): ReconcileResult {
        val current = readState(stateFile, warnLogger)
        val result = evaluateReconcile(
            current, exitRecords, moduleVersion, hostVersionCode, osFingerprint, currentPid, resetEpoch, nowMs,
        )
        if (result.state != current) writeState(stateFile, result.state, warnLogger)
        return result
    }

    /** 起動完了後のクラッシュも数えるため、時間窓内のストライクと起動情報を残す。 */
    @Synchronized
    fun markHealthy(resetEpoch: Long = 0L, nowMs: Long = clock()): State {
        val current = readState(stateFile, warnLogger)
        val healthy = evaluateHealthy(
            moduleVersion, hostVersionCode, osFingerprint, resetEpoch, current, nowMs,
        )
        writeState(stateFile, healthy, warnLogger)
        return healthy
    }

    /** 現在のバージョン・リセットエポック条件でクラッシュ保護がブロック状態かを返す。 */
    @Synchronized
    fun isBlocked(resetEpoch: Long = 0L): Boolean {
        val current = readState(stateFile, warnLogger)
        return isEffectivelyBlocked(
            state = current,
            moduleVersion = moduleVersion,
            hostVersionCode = hostVersionCode,
            osFingerprint = osFingerprint,
            resetEpoch = resetEpoch,
        )
    }

    companion object {
        private const val TAG = "SpeakerSoundTools"
        internal const val PREFS_NAME = "speaker_sound_crash_guard"
        internal const val KEY_RESET_EPOCH = "reset_epoch"
        internal const val STORAGE_SUBDIR = "speaker_sound_tools"
        internal const val STATE_FILE_NAME = "crash_guard.properties"
        internal const val MAX_STRIKES = CrashGuardPolicy.DEFAULT_MAX_STRIKES
        internal const val STRIKE_WINDOW_MS = CrashGuardPolicy.DEFAULT_STRIKE_WINDOW_MS

        internal fun safeMyPid(): Int = runCatching { Process.myPid() }.getOrDefault(0)

        internal fun collectExitRecords(context: Context, maxNum: Int = 16): List<ExitRecord> =
            runCatching {
                val manager = context.getSystemService(ActivityManager::class.java) ?: return emptyList()
                manager.getHistoricalProcessExitReasons(context.packageName, 0, maxNum).map {
                    ExitRecord(it.pid, it.reason, it.importance, it.timestamp)
                }
            }.getOrDefault(emptyList())

        internal fun isCrashExit(record: ExitRecord): Boolean = when (record.reason) {
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE -> true
            ApplicationExitInfo.REASON_ANR -> record.importance in 1..IMPORTANCE_FOREGROUND_SERVICE
            else -> false
        }

        /** 重要度が不明な ANR やシグナル終了は正常終了と断定しない。 */
        internal fun isBenignExit(record: ExitRecord): Boolean = when (record.reason) {
            ApplicationExitInfo.REASON_EXIT_SELF,
            ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_USER_REQUESTED,
            ApplicationExitInfo.REASON_USER_STOPPED,
            ApplicationExitInfo.REASON_DEPENDENCY_DIED,
            ApplicationExitInfo.REASON_PERMISSION_CHANGE,
            ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
            ApplicationExitInfo.REASON_PACKAGE_UPDATED,
            ApplicationExitInfo.REASON_OTHER,
            ApplicationExitInfo.REASON_FREEZER,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> true
            ApplicationExitInfo.REASON_ANR -> record.importance > IMPORTANCE_FOREGROUND_SERVICE
            else -> false
        }

        internal fun isOutsideStrikeWindow(referenceMs: Long, nowMs: Long): Boolean {
            if (referenceMs <= 0L || nowMs <= 0L) return false
            val elapsed = nowMs - referenceMs
            return elapsed < 0L || elapsed > STRIKE_WINDOW_MS
        }

        /** ホストプロセス自身の DE 領域配下の専用サブディレクトリを返す。 */
        internal fun hostStorageDir(deviceProtectedDataDir: String?, dataDir: String?): File? {
            val baseDir = deviceProtectedDataDir?.takeIf { it.isNotBlank() }
                ?: dataDir?.takeIf { it.isNotBlank() }
                ?: return null
            return File(File(baseDir, "files"), STORAGE_SUBDIR)
        }

        /** ホスト側のガード状態ファイルパスを返す。 */
        internal fun hostStateFile(deviceProtectedDataDir: String?, dataDir: String?): File? {
            val dir = hostStorageDir(deviceProtectedDataDir, dataDir) ?: return null
            return File(dir, STATE_FILE_NAME)
        }

        /** RemotePreferences から GUI リセットエポックのみを安全に読み取る。 */
        internal fun readResetEpoch(prefs: SharedPreferences?): Long =
            runCatching { prefs?.getLong(KEY_RESET_EPOCH, 0L) ?: 0L }.getOrDefault(0L)

        /** モジュールアプリ側から RemotePreferences のリセットエポックを同期コミットで更新する。 */
        internal fun bumpResetEpoch(
            prefs: SharedPreferences,
            nowMs: Long = System.currentTimeMillis(),
        ): Long? {
            val nextEpoch = maxOf(nowMs, readResetEpoch(prefs) + 1L)
            val committed = runCatching {
                prefs.edit().putLong(KEY_RESET_EPOCH, nextEpoch).commit()
            }.getOrDefault(false)
            return if (committed) nextEpoch else null
        }

        private fun State.matchesEnvironment(
            moduleVersion: Int,
            hostVersionCode: Long,
            osFingerprint: String,
            resetEpoch: Long,
        ): Boolean = this.moduleVersion == moduleVersion &&
            this.hostVersionCode == hostVersionCode &&
            this.osFingerprint == osFingerprint &&
            (resetEpoch <= 0L || this.resetEpoch == resetEpoch)

        private fun State.strikesExpired(nowMs: Long): Boolean =
            isOutsideStrikeWindow(if (lastStrikeAtMs > 0L) lastStrikeAtMs else lastAttemptAtMs, nowMs)

        private fun State.clearPendingExit(): State = copy(
            pendingExitPid = 0,
            provisionalStrikeAdded = false,
            previousStrikes = 0,
            previousStrikeAtMs = 0L,
        )

        /** 起動試行時の状態遷移を純粋関数として評価する。 */
        internal fun evaluateEnter(
            current: State,
            moduleVersion: Int,
            hostVersionCode: Long,
            osFingerprint: String,
            resetEpoch: Long = 0L,
            nowMs: Long = 0L,
            pid: Int = 0,
        ): Pair<Boolean, State> {
            if (!current.matchesEnvironment(moduleVersion, hostVersionCode, osFingerprint, resetEpoch)) {
                return true to State(
                    moduleVersion = moduleVersion,
                    hostVersionCode = hostVersionCode,
                    osFingerprint = osFingerprint,
                    resetEpoch = maxOf(current.resetEpoch, resetEpoch),
                    inProgress = true,
                    lastPid = pid,
                    lastAttemptAtMs = nowMs,
                )
            }
            if (current.blocked) {
                // 前回の照合前にプロセスが終了した場合は、元の照合対象を引き継ぐ。
                if (current.provisionalStrikeAdded && current.pendingExitPid > 0 && current.pendingExitPid != pid) {
                    return false to current.copy(lastPid = pid, lastAttemptAtMs = nowMs)
                }
                return false to current.clearPendingExit().copy(inProgress = false)
            }

            val expired = current.strikesExpired(nowMs)
            val baseStrikes = if (expired) 0 else current.strikes
            val baseStrikeAtMs = if (expired) 0L else current.lastStrikeAtMs
            val attemptExpired = isOutsideStrikeWindow(current.lastAttemptAtMs, nowMs)
            val previousPid = if (current.lastPid > 0 && current.lastPid != pid) current.lastPid else 0
            val addProvisional = current.inProgress && !attemptExpired
            val nextStrikes = if (addProvisional) baseStrikes + 1 else baseStrikes
            val willBlock = nextStrikes >= MAX_STRIKES
            return !willBlock to current.copy(
                strikes = nextStrikes,
                inProgress = !willBlock,
                blocked = willBlock,
                lastPid = pid,
                lastAttemptAtMs = nowMs,
                lastStrikeAtMs = if (addProvisional) nowMs else baseStrikeAtMs,
                pendingExitPid = previousPid,
                provisionalStrikeAdded = addProvisional && previousPid > 0,
                previousStrikes = baseStrikes,
                previousStrikeAtMs = baseStrikeAtMs,
            )
        }

        /** 前回の終了記録を一度だけ照合し、暫定加算を取り消すか確定する。 */
        internal fun evaluateReconcile(
            current: State,
            exitRecords: List<ExitRecord>,
            moduleVersion: Int = current.moduleVersion,
            hostVersionCode: Long = current.hostVersionCode,
            osFingerprint: String = current.osFingerprint,
            currentPid: Int = 0,
            resetEpoch: Long = 0L,
            nowMs: Long = 0L,
        ): ReconcileResult {
            val targetPid = current.pendingExitPid
            if (!current.matchesEnvironment(moduleVersion, hostVersionCode, osFingerprint, resetEpoch) ||
                targetPid <= 0 || targetPid == currentPid
            ) return ReconcileResult(current)

            val matched = exitRecords.asSequence()
                .filter { it.pid == targetPid && (current.lastExitTimestamp <= 0L || it.timestampMs > current.lastExitTimestamp) }
                .maxByOrNull { it.timestampMs }
            val cleared = current.clearPendingExit()
            if (matched == null) return ReconcileResult(cleared)
            val next = cleared.copy(lastExitTimestamp = maxOf(current.lastExitTimestamp, matched.timestampMs))
            if (current.provisionalStrikeAdded && isBenignExit(matched)) {
                // 今回の起動は引き続き監視し、取り消した分で時間窓が延びないようにする。
                return ReconcileResult(
                    state = next.copy(
                        strikes = current.previousStrikes,
                        lastStrikeAtMs = current.previousStrikeAtMs,
                        blocked = false,
                        inProgress = true,
                    ),
                    matchedRecord = matched,
                    rolledBackBlock = current.blocked,
                )
            }
            // 加算済みなら二重に数えず、理由不明の場合も暫定判定を維持する。
            if (current.provisionalStrikeAdded || !isCrashExit(matched) ||
                isOutsideStrikeWindow(matched.timestampMs, nowMs)
            ) return ReconcileResult(next, matched)

            val strikes = if (current.strikesExpired(nowMs)) 1 else current.strikes + 1
            val blocked = current.blocked || strikes >= MAX_STRIKES
            return ReconcileResult(
                state = next.copy(
                    strikes = strikes,
                    lastStrikeAtMs = matched.timestampMs,
                    blocked = blocked,
                    inProgress = !blocked && current.inProgress,
                ),
                matchedRecord = matched,
                newlyBlocked = !current.blocked && blocked,
            )
        }

        /** 正常起動確認後も、確定したブロックをタイマーで解除しない。 */
        internal fun evaluateHealthy(
            moduleVersion: Int,
            hostVersionCode: Long,
            osFingerprint: String,
            resetEpoch: Long = 0L,
            current: State = State(),
            nowMs: Long = 0L,
        ): State {
            if (current.blocked) return current
            val expired = current.strikesExpired(nowMs)
            return current.copy(
                moduleVersion = moduleVersion,
                hostVersionCode = hostVersionCode,
                osFingerprint = osFingerprint,
                resetEpoch = maxOf(current.resetEpoch, resetEpoch),
                inProgress = false,
                strikes = if (expired) 0 else current.strikes,
                lastStrikeAtMs = if (expired) 0L else current.lastStrikeAtMs,
            )
        }

        /** 記録された状態が現在の環境・リセットエポックにおいてブロック中かを判定する。 */
        internal fun isEffectivelyBlocked(
            state: State,
            moduleVersion: Int,
            hostVersionCode: Long,
            osFingerprint: String,
            resetEpoch: Long = 0L,
        ): Boolean = state.matchesEnvironment(moduleVersion, hostVersionCode, osFingerprint, resetEpoch) &&
            (state.blocked || state.strikes >= MAX_STRIKES)

        /** プロパティファイルから保護状態を読み込む。未作成時は初期状態を返す。 */
        internal fun readState(
            file: File,
            warnLogger: (String, Throwable?) -> Unit = ::defaultWarnLog,
        ): State {
            if (!file.exists()) return State()
            return runCatching {
                val props = Properties()
                FileInputStream(file).use { props.load(it) }
                State(
                    moduleVersion = props.getProperty("moduleVersion", "0").toIntOrNull() ?: 0,
                    hostVersionCode = props.getProperty("hostVersionCode", "0").toLongOrNull() ?: 0L,
                    osFingerprint = props.getProperty("osFingerprint", ""),
                    strikes = props.getProperty("strikes", "0").toIntOrNull() ?: 0,
                    inProgress = props.getProperty("inProgress", "false").toBoolean(),
                    blocked = props.getProperty("blocked", "false").toBoolean(),
                    resetEpoch = props.getProperty("resetEpoch", "0").toLongOrNull() ?: 0L,
                    lastPid = props.getProperty("lastPid", "").toIntOrNull() ?: 0,
                    lastAttemptAtMs = props.getProperty("lastAttemptAtMs", "").toLongOrNull() ?: 0L,
                    lastExitTimestamp = props.getProperty("lastExitTimestamp", "").toLongOrNull() ?: 0L,
                    lastStrikeAtMs = props.getProperty("lastStrikeAtMs", "").toLongOrNull() ?: 0L,
                    pendingExitPid = props.getProperty("pendingExitPid", "").toIntOrNull() ?: 0,
                    provisionalStrikeAdded = props.getProperty("provisionalStrikeAdded", "").toBoolean(),
                    previousStrikes = props.getProperty("previousStrikes", "").toIntOrNull() ?: 0,
                    previousStrikeAtMs = props.getProperty("previousStrikeAtMs", "").toLongOrNull() ?: 0L,
                )
            }.getOrElse { error ->
                warnLogger("CrashGuard read failed: ${file.path}", error)
                State()
            }
        }

        /** 一時ファイルへ書き出し fd.sync() 後に原子リネームして永続化する。 */
        internal fun writeState(
            file: File,
            state: State,
            warnLogger: (String, Throwable?) -> Unit = ::defaultWarnLog,
        ): Boolean = runCatching {
            val parent = file.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
                warnLogger("CrashGuard failed to create dir: ${parent.path}", null)
                return false
            }
            val props = Properties().apply {
                setProperty("moduleVersion", state.moduleVersion.toString())
                setProperty("hostVersionCode", state.hostVersionCode.toString())
                setProperty("osFingerprint", state.osFingerprint)
                setProperty("strikes", state.strikes.toString())
                setProperty("inProgress", state.inProgress.toString())
                setProperty("blocked", state.blocked.toString())
                setProperty("lastPid", state.lastPid.toString())
                setProperty("lastAttemptAtMs", state.lastAttemptAtMs.toString())
                setProperty("lastExitTimestamp", state.lastExitTimestamp.toString())
                setProperty("lastStrikeAtMs", state.lastStrikeAtMs.toString())
                setProperty("pendingExitPid", state.pendingExitPid.toString())
                setProperty("provisionalStrikeAdded", state.provisionalStrikeAdded.toString())
                setProperty("previousStrikes", state.previousStrikes.toString())
                setProperty("previousStrikeAtMs", state.previousStrikeAtMs.toString())
                if (state.resetEpoch > 0L) {
                    setProperty("resetEpoch", state.resetEpoch.toString())
                }
            }
            val temp = File(parent, "${file.name}.tmp")
            FileOutputStream(temp).use { out ->
                props.store(out, "SpeakerSoundTools CrashGuard")
                out.flush()
                out.fd.sync()
            }
            if (!temp.renameTo(file)) {
                temp.delete()
                warnLogger("CrashGuard atomic rename failed: ${file.path}", null)
                return false
            }
            true
        }.getOrElse { error ->
            warnLogger("CrashGuard write failed: ${file.path}", error)
            false
        }

        internal fun safeBuildFingerprint(): String =
            runCatching { Build.FINGERPRINT ?: "" }.getOrDefault("")

        private fun defaultWarnLog(message: String, error: Throwable?) {
            runCatching {
                if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
            }
        }
    }
}
