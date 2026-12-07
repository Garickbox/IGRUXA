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
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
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
import com.garickbox.igruxa.core.BiosManager
import com.garickbox.igruxa.core.ConsoleSystem
import com.garickbox.igruxa.core.HardwareControllerConfig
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
        private const val KEY_LAST_CONSOLE = "last_selected_console"
    }

    private enum class MainTab {
        MY_GAMES,
        CATALOG
    }

    private lateinit var repo: RomRepository

    // Root views toggling between Step 1 (Console Picker) and Step 2 (Console Shell)
    private lateinit var pickerScreen: ScrollView
    private lateinit var shellScreen: LinearLayout

    // Console Picker count/status labels
    private lateinit var nesCardMeta: TextView
    private lateinit var segaCardMeta: TextView
    private lateinit var ps1CardMeta: TextView
    private lateinit var pickerGamepadStatus: TextView
    private lateinit var firstConsoleCard: LinearLayout

    // Console Shell header + Port 1 / Controller Config bar
    private lateinit var shellConsoleBadge: TextView
    private lateinit var shellConsoleTitle: TextView
    private lateinit var shellBiosBtn: TextView
    private lateinit var port1CycleBtn: TextView
    private lateinit var dualShockBtn: TextView
    private lateinit var padRemapBtn: TextView
    private lateinit var padStatusText: TextView

    // Console Shell library & catalog controls
    private lateinit var navMyGames: TextView
    private lateinit var navCatalog: TextView
    private lateinit var libraryToolsBar: LinearLayout
    private lateinit var catalogBar: LinearLayout
    private lateinit var srcGithubCatalog: TextView
    private lateinit var srcGameRomsLive: TextView
    private lateinit var srcCustom: TextView
    private lateinit var searchInput: EditText
    private lateinit var catalogStatusText: TextView
    private lateinit var emptyState: LinearLayout
    private lateinit var emptyStateDesc: TextView
    private lateinit var recyclerView: RecyclerView

    private lateinit var localAdapter: RomAdapter
    private lateinit var catalogAdapter: CatalogAdapter

    private var selectedConsole: ConsoleSystem? = null
    private var currentTab = MainTab.MY_GAMES
    private var catalogSource = CatalogSource.GITHUB_CATALOG
    private var searchQuery = ""

    private var allLocalRoms: List<RomEntry> = emptyList()
    private var allCatalogGames: List<CatalogGame> = emptyList()
    private var downloadingId: String? = null
    private var downloadPercent: Int = 0

    private val pickMultipleRomsLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            val hint = selectedConsole
            Toast.makeText(this, "Импортируем файлы...", Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val imported = withContext(Dispatchers.IO) {
                    repo.importMultipleUris(uris, hintSystem = hint)
                }
                if (imported > 0) {
                    Toast.makeText(this@MainActivity, "Добавлено игр: $imported", Toast.LENGTH_SHORT).show()
                    switchMainTab(MainTab.MY_GAMES)
                    refreshLibrary()
                } else {
                    val allowed = hint?.extensions?.joinToString(", ") { ".$it" }
                        ?: ".nes, .md, .chd, .pbp, .cue, .bin, .zip"
                    Toast.makeText(
                        this@MainActivity,
                        "Не найдено поддерживаемых файлов ($allowed)",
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
                    Toast.makeText(this@MainActivity, "В папке нет ROM/ISO/ZIP файлов", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private val pickBiosLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) { BiosManager.importFromUri(this@MainActivity, uri) }
                res.onSuccess { msg ->
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                    updateShellHeaderAndControllers()
                }.onFailure { err ->
                    Toast.makeText(this@MainActivity, "Ошибка BIOS: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // TV = ultra-lightweight client: launch straight into "Мой IP ..., жду подключения!"
        if (RetroHostHelper.isTelevisionDevice(this)) {
            startActivity(Intent(this, TvReceiverActivity::class.java))
            finish()
            return
        }

        repo = RomRepository(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.parseColor(UiKit.BG_CHASSIS)

        val root = buildRootUi()
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(
                bars.left + UiKit.dp(this, 14),
                bars.top + UiKit.dp(this, 10),
                bars.right + UiKit.dp(this, 14),
                bars.bottom + UiKit.dp(this, 10)
            )
            insets
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (selectedConsole != null) {
                    showConsolePicker()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        lifecycleScope.launch(Dispatchers.IO) {
            BiosManager.ensureBiosReady(this@MainActivity)
            withContext(Dispatchers.Main) {
                updateConsolePickerCounts()
                updateShellHeaderAndControllers()
            }
        }

        refreshLibrary()
        loadCatalog(CatalogSource.GITHUB_CATALOG)
        showConsolePicker()
    }

    override fun onResume() {
        super.onResume()
        refreshLibrary()
        updateConsolePickerCounts()
        updateShellHeaderAndControllers()
    }

    private fun buildRootUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(UiKit.BG_CHASSIS))
        }

        pickerScreen = buildConsolePickerScreen()
        shellScreen = buildConsoleShellScreen()

        root.addView(pickerScreen, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(shellScreen, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    // -------------------------------------------------------------------------
    // STEP 1: PHONE CONSOLE PICKER (8-BIT / 16-BIT / PS1)
    // -------------------------------------------------------------------------
    private fun buildConsolePickerScreen(): ScrollView {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 12))
        }

        // Top Brand + Role pill
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, UiKit.dp(context, 12))
        }
        val brandCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brandCol.addView(TextView(this).apply {
            text = "IGRUXA"
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 24f
            letterSpacing = 0.08f
            setTypeface(null, Typeface.BOLD)
        })
        brandCol.addView(TextView(this).apply {
            text = "ТЕЛЕФОН-СЕРВЕР · ВЫБЕРИ ПРИСТАВКУ"
            setTextColor(Color.parseColor(UiKit.AMBER))
            textSize = 10f
            letterSpacing = 0.06f
            typeface = Typeface.MONOSPACE
        })

        val tvHostBtn = UiKit.makeHardwareButton(
            this, "РЕЖИМ ТВ-ПРИЁМНИКА",
            fillHex = UiKit.SURFACE_KEY_ALT,
            strokeHex = UiKit.BORDER_ACTIVE,
            textHex = UiKit.TEXT_MAIN,
            textSizeSp = 11f,
            padH = 11,
            padV = 8
        ).apply {
            setOnClickListener {
                startActivity(Intent(this@MainActivity, TvReceiverActivity::class.java))
            }
        }
        header.addView(brandCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(tvHostBtn)
        content.addView(header)

        // 3 Big Console Cards
        val (nesCard, nesMeta) = buildConsoleChoiceCard(
            system = ConsoleSystem.NES,
            accentHex = UiKit.NES_RED,
            badgeText = "8-BIT",
            title = "DENDY / NES",
            subtitle = "Классика 8-бит · xBR 3× / CUT3 · 69 игр в каталоге"
        ) { enterConsoleShell(ConsoleSystem.NES) }
        firstConsoleCard = nesCard
        nesCardMeta = nesMeta
        content.addView(nesCard, cardMarginParams())

        val (segaCard, segaMeta) = buildConsoleChoiceCard(
            system = ConsoleSystem.SEGA_MD,
            accentHex = UiKit.SEGA_BLUE,
            badgeText = "16-BIT",
            title = "SEGA MEGA DRIVE",
            subtitle = "6-кнопочный пад · Hollow Knight 16-Bit · 106 игр в каталоге"
        ) { enterConsoleShell(ConsoleSystem.SEGA_MD) }
        segaCardMeta = segaMeta
        content.addView(segaCard, cardMarginParams())

        val (ps1Card, ps1Meta) = buildConsoleChoiceCard(
            system = ConsoleSystem.PS1,
            accentHex = UiKit.PS_INDIGO,
            badgeText = "PS1",
            title = "PLAYSTATION 1 (PSX)",
            subtitle = "DualShock · .chd / .pbp / .cue / .zip · 28+ игр RUS и GameROMs Live"
        ) { enterConsoleShell(ConsoleSystem.PS1) }
        ps1CardMeta = ps1Meta
        content.addView(ps1Card, cardMarginParams())

        // Port 1 & Phone-Server / TV-Client quick card
        val utilCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.makeCardDrawable(context, fillHex = UiKit.SURFACE_PANEL, accentHex = UiKit.EMERALD, radiusDp = 12)
            setPadding(UiKit.dp(context, 14), UiKit.dp(context, 12), UiKit.dp(context, 14), UiKit.dp(context, 12))
        }
        pickerGamepadStatus = TextView(this).apply {
            text = "Геймпад и Порт 1: проверка..."
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
        }
        utilCard.addView(pickerGamepadStatus)
        utilCard.addView(TextView(this).apply {
            text = "Все игры, ISO/ROM и сохранения хранятся на телефоне — при нажатии «НА ТВ» видео и звук транслируются на телевизор без загрузки его памяти."
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            textSize = 11f
            setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 10))
        })

        val utilBtnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val remapAllBtn = UiKit.makeHardwareButton(
            this, "Порт 1 / Кнопки",
            fillHex = "#1E1B4B", strokeHex = UiKit.PS_INDIGO, textHex = "#E0E7FF",
            textSizeSp = 12f, padV = 9
        ).apply {
            setOnClickListener {
                ControllerRemapDialog.show(this@MainActivity, ConsoleSystem.PS1) {
                    updateConsolePickerCounts()
                    updateShellHeaderAndControllers()
                }
            }
        }
        val legacyRemoteBtn = UiKit.makeHardwareButton(
            this, "Wi-Fi Пульт ТВ",
            fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.BORDER_ACTIVE, textHex = UiKit.TEXT_MAIN,
            textSizeSp = 12f, padV = 9
        ).apply {
            setOnClickListener {
                startActivity(Intent(this@MainActivity, TvRemoteControllerActivity::class.java))
            }
        }
        utilBtnRow.addView(remapAllBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f))
        utilBtnRow.addView(legacyRemoteBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f).apply {
            marginStart = UiKit.dp(this@MainActivity, 8)
        })
        utilCard.addView(utilBtnRow)

        content.addView(utilCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = UiKit.dp(this@MainActivity, 4) })

        scroll.addView(content)
        return scroll
    }

    private fun buildConsoleChoiceCard(
        system: ConsoleSystem,
        accentHex: String,
        badgeText: String,
        title: String,
        subtitle: String,
        onClick: () -> Unit
    ): Pair<LinearLayout, TextView> {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            background = UiKit.makeCardDrawable(context, fillHex = UiKit.SURFACE_PANEL, accentHex = accentHex, radiusDp = 12)
            setPadding(UiKit.dp(context, 18), UiKit.dp(context, 14), UiKit.dp(context, 16), UiKit.dp(context, 14))
            setOnClickListener { onClick() }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val badge = TextView(this).apply {
            text = badgeText
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 11f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(UiKit.dp(context, 9), UiKit.dp(context, 4), UiKit.dp(context, 9), UiKit.dp(context, 4))
            background = makeSystemTagBg(context, system)
        }
        val titleTv = TextView(this).apply {
            text = title
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setPadding(UiKit.dp(context, 12), 0, 0, 0)
        }
        val enterArrow = UiKit.makeHardwareButton(
            this, "ОТКРЫТЬ →",
            fillHex = UiKit.SURFACE_KEY, strokeHex = accentHex, textHex = UiKit.TEXT_MAIN,
            textSizeSp = 11f, padH = 10, padV = 6
        ).apply {
            isFocusable = false
            isClickable = false
        }
        topRow.addView(badge)
        topRow.addView(titleTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topRow.addView(enterArrow)
        card.addView(topRow)

        card.addView(TextView(this).apply {
            text = subtitle
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            textSize = 12f
            setPadding(0, UiKit.dp(context, 6), 0, UiKit.dp(context, 6))
        })

        val metaTv = TextView(this).apply {
            text = "Моих игр: 0"
            setTextColor(Color.parseColor(accentHex))
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
        }
        card.addView(metaTv)
        return card to metaTv
    }

    private fun cardMarginParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = UiKit.dp(this@MainActivity, 10) }

    // -------------------------------------------------------------------------
    // STEP 2: CONSOLE SHELL (SELECTED CONSOLE + PORT 1 BAR + LIBRARY + CATALOG)
    // -------------------------------------------------------------------------
    private fun buildConsoleShellScreen(): LinearLayout {
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        // Top Bar: [← Приставки] [BADGE TITLE] [BIOS / ТВ]
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, UiKit.dp(context, 8))
        }
        val backBtn = UiKit.makeHardwareButton(
            this, "← Приставки",
            fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.BORDER_ACTIVE, textHex = UiKit.TEXT_MAIN,
            textSizeSp = 12f, padH = 11, padV = 8
        ).apply {
            setOnClickListener { showConsolePicker() }
        }

        val titleWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiKit.dp(context, 10), 0, UiKit.dp(context, 6), 0)
        }
        shellConsoleBadge = TextView(this).apply {
            textSize = 10f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            setPadding(UiKit.dp(context, 7), UiKit.dp(context, 3), UiKit.dp(context, 7), UiKit.dp(context, 3))
        }
        shellConsoleTitle = TextView(this).apply {
            text = "IGRUXA"
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setPadding(UiKit.dp(context, 8), 0, 0, 0)
        }
        titleWrap.addView(shellConsoleBadge)
        titleWrap.addView(shellConsoleTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        shellBiosBtn = UiKit.makeHardwareButton(
            this, "BIOS",
            fillHex = "#1E1B4B", strokeHex = UiKit.PS_INDIGO, textHex = "#C7D2FE",
            textSizeSp = 11f, padH = 10, padV = 7
        ).apply {
            setOnClickListener { showPs1BiosDialog() }
        }

        topBar.addView(backBtn)
        topBar.addView(titleWrap, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(shellBiosBtn)
        shell.addView(topBar)

        // Explicit Port 1 & Controller Config Bar right on the Console Shell screen
        val padCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.makeCardDrawable(context, fillHex = UiKit.SURFACE_PANEL, accentHex = UiKit.BORDER_ACTIVE, radiusDp = 9)
            setPadding(UiKit.dp(context, 10), UiKit.dp(context, 8), UiKit.dp(context, 10), UiKit.dp(context, 8))
        }
        padStatusText = TextView(this).apply {
            text = "Порт 1: проверка геймпада..."
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            textSize = 11f
            setPadding(0, 0, 0, UiKit.dp(context, 6))
        }
        padCard.addView(padStatusText)

        val padBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        port1CycleBtn = UiKit.makeHardwareButton(
            this, "Порт 1: Физический",
            fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#D1FAE5",
            textSizeSp = 11f, padH = 8, padV = 7
        ).apply {
            setOnClickListener {
                val next = HardwareControllerConfig.getPort1Priority(this@MainActivity).next()
                HardwareControllerConfig.setPort1Priority(this@MainActivity, next)
                Toast.makeText(this@MainActivity, "${next.label}\n${next.description}", Toast.LENGTH_LONG).show()
                updateShellHeaderAndControllers()
            }
        }
        dualShockBtn = UiKit.makeHardwareButton(
            this, "DualShock",
            fillHex = "#1E1B4B", strokeHex = UiKit.PS_INDIGO, textHex = "#E0E7FF",
            textSizeSp = 11f, padH = 8, padV = 7
        ).apply {
            setOnClickListener {
                val next = !HardwareControllerConfig.isPs1DualShockEnabled(this@MainActivity)
                HardwareControllerConfig.setPs1DualShockEnabled(this@MainActivity, next)
                Toast.makeText(
                    this@MainActivity,
                    if (next) "PS1: DualShock (стики + вибро)" else "PS1: Digital Standard (для старых игр)",
                    Toast.LENGTH_SHORT
                ).show()
                updateShellHeaderAndControllers()
            }
        }
        padRemapBtn = UiKit.makeHardwareButton(
            this, "Кнопки / Тест",
            fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.BORDER_ACTIVE, textHex = UiKit.TEXT_MAIN,
            textSizeSp = 11f, padH = 8, padV = 7
        ).apply {
            setOnClickListener {
                val sys = selectedConsole ?: ConsoleSystem.NES
                ControllerRemapDialog.show(this@MainActivity, sys) {
                    updateShellHeaderAndControllers()
                    updateConsolePickerCounts()
                }
            }
        }
        padBtnRow.addView(port1CycleBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.45f))
        padBtnRow.addView(dualShockBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f).apply {
            marginStart = UiKit.dp(this@MainActivity, 6)
        })
        padBtnRow.addView(padRemapBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.95f).apply {
            marginStart = UiKit.dp(this@MainActivity, 6)
        })
        padCard.addView(padBtnRow)
        shell.addView(padCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = UiKit.dp(this@MainActivity, 8) })

        // Primary segmented switch: МОИ ИГРЫ | КАТАЛОГ ИГР
        val mainTabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = UiKit.makeCardDrawable(this@MainActivity, fillHex = UiKit.SURFACE_KEY_ALT, radiusDp = 8)
            setPadding(UiKit.dp(context, 4), UiKit.dp(context, 4), UiKit.dp(context, 4), UiKit.dp(context, 4))
        }
        navMyGames = UiKit.makeHardwareButton(this, "МОИ ИГРЫ", textSizeSp = 12f, padV = 9).apply {
            setOnClickListener { switchMainTab(MainTab.MY_GAMES) }
        }
        navCatalog = UiKit.makeHardwareButton(this, "КАТАЛОГ ИГР", textSizeSp = 12f, padV = 9).apply {
            setOnClickListener { switchMainTab(MainTab.CATALOG) }
        }
        mainTabsRow.addView(navMyGames, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        mainTabsRow.addView(navCatalog, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = UiKit.dp(this@MainActivity, 4)
        })
        shell.addView(mainTabsRow)

        // Library import toolbar (+ Файл, + Папка, + URL)
        libraryToolsBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(this@MainActivity, 8), 0, UiKit.dp(this@MainActivity, 6))
        }
        val addFilesBtn = UiKit.makeHardwareButton(
            this, "+ Файл / ZIP",
            fillHex = "#241416", strokeHex = UiKit.NES_RED, textHex = "#FCA5A5",
            textSizeSp = 12f, padV = 8
        ).apply {
            setOnClickListener { pickMultipleRomsLauncher.launch(arrayOf("*/*")) }
        }
        val addFolderBtn = UiKit.makeHardwareButton(
            this, "+ Папка",
            fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.BORDER_ACTIVE, textHex = UiKit.TEXT_MAIN,
            textSizeSp = 12f, padV = 8
        ).apply {
            setOnClickListener { pickFolderLauncher.launch(null) }
        }
        val addUrlBtn = UiKit.makeHardwareButton(
            this, "+ Ссылка URL",
            fillHex = "#142038", strokeHex = UiKit.SEGA_BLUE, textHex = "#DBEAFE",
            textSizeSp = 12f, padV = 8
        ).apply {
            setOnClickListener { promptDirectUrlDownload() }
        }
        libraryToolsBar.addView(addFilesBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f))
        libraryToolsBar.addView(addFolderBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f).apply {
            marginStart = UiKit.dp(this@MainActivity, 6)
        })
        libraryToolsBar.addView(addUrlBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f).apply {
            marginStart = UiKit.dp(this@MainActivity, 6)
        })
        shell.addView(libraryToolsBar)

        // Catalog sub-controls
        catalogBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, UiKit.dp(this@MainActivity, 8), 0, UiKit.dp(this@MainActivity, 4))
        }
        val srcRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        srcGithubCatalog = UiKit.makeHardwareButton(this, "Каталог IGRUXA", textSizeSp = 11f, padH = 8, padV = 7).apply {
            setOnClickListener { loadCatalog(CatalogSource.GITHUB_CATALOG) }
        }
        srcGameRomsLive = UiKit.makeHardwareButton(this, "GameROMs PS1 Live", textSizeSp = 11f, padH = 8, padV = 7).apply {
            setOnClickListener { loadCatalog(CatalogSource.GAMEROMS_PS1) }
        }
        srcCustom = UiKit.makeHardwareButton(this, "Свой репо", textSizeSp = 11f, padH = 8, padV = 7).apply {
            setOnClickListener { promptCustomRepo() }
        }
        srcRow.addView(srcGithubCatalog, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.05f))
        srcRow.addView(srcGameRomsLive, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f).apply {
            marginStart = UiKit.dp(this@MainActivity, 5)
        })
        srcRow.addView(srcCustom, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f).apply {
            marginStart = UiKit.dp(this@MainActivity, 5)
        })
        catalogBar.addView(srcRow)

        searchInput = EditText(this).apply {
            hint = "Поиск игры по названию или жанру..."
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
        ).apply { topMargin = UiKit.dp(this@MainActivity, 7) })

        catalogStatusText = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            textSize = 11f
            setPadding(0, UiKit.dp(this@MainActivity, 5), 0, UiKit.dp(this@MainActivity, 2))
        }
        catalogBar.addView(catalogStatusText)
        shell.addView(catalogBar)

        // Empty state card
        emptyState = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.makeCardDrawable(this@MainActivity, accentHex = UiKit.AMBER)
            setPadding(UiKit.dp(this@MainActivity, 18), UiKit.dp(this@MainActivity, 16), UiKit.dp(this@MainActivity, 18), UiKit.dp(this@MainActivity, 16))
            addView(TextView(context).apply {
                text = "Для этой приставки пока нет игр"
                setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
            })
            emptyStateDesc = TextView(context).apply {
                text = "Добавь свои файлы кнопками выше или скачай в один клик из «КАТАЛОГ ИГР» — всё хранится только на телефоне."
                setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
                textSize = 13f
                setPadding(0, UiKit.dp(context, 6), 0, UiKit.dp(context, 14))
            }
            addView(emptyStateDesc)
            addView(UiKit.makeHardwareButton(
                context, "Открыть каталог игр",
                fillHex = "#142038", strokeHex = UiKit.SEGA_BLUE, textHex = "#DBEAFE"
            ).apply {
                setOnClickListener { switchMainTab(MainTab.CATALOG) }
            })
        }
        shell.addView(emptyState, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = UiKit.dp(this@MainActivity, 8) })

        localAdapter = RomAdapter(
            onPlayPhone = { rom -> launchPhone(rom) },
            onProjectToTv = { rom -> launchTvStream(rom) },
            onDelete = { rom ->
                AlertDialog.Builder(this)
                    .setTitle("Удалить «${rom.title}»?")
                    .setPositiveButton("Удалить") { _, _ ->
                        repo.deleteRom(rom.id)
                        refreshLibrary()
                        updateConsolePickerCounts()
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
            setPadding(0, UiKit.dp(this@MainActivity, 4), 0, UiKit.dp(this@MainActivity, 8))
            clipToPadding = false
        }
        shell.addView(recyclerView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        updateNavStyles()
        return shell
    }

    private fun showConsolePicker() {
        selectedConsole = null
        pickerScreen.visibility = View.VISIBLE
        shellScreen.visibility = View.GONE
        updateConsolePickerCounts()
        firstConsoleCard.post { firstConsoleCard.requestFocus() }
    }

    private fun enterConsoleShell(system: ConsoleSystem) {
        selectedConsole = system
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_LAST_CONSOLE, system.id).apply()
        pickerScreen.visibility = View.GONE
        shellScreen.visibility = View.VISIBLE

        searchQuery = ""
        searchInput.setText("")
        searchInput.hint = when (system) {
            ConsoleSystem.NES -> "Поиск Dendy: Contra, Battle City, Mario, Chip 'n Dale..."
            ConsoleSystem.SEGA_MD -> "Поиск Sega: Mortal Kombat, Sonic, Hollow Knight, Streets of Rage..."
            ConsoleSystem.PS1 -> "Поиск PS1: Tekken 3, Resident Evil, Silent Hill, Diablo..."
        }
        emptyStateDesc.text = when (system) {
            ConsoleSystem.PS1 -> "Добавь .chd, .pbp, .cue/.bin, .iso или .zip архив с игрой PS1, либо открой «КАТАЛОГ ИГР» / GameROMs PS1 Live."
            else -> "Добавь ROM/ZIP с телефона кнопками выше, либо открой «КАТАЛОГ ИГР» и скачай любую игру в один клик."
        }

        // Reset catalog source to unified JSON when moving out of GameROMs PS1 Live onto NES/Sega
        if (system != ConsoleSystem.PS1 && catalogSource == CatalogSource.GAMEROMS_PS1) {
            loadCatalog(CatalogSource.GITHUB_CATALOG)
        }

        updateShellHeaderAndControllers()
        val hasLocal = allLocalRoms.any { it.system == system }
        switchMainTab(if (hasLocal) MainTab.MY_GAMES else MainTab.CATALOG)
    }

    private fun updateConsolePickerCounts() {
        if (!::nesCardMeta.isInitialized) return
        val nesLocal = allLocalRoms.count { it.system == ConsoleSystem.NES }
        val mdLocal = allLocalRoms.count { it.system == ConsoleSystem.SEGA_MD }
        val ps1Local = allLocalRoms.count { it.system == ConsoleSystem.PS1 }

        val nesCat = allCatalogGames.count { it.system == ConsoleSystem.NES }
        val mdCat = allCatalogGames.count { it.system == ConsoleSystem.SEGA_MD }
        val ps1Cat = allCatalogGames.count { it.system == ConsoleSystem.PS1 }

        nesCardMeta.text = "На телефоне: $nesLocal  ·  В каталоге: ${if (nesCat > 0) nesCat else 69}"
        segaCardMeta.text = "На телефоне: $mdLocal  ·  В каталоге: ${if (mdCat > 0) mdCat else 106}"
        val bios = BiosManager.getStatus(this)
        ps1CardMeta.text = "На телефоне: $ps1Local  ·  В каталоге: ${if (ps1Cat > 0) ps1Cat else 28}  ·  ${bios.shortLabel()}"

        val pads = HardwareControllerConfig.getConnectedControllers()
        val p1 = HardwareControllerConfig.getPort1Priority(this)
        pickerGamepadStatus.text = if (pads.isNotEmpty()) {
            "Подключён геймпад: ${pads.joinToString(", ")} · ${p1.shortLabel}"
        } else {
            "${p1.shortLabel} · Внешний BT/USB геймпад не обнаружен"
        }
    }

    private fun updateShellHeaderAndControllers() {
        val sys = selectedConsole ?: return
        shellConsoleBadge.text = sys.badge
        shellConsoleBadge.background = makeSystemTagBg(this, sys)
        shellConsoleTitle.text = sys.displayName

        if (sys == ConsoleSystem.PS1) {
            shellBiosBtn.visibility = View.VISIBLE
            shellBiosBtn.text = BiosManager.getStatus(this).shortLabel()
            dualShockBtn.visibility = View.VISIBLE
            val ds = HardwareControllerConfig.isPs1DualShockEnabled(this)
            dualShockBtn.text = if (ds) "DualShock ✓" else "Digital Pad"
            UiKit.styleHardwareButton(
                dualShockBtn, ds,
                accentFill = "#1E1B4B", accentStroke = UiKit.PS_INDIGO, accentText = "#E0E7FF"
            )
            srcGameRomsLive.visibility = View.VISIBLE
        } else {
            shellBiosBtn.visibility = View.GONE
            dualShockBtn.visibility = View.GONE
            srcGameRomsLive.visibility = View.GONE
        }

        val priority = HardwareControllerConfig.getPort1Priority(this)
        port1CycleBtn.text = priority.shortLabel
        val pads = HardwareControllerConfig.getConnectedControllers()
        padStatusText.text = if (pads.isNotEmpty()) {
            "Геймпад: ${pads.joinToString(", ")} → ${priority.label}"
        } else {
            "${priority.label} (тач-кнопки работают сразу)"
        }

        val localCount = allLocalRoms.count { it.system == sys }
        val catCount = allCatalogGames.count { it.system == sys }
        navMyGames.text = "МОИ ИГРЫ ($localCount)"
        navCatalog.text = "КАТАЛОГ ($catCount)"
        updateNavStyles()
    }

    private fun switchMainTab(tab: MainTab) {
        currentTab = tab
        libraryToolsBar.visibility = if (tab == MainTab.MY_GAMES) View.VISIBLE else View.GONE
        catalogBar.visibility = if (tab == MainTab.CATALOG) View.VISIBLE else View.GONE
        recyclerView.adapter = if (tab == MainTab.MY_GAMES) localAdapter else catalogAdapter
        updateNavStyles()
        renderActiveList()
        if (tab == MainTab.CATALOG && allCatalogGames.isEmpty()) {
            loadCatalog(catalogSource)
        }
    }

    private fun updateNavStyles() {
        if (!::navMyGames.isInitialized) return
        val activeStroke = when (selectedConsole) {
            ConsoleSystem.NES -> UiKit.NES_RED
            ConsoleSystem.PS1 -> UiKit.PS_INDIGO
            else -> UiKit.SEGA_BLUE
        }
        UiKit.styleHardwareButton(
            navMyGames, currentTab == MainTab.MY_GAMES,
            accentFill = UiKit.SURFACE_KEY, accentStroke = activeStroke, accentText = UiKit.TEXT_MAIN,
            idleFill = UiKit.SURFACE_KEY_ALT, idleStroke = UiKit.SURFACE_KEY_ALT
        )
        UiKit.styleHardwareButton(
            navCatalog, currentTab == MainTab.CATALOG,
            accentFill = UiKit.SURFACE_KEY, accentStroke = activeStroke, accentText = UiKit.TEXT_MAIN,
            idleFill = UiKit.SURFACE_KEY_ALT, idleStroke = UiKit.SURFACE_KEY_ALT
        )

        UiKit.styleHardwareButton(srcGithubCatalog, catalogSource == CatalogSource.GITHUB_CATALOG, "#2A2010", UiKit.AMBER, "#FDE68A")
        UiKit.styleHardwareButton(srcGameRomsLive, catalogSource == CatalogSource.GAMEROMS_PS1, "#1E1B4B", UiKit.PS_INDIGO, "#E0E7FF")
        UiKit.styleHardwareButton(srcCustom, catalogSource == CatalogSource.CUSTOM, "#1F1B2E", "#8B5CF6", "#DDD6FE")
    }

    private fun refreshLibrary() {
        allLocalRoms = repo.listRoms()
        updateConsolePickerCounts()
        updateShellHeaderAndControllers()
        renderActiveList()
    }

    private fun loadCatalog(source: CatalogSource) {
        catalogSource = source
        updateNavStyles()
        if (::catalogStatusText.isInitialized) {
            catalogStatusText.text = "Загружаем (${source.label})..."
        }
        val customSpec = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_CUSTOM_REPO, null)

        lifecycleScope.launch {
            val res = GameCatalogClient.fetchCatalog(this@MainActivity, source, customSpec)
            res.onSuccess { list ->
                allCatalogGames = list
                updateConsolePickerCounts()
                updateShellHeaderAndControllers()
                if (::catalogStatusText.isInitialized) {
                    val sys = selectedConsole
                    val sysCount = if (sys != null) list.count { it.system == sys } else list.size
                    catalogStatusText.text = "Доступно игр: $sysCount (выбрал — скачал — играешь)"
                }
                renderActiveList()
            }.onFailure { err ->
                if (::catalogStatusText.isInitialized) {
                    catalogStatusText.text = "Ошибка загрузки каталога: ${err.message}"
                }
                Toast.makeText(this@MainActivity, "Ошибка: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun promptCustomRepo() {
        val current = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_CUSTOM_REPO, "Garickbox/IGRUXA")
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(current)
            hint = "owner/repo, gameroms.ru или https://.../games.json"
        }
        AlertDialog.Builder(this)
            .setTitle("Свой источник ROM на GitHub / URL")
            .setMessage("Укажи репозиторий (например user/my-roms), gameroms.ru/platforms/ps1 или прямую ссылку на games.json:")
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

    private fun promptDirectUrlDownload() {
        val sys = selectedConsole ?: ConsoleSystem.NES
        val input = EditText(this).apply {
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            hint = "https://.../game.zip (или .nes, .md, .chd, .pbp, BIOS .bin)"
        }
        AlertDialog.Builder(this)
            .setTitle("Скачать по прямой ссылке (${sys.displayName})")
            .setMessage("Файл скачается сразу в память телефона и появится в «МОИ ИГРЫ»:")
            .setView(input)
            .setPositiveButton("Скачать") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isEmpty()) return@setPositiveButton
                val name = url.substringAfterLast('/').substringBefore('?').ifBlank { "download.zip" }
                val fakeCatalogItem = CatalogGame(
                    id = "url_${System.currentTimeMillis()}",
                    title = name.substringBeforeLast('.').replace('_', ' '),
                    system = sys,
                    category = if ("scph" in name.lowercase() || "bios" in name.lowercase()) "bios" else "game",
                    genre = "Прямая ссылка",
                    sizeBytes = 0L,
                    description = url,
                    fileName = name,
                    downloadUrl = url
                )
                switchMainTab(MainTab.CATALOG)
                handleCatalogAction(fakeCatalogItem, toTv = false)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showPs1BiosDialog() {
        val status = BiosManager.getStatus(this)
        val info = buildString {
            appendLine("Папка BIOS: files/system/")
            appendLine("Состояние: ${if (status.hasRealBios) status.files.joinToString(", ") else "внешний BIOS не установлен"}")
            appendLine("Режим: ${if (status.preferHle || !status.hasRealBios) "Встроенный HLE" else "Оригинальный Sony BIOS ✓"}")
            if (!status.lastAutoMessage.isNullOrBlank()) {
                appendLine("Последнее действие: ${status.lastAutoMessage}")
            }
            append("\nСовет: оригинальный scph5501.bin / scph5502.bin (512 КБ) или psxonpsp660.bin даёт 100% совместимость с роликами и сохранениями PS1.")
        }

        val actions = arrayOf(
            "Автопоиск BIOS в Download / RetroArch",
            "Выбрать .bin / .zip файл BIOS с телефона",
            "Скачать BIOS по прямой ссылке (URL)",
            if (status.preferHle) "Использовать оригинальный BIOS" else "Переключить на встроенный HLE",
            "Очистить внешний BIOS"
        )
        AlertDialog.Builder(this)
            .setTitle("PS1 BIOS Менеджер")
            .setMessage(info)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> {
                        lifecycleScope.launch(Dispatchers.IO) {
                            val st = BiosManager.ensureBiosReady(this@MainActivity)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(this@MainActivity, st.lastAutoMessage ?: st.shortLabel(), Toast.LENGTH_LONG).show()
                                updateShellHeaderAndControllers()
                                updateConsolePickerCounts()
                            }
                        }
                    }
                    1 -> pickBiosLauncher.launch(arrayOf("*/*"))
                    2 -> promptBiosUrlDialog()
                    3 -> {
                        BiosManager.setPreferHle(this, !status.preferHle)
                        updateShellHeaderAndControllers()
                    }
                    4 -> {
                        BiosManager.clearCustomBios(this)
                        updateShellHeaderAndControllers()
                        updateConsolePickerCounts()
                    }
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun promptBiosUrlDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setText(BiosManager.getCustomBiosUrl(this@MainActivity))
            hint = "https://.../scph5501.bin или bios.zip"
        }
        AlertDialog.Builder(this)
            .setTitle("Скачать PS1 BIOS по URL")
            .setView(input)
            .setPositiveButton("Скачать") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isBlank()) return@setPositiveButton
                Toast.makeText(this, "Загружаем BIOS...", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch(Dispatchers.IO) {
                    val res = BiosManager.downloadBiosFromUrl(this@MainActivity, url)
                    withContext(Dispatchers.Main) {
                        res.onSuccess { msg ->
                            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                            updateShellHeaderAndControllers()
                            updateConsolePickerCounts()
                        }.onFailure { err ->
                            Toast.makeText(this@MainActivity, "Ошибка BIOS: ${err.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun renderActiveList() {
        val sys = selectedConsole ?: return
        if (currentTab == MainTab.MY_GAMES) {
            val filtered = allLocalRoms.filter { it.system == sys }
            localAdapter.submitList(filtered)
            emptyState.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
            recyclerView.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
        } else {
            emptyState.visibility = View.GONE
            recyclerView.visibility = View.VISIBLE
            val q = searchQuery.lowercase()
            val filtered = allCatalogGames.filter { game ->
                val matchesSys = game.system == sys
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
        if (game.category == "bios") return null
        val targetBase = game.fileName.substringBeforeLast('.').lowercase()
        return allLocalRoms.firstOrNull { rom ->
            rom.system == game.system &&
                (rom.fileName.equals(game.fileName, ignoreCase = true) ||
                    rom.fileName.substringBeforeLast('.').equals(targetBase, ignoreCase = true) ||
                    rom.title.equals(game.title, ignoreCase = true))
        }
    }

    private fun handleCatalogAction(game: CatalogGame, toTv: Boolean) {
        if (game.category != "bios") {
            val existing = findDownloadedMatch(game)
            if (existing != null) {
                if (toTv) launchTvStream(existing) else launchPhone(existing)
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
        catalogStatusText.text = "Скачиваем «${game.title}»..."

        lifecycleScope.launch {
            val tmpFile = File(cacheDir, "dl_${game.id}_${System.currentTimeMillis()}.tmp")
            val dlRes = GameCatalogClient.downloadToFile(
                url = game.downloadUrl,
                destFile = tmpFile
            ) { pct, downloaded, total ->
                runOnUiThread {
                    val mbDone = downloaded / (1024.0 * 1024.0)
                    val mbTot = total / (1024.0 * 1024.0)
                    if (total > 0L) {
                        catalogStatusText.text = if (mbTot >= 2.0) {
                            String.format("Скачиваем «%s»: %d%% (%.1f / %.1f МБ)", game.title, pct, mbDone, mbTot)
                        } else {
                            "Скачиваем «${game.title}»: $pct%"
                        }
                    } else {
                        catalogStatusText.text = String.format("Скачиваем «%s»: %.1f МБ", game.title, mbDone)
                    }
                    if (downloadPercent != pct) {
                        downloadPercent = pct
                        catalogAdapter.notifyDataSetChanged()
                    }
                }
            }

            dlRes.onSuccess { downloadedFile ->
                if (game.category == "bios") {
                    val biosRes = withContext(Dispatchers.IO) {
                        try {
                            BiosManager.installFromFile(this@MainActivity, downloadedFile)
                        } finally {
                            downloadedFile.delete()
                        }
                    }
                    downloadingId = null
                    catalogAdapter.notifyDataSetChanged()
                    biosRes.onSuccess { msg ->
                        catalogStatusText.text = msg
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                        updateShellHeaderAndControllers()
                        updateConsolePickerCounts()
                    }.onFailure { err ->
                        catalogStatusText.text = "Ошибка BIOS: ${err.message}"
                        Toast.makeText(this@MainActivity, "Ошибка BIOS: ${err.message}", Toast.LENGTH_LONG).show()
                    }
                    return@onSuccess
                }

                catalogStatusText.text = "Распаковываем и сохраняем «${game.title}»..."
                val importRes = withContext(Dispatchers.IO) {
                    try {
                        repo.importFromFile(
                            fileName = game.fileName,
                            file = downloadedFile,
                            preferredTitle = game.title,
                            hintSystem = game.system
                        )
                    } finally {
                        downloadedFile.delete()
                    }
                }
                importRes.onSuccess { entries ->
                    downloadingId = null
                    refreshLibrary()
                    val entry = entries.first()
                    catalogStatusText.text = "Готово: ${entry.title}"
                    if (toTv) launchTvStream(entry) else launchPhone(entry)
                }.onFailure { err ->
                    downloadingId = null
                    catalogAdapter.notifyDataSetChanged()
                    catalogStatusText.text = "Ошибка импорта: ${err.message}"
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

    private fun launchTvStream(rom: RomEntry) {
        startActivity(
            Intent(this, TvMirrorControllerActivity::class.java)
                .putExtra(TvMirrorControllerActivity.EXTRA_ROM_ID, rom.id)
        )
    }

    private fun accentFor(sys: ConsoleSystem): String = when (sys) {
        ConsoleSystem.NES -> UiKit.NES_RED
        ConsoleSystem.SEGA_MD -> UiKit.SEGA_BLUE
        ConsoleSystem.PS1 -> UiKit.PS_INDIGO
    }

    private fun fillFor(sys: ConsoleSystem): String = when (sys) {
        ConsoleSystem.NES -> "#2C1416"
        ConsoleSystem.SEGA_MD -> "#132038"
        ConsoleSystem.PS1 -> "#1E1B4B"
    }

    private fun makeSystemTagBg(ctx: android.content.Context, sys: ConsoleSystem): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = UiKit.dp(ctx, 4).toFloat()
            setColor(Color.parseColor(fillFor(sys)))
            setStroke(UiKit.dp(ctx, 1).coerceAtLeast(1), Color.parseColor(accentFor(sys)))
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
            holder.card.background = UiKit.makeCardDrawable(holder.card.context, accentHex = accentFor(item.system))
            holder.badge.text = item.system.badge
            holder.badge.background = makeSystemTagBg(holder.badge.context, item.system)
            holder.title.text = item.title
            val discText = if (item.discCount > 1) " · ${item.discCount} дисков" else ""
            holder.subtitle.text = "${item.system.displayName} · ${item.formattedSize()}$discText · ${item.fileName}"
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
            val isBios = game.category == "bios"

            holder.card.background = UiKit.makeCardDrawable(holder.card.context, accentHex = accentFor(game.system))
            holder.badge.text = if (isBios) "BIOS" else game.system.badge
            holder.badge.background = makeSystemTagBg(holder.badge.context, game.system)
            holder.title.text = game.title
            holder.meta.text = game.sizeLabel()
            holder.desc.text = if (game.description.isNotBlank()) {
                "${game.genre} · ${game.description}"
            } else {
                "${game.genre} · ${game.fileName}"
            }
            holder.tvBtn.visibility = if (isBios) View.GONE else View.VISIBLE

            when {
                loading -> {
                    val p = getProgress()
                    holder.actionBtn.text = if (p > 0) "ЗАГРУЗКА $p%" else "ЗАГРУЗКА..."
                    UiKit.styleHardwareButton(holder.actionBtn, true, "#2A2010", UiKit.AMBER, "#FDE68A")
                }
                isBios -> {
                    holder.actionBtn.text = "УСТАНОВИТЬ BIOS"
                    UiKit.styleHardwareButton(holder.actionBtn, true, "#1E1B4B", UiKit.PS_INDIGO, "#E0E7FF")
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
