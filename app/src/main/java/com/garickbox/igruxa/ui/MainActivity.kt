package com.garickbox.igruxa.ui

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.garickbox.igruxa.core.ConsoleSystem
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import com.google.android.material.button.MaterialButton

class MainActivity : AppCompatActivity() {

    private lateinit var repo: RomRepository
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyState: LinearLayout
    private lateinit var adapter: RomAdapter

    private var activeFilter: ConsoleSystem? = null
    private var allRoms: List<RomEntry> = emptyList()

    private lateinit var tabAll: MaterialButton
    private lateinit var tabNes: MaterialButton
    private lateinit var tabSega: MaterialButton

    private val pickRomLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            repo.importFromUri(uri)
                .onSuccess { entry ->
                    Toast.makeText(
                        this,
                        "Добавлено: ${entry.title} (${entry.system.badge})",
                        Toast.LENGTH_SHORT
                    ).show()
                    refreshLibrary()
                }
                .onFailure { err ->
                    Toast.makeText(
                        this,
                        "Ошибка: ${err.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = RomRepository(this)
        setContentView(buildUi())
        refreshLibrary()
    }

    override fun onResume() {
        super.onResume()
        refreshLibrary()
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#090B11"))
            setPadding(dp(16), dp(14), dp(16), dp(10))
        }

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        header.addView(TextView(this).apply {
            text = "IGRUXA"
            setTextColor(Color.WHITE)
            textSize = 26f
            setTypeface(null, Typeface.BOLD)
        })
        header.addView(TextView(this).apply {
            text = "8-Bit NES / Dendy · 16-Bit Sega Mega Drive · Мультитач + Проецирование на ТВ"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 13f
            setPadding(0, dp(2), 0, dp(10))
        })

        // Primary actions
        val actionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val addBtn = MaterialButton(this).apply {
            text = "+ Загрузить ROM"
            setBackgroundColor(Color.parseColor("#FF3D2E"))
            setTextColor(Color.WHITE)
            setOnClickListener { pickRomLauncher.launch(arrayOf("*/*")) }
        }
        val tvPadBtn = MaterialButton(this).apply {
            text = "🎮 Геймпад для ТВ"
            setBackgroundColor(Color.parseColor("#1E293B"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                startActivity(Intent(this@MainActivity, TvRemoteControllerActivity::class.java))
            }
        }
        val tvHostBtn = MaterialButton(this).apply {
            text = "📺 Режим ТВ"
            setBackgroundColor(Color.parseColor("#1E293B"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                startActivity(Intent(this@MainActivity, TvReceiverActivity::class.java))
            }
        }

        actionBar.addView(addBtn, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f
        ))
        actionBar.addView(tvPadBtn, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f
        ).apply { marginStart = dp(8) })
        actionBar.addView(tvHostBtn, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f
        ).apply { marginStart = dp(8) })
        header.addView(actionBar)

        // Filter row
        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        tabAll = MaterialButton(this).apply {
            text = "Все"
            setOnClickListener { setFilter(null) }
        }
        tabNes = MaterialButton(this).apply {
            text = "8-Bit NES"
            setOnClickListener { setFilter(ConsoleSystem.NES) }
        }
        tabSega = MaterialButton(this).apply {
            text = "16-Bit Sega"
            setOnClickListener { setFilter(ConsoleSystem.SEGA_MD) }
        }
        filterRow.addView(tabAll)
        filterRow.addView(tabNes, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8) })
        filterRow.addView(tabSega, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8) })
        header.addView(filterRow)

        root.addView(header)

        // Empty state
        emptyState = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#121622"))
            setPadding(dp(20), dp(28), dp(20), dp(28))
            addView(TextView(context).apply {
                text = "Библиотека пока пуста"
                setTextColor(Color.WHITE)
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
            })
            addView(TextView(context).apply {
                text = "Нажми «+ Загрузить ROM» и выбери файл игры:\n" +
                    "• 8-бит Dendy / NES (.nes, .fds)\n" +
                    "• 16-бит Sega Mega Drive (.md, .gen, .bin, .smd, .sms, .gg)\n" +
                    "• Архивы .zip (распакуются автоматически)\n\n" +
                    "Управление поддерживает полноценный мультитач (крестовина + бег + прыжок + A+B и 6 кнопок Sega одновременно)."
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 14f
                setPadding(0, dp(10), 0, dp(14))
            })
        }
        root.addView(emptyState)

        recyclerView = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
        }
        adapter = RomAdapter(
            onPlayPhone = { rom ->
                startActivity(
                    Intent(this, EmulationActivity::class.java)
                        .putExtra(EmulationActivity.EXTRA_ROM_ID, rom.id)
                )
            },
            onProjectToTv = { rom ->
                startActivity(
                    Intent(this, TvRemoteControllerActivity::class.java)
                        .putExtra(TvRemoteControllerActivity.EXTRA_ROM_ID, rom.id)
                )
            },
            onDelete = { rom ->
                AlertDialog.Builder(this)
                    .setTitle("Удалить ${rom.title}?")
                    .setPositiveButton("Удалить") { _, _ ->
                        repo.deleteRom(rom.id)
                        refreshLibrary()
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
        )
        recyclerView.adapter = adapter
        root.addView(
            recyclerView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        updateFilterButtons()
        return root
    }

    private fun setFilter(system: ConsoleSystem?) {
        activeFilter = system
        updateFilterButtons()
        applyFilter()
    }

    private fun updateFilterButtons() {
        styleFilterTab(tabAll, activeFilter == null, "#334155")
        styleFilterTab(tabNes, activeFilter == ConsoleSystem.NES, "#FF3D2E")
        styleFilterTab(tabSega, activeFilter == ConsoleSystem.SEGA_MD, "#2563EB")
    }

    private fun styleFilterTab(btn: MaterialButton, selected: Boolean, activeHex: String) {
        btn.setBackgroundColor(Color.parseColor(if (selected) activeHex else "#161C2C"))
        btn.setTextColor(Color.parseColor(if (selected) "#FFFFFF" else "#94A3B8"))
    }

    private fun refreshLibrary() {
        allRoms = repo.listRoms()
        applyFilter()
    }

    private fun applyFilter() {
        val filtered = if (activeFilter == null) {
            allRoms
        } else {
            allRoms.filter { it.system == activeFilter }
        }
        adapter.submitList(filtered)
        emptyState.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        recyclerView.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
    }

    private inner class RomAdapter(
        private val onPlayPhone: (RomEntry) -> Unit,
        private val onProjectToTv: (RomEntry) -> Unit,
        private val onDelete: (RomEntry) -> Unit
    ) : RecyclerView.Adapter<RomAdapter.Holder>() {

        private var items: List<RomEntry> = emptyList()

        fun submitList(newItems: List<RomEntry>) {
            items = newItems
            notifyDataSetChanged()
        }

        inner class Holder(
            val card: LinearLayout,
            val badge: TextView,
            val title: TextView,
            val subtitle: TextView,
            val playBtn: MaterialButton,
            val tvBtn: MaterialButton,
            val delBtn: MaterialButton
        ) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val ctx = parent.context
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#121622"))
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }

            val topRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val badge = TextView(ctx).apply {
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                setPadding(dp(8), dp(3), dp(8), dp(3))
            }
            val title = TextView(ctx).apply {
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                setPadding(dp(10), 0, 0, 0)
            }
            topRow.addView(badge)
            topRow.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(topRow)

            val subtitle = TextView(ctx).apply {
                textSize = 12f
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(0, dp(4), 0, dp(10))
            }
            card.addView(subtitle)

            val btnRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val playBtn = MaterialButton(ctx).apply {
                text = "▶ Играть"
                setBackgroundColor(Color.parseColor("#10B981"))
                setTextColor(Color.BLACK)
            }
            val tvBtn = MaterialButton(ctx).apply {
                text = "📺 На ТВ"
                setBackgroundColor(Color.parseColor("#2563EB"))
                setTextColor(Color.WHITE)
            }
            val delBtn = MaterialButton(ctx).apply {
                text = "✕"
                setBackgroundColor(Color.parseColor("#1E293B"))
                setTextColor(Color.parseColor("#94A3B8"))
            }

            btnRow.addView(playBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f))
            btnRow.addView(tvBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f).apply {
                marginStart = dp(8)
            })
            btnRow.addView(delBtn, LinearLayout.LayoutParams(dp(52), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            })
            card.addView(btnRow)

            return Holder(card, badge, title, subtitle, playBtn, tvBtn, delBtn)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            holder.badge.text = item.system.badge
            holder.badge.setBackgroundColor(
                Color.parseColor(if (item.system == ConsoleSystem.NES) "#FF3D2E" else "#2563EB")
            )
            holder.title.text = item.title
            val kb = (item.sizeBytes / 1024L).coerceAtLeast(1L)
            holder.subtitle.text = "${item.system.displayName} · $kb КБ · ${item.fileName}"
            holder.playBtn.setOnClickListener { onPlayPhone(item) }
            holder.tvBtn.setOnClickListener { onProjectToTv(item) }
            holder.delBtn.setOnClickListener { onDelete(item) }
        }

        override fun getItemCount(): Int = items.size
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
