package net.ryuya_dev.speakersoundtools

import android.content.SharedPreferences

/**
 * 連続クラッシュ発生時にフックを自動抑止し、モジュール更新（versionCode 変更）で自動復帰するガード。
 */
internal class CrashGuard(
    private val prefs: SharedPreferences,
    private val moduleVersion: Int = BuildConfig.VERSION_CODE,
) {
    /** 起動時の記録を行い、許容回数内であれば true を返す。 */
    fun enter(): Boolean {
        val savedVersion = prefs.getInt(KEY_VERSION, -1)
        if (savedVersion != moduleVersion) {
            prefs.edit()
                .putInt(KEY_VERSION, moduleVersion)
                .putInt(KEY_STRIKES, 0)
                .putBoolean(KEY_IN_PROGRESS, false)
                .apply()
        }
        var strikes = prefs.getInt(KEY_STRIKES, 0)
        if (prefs.getBoolean(KEY_IN_PROGRESS, false)) {
            strikes++
        }
        if (strikes >= MAX_STRIKES) {
            prefs.edit()
                .putInt(KEY_STRIKES, strikes)
                .putBoolean(KEY_IN_PROGRESS, false)
                .apply()
            return false
        }
        prefs.edit()
            .putInt(KEY_STRIKES, strikes)
            .putBoolean(KEY_IN_PROGRESS, true)
            .apply()
        return true
    }

    /** 初期化が正常完了したことを記録し、ストライクをクリアする。 */
    fun markHealthy() {
        prefs.edit()
            .putInt(KEY_VERSION, moduleVersion)
            .putInt(KEY_STRIKES, 0)
            .putBoolean(KEY_IN_PROGRESS, false)
            .apply()
    }

    /** 現在のモジュールバージョンでクラッシュ保護がブロック状態かを返す。 */
    fun isBlocked(): Boolean =
        prefs.getInt(KEY_VERSION, -1) == moduleVersion &&
            prefs.getInt(KEY_STRIKES, 0) >= MAX_STRIKES

    /** GUI 操作からクラッシュ保護のブロック状態を同期的に解除する。 */
    fun reset(): Boolean =
        prefs.edit()
            .putInt(KEY_VERSION, moduleVersion)
            .putInt(KEY_STRIKES, 0)
            .putBoolean(KEY_IN_PROGRESS, false)
            .commit()

    companion object {
        internal const val PREFS_NAME = "speaker_sound_crash_guard"
        private const val KEY_VERSION = "module_version"
        private const val KEY_STRIKES = "strikes"
        private const val KEY_IN_PROGRESS = "in_progress"
        private const val MAX_STRIKES = 3
    }
}
