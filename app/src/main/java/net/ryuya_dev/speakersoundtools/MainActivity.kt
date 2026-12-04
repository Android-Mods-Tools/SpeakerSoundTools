package net.ryuya_dev.speakersoundtools

import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.TextViewCompat
import com.google.android.material.R as MaterialR
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textview.MaterialTextView

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = (application as SoundToolsApp)
        val hasDolbyUi = runCatching {
            packageManager.getApplicationInfo(DOLBY_UI, PackageManager.ApplicationInfoFlags.of(0L))
        }.isSuccess

        val scroll = ScrollView(this).apply {
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(24))
        }
        scroll.addView(root, ViewGroup.LayoutParams(MATCH, WRAP))
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // Header
        root.addView(text(R.string.app_name, MaterialR.attr.textAppearanceHeadlineMedium, MaterialR.attr.colorOnSurface).apply {
            ViewCompat.setAccessibilityHeading(this, true)
            setPadding(dp(4), 0, dp(4), 0)
        })
        root.addView(text(R.string.subtitle, MaterialR.attr.textAppearanceBodyLarge, MaterialR.attr.colorOnSurfaceVariant).apply {
            setPadding(dp(4), dp(4), dp(4), dp(20))
        })

        // Status banner (placed first so it is easy to spot)
        val status = text(R.string.vector_required, MaterialR.attr.textAppearanceTitleSmall, MaterialR.attr.colorOnSurface).apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
            minHeight = dp(48)
            gravity = android.view.Gravity.CENTER_VERTICAL
            ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
        }
        val statusCard = MaterialCardView(this).apply {
            strokeWidth = 0
            cardElevation = 0f
            addView(status)
        }
        root.addView(statusCard, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(16) })

        // Settings card
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val card = MaterialCardView(this).apply {
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(color(MaterialR.attr.colorSurfaceContainerLow))
            addView(body)
        }
        root.addView(card, LinearLayout.LayoutParams(MATCH, WRAP))

        val toggle = switch(R.string.allow_speaker_toggle)
        body.addView(toggle, rowParams())
        body.addView(hint(R.string.allow_speaker_toggle_hint))
        body.addView(MaterialDivider(this).apply {
            dividerInsetStart = dp(16)
            dividerInsetEnd = dp(16)
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4); bottomMargin = dp(4) })
        val profiles = switch(R.string.show_advanced_profiles)
        body.addView(profiles, rowParams())
        body.addView(hint(R.string.advanced_profiles_hint))

        setContentView(scroll)
        WindowCompat.getInsetsController(window, scroll).isAppearanceLightStatusBars =
            resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK != Configuration.UI_MODE_NIGHT_YES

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
            val message = when {
                !hasDolbyUi -> R.string.dolby_ui_absent
                state.failed -> R.string.save_failed
                state.saving -> R.string.saving
                state.connected -> R.string.vector_connected
                else -> R.string.vector_required
            }
            status.setText(message)
            val (bg, fg) = when (message) {
                R.string.dolby_ui_absent, R.string.save_failed ->
                    MaterialR.attr.colorErrorContainer to MaterialR.attr.colorOnErrorContainer
                R.string.vector_connected ->
                    MaterialR.attr.colorPrimaryContainer to MaterialR.attr.colorOnPrimaryContainer
                R.string.saving ->
                    MaterialR.attr.colorSecondaryContainer to MaterialR.attr.colorOnSecondaryContainer
                else ->
                    MaterialR.attr.colorTertiaryContainer to MaterialR.attr.colorOnTertiaryContainer
            }
            statusCard.setCardBackgroundColor(color(bg))
            status.setTextColor(color(fg))
        }
    }

    private fun switch(res: Int) = MaterialSwitch(this).apply {
        setText(res)
        val statefulTextColors = textColors
        TextViewCompat.setTextAppearance(this, attrRes(MaterialR.attr.textAppearanceTitleMedium))
        setTextColor(statefulTextColors)
        minHeight = dp(56)
        setPadding(dp(16), dp(8), dp(16), dp(4))
        switchPadding = dp(16)
    }

    private fun hint(res: Int) = text(res, MaterialR.attr.textAppearanceBodyMedium, MaterialR.attr.colorOnSurfaceVariant).apply {
        setPadding(dp(16), 0, dp(16), dp(12))
    }

    private fun rowParams() = LinearLayout.LayoutParams(MATCH, WRAP)

    private fun text(res: Int, appearanceAttr: Int, colorAttr: Int) = MaterialTextView(this).apply {
        TextViewCompat.setTextAppearance(this, attrRes(appearanceAttr))
        setTextColor(color(colorAttr))
        setText(res)
    }

    private fun attrRes(attr: Int): Int {
        val tv = TypedValue()
        theme.resolveAttribute(attr, tv, true)
        return tv.resourceId
    }

    private fun color(attr: Int) = MaterialColors.getColor(this, attr, "MainActivity")

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
