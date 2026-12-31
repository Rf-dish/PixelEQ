package com.pixeleq.app

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import androidx.fragment.app.DialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.shape.MaterialShapeDrawable

private const val GITHUB_URL = "https://github.com/Rf-dish/PixelEQ"

// Ganti di sini setelah akun dukungan siap
private const val SUPPORT_URL = "https://saweria.co/Rfdish"

/** Dialog "About". Warna aksen dibaca sekali saat dialog dibuka. */
class AboutDialog : DialogFragment() {
    private var accent = 0

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        val main = activity as? MainActivity
        val builder = MaterialAlertDialogBuilder(context)
        // inflate dengan context builder agar mengikuti tema dialog
        val view = LayoutInflater.from(builder.context).inflate(R.layout.dialog_about, null)
        accent = main?.activeAccent ?: MaterialColors.getColor(
            view, androidx.appcompat.R.attr.colorPrimary, Color.GRAY)
        // suasana musim gugur: latar dialog ikut hangat
        main?.moodCard?.let { card ->
            (builder.background as? MaterialShapeDrawable)?.fillColor = ColorStateList.valueOf(card)
        }
        bind(view)
        return builder
            .setView(view)
            .setPositiveButton(android.R.string.ok, null)
            .create()
    }

    override fun onStart() {
        super.onStart()
        // tombol dialog baru tersedia setelah dialog tampil
        (dialog as? AlertDialog)?.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(accent)
    }

    private fun bind(view: View) {
        val tint = ColorStateList.valueOf(accent)
        view.findViewById<TextView>(R.id.aboutName).setTextColor(accent)
        view.findViewById<TextView>(R.id.aboutVersion).text =
            getString(R.string.about_version, BuildConfig.VERSION_NAME)
        view.findViewById<TextView>(R.id.aboutDeveloperLabel).setTextColor(accent)

        view.findViewById<MaterialButton>(R.id.aboutGithub).apply {
            setTextColor(accent)
            strokeColor = tint
            rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 40))
            setOnClickListener { open(GITHUB_URL) }
        }

        // teks hitam atau putih, mana yang lebih kontras di atas aksen
        val onAccent = if (ColorUtils.calculateContrast(Color.WHITE, accent) >
            ColorUtils.calculateContrast(Color.BLACK, accent)
        ) Color.WHITE else Color.BLACK
        view.findViewById<MaterialButton>(R.id.aboutSupport).apply {
            backgroundTintList = tint
            setTextColor(onAccent)
            setOnClickListener { open(SUPPORT_URL) }
        }
    }

    private fun open(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            // tidak ada browser: tampilkan alamatnya agar bisa disalin manual
            Toast.makeText(requireContext(), getString(R.string.about_no_browser, url),
                Toast.LENGTH_LONG).show()
        }
    }
}