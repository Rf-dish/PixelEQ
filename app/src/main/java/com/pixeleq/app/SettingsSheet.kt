package com.pixeleq.app

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider

class SettingsSheet : BottomSheetDialogFragment() {
    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.sheet_settings, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val prefs = Prefs(requireContext())
        val offsetLabel = view.findViewById<TextView>(R.id.offsetLabel)
        val offset = view.findViewById<Slider>(R.id.offsetSlider)
        fun showOffset(ms: Int) {
            offsetLabel.text = getString(R.string.lyrics_offset, ms)
        }
        // dibulatkan agar selalu pas dengan stepSize
        val saved = prefs.lyricsOffset / 100 * 100
        offset.value = saved.toFloat()
        showOffset(saved)
        offset.addOnChangeListener { _, value, _ ->
            prefs.lyricsOffset = value.toInt()
            showOffset(value.toInt())
        }
        val kinetic = view.findViewById<MaterialSwitch>(R.id.kineticSwitch)
        kinetic.isChecked = prefs.kineticEffects
        kinetic.setOnCheckedChangeListener { _, checked -> prefs.kineticEffects = checked }
        val pauseJump = view.findViewById<MaterialSwitch>(R.id.pauseJumpSwitch)
        pauseJump.isChecked = prefs.pauseMascotJumpOnLyrics
        pauseJump.setOnCheckedChangeListener { _, checked -> prefs.pauseMascotJumpOnLyrics = checked }
        view.findViewById<View>(R.id.lyricsProviders).setOnClickListener {
            LyricsProvidersDialog().show(parentFragmentManager, "providers")
        }
        view.findViewById<View>(R.id.aboutButton).setOnClickListener {
            if (parentFragmentManager.findFragmentByTag("about") == null) {
                AboutDialog().show(parentFragmentManager, "about")
            }
        }
        val group = view.findViewById<RadioGroup>(R.id.themeGroup)
        group.check(
            when (prefs.themeMode) {
                Prefs.THEME_DARK -> R.id.themeDark
                Prefs.THEME_LIGHT -> R.id.themeLight
                else -> R.id.themeSystem
            }
        )
        group.setOnCheckedChangeListener { _, id ->
            prefs.themeMode = when (id) {
                R.id.themeDark -> Prefs.THEME_DARK
                R.id.themeLight -> Prefs.THEME_LIGHT
                else -> Prefs.THEME_SYSTEM
            }
            dismiss()
            AppCompatDelegate.setDefaultNightMode(prefs.nightMode)
        }
    }
}