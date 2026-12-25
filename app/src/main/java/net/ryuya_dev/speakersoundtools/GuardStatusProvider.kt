package net.ryuya_dev.speakersoundtools

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.util.Log

/**
 * ホストプロセス（Dolby Atmos UI）からのクラッシュ保護状態通知を受け取り、
 * モジュール側の DE ストレージへ同期保存する ContentProvider。
 * 呼び出し元 UID は自アプリまたは Dolby Atmos UI パッケージのみに厳格制限する。
 */
class GuardStatusProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        if (!isAuthorizedCaller(ctx, Binder.getCallingUid())) {
            throw SecurityException("Unauthorized caller uid=${Binder.getCallingUid()}")
        }
        if (method != METHOD_REPORT || extras == null) return null
        @Suppress("DEPRECATION")
        val reported = runCatching {
            decodeReport { key -> if (extras.containsKey(key)) extras.get(key) else null }
        }.getOrNull()
        val saved = reported != null && GuardStatusStore.saveReportedState(ctx, reported)
        if (saved) (ctx.applicationContext as? SoundToolsApp)?.onGuardStatusReported()
        return Bundle().apply { putBoolean(KEY_OK, saved) }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        private const val TAG = "SpeakerSoundTools"
        internal const val AUTHORITY = "${BuildConfig.APPLICATION_ID}.guardstatus"
        internal const val METHOD_REPORT = "report_guard_status"
        internal const val KEY_MODULE_VERSION = "module_version"
        internal const val KEY_HOST_VERSION_CODE = "host_version_code"
        internal const val KEY_OS_FINGERPRINT = "os_fingerprint"
        internal const val KEY_STRIKES = "strikes"
        internal const val KEY_IN_PROGRESS = "in_progress"
        internal const val KEY_BLOCKED = "blocked"
        internal const val KEY_RESET_EPOCH = "reset_epoch"
        internal const val KEY_OK = "ok"
        private const val PER_USER_RANGE = 100_000

        /** 型の違いや欠落を既定値で埋めると、保存済みのブロックを誤って解除してしまう。 */
        internal fun decodeReport(value: (String) -> Any?): CrashGuard.State? {
            val state = CrashGuard.State(
                moduleVersion = value(KEY_MODULE_VERSION) as? Int ?: return null,
                hostVersionCode = value(KEY_HOST_VERSION_CODE) as? Long ?: return null,
                osFingerprint = value(KEY_OS_FINGERPRINT) as? String ?: return null,
                strikes = value(KEY_STRIKES) as? Int ?: return null,
                inProgress = value(KEY_IN_PROGRESS) as? Boolean ?: return null,
                blocked = value(KEY_BLOCKED) as? Boolean ?: return null,
                resetEpoch = value(KEY_RESET_EPOCH) as? Long ?: return null,
            )
            return state.takeIf {
                it.moduleVersion == BuildConfig.VERSION_CODE && it.hostVersionCode >= 0L &&
                    it.osFingerprint.isNotBlank() && it.resetEpoch >= 0L &&
                    it.strikes in 0..CrashGuard.MAX_STRIKES &&
                    it.blocked == (it.strikes == CrashGuard.MAX_STRIKES) && !(it.blocked && it.inProgress)
            }
        }

        /** 呼び出し元 UID が自アプリまたは対象 Dolby UI の appId と一致するか検証する。 */
        internal fun isAuthorizedUid(callingUid: Int, myUid: Int, allowedPackageUid: Int?): Boolean {
            if (callingUid == myUid) return true
            if (allowedPackageUid == null || allowedPackageUid < 0) return false
            return callingUid % PER_USER_RANGE == allowedPackageUid % PER_USER_RANGE
        }

        private fun isAuthorizedCaller(context: Context, callingUid: Int): Boolean {
            val dolbyUid = runCatching {
                context.packageManager.getPackageUid(DOLBY_UI, PackageManager.PackageInfoFlags.of(0L))
            }.getOrNull()
            return isAuthorizedUid(callingUid, Process.myUid(), dolbyUid)
        }

        /** ホスト側から Unstable Provider Client 経由で保護状態を非同期報告する。 */
        internal fun reportFromHost(context: Context, state: CrashGuard.State) {
            runCatching {
                val extras = Bundle().apply {
                    putInt(KEY_MODULE_VERSION, state.moduleVersion)
                    putLong(KEY_HOST_VERSION_CODE, state.hostVersionCode)
                    putString(KEY_OS_FINGERPRINT, state.osFingerprint)
                    putInt(KEY_STRIKES, state.strikes)
                    putBoolean(KEY_IN_PROGRESS, state.inProgress)
                    putBoolean(KEY_BLOCKED, state.blocked)
                    putLong(KEY_RESET_EPOCH, state.resetEpoch)
                }
                val uri = Uri.parse("content://$AUTHORITY")
                val client = context.contentResolver.acquireUnstableContentProviderClient(uri)
                    ?: error("保護状態の報告先を取得できません")
                val result = client.use { it.call(METHOD_REPORT, null, extras) }
                check(result?.getBoolean(KEY_OK, false) == true) { "保護状態が保存されませんでした" }
            }.onFailure { error ->
                runCatching { Log.w(TAG, "GuardStatusProvider report skipped: ${error.javaClass.simpleName}") }
            }
        }
    }
}

