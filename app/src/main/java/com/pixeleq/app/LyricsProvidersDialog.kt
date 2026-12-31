package com.pixeleq.app

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.DialogFragment
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.radiobutton.MaterialRadioButton
import java.util.Collections
import java.util.concurrent.Executors

private const val TYPE_HEADER = 0
private const val TYPE_CHOICE = 1
private const val TYPE_ORDER = 2
private const val TYPE_CLEAR = 3

/** Payload: cukup perbarui isi baris pilihan, tanpa bind penuh. */
private val STATE = Any()

/** Dialog, bukan bottom sheet, agar seret vertikal tidak berebut dengan gestur sheet. */
class LyricsProvidersDialog : DialogFragment() {
    private class HeaderHolder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.headerTitle)
        val subtitle: TextView = view.findViewById(R.id.headerSubtitle)
    }

    private class ChoiceHolder(view: View) : RecyclerView.ViewHolder(view) {
        val radio: MaterialRadioButton = view.findViewById(R.id.radio)
        val name: TextView = view.findViewById(R.id.choiceName)
        val detail: TextView = view.findViewById(R.id.choiceDetail)
        val nameColor = name.currentTextColor
        val detailColor = detail.currentTextColor
    }

    private class OrderHolder(view: View) : RecyclerView.ViewHolder(view) {
        val handle: View = view.findViewById(R.id.handle)
        val name: TextView = view.findViewById(R.id.name)
        val description: TextView = view.findViewById(R.id.description)
        val toggle: MaterialSwitch = view.findViewById(R.id.toggle)
    }

    private class ClearHolder(view: View) : RecyclerView.ViewHolder(view)

    // probe: jaringan dan cache; disk: pilihan dan hapus cache, berurutan sesuai ketukan
    private val probes = Executors.newFixedThreadPool(5)
    private val disk = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var activeListener: (() -> Unit)? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        val list = LayoutInflater.from(context)
            .inflate(R.layout.dialog_lyrics_providers, null) as RecyclerView
        bind(list)
        return MaterialAlertDialogBuilder(context)
            .setTitle(R.string.providers_title)
            .setView(list)
            .setPositiveButton(android.R.string.ok, null)
            .create()
    }

    private fun bind(list: RecyclerView) {
        val app = list.context.applicationContext
        val prefs = Prefs(app)
        val repository = LyricsRepository(app)
        val song = LyricsController.currentSong?.invoke() // sekali saja saat dialog dibuka
        val order = prefs.lyricsProviders.toMutableList()
        val providers = LyricsProvider.values()

        // semua teks disiapkan di sini agar bind tidak membuat String baru
        val songTitle = when {
            song == null -> getString(R.string.no_song)
            song.artist.isBlank() -> song.title
            else -> "${song.title} — ${song.artist}"
        }
        val thisSong = getString(R.string.this_song)
        val autoOrder = getString(R.string.auto_order)
        val autoName = getString(R.string.source_auto)
        val autoHint = getString(R.string.source_auto_hint)
        val kinds = intArrayOf(
            R.string.kind_searching, R.string.kind_failed, R.string.kind_word,
            R.string.kind_line, R.string.kind_plain, R.string.kind_missing
        ).associateWith { getString(it) }
        val kindsInUse = kinds.mapValues { getString(R.string.source_in_use, it.value) }
        val disabledColor = MaterialColors.getColor(
            list, com.google.android.material.R.attr.colorOutline, Color.GRAY)

        // baris 0 = judul lagu, lalu pilihan (indeks 0 = otomatis), judul urutan, urutan, tombol
        val choiceCount = if (song == null) 0 else providers.size + 1
        val orderHeader = 1 + choiceCount
        val orderStart = orderHeader + 1
        val clearAt = orderStart + order.size

        val results = arrayOfNulls<Probe>(providers.size)
        var selected = -1 // -1 = pilihan tersimpan belum dibaca

        fun kindOf(probe: Probe?) = when {
            probe == null -> R.string.kind_searching
            probe.failed -> R.string.kind_failed
            probe.kind == LyricsKind.WORD -> R.string.kind_word
            probe.kind == LyricsKind.LINE -> R.string.kind_line
            probe.kind == LyricsKind.PLAIN -> R.string.kind_plain
            else -> R.string.kind_missing
        }

        fun activeIndex(): Int {
            val playing = LyricsController.activeSong ?: return -1
            if (song == null || playing.title != song.title || playing.artist != song.artist) return -1
            return LyricsController.activeProvider?.ordinal ?: -1
        }
        var inUse = activeIndex()

        lateinit var touch: ItemTouchHelper
        lateinit var adapter: RecyclerView.Adapter<RecyclerView.ViewHolder>

        fun redraw(choice: Int) {
            if (choice in 0 until choiceCount) adapter.notifyItemChanged(1 + choice, STATE)
        }

        fun select(choice: Int) {
            if (song == null || selected < 0 || choice == selected) return
            val old = selected
            selected = choice
            redraw(old)
            redraw(choice)
            val provider = if (choice == 0) null else providers[choice - 1]
            disk.execute {
                repository.choose(song, provider)
                prefs.lyricsEpoch++ // controller memuat ulang lagu ini
            }
        }

        fun bindChoice(holder: ChoiceHolder, choice: Int) {
            val name: String
            val detail: String
            var enabled = true
            if (choice == 0) {
                name = autoName
                detail = autoHint
            } else {
                val index = choice - 1
                val probe = results[index]
                name = providers[index].title
                detail = (if (index == inUse) kindsInUse else kinds).getValue(kindOf(probe))
                enabled = probe == null || probe.failed || probe.kind != null
            }
            if (holder.name.text != name) holder.name.text = name
            if (holder.detail.text != detail) holder.detail.text = detail
            holder.radio.isChecked = choice == selected
            holder.radio.isEnabled = enabled
            holder.itemView.isEnabled = enabled
            holder.name.setTextColor(if (enabled) holder.nameColor else disabledColor)
            holder.detail.setTextColor(if (enabled) holder.detailColor else disabledColor)
        }

        adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = clearAt + 1

            override fun getItemViewType(position: Int) = when {
                position == 0 || position == orderHeader -> TYPE_HEADER
                position < orderHeader -> TYPE_CHOICE
                position < clearAt -> TYPE_ORDER
                else -> TYPE_CLEAR
            }

            @SuppressLint("ClickableViewAccessibility")
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val inflater = LayoutInflater.from(parent.context)
                fun inflate(layout: Int) = inflater.inflate(layout, parent, false)
                return when (viewType) {
                    TYPE_HEADER -> HeaderHolder(inflate(R.layout.item_lyrics_header))
                    TYPE_CHOICE -> ChoiceHolder(inflate(R.layout.item_lyrics_choice)).also { holder ->
                        holder.itemView.setOnClickListener {
                            val at = holder.bindingAdapterPosition
                            if (at != RecyclerView.NO_POSITION) select(at - 1)
                        }
                    }
                    TYPE_ORDER -> OrderHolder(inflate(R.layout.item_lyrics_provider)).also { holder ->
                        holder.handle.setOnTouchListener { _, event ->
                            if (event.actionMasked == MotionEvent.ACTION_DOWN) touch.startDrag(holder)
                            false
                        }
                        holder.toggle.setOnCheckedChangeListener { _, checked ->
                            val at = holder.bindingAdapterPosition - orderStart
                            // bind juga memicu listener ini: hanya simpan bila benar-benar berubah
                            if (at in order.indices && order[at].second != checked) {
                                order[at] = order[at].first to checked
                                prefs.lyricsProviders = order
                            }
                        }
                    }
                    else -> ClearHolder(inflate(R.layout.item_lyrics_clear)).also { holder ->
                        holder.itemView.findViewById<View>(R.id.clearCache).setOnClickListener {
                            disk.execute {
                                repository.clearCache()
                                prefs.lyricsEpoch++
                                main.post {
                                    Toast.makeText(app, R.string.cache_cleared, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                }
            }

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                when (holder) {
                    is HeaderHolder -> {
                        val first = position == 0
                        holder.title.text = if (first) thisSong else autoOrder
                        holder.subtitle.text = if (first) songTitle else ""
                        holder.subtitle.visibility = if (first) View.VISIBLE else View.GONE
                    }
                    is ChoiceHolder -> {
                        bindChoice(holder, position - 1)
                        holder.radio.jumpDrawablesToCurrentState() // tanpa animasi saat muncul
                    }
                    is OrderHolder -> {
                        val (provider, enabled) = order[position - orderStart]
                        holder.name.text = provider.title
                        holder.description.setText(provider.description)
                        holder.toggle.isChecked = enabled
                        holder.toggle.jumpDrawablesToCurrentState()
                        holder.toggle.contentDescription = provider.title
                    }
                }
            }

            override fun onBindViewHolder(
                holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>
            ) {
                if (holder is ChoiceHolder && payloads.isNotEmpty()) bindChoice(holder, position - 1)
                else onBindViewHolder(holder, position)
            }
        }

        touch = ItemTouchHelper(object : ItemTouchHelper.Callback() {
            override fun getMovementFlags(view: RecyclerView, holder: RecyclerView.ViewHolder) =
                if (holder is OrderHolder) {
                    makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0)
                } else 0

            // seret hanya lewat pegangan, agar tidak berebut dengan scroll
            override fun isLongPressDragEnabled() = false

            override fun canDropOver(
                view: RecyclerView, current: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder
            ) = target is OrderHolder

            override fun onMove(
                view: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder
            ): Boolean {
                val a = from.bindingAdapterPosition
                val b = to.bindingAdapterPosition
                if (a - orderStart !in order.indices || b - orderStart !in order.indices) return false
                Collections.swap(order, a - orderStart, b - orderStart)
                adapter.notifyItemMoved(a, b)
                return true
            }

            override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) {}

            // simpan sekali saat dilepas, bukan di tiap pergeseran
            override fun clearView(view: RecyclerView, holder: RecyclerView.ViewHolder) {
                super.clearView(view, holder)
                prefs.lyricsProviders = order
            }
        })

        list.layoutManager = LinearLayoutManager(list.context)
        list.itemAnimator = null // tanpa silang-pudar saat status berubah
        list.setHasFixedSize(true) // jumlah baris tetap
        list.setItemViewCacheSize(clearAt + 1) // semua baris disimpan: tak ada inflate/bind ulang
        list.adapter = adapter
        touch.attachToRecyclerView(list)

        val listener: () -> Unit = {
            val now = activeIndex()
            if (now != inUse) {
                val old = inUse
                inUse = now
                if (old >= 0) redraw(old + 1)
                if (now >= 0) redraw(now + 1)
            }
        }
        activeListener = listener
        LyricsController.onActiveChanged = listener

        if (song == null) return
        disk.execute {
            val saved = repository.choice(song)
            main.post {
                if (probes.isShutdown) return@post
                selected = if (saved == null) 0 else saved.ordinal + 1
                redraw(selected)
            }
        }
        for (provider in providers) {
            probes.execute {
                val probe = repository.probe(song, provider)
                main.post {
                    if (probes.isShutdown) return@post
                    results[provider.ordinal] = probe
                    redraw(provider.ordinal + 1)
                }
            }
        }
    }

    override fun onDestroy() {
        probes.shutdownNow()
        disk.shutdown() // tulisan yang sudah antre tetap diselesaikan
        main.removeCallbacksAndMessages(null)
        if (LyricsController.onActiveChanged === activeListener) LyricsController.onActiveChanged = null
        activeListener = null
        super.onDestroy()
    }
}