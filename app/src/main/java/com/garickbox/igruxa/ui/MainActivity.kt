package com.garickbox.igruxa.ui

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.garickbox.igruxa.catalog.CatalogGame
import com.garickbox.igruxa.catalog.CatalogSource
import com.garickbox.igruxa.catalog.GameCatalogClient
import com.garickbox.igruxa.core.ConsoleSystem
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    companion object {
        private const val PREFS = "igruxa_catalog_prefs"
        private const val KEY_CUSTOM_REPO = "custom_github_source"
    }

    private enum class MainTab {
        MY_GAMES,
        GITHUB_CATALOG
    }

    private lateinit var repo: RomRepository
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyState: LinearLayout
    private lateinit var catalogBar: LinearLayout
    private lateinit var catalogStatusText: TextView
    private lateinit var searchInput: EditText

    private lateinit var localAdapter: RomAdapter
    private lateinit var catalogAdapter: CatalogAdapter

    private var currentTab = MainTab.MY_GAMES
    private var activeFilter: ConsoleSystem? = null
    private var catalogSource = CatalogSource.FEATURED
    private var searchQuery = ""

    private var allLocalRoms: List<RomEntry> = emptyList()
    private var allCatalogGames: List<CatalogGame> = emptyList()
    private var downloadingId: String? = null
    private var downloadPercent: Int = 0

    private lateinit var navMyGames: MaterialButton
    private lateinit var navCatalog: MaterialButton
    private lateinit var tabAll: MaterialButton
    private lateinit var tabNes: MaterialButton
    private lateinit var tabSega: MaterialButton

    private lateinit var srcFeatured: MaterialButton
    private lateinit var srcNesFull: MaterialButton
    private lateinit var srcSegaFull: MaterialButton
    private lateinit var srcCustom: MaterialButton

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
                    switchMainTab(MainTab.MY_GAMES)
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
        loadCatalog(CatalogSource.FEATURED)
    }

    override fun onResume() {
        super.onResume()
        refreshLibrary()
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#090B11"))
            setPadding(dp(14), dp(12), dp(14), dp(8))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(8))
        }

        header.addView(TextView(this).apply {
            text = "IGRUXA"
            setTextColor(Color.WHITE)
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
        })
        header.addView(TextView(this).apply {
            text = "8-Bit NES / Dendy · 16-Bit Sega · Мультитач + База GitHub + Режим ТВ"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            setPadding(0, dp(2), 0, dp(10))
        })

        // Top quick actions
        val actionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val addBtn = MaterialButton(this).apply {
            text = "+ Свой ROM"
            setBackgroundColor(Color.parseColor("#FF3D2E"))
            setTextColor(Color.WHITE)
            setOnClickListener { pickRomLauncher.launch(arrayOf("*/*")) }
        }
        val tvPadBtn = MaterialButton(this).apply {
            text = "🎮 Геймпад ТВ"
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

        actionBar.addView(addBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f))
        actionBar.addView(tvPadBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f).apply {
            marginStart = dp(6)
        })
        actionBar.addView(tvHostBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.95f).apply {
            marginStart = dp(6)
        })
        header.addView(actionBar)

        // Primary Mode Tabs: Мои игры vs Каталог GitHub
        val mainTabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        navMyGames = MaterialButton(this).apply {
            text = "📁 Мои игры"
            setOnClickListener { switchMainTab(MainTab.MY_GAMES) }
        }
        navCatalog = MaterialButton(this).apply {
            text = "🌐 Каталог игр (GitHub)"
            setOnClickListener { switchMainTab(MainTab.GITHUB_CATALOG) }
        }
        mainTabsRow.addView(navMyGames, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        mainTabsRow.addView(navCatalog, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f).apply {
            marginStart = dp(8)
        })
        header.addView(mainTabsRow)

        // Filter row (Все / 8-Bit / 16-Bit)
        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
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
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6) })
        filterRow.addView(tabSega, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6) })
        header.addView(filterRow)

        // GitHub Catalog sub-controls
        catalogBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(8), 0, 0)
        }

        val srcRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        srcFeatured = MaterialButton(this).apply {
            text = "Топ"
            setOnClickListener { loadCatalog(CatalogSource.FEATURED) }
        }
        srcNesFull = MaterialButton(this).apply {
            text = "NES (80+)"
            setOnClickListener { loadCatalog(CatalogSource.NES_FULL) }
        }
        srcSegaFull = MaterialButton(this).apply {
            text = "Sega (60+)"
            setOnClickListener { loadCatalog(CatalogSource.SEGA_FULL) }
        }
        srcCustom = MaterialButton(this).apply {
            text = "⚙ Свой"
            setOnClickListener { promptCustomRepo() }
        }
        srcRow.addView(srcFeatured, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f))
        srcRow.addView(srcNesFull, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f).apply { marginStart = dp(6) })
        srcRow.addView(srcSegaFull, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.05f).apply { marginStart = dp(6) })
        srcRow.addView(srcCustom, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f).apply { marginStart = dp(6) })
        catalogBar.addView(srcRow)

        searchInput = EditText(this).apply {
            hint = "Поиск игры в базе (например: Cave Story, Nova, Flappy)..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#121622"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            textSize = 14f
            isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    searchQuery = s?.toString()?.trim().orEmpty()
                    renderActiveList()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        catalogBar.addView(searchInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        catalogStatusText = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            setPadding(0, dp(6), 0, dp(2))
        }
        catalogBar.addView(catalogStatusText)

        header.addView(catalogBar)
        root.addView(header)

        // Empty state for local tab
        emptyState = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#121622"))
            setPadding(dp(20), dp(24), dp(20), dp(24))
            addView(TextView(context).apply {
                text = "У тебя пока нет локальных игр"
                setTextColor(Color.WHITE)
                textSize = 17f
                setTypeface(null, Typeface.BOLD)
            })
            addView(TextView(context).apply {
                text = "Открой «🌐 Каталог игр (GitHub)» — там уже доступны игры для 8-битной Денди и 16-битной Sega (скачиваются в 1 тап!), либо загрузи свой ROM (.nes, .md, .bin, .zip) с телефона."
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 13f
                setPadding(0, dp(8), 0, dp(14))
            })
            addView(MaterialButton(context).apply {
                text = "🌐 Перейти в Каталог игр (GitHub)"
                setBackgroundColor(Color.parseColor("#2563EB"))
                setTextColor(Color.WHITE)
                setOnClickListener { switchMainTab(MainTab.GITHUB_CATALOG) }
            })
        }
        root.addView(emptyState)

        localAdapter = RomAdapter(
            onPlayPhone = { rom -> launchPhone(rom) },
            onProjectToTv = { rom -> launchTv(rom) },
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

        catalogAdapter = CatalogAdapter(
            isDownloaded = { game -> findDownloadedMatch(game) != null },
            isDownloading = { game -> downloadingId == game.id },
            getProgress = { downloadPercent },
            onDownloadOrPlay = { game -> handleCatalogAction(game, toTv = false) },
            onProjectToTv = { game -> handleCatalogAction(game, toTv = true) }
        )

        recyclerView = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = localAdapter
        }
        root.addView(recyclerView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        updateNavStyles()
        return root
    }

    private fun switchMainTab(tab: MainTab) {
        currentTab = tab
        catalogBar.visibility = if (tab == MainTab.GITHUB_CATALOG) View.VISIBLE else View.GONE
        recyclerView.adapter = if (tab == MainTab.MY_GAMES) localAdapter else catalogAdapter
        updateNavStyles()
        renderActiveList()
        if (tab == MainTab.GITHUB_CATALOG && allCatalogGames.isEmpty()) {
            loadCatalog(catalogSource)
        }
    }

    private fun setFilter(system: ConsoleSystem?) {
        activeFilter = system
        updateNavStyles()
        renderActiveList()
    }

    private fun updateNavStyles() {
        styleTab(navMyGames, currentTab == MainTab.MY_GAMES, "#10B981", "#000000")
        styleTab(navCatalog, currentTab == MainTab.GITHUB_CATALOG, "#2563EB", "#FFFFFF")

        styleTab(tabAll, activeFilter == null, "#334155", "#FFFFFF")
        styleTab(tabNes, activeFilter == ConsoleSystem.NES, "#FF3D2E", "#FFFFFF")
        styleTab(tabSega, activeFilter == ConsoleSystem.SEGA_MD, "#2563EB", "#FFFFFF")

        styleTab(srcFeatured, catalogSource == CatalogSource.FEATURED, "#F59E0B", "#000000")
        styleTab(srcNesFull, catalogSource == CatalogSource.NES_FULL, "#FF3D2E", "#FFFFFF")
        styleTab(srcSegaFull, catalogSource == CatalogSource.SEGA_FULL, "#2563EB", "#FFFFFF")
        styleTab(srcCustom, catalogSource == CatalogSource.CUSTOM, "#8B5CF6", "#FFFFFF")
    }

    private fun styleTab(btn: MaterialButton, selected: Boolean, activeBg: String, activeFg: String) {
        btn.setBackgroundColor(Color.parseColor(if (selected) activeBg else "#161C2C"))
        btn.setTextColor(Color.parseColor(if (selected) activeFg else "#94A3B8"))
    }

    private fun refreshLibrary() {
        allLocalRoms = repo.listRoms()
        renderActiveList()
    }

    private fun loadCatalog(source: CatalogSource) {
        catalogSource = source
        updateNavStyles()
        catalogStatusText.text = "Загружаем список игр (${source.label})..."
        val customSpec = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_CUSTOM_REPO, null)

        lifecycleScope.launch {
            val res = GameCatalogClient.fetchCatalog(source, customSpec)
            res.onSuccess { list ->
                allCatalogGames = list
                catalogStatusText.text = "В базе игр: ${list.size} (${source.label})"
                renderActiveList()
            }.onFailure { err ->
                catalogStatusText.text = "Ошибка загрузки базы: ${err.message}"
                Toast.makeText(this@MainActivity, "Ошибка: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun promptCustomRepo() {
        val current = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_CUSTOM_REPO, "Garickbox/IGRUXA/catalog")
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(current)
            hint = "owner/repo или https://.../games.json"
        }
        AlertDialog.Builder(this)
            .setTitle("Своя база игр на GitHub")
            .setMessage("Введи GitHub-репозиторий (например Garickbox/my-roms) или прямую ссылку на games.json:")
            .setView(input)
            .setPositiveButton("Загрузить") { _, _ ->
                val spec = input.text.toString().trim()
                if (spec.isNotEmpty()) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_CUSTOM_REPO, spec).apply()
                    loadCatalog(CatalogSource.CUSTOM)
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun renderActiveList() {
        if (currentTab == MainTab.MY_GAMES) {
            val filtered = if (activeFilter == null) {
                allLocalRoms
            } else {
                allLocalRoms.filter { it.system == activeFilter }
            }
            localAdapter.submitList(filtered)
            emptyState.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
            recyclerView.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
        } else {
            emptyState.visibility = View.GONE
            recyclerView.visibility = View.VISIBLE
            val q = searchQuery.lowercase()
            val filtered = allCatalogGames.filter { game ->
                val matchesSys = activeFilter == null || game.system == activeFilter
                val matchesQuery = q.isEmpty() ||
                    game.title.lowercase().contains(q) ||
                    game.genre.lowercase().contains(q) ||
                    game.fileName.lowercase().contains(q)
                matchesSys && matchesQuery
            }
            catalogAdapter.submitList(filtered)
        }
    }

    private fun findDownloadedMatch(game: CatalogGame): RomEntry? {
        val targetBase = game.fileName.substringBeforeLast('.').lowercase()
        return allLocalRoms.firstOrNull { rom ->
            rom.system == game.system &&
                (rom.fileName.equals(game.fileName, ignoreCase = true) ||
                    rom.fileName.substringBeforeLast('.').equals(targetBase, ignoreCase = true))
        }
    }

    private fun handleCatalogAction(game: CatalogGame, toTv: Boolean) {
        val existing = findDownloadedMatch(game)
        if (existing != null) {
            if (toTv) launchTv(existing) else launchPhone(existing)
            return
        }
        if (downloadingId != null) {
            Toast.makeText(this, "Дождись окончания текущей загрузки", Toast.LENGTH_SHORT).show()
            return
        }

        downloadingId = game.id
        downloadPercent = 0
        catalogAdapter.notifyDataSetChanged()
        catalogStatusText.text = "Скачиваем ${game.title}..."

        lifecycleScope.launch {
            val dlRes = GameCatalogClient.downloadRom(game.downloadUrl) { pct ->
                runOnUiThread {
                    downloadPercent = pct
                    catalogAdapter.notifyDataSetChanged()
                }
            }
            dlRes.onSuccess { bytes ->
                repo.importBytes(game.fileName, bytes)
                    .onSuccess { entry ->
                        downloadingId = null
                        refreshLibrary()
                        catalogStatusText.text = "Скачано: ${entry.title}!"
                        if (toTv) launchTv(entry) else launchPhone(entry)
                    }
                    .onFailure { err ->
                        downloadingId = null
                        catalogAdapter.notifyDataSetChanged()
                        catalogStatusText.text = "Ошибка импорта: ${err.message}"
                        Toast.makeText(this@MainActivity, "Ошибка ROM: ${err.message}", Toast.LENGTH_LONG).show()
                    }
            }.onFailure { err ->
                downloadingId = null
                catalogAdapter.notifyDataSetChanged()
                catalogStatusText.text = "Ошибка сети: ${err.message}"
                Toast.makeText(this@MainActivity, "Ошибка скачивания: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun launchPhone(rom: RomEntry) {
        startActivity(
            Intent(this, EmulationActivity::class.java)
                .putExtra(EmulationActivity.EXTRA_ROM_ID, rom.id)
        )
    }

    private fun launchTv(rom: RomEntry) {
        startActivity(
            Intent(this, TvRemoteControllerActivity::class.java)
                .putExtra(TvRemoteControllerActivity.EXTRA_ROM_ID, rom.id)
        )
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

    private inner class CatalogAdapter(
        private val isDownloaded: (CatalogGame) -> Boolean,
        private val isDownloading: (CatalogGame) -> Boolean,
        private val getProgress: () -> Int,
        private val onDownloadOrPlay: (CatalogGame) -> Unit,
        private val onProjectToTv: (CatalogGame) -> Unit
    ) : RecyclerView.Adapter<CatalogAdapter.Holder>() {

        private var items: List<CatalogGame> = emptyList()

        fun submitList(newItems: List<CatalogGame>) {
            items = newItems
            notifyDataSetChanged()
        }

        inner class Holder(
            val card: LinearLayout,
            val badge: TextView,
            val title: TextView,
            val meta: TextView,
            val desc: TextView,
            val actionBtn: MaterialButton,
            val tvBtn: MaterialButton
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
            val meta = TextView(ctx).apply {
                textSize = 11f
                setTextColor(Color.parseColor("#F59E0B"))
            }
            topRow.addView(badge)
            topRow.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            topRow.addView(meta)
            card.addView(topRow)

            val desc = TextView(ctx).apply {
                textSize = 12f
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(0, dp(4), 0, dp(10))
            }
            card.addView(desc)

            val btnRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val actionBtn = MaterialButton(ctx)
            val tvBtn = MaterialButton(ctx).apply {
                text = "📺 На ТВ"
                setBackgroundColor(Color.parseColor("#2563EB"))
                setTextColor(Color.WHITE)
            }
            btnRow.addView(actionBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f))
            btnRow.addView(tvBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f).apply {
                marginStart = dp(8)
            })
            card.addView(btnRow)

            return Holder(card, badge, title, meta, desc, actionBtn, tvBtn)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val game = items[position]
            val downloaded = isDownloaded(game)
            val loading = isDownloading(game)

            holder.badge.text = game.system.badge
            holder.badge.setBackgroundColor(
                Color.parseColor(if (game.system == ConsoleSystem.NES) "#FF3D2E" else "#2563EB")
            )
            holder.title.text = game.title
            holder.meta.text = if (game.sizeKb > 0) "${game.genre} · ${game.sizeKb} КБ" else game.genre
            holder.desc.text = game.description

            when {
                loading -> {
                    holder.actionBtn.text = "Загрузка ${getProgress()}%..."
                    holder.actionBtn.setBackgroundColor(Color.parseColor("#F59E0B"))
                    holder.actionBtn.setTextColor(Color.BLACK)
                }
                downloaded -> {
                    holder.actionBtn.text = "▶ Скачано — Играть"
                    holder.actionBtn.setBackgroundColor(Color.parseColor("#10B981"))
                    holder.actionBtn.setTextColor(Color.BLACK)
                }
                else -> {
                    holder.actionBtn.text = "⬇ Скачать и играть"
                    holder.actionBtn.setBackgroundColor(Color.parseColor("#334155"))
                    holder.actionBtn.setTextColor(Color.WHITE)
                }
            }

            holder.actionBtn.setOnClickListener { onDownloadOrPlay(game) }
            holder.tvBtn.setOnClickListener { onProjectToTv(game) }
        }

        override fun getItemCount(): Int = items.size
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