/**
 * モジュールアプリ側 DE ストレージでホストのクラッシュ保護状態を保持・判定するストア。
 */
internal object GuardStatusStore {
    private const val PREFS_NAME = "guard_status_cache"

    private fun prefs(context: Context): SharedPreferences =
        context.createDeviceProtectedStorageContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** ホストから通知された保護状態を同期コミットで保存する。 */
    internal fun saveReportedState(context: Context, state: CrashGuard.State): Boolean =
        saveToPrefs(prefs(context), state)

    /** テスト可能な SharedPreferences への同期保存処理。 */
    @Synchronized
    internal fun saveToPrefs(prefs: SharedPreferences, state: CrashGuard.State): Boolean =
        runCatching {
            if (prefs.getLong(GuardStatusProvider.KEY_RESET_EPOCH, 0L) > state.resetEpoch) return false
            prefs.edit()
                .putInt(GuardStatusProvider.KEY_MODULE_VERSION, state.moduleVersion)
                .putLong(GuardStatusProvider.KEY_HOST_VERSION_CODE, state.hostVersionCode)
                .putString(GuardStatusProvider.KEY_OS_FINGERPRINT, state.osFingerprint)
                .putInt(GuardStatusProvider.KEY_STRIKES, state.strikes)
                .putBoolean(GuardStatusProvider.KEY_IN_PROGRESS, state.inProgress)
                .putBoolean(GuardStatusProvider.KEY_BLOCKED, state.blocked)
                .putLong(GuardStatusProvider.KEY_RESET_EPOCH, state.resetEpoch)
                .commit()
        }.getOrDefault(false)

    /** 保存済みのホスト保護状態を読み出す。 */
    internal fun readReportedState(context: Context): CrashGuard.State =
        readFromPrefs(prefs(context))

    /** テスト可能な SharedPreferences からの読み出し処理。 */
    @Synchronized
    internal fun readFromPrefs(prefs: SharedPreferences): CrashGuard.State =
        CrashGuard.State(
            moduleVersion = prefs.getInt(GuardStatusProvider.KEY_MODULE_VERSION, 0),
            hostVersionCode = prefs.getLong(GuardStatusProvider.KEY_HOST_VERSION_CODE, 0L),
            osFingerprint = prefs.getString(GuardStatusProvider.KEY_OS_FINGERPRINT, "") ?: "",
            strikes = prefs.getInt(GuardStatusProvider.KEY_STRIKES, 0),
            inProgress = prefs.getBoolean(GuardStatusProvider.KEY_IN_PROGRESS, false),
            blocked = prefs.getBoolean(GuardStatusProvider.KEY_BLOCKED, false),
            resetEpoch = prefs.getLong(GuardStatusProvider.KEY_RESET_EPOCH, 0L),
        )

    /** GUI で手動リセットされた際に、ローカルのブロック表示状態を同期更新する。 */
    @Synchronized
    internal fun recordManualReset(context: Context, resetEpoch: Long): Boolean =
        runCatching {
            val local = prefs(context)
            // ホストが先に同じエポックの再開結果を報告していれば、その結果を優先する。
            if (local.getLong(GuardStatusProvider.KEY_RESET_EPOCH, 0L) >= resetEpoch) return true
            local.edit()
                .putBoolean(GuardStatusProvider.KEY_BLOCKED, false)
                .putBoolean(GuardStatusProvider.KEY_IN_PROGRESS, false)
                .putInt(GuardStatusProvider.KEY_STRIKES, 0)
                .putLong(GuardStatusProvider.KEY_RESET_EPOCH, resetEpoch)
                .commit()
        }.getOrDefault(false)

    /**
     * 現在のモジュール版・ホスト APK 版・OS 指紋・RemotePreferences のリセットエポックと照合し、
     * 実際にブロック中かどうかを判定する。更新済み・リセット済みであれば自動的に false を返す。
     */
    internal fun isCurrentlyBlocked(
        context: Context,
        remoteResetEpoch: Long,
        hostVersionCode: Long,
        moduleVersion: Int = BuildConfig.VERSION_CODE,
        osFingerprint: String = CrashGuard.safeBuildFingerprint(),
    ): Boolean {
        val reported = readReportedState(context)
        return CrashGuard.isEffectivelyBlocked(
            state = reported,
            moduleVersion = moduleVersion,
            hostVersionCode = hostVersionCode,
            osFingerprint = osFingerprint,
            resetEpoch = remoteResetEpoch,
        )
    }
}
