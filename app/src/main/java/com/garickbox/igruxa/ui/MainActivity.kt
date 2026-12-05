package com.garickbox.igruxa.ui

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.garickbox.igruxa.catalog.CatalogGame
import com.garickbox.igruxa.catalog.CatalogSource
import com.garickbox.igruxa.catalog.GameCatalogClient
import com.garickbox.igruxa.core.ConsoleSystem
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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
    private lateinit var libraryToolsBar: LinearLayout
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

    private lateinit var navMyGames: TextView
    private lateinit var navCatalog: TextView
    private lateinit var tabAll: TextView
    private lateinit var tabNes: TextView
    private lateinit var tabSega: TextView

    private lateinit var srcFeatured: TextView
    private lateinit var srcNesFull: TextView
    private lateinit var srcSegaFull: TextView
    private lateinit var srcCustom: TextView

    private val pickMultipleRomsLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            lifecycleScope.launch {
                val imported = withContext(Dispatchers.IO) { repo.importMultipleUris(uris) }
                if (imported > 0) {
                    Toast.makeText(this@MainActivity, "Добавлено игр: $imported", Toast.LENGTH_SHORT).show()
                    switchMainTab(MainTab.MY_GAMES)
                    refreshLibrary()
                } else {
                    Toast.makeText(
                        this@MainActivity,
                        "Не найдено поддерживаемых ROM (.nes, .md, .bin, .zip)",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private val pickFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            Toast.makeText(this, "Сканируем папку...", Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val imported = withContext(Dispatchers.IO) { repo.importFolderTree(treeUri) }
                if (imported > 0) {
                    Toast.makeText(this@MainActivity, "Импортировано из папки: $imported", Toast.LENGTH_SHORT).show()
                    switchMainTab(MainTab.MY_GAMES)
                    refreshLibrary()
                } else {
                    Toast.makeText(this@MainActivity, "В папке нет ROM-файлов (.nes, .md, .bin, .zip)", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = RomRepository(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.parseColor(UiKit.BG_CHASSIS)

        val root = buildUi()
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(
                bars.left + UiKit.dp(this, 14),
                bars.top + UiKit.dp(this, 10),
                bars.right + UiKit.dp(this, 14),
                bars.bottom + UiKit.dp(this, 8)
            )
            insets
        }

        refreshLibrary()
        loadCatalog(CatalogSource.FEATURED)
        if (RetroHostHelper.isTelevisionDevice(this)) {
            navMyGames.post { navMyGames.requestFocus() }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshLibrary()
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(UiKit.BG_CHASSIS))
        }

        // Top hardware console header
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, UiKit.dp(this@MainActivity, 10))
        }

        val brandCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brandCol.addView(TextView(this).apply {
            text = "IGRUXA"
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 21f
            letterSpacing = 0.08f
            setTypeface(null, Typeface.BOLD)
        })
        brandCol.addView(TextView(this).apply {
            text = "8-BIT DENDY / 16-BIT SEGA"
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            textSize = 10f
            letterSpacing = 0.06f
            typeface = Typeface.MONOSPACE
        })

        val tvPadBtn = UiKit.makeHardwareButton(
            this, "ПУЛЬТ ТВ",
            fillHex = UiKit.SURFACE_KEY_ALT,
            strokeHex = UiKit.BORDER_SUBTLE,
            textHex = UiKit.TEXT_MUTED,
            textSizeSp = 11f,
            padH = 11,
            padV = 7
        ).apply {
            setOnClickListener {
                startActivity(Intent(this@MainActivity, TvRemoteControllerActivity::class.java))
            }
        }
        val tvHostBtn = UiKit.makeHardwareButton(
            this, "ЭКРАН ТВ",
            fillHex = UiKit.SURFACE_KEY_ALT,
            strokeHex = UiKit.BORDER_SUBTLE,
            textHex = UiKit.TEXT_MUTED,
            textSizeSp = 11f,
            padH = 11,
            padV = 7
        ).apply {
            setOnClickListener {
                startActivity(Intent(this@MainActivity, TvReceiverActivity::class.java))
            }
        }

        topBar.addView(brandCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(tvPadBtn)
        topBar.addView(tvHostBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@MainActivity, 6) })
        root.addView(topBar)

        // Primary segmented switch: БИБЛИОТЕКА | КАТАЛОГ
        val mainTabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = UiKit.makeCardDrawable(this@MainActivity, fillHex = UiKit.SURFACE_KEY_ALT, radiusDp = 8)
            setPadding(UiKit.dp(context, 4), UiKit.dp(context, 4), UiKit.dp(context, 4), UiKit.dp(context, 4))
        }
        navMyGames = UiKit.makeHardwareButton(this, "МОИ ИГРЫ", textSizeSp = 12f, padV = 9).apply {
            setOnClickListener { switchMainTab(MainTab.MY_GAMES) }
        }
        navCatalog = UiKit.makeHardwareButton(this, "КАТАЛОГ ИГР", textSizeSp = 12f, padV = 9).apply {
            setOnClickListener { switchMainTab(MainTab.GITHUB_CATALOG) }
        }
        mainTabsRow.addView(navMyGames, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        mainTabsRow.addView(navCatalog, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = UiKit.dp(this@MainActivity, 4)
        })
        root.addView(mainTabsRow)

        // Filter row (Все / 8-Bit / 16-Bit)
        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(this@MainActivity, 8), 0, 0)
        }
        tabAll = UiKit.makeHardwareButton(this, "Все", textSizeSp = 12f, padH = 14, padV = 7).apply {
            setOnClickListener { setFilter(null) }
        }
        tabNes = UiKit.makeHardwareButton(this, "8-Bit Dendy", textSizeSp = 12f, padH = 14, padV = 7).apply {
            setOnClickListener { setFilter(ConsoleSystem.NES) }
        }
        tabSega = UiKit.makeHardwareButton(this, "16-Bit Sega", textSizeSp = 12f, padH = 14, padV = 7).apply {
            setOnClickListener { setFilter(ConsoleSystem.SEGA_MD) }
        }
        filterRow.addView(tabAll)
        filterRow.addView(tabNes, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@MainActivity, 6) })
        filterRow.addView(tabSega, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@MainActivity, 6) })
        root.addView(filterRow)

        // Library import toolbar (visible on MY_GAMES)
        libraryToolsBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(this@MainActivity, 8), 0, UiKit.dp(this@MainActivity, 6))
        }
        val addFilesBtn = UiKit.makeHardwareButton(
            this, "+ Выбрать ROM / ZIP",
            fillHex = "#241416",
            strokeHex = UiKit.NES_RED,
            textHex = "#FCA5A5",
            textSizeSp = 12f,
            padV = 8
        ).apply {
            setOnClickListener { pickMultipleRomsLauncher.launch(arrayOf("*/*")) }
        }
        val addFolderBtn = UiKit.makeHardwareButton(
            this, "+ Импорт папки",
            fillHex = UiKit.SURFACE_KEY,
            strokeHex = UiKit.BORDER_ACTIVE,
            textHex = UiKit.TEXT_MAIN,
            textSizeSp = 12f,
            padV = 8
        ).apply {
            setOnClickListener { pickFolderLauncher.launch(null) }
        }
        libraryToolsBar.addView(addFilesBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f))
        libraryToolsBar.addView(addFolderBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = UiKit.dp(this@MainActivity, 8)
        })
        root.addView(libraryToolsBar)

        // GitHub Catalog sub-controls (visible on GITHUB_CATALOG)
        catalogBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, UiKit.dp(this@MainActivity, 8), 0, UiKit.dp(this@MainActivity, 4))
        }

        val srcRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        srcFeatured = UiKit.makeHardwareButton(this, "Сборники / Хиты", textSizeSp = 11f, padH = 6, padV = 7).apply {
            setOnClickListener { loadCatalog(CatalogSource.FEATURED) }
        }
        srcNesFull = UiKit.makeHardwareButton(this, "NES (150+)", textSizeSp = 11f, padH = 6, padV = 7).apply {
            setOnClickListener { loadCatalog(CatalogSource.NES_FULL) }
        }
        srcSegaFull = UiKit.makeHardwareButton(this, "Sega (160+)", textSizeSp = 11f, padH = 6, padV = 7).apply {
            setOnClickListener { loadCatalog(CatalogSource.SEGA_FULL) }
        }
        srcCustom = UiKit.makeHardwareButton(this, "Свой репо", textSizeSp = 11f, padH = 6, padV = 7).apply {
            setOnClickListener { promptCustomRepo() }
        }
        srcRow.addView(srcFeatured, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        srcRow.addView(srcNesFull, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.95f).apply {
            marginStart = UiKit.dp(this@MainActivity, 5)
        })
        srcRow.addView(srcSegaFull, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.98f).apply {
            marginStart = UiKit.dp(this@MainActivity, 5)
        })
        srcRow.addView(srcCustom, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.92f).apply {
            marginStart = UiKit.dp(this@MainActivity, 5)
        })
        catalogBar.addView(srcRow)

        searchInput = EditText(this).apply {
            hint = "Поиск: Tetris, Rick, Cave Story, Ninja, 31-in-1..."
            setHintTextColor(Color.parseColor("#5B657A"))
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            background = UiKit.makeCardDrawable(this@MainActivity, fillHex = UiKit.SURFACE_PANEL, radiusDp = 6)
            setPadding(UiKit.dp(this@MainActivity, 12), UiKit.dp(this@MainActivity, 9), UiKit.dp(this@MainActivity, 12), UiKit.dp(this@MainActivity, 9))
            textSize = 13f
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
        ).apply { topMargin = UiKit.dp(this@MainActivity, 8) })

        catalogStatusText = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            textSize = 11f
            setPadding(0, UiKit.dp(this@MainActivity, 5), 0, UiKit.dp(this@MainActivity, 2))
        }
        catalogBar.addView(catalogStatusText)
        root.addView(catalogBar)

        // Empty state card
        emptyState = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.makeCardDrawable(this@MainActivity, accentHex = UiKit.AMBER)
            setPadding(UiKit.dp(this@MainActivity, 18), UiKit.dp(this@MainActivity, 18), UiKit.dp(this@MainActivity, 18), UiKit.dp(this@MainActivity, 18))
            addView(TextView(context).apply {
                text = "Библиотека пуста"
                setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
            })
            addView(TextView(context).apply {
                text = "Выбери свои файлы (.nes, .md, .bin, .zip) кнопками выше — можно сразу целой папкой, либо перейди в «КАТАЛОГ ИГР» и скачай проверенные ретро-игры в один клик."
                setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
                textSize = 13f
                setPadding(0, UiKit.dp(context, 6), 0, UiKit.dp(context, 14))
            })
            addView(UiKit.makeHardwareButton(
                context, "Открыть каталог игр",
                fillHex = "#142038", strokeHex = UiKit.SEGA_BLUE, textHex = "#DBEAFE"
            ).apply {
                setOnClickListener { switchMainTab(MainTab.GITHUB_CATALOG) }
            })
        }
        root.addView(emptyState, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = UiKit.dp(this@MainActivity, 8) })

        localAdapter = RomAdapter(
            onPlayPhone = { rom -> launchPhone(rom) },
            onProjectToTv = { rom -> launchTv(rom) },
            onDelete = { rom ->
                AlertDialog.Builder(this)
                    .setTitle("Удалить «${rom.title}»?")
                    .setPositiveButton("Удалить") { _, _ ->
                        repo.deleteRom(rom.id)
                        refreshLibrary()
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
        )

        catalogAdapter = CatalogAdapter(
            isDownloaded = { game ->
                if (game.isPack) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("pack_${game.id}", false)
                } else {
                    findDownloadedMatch(game) != null
                }
            },
            isDownloading = { game -> downloadingId == game.id },
            getProgress = { downloadPercent },
            onDownloadOrPlay = { game -> handleCatalogAction(game, toTv = false) },
            onProjectToTv = { game -> handleCatalogAction(game, toTv = true) }
        )

        recyclerView = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = localAdapter
            setPadding(0, UiKit.dp(this@MainActivity, 4), 0, UiKit.dp(this@MainActivity, 8))
            clipToPadding = false
        }
        root.addView(recyclerView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        updateNavStyles()
        return root
    }

    private fun switchMainTab(tab: MainTab) {
        currentTab = tab
        libraryToolsBar.visibility = if (tab == MainTab.MY_GAMES) View.VISIBLE else View.GONE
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
        UiKit.styleHardwareButton(
            navMyGames, currentTab == MainTab.MY_GAMES,
            accentFill = UiKit.SURFACE_KEY, accentStroke = UiKit.BORDER_ACTIVE, accentText = UiKit.TEXT_MAIN,
            idleFill = UiKit.SURFACE_KEY_ALT, idleStroke = UiKit.SURFACE_KEY_ALT
        )
        UiKit.styleHardwareButton(
            navCatalog, currentTab == MainTab.GITHUB_CATALOG,
            accentFill = UiKit.SURFACE_KEY, accentStroke = UiKit.SEGA_BLUE, accentText = UiKit.TEXT_MAIN,
            idleFill = UiKit.SURFACE_KEY_ALT, idleStroke = UiKit.SURFACE_KEY_ALT
        )

        UiKit.styleHardwareButton(tabAll, activeFilter == null, "#232A3B", "#475569", UiKit.TEXT_MAIN)
        UiKit.styleHardwareButton(tabNes, activeFilter == ConsoleSystem.NES, "#2C1416", UiKit.NES_RED, "#FCA5A5")
        UiKit.styleHardwareButton(tabSega, activeFilter == ConsoleSystem.SEGA_MD, "#132038", UiKit.SEGA_BLUE, "#BFDBFE")

        UiKit.styleHardwareButton(srcFeatured, catalogSource == CatalogSource.FEATURED, "#2A2010", UiKit.AMBER, "#FDE68A")
        UiKit.styleHardwareButton(srcNesFull, catalogSource == CatalogSource.NES_FULL, "#2C1416", UiKit.NES_RED, "#FCA5A5")
        UiKit.styleHardwareButton(srcSegaFull, catalogSource == CatalogSource.SEGA_FULL, "#132038", UiKit.SEGA_BLUE, "#BFDBFE")
        UiKit.styleHardwareButton(srcCustom, catalogSource == CatalogSource.CUSTOM, "#1F1B2E", "#8B5CF6", "#DDD6FE")
    }

    private fun refreshLibrary() {
        allLocalRoms = repo.listRoms()
        renderActiveList()
    }

    private fun loadCatalog(source: CatalogSource) {
        catalogSource = source
        updateNavStyles()
        catalogStatusText.text = "Загружаем список (${source.label})..."
        val customSpec = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_CUSTOM_REPO, null)

        lifecycleScope.launch {
            val res = GameCatalogClient.fetchCatalog(source, customSpec)
            res.onSuccess { list ->
                allCatalogGames = list
                catalogStatusText.text = "Найдено в каталоге: ${list.size} (${source.label})"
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
            .setTitle("Свой источник ROM на GitHub")
            .setMessage("Укажи репозиторий (например user/my-roms) или прямую ссылку на games.json:")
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
                    rom.fileName.substringBeforeLast('.').equals(targetBase, ignoreCase = true) ||
                    rom.title.equals(game.title, ignoreCase = true))
        }
    }

    private fun handleCatalogAction(game: CatalogGame, toTv: Boolean) {
        if (!game.isPack) {
            val existing = findDownloadedMatch(game)
            if (existing != null) {
                if (toTv) launchTv(existing) else launchPhone(existing)
                return
            }
        }
        if (downloadingId != null) {
            Toast.makeText(this, "Дождись окончания текущей загрузки", Toast.LENGTH_SHORT).show()
            return
        }

        downloadingId = game.id
        downloadPercent = 0
        catalogAdapter.notifyDataSetChanged()
        catalogStatusText.text = if (game.isPack) {
            "Скачиваем сборник «${game.title}»..."
        } else {
            "Скачиваем ${game.title}..."
        }

        lifecycleScope.launch {
            val tmpFile = File(cacheDir, "dl_${game.id}_${System.currentTimeMillis()}.tmp")
            val dlRes = GameCatalogClient.downloadToFile(
                primaryUrl = game.downloadUrl,
                fallbackUrl = game.fallbackUrl,
                destFile = tmpFile
            ) { pct ->
                runOnUiThread {
                    if (downloadPercent != pct) {
                        downloadPercent = pct
                        catalogAdapter.notifyDataSetChanged()
                    }
                }
            }
            dlRes.onSuccess { downloadedFile ->
                if (game.isPack) {
                    runOnUiThread { catalogStatusText.text = "Распаковываем игры из архива..." }
                }
                val importRes = withContext(Dispatchers.IO) {
                    try {
                        repo.importFromFile(game.fileName, downloadedFile)
                    } finally {
                        downloadedFile.delete()
                    }
                }
                importRes.onSuccess { entries ->
                    downloadingId = null
                    if (game.isPack) {
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("pack_${game.id}", true).apply()
                    }
                    refreshLibrary()
                    if (game.isPack || entries.size > 1) {
                        catalogStatusText.text = "Готово! Добавлено игр: ${entries.size}"
                        Toast.makeText(
                            this@MainActivity,
                            "Сборник установлен: добавлено ${entries.size} игр!",
                            Toast.LENGTH_LONG
                        ).show()
                        switchMainTab(MainTab.MY_GAMES)
                        setFilter(game.system)
                    } else {
                        val entry = entries.first()
                        catalogStatusText.text = "Готово: ${entry.title}"
                        if (toTv) launchTv(entry) else launchPhone(entry)
                    }
                }.onFailure { err ->
                    downloadingId = null
                    catalogAdapter.notifyDataSetChanged()
                    catalogStatusText.text = "Ошибка распаковки: ${err.message}"
                    Toast.makeText(this@MainActivity, "Ошибка ROM: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }.onFailure { err ->
                tmpFile.delete()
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

    private fun makeSystemTagBg(ctx: android.content.Context, sys: ConsoleSystem): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = UiKit.dp(ctx, 4).toFloat()
            setColor(Color.parseColor(if (sys == ConsoleSystem.NES) "#2C1416" else "#132038"))
            setStroke(UiKit.dp(ctx, 1).coerceAtLeast(1), Color.parseColor(if (sys == ConsoleSystem.NES) UiKit.NES_RED else UiKit.SEGA_BLUE))
        }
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
            val playBtn: TextView,
            val tvBtn: TextView,
            val delBtn: TextView
        ) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val ctx = parent.context
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 12), UiKit.dp(ctx, 14), UiKit.dp(ctx, 12))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiKit.dp(ctx, 9) }
            }

            val topRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val badge = TextView(ctx).apply {
                textSize = 10f
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
                setPadding(UiKit.dp(ctx, 7), UiKit.dp(ctx, 3), UiKit.dp(ctx, 7), UiKit.dp(ctx, 3))
            }
            val title = TextView(ctx).apply {
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
                setPadding(UiKit.dp(ctx, 10), 0, 0, 0)
            }
            topRow.addView(badge)
            topRow.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(topRow)

            val subtitle = TextView(ctx).apply {
                textSize = 11f
                setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
                setPadding(0, UiKit.dp(ctx, 4), 0, UiKit.dp(ctx, 10))
            }
            card.addView(subtitle)

            val btnRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val playBtn = UiKit.makeHardwareButton(
                ctx, "ИГРАТЬ",
                fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#D1FAE5",
                textSizeSp = 12f, padV = 8
            )
            val tvBtn = UiKit.makeHardwareButton(
                ctx, "НА ТВ",
                fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.BORDER_ACTIVE, textHex = UiKit.TEXT_MAIN,
                textSizeSp = 12f, padV = 8
            )
            val delBtn = UiKit.makeHardwareButton(
                ctx, "×",
                fillHex = UiKit.SURFACE_KEY_ALT, strokeHex = UiKit.BORDER_SUBTLE, textHex = UiKit.TEXT_MUTED,
                textSizeSp = 14f, padH = 0, padV = 7
            )

            btnRow.addView(playBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f))
            btnRow.addView(tvBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f).apply {
                marginStart = UiKit.dp(ctx, 8)
            })
            btnRow.addView(delBtn, LinearLayout.LayoutParams(UiKit.dp(ctx, 42), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = UiKit.dp(ctx, 8)
            })
            card.addView(btnRow)

            return Holder(card, badge, title, subtitle, playBtn, tvBtn, delBtn)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val accent = if (item.system == ConsoleSystem.NES) UiKit.NES_RED else UiKit.SEGA_BLUE
            holder.card.background = UiKit.makeCardDrawable(holder.card.context, accentHex = accent)
            holder.badge.text = item.system.badge
            holder.badge.background = makeSystemTagBg(holder.badge.context, item.system)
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
            val actionBtn: TextView,
            val tvBtn: TextView
        ) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val ctx = parent.context
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 12), UiKit.dp(ctx, 14), UiKit.dp(ctx, 12))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiKit.dp(ctx, 9) }
            }

            val topRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val badge = TextView(ctx).apply {
                textSize = 10f
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
                setPadding(UiKit.dp(ctx, 7), UiKit.dp(ctx, 3), UiKit.dp(ctx, 7), UiKit.dp(ctx, 3))
            }
            val title = TextView(ctx).apply {
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
                setPadding(UiKit.dp(ctx, 10), 0, UiKit.dp(ctx, 6), 0)
            }
            val meta = TextView(ctx).apply {
                textSize = 10f
                setTextColor(Color.parseColor(UiKit.AMBER))
            }
            topRow.addView(badge)
            topRow.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            topRow.addView(meta)
            card.addView(topRow)

            val desc = TextView(ctx).apply {
                textSize = 12f
                setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
                setPadding(0, UiKit.dp(ctx, 4), 0, UiKit.dp(ctx, 10))
            }
            card.addView(desc)

            val btnRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val actionBtn = UiKit.makeHardwareButton(ctx, "СКАЧАТЬ", textSizeSp = 12f, padV = 8)
            val tvBtn = UiKit.makeHardwareButton(
                ctx, "НА ТВ",
                fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.BORDER_ACTIVE, textHex = UiKit.TEXT_MAIN,
                textSizeSp = 12f, padV = 8
            )
            btnRow.addView(actionBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f))
            btnRow.addView(tvBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f).apply {
                marginStart = UiKit.dp(ctx, 8)
            })
            card.addView(btnRow)

            return Holder(card, badge, title, meta, desc, actionBtn, tvBtn)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val game = items[position]
            val downloaded = isDownloaded(game)
            val loading = isDownloading(game)
            val accent = if (game.system == ConsoleSystem.NES) UiKit.NES_RED else UiKit.SEGA_BLUE

            holder.card.background = UiKit.makeCardDrawable(holder.card.context, accentHex = accent)
            holder.badge.text = game.system.badge
            holder.badge.background = makeSystemTagBg(holder.badge.context, game.system)
            holder.title.text = game.title
            holder.meta.text = when {
                game.sizeKb >= 1024 -> String.format("%.1f МБ", game.sizeKb / 1024.0)
                game.sizeKb > 0 -> "${game.sizeKb} КБ"
                else -> game.genre
            }
            holder.desc.text = "${game.genre} · ${game.description}"
            holder.tvBtn.visibility = if (game.isPack) View.GONE else View.VISIBLE

            when {
                loading -> {
                    holder.actionBtn.text = "ЗАГРУЗКА ${getProgress()}%"
                    UiKit.styleHardwareButton(holder.actionBtn, true, "#2A2010", UiKit.AMBER, "#FDE68A")
                }
                game.isPack && downloaded -> {
                    holder.actionBtn.text = "УСТАНОВЛЕН · ОБНОВИТЬ"
                    UiKit.styleHardwareButton(holder.actionBtn, true, "#133528", UiKit.EMERALD, "#D1FAE5")
                }
                game.isPack -> {
                    holder.actionBtn.text = "СКАЧАТЬ СБОРНИК В БИБЛИОТЕКУ"
                    UiKit.styleHardwareButton(holder.actionBtn, true, "#1E2536", UiKit.AMBER, "#FDE68A")
                }
                downloaded -> {
                    holder.actionBtn.text = "ИГРАТЬ"
                    UiKit.styleHardwareButton(holder.actionBtn, true, "#133528", UiKit.EMERALD, "#D1FAE5")
                }
                else -> {
                    holder.actionBtn.text = "СКАЧАТЬ И ИГРАТЬ"
                    UiKit.styleHardwareButton(holder.actionBtn, true, UiKit.SURFACE_KEY, UiKit.BORDER_ACTIVE, UiKit.TEXT_MAIN)
                }
            }

            holder.actionBtn.setOnClickListener { onDownloadOrPlay(game) }
            holder.tvBtn.setOnClickListener { onProjectToTv(game) }
        }

        override fun getItemCount(): Int = items.size
    }
}
