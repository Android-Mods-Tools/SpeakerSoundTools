package net.ryuya_dev.speakersoundtools

import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Properties

/**
 * 連続クラッシュ発生時にフックを自動抑止するホスト側ファイルベースのクラッシュガード。
 * モジュール版・ホスト APK 版・OS ビルド指紋の変化、または GUI リセットエポック更新で自動復帰する。
 * ホストプロセス自身の DE ストレージ配下の専用サブディレクトリに同期書込（fd.sync）を行う。
 */
internal class CrashGuard(
    private val stateFile: File,
    private val moduleVersion: Int = BuildConfig.VERSION_CODE,
    private val hostVersionCode: Long = 0L,
    private val osFingerprint: String = safeBuildFingerprint(),
    private val warnLogger: (String, Throwable?) -> Unit = ::defaultWarnLog,
) {
    /** 永続化されるクラッシュ保護状態。 */
    internal data class State(
        val moduleVersion: Int = 0,
        val hostVersionCode: Long = 0L,
        val osFingerprint: String = "",
        val strikes: Int = 0,
        val inProgress: Boolean = false,
        val blocked: Boolean = false,
        val resetEpoch: Long = 0L,
    )

    /** 起動試行の判定結果。 */
    internal data class EnterResult(
        val allowed: Boolean,
        val state: State,
    )

    /** 起動時の記録を行い、許容回数内であれば allowed=true を返す。 */
    @Synchronized
    fun enter(resetEpoch: Long = 0L): EnterResult {
        val current = readState(stateFile, warnLogger)
        val (allowed, next) = evaluateEnter(
            current = current,
            moduleVersion = moduleVersion,
            hostVersionCode = hostVersionCode,
            osFingerprint = osFingerprint,
            resetEpoch = resetEpoch,
        )
        writeState(stateFile, next, warnLogger)
        return EnterResult(allowed = allowed, state = next)
    }

    /** 起動安定確認後に正常完了を記録し、ストライクと進行中フラグをクリアする。 */
    @Synchronized
    fun markHealthy(resetEpoch: Long = 0L): State {
        val current = readState(stateFile, warnLogger)
        val effectiveEpoch = maxOf(current.resetEpoch, resetEpoch)
        val healthy = evaluateHealthy(
            moduleVersion = moduleVersion,
            hostVersionCode = hostVersionCode,
            osFingerprint = osFingerprint,
            resetEpoch = effectiveEpoch,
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
        internal const val MAX_STRIKES = 3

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

        /** 起動試行時の状態遷移を純粋関数として評価する。 */
        internal fun evaluateEnter(
            current: State,
            moduleVersion: Int,
            hostVersionCode: Long,
            osFingerprint: String,
            resetEpoch: Long = 0L,
        ): Pair<Boolean, State> {
            val versionChanged = current.moduleVersion != moduleVersion ||
                current.hostVersionCode != hostVersionCode ||
                current.osFingerprint != osFingerprint
            val epochChanged = resetEpoch > 0L && resetEpoch != current.resetEpoch
            val effectiveEpoch = maxOf(current.resetEpoch, resetEpoch)
            val base = if (versionChanged || epochChanged) {
                State(
                    moduleVersion = moduleVersion,
                    hostVersionCode = hostVersionCode,
                    osFingerprint = osFingerprint,
                    strikes = 0,
                    inProgress = false,
                    blocked = false,
                    resetEpoch = effectiveEpoch,
                )
            } else {
                current
            }
            var strikes = base.strikes
            if (base.inProgress) {
                strikes++
            }
            if (base.blocked || strikes >= MAX_STRIKES) {
                return false to base.copy(
                    moduleVersion = moduleVersion,
                    hostVersionCode = hostVersionCode,
                    osFingerprint = osFingerprint,
                    strikes = maxOf(strikes, MAX_STRIKES),
                    inProgress = false,
                    blocked = true,
                    resetEpoch = effectiveEpoch,
                )
            }
            return true to base.copy(
                moduleVersion = moduleVersion,
                hostVersionCode = hostVersionCode,
                osFingerprint = osFingerprint,
                strikes = strikes,
                inProgress = true,
                blocked = false,
                resetEpoch = effectiveEpoch,
            )
        }

        /** 正常起動確認後の状態を構築する。 */
        internal fun evaluateHealthy(
            moduleVersion: Int,
            hostVersionCode: Long,
            osFingerprint: String,
            resetEpoch: Long = 0L,
        ): State = State(
            moduleVersion = moduleVersion,
            hostVersionCode = hostVersionCode,
            osFingerprint = osFingerprint,
            strikes = 0,
            inProgress = false,
            blocked = false,
            resetEpoch = resetEpoch,
        )

        /** 記録された状態が現在の環境・リセットエポックにおいてブロック中かを判定する。 */
        internal fun isEffectivelyBlocked(
            state: State,
            moduleVersion: Int,
            hostVersionCode: Long,
            osFingerprint: String,
            resetEpoch: Long = 0L,
        ): Boolean {
            if (state.moduleVersion != moduleVersion) return false
            if (state.hostVersionCode != hostVersionCode) return false
            if (state.osFingerprint != osFingerprint) return false
            if (resetEpoch > 0L && resetEpoch != state.resetEpoch) return false
            return state.blocked || state.strikes >= MAX_STRIKES
        }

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
