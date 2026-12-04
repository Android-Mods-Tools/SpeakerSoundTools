package net.ryuya_dev.speakersoundtools

import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textview.MaterialTextView

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = (application as SoundToolsApp)
        val hasDolbyUi = runCatching {
            packageManager.getApplicationInfo(DOLBY_UI, PackageManager.ApplicationInfoFlags.of(0L))
        }.isSuccess
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left + dp(20), bars.top + dp(18), bars.right + dp(20), bars.bottom + dp(20))
            insets
        }
        root.addView(text(R.string.app_name, 28))
        root.addView(text(R.string.subtitle, 14).apply { setPadding(0, dp(4), 0, dp(16)) })

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val card = MaterialCardView(this).apply { addView(body) }
        root.addView(card)
        val toggle = MaterialSwitch(this).apply { setText(R.string.allow_speaker_toggle) }
        body.addView(toggle)
        val profiles = MaterialSwitch(this).apply { setText(R.string.show_advanced_profiles) }
        body.addView(profiles)
        body.addView(text(R.string.advanced_profiles_hint, 14).apply { setPadding(0, 0, 0, dp(8)) })
        val status = text(R.string.vector_required, 14)
        body.addView(status)
        setContentView(root)

        settings.state.observe(this) { state ->
            val canEdit = hasDolbyUi && state.connected && !state.saving
            toggle.setOnCheckedChangeListener(null)
            toggle.isChecked = state.allowSpeakerToggle
            toggle.isEnabled = canEdit
            toggle.setOnCheckedChangeListener { _, enabled -> settings.setSpeakerToggle(enabled) }
            profiles.setOnCheckedChangeListener(null)
            profiles.isChecked = state.showAdvancedProfiles
            profiles.isEnabled = canEdit
            profiles.setOnCheckedChangeListener { _, enabled -> settings.setAdvancedProfiles(enabled) }
            status.setText(when {
                !hasDolbyUi -> R.string.dolby_ui_absent
                state.failed -> R.string.save_failed
                state.saving -> R.string.saving
                state.connected -> R.string.vector_connected
                else -> R.string.vector_required
            })
        }
    }

    private fun text(res: Int, size: Int) = MaterialTextView(this).apply {
        setText(res)
        textSize = size.toFloat()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
