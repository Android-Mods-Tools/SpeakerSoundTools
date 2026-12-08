package net.ryuya_dev.speakersoundtools

import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.TextViewCompat
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textview.MaterialTextView

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = (application as SoundToolsApp)
        val hasDolbyUi = runCatching {
            packageManager.getApplicationInfo(DOLBY_UI, PackageManager.ApplicationInfoFlags.of(0L))
        }.isSuccess

        // The inset padding lives on a non-scrolling frame so content can never slide
        // underneath the status bar (seen in landscape before).
        val frame = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(MaterialR.attr.colorSurface))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = true
        }
        frame.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
        val side = sidePadding()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, dp(28), side, dp(32))
        }
        scroll.addView(root, ViewGroup.LayoutParams(MATCH, WRAP))
        ViewCompat.setOnApplyWindowInsetsListener(frame) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // Header: confident title, quiet one-line description.
        root.addView(text(R.string.app_name, MaterialR.attr.textAppearanceHeadlineMedium, MaterialR.attr.colorOnSurface).apply {
            ViewCompat.setAccessibilityHeading(this, true)
            setPadding(dp(4), 0, dp(4), 0)
        })
        root.addView(text(R.string.subtitle, MaterialR.attr.textAppearanceBodyLarge, MaterialR.attr.colorOnSurfaceVariant).apply {
            setPadding(dp(4), dp(6), dp(4), dp(24))
        })

        // Status strip: calm surface, semantic colour carried by an outline and a dot
        // instead of a saturated full-bleed slab.
        val dot = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val status = text(R.string.vector_required, MaterialR.attr.textAppearanceTitleSmall, MaterialR.attr.colorOnSurface).apply {
            gravity = Gravity.CENTER_VERTICAL
            ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
        }
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(18), dp(14), dp(18), dp(14))
            addView(dot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(14) })
            addView(status, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        val statusCard = MaterialCardView(this).apply {
            cardElevation = 0f
            radius = dp(18).toFloat()
            strokeWidth = dp(1)
            setCardBackgroundColor(color(MaterialR.attr.colorSurfaceContainerHigh))
            addView(statusRow)
        }
        root.addView(statusCard, LinearLayout.LayoutParams(MATCH, WRAP))

        // Section label + grouped list of settings.
        root.addView(text(R.string.section_speaker, MaterialR.attr.textAppearanceLabelLarge, androidx.appcompat.R.attr.colorPrimary).apply {
            ViewCompat.setAccessibilityHeading(this, true)
            letterSpacing = 0.04f
            setPadding(dp(4), dp(28), dp(4), dp(10))
        })
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val card = MaterialCardView(this).apply {
            cardElevation = 0f
            strokeWidth = 0
            radius = dp(22).toFloat()
            setCardBackgroundColor(color(MaterialR.attr.colorSurfaceContainerHigh))
            addView(body)
        }
        root.addView(card, LinearLayout.LayoutParams(MATCH, WRAP))

        val unavailable = hint(R.string.controls_unavailable).apply { visibility = View.GONE }
        body.addView(unavailable)

        val toggle = switch(R.string.allow_speaker_toggle)
        body.addView(toggle, rowParams())
        body.addView(hint(R.string.allow_speaker_toggle_hint))
        body.addView(MaterialDivider(this).apply {
            dividerInsetStart = dp(20)
            dividerInsetEnd = dp(20)
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(2); bottomMargin = dp(2) })
        val profiles = switch(R.string.show_advanced_profiles)
        body.addView(profiles, rowParams())
        body.addView(hint(R.string.advanced_profiles_hint))

        // クラッシュ保護セクション
        root.addView(text(R.string.section_crash_guard, MaterialR.attr.textAppearanceLabelLarge, androidx.appcompat.R.attr.colorPrimary).apply {
            ViewCompat.setAccessibilityHeading(this, true)
            letterSpacing = 0.04f
            setPadding(dp(4), dp(28), dp(4), dp(10))
        })
        val guardBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }
        guardBody.addView(text(R.string.crash_guard_hint, MaterialR.attr.textAppearanceBodyMedium, MaterialR.attr.colorOnSurfaceVariant).apply {
            setLineSpacing(dp(2).toFloat(), 1f)
        })
        val resetGuardButton = MaterialButton(this, null, MaterialR.attr.materialButtonOutlinedStyle).apply {
            setText(R.string.crash_guard_reset)
            minHeight = dp(48)
            minimumHeight = dp(48)
            setOnClickListener {
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(R.string.crash_guard_reset_title)
                    .setMessage(R.string.crash_guard_reset_message)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.crash_guard_reset_confirm) { _, _ ->
                        settings.resetCrashGuard { ok ->
                            if (isDestroyed || isFinishing) return@resetCrashGuard
                            val msg = if (ok) R.string.crash_guard_reset_done else R.string.save_failed
                            Snackbar.make(frame, msg, Snackbar.LENGTH_LONG).show()
                        }
                    }
                    .show()
            }
        }
        guardBody.addView(resetGuardButton, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })
        val guardCard = MaterialCardView(this).apply {
            cardElevation = 0f
            strokeWidth = 0
            radius = dp(22).toFloat()
            setCardBackgroundColor(color(MaterialR.attr.colorSurfaceContainerHigh))
            addView(guardBody)
        }
        root.addView(guardCard, LinearLayout.LayoutParams(MATCH, WRAP))

        root.addView(LicenseDocuments.button(this))
        setContentView(frame)
        WindowCompat.getInsetsController(window, frame).isAppearanceLightStatusBars =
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
            resetGuardButton.isEnabled = state.connected && !state.saving
            unavailable.visibility = if (hasDolbyUi && state.connected) View.GONE else View.VISIBLE
            val message = when {
                !hasDolbyUi -> R.string.dolby_ui_absent
                state.crashGuardBlocked -> R.string.crash_guard_blocked
                state.failed -> R.string.save_failed
                state.saving -> R.string.saving
                state.connected -> R.string.vector_connected
                else -> R.string.vector_required
            }
            status.setText(message)
            val accent = when (message) {
                R.string.dolby_ui_absent, R.string.save_failed, R.string.crash_guard_blocked -> androidx.appcompat.R.attr.colorError
                R.string.vector_connected -> androidx.appcompat.R.attr.colorPrimary
                R.string.saving -> MaterialR.attr.colorSecondary
                else -> MaterialR.attr.colorTertiary
            }
            val accentColor = color(accent)
            (dot.background as GradientDrawable).setColor(accentColor)
            statusCard.strokeColor = accentColor
        }
    }

    override fun onResume() {
        super.onResume()
        (application as SoundToolsApp).refreshGuardStatus()
    }

    private fun switch(res: Int) = MaterialSwitch(this).apply {
        setText(res)
        TextViewCompat.setTextAppearance(this, attrRes(MaterialR.attr.textAppearanceTitleMedium))
        // Disabled titles stay readable (on-surface-variant) instead of fading to 38 %;
        // the switch thumb/track still communicates the disabled state.
        setTextColor(
            ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(color(MaterialR.attr.colorOnSurfaceVariant), color(MaterialR.attr.colorOnSurface)),
            )
        )
        minHeight = dp(56)
        setPadding(dp(20), dp(10), dp(20), dp(2))
        switchPadding = dp(20)
    }

    // Supporting text keeps clear of the switch column so the row reads as two columns.
    private fun hint(res: Int) = text(res, MaterialR.attr.textAppearanceBodyMedium, MaterialR.attr.colorOnSurfaceVariant).apply {
        setPadding(dp(20), 0, dp(92), dp(16))
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    private fun rowParams() = LinearLayout.LayoutParams(MATCH, WRAP)

    private fun sidePadding(): Int {
        val width = resources.configuration.screenWidthDp
        return dp(maxOf(16, (width - 640) / 2))
    }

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
