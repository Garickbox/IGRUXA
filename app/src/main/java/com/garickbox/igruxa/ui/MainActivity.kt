package com.garickbox.igruxa.ui

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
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
import com.garickbox.igruxa.service.ConsoleMirrorHostService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    companion object {
        private const val PREFS = "igruxa_catalog_prefs"
        private const val KEY_LAST_CONSOLE = "last_selected_console"
    }

    private enum class MainTab {
        MY_GAMES,
        CATALOG
    }

    private lateinit var repo: RomRepository

    // Window №1 (Launch Mode Picker) + Phone Branch (Window №2 Console Picker + Console Shell)
    private lateinit var modeScreen: ScrollView
    private lateinit var modeGamepadStatus: TextView
    private lateinit var pickerScreen: ScrollView
    private lateinit var shellScreen: LinearLayout

    // Console Picker count/status labels
    private lateinit var nesCardMeta: TextView
    private lateinit var segaCardMeta: TextView
    private lateinit var ps1CardMeta: TextView
    private lateinit var ps2CardMeta: TextView
    private lateinit var pickerGamepadStatus: TextView
    private lateinit var firstModeCard: LinearLayout
    private lateinit var firstConsoleCard: LinearLayout

    // Console Shell header + Port 1 / Controller Config bar
    private lateinit var shellConsoleBadge: TextView
    private lateinit var shellConsoleTitle: TextView
    private lateinit var shellBiosBtn: TextView
    private lateinit var ps2ConfigRow: LinearLayout
    private lateinit var ps2RendererBtn: TextView
    private lateinit var ps2PrefsBtn: TextView
    private lateinit var port1CycleBtn: TextView
    private lateinit var dualShockBtn: TextView
    private lateinit var padRemapBtn: TextView
    private lateinit var padStatusText: TextView

    // Console Shell library & catalog controls
    private lateinit var navMyGames: TextView
    private lateinit var navCatalog: TextView
    private lateinit var catalogBar: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var catalogStatusText: TextView
    private lateinit var emptyState: LinearLayout
    private lateinit var emptyStateDesc: TextView
    private lateinit var emptyBiosBtn: TextView
    private lateinit var importOverlay: FrameLayout
    private lateinit var importStatusText: TextView
    private lateinit var recyclerView: RecyclerView

    private lateinit var localAdapter: RomAdapter
    private lateinit var catalogAdapter: CatalogAdapter

    private var phoneBranchActive = false
    private var selectedConsole: ConsoleSystem? = null
    private var currentTab = MainTab.MY_GAMES
    private var searchQuery = ""

    private var allLocalRoms: List<RomEntry> = emptyList()
    private var allCatalogGames: List<CatalogGame> = emptyList()
    private var downloadingId: String? = null
    private var downloadPercent: Int = 0

    private val pickFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            val hint = selectedConsole
            runImportWithProgress("Импорт файлов (${uris.size})...") { report ->
                val res = repo.importMultipleWithOutcome(uris, hintSystem = hint, onProgress = report)
                val msg = when {
                    res.entries.isNotEmpty() && res.biosMessages.isNotEmpty() ->
                        "Добавлено игр: ${res.entries.size} · ${res.biosMessages.joinToString("; ")}"
                    res.biosMessages.isNotEmpty() ->
                        res.biosMessages.joinToString("\n")
                    else ->
                        "Добавлено игр: ${res.entries.size}"
                }
                val targetSys = res.entries.firstOrNull()?.system ?: res.biosSystem ?: hint
                msg to targetSys
            }
        }
    }

    private val pickFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            val hint = selectedConsole
            runImportWithProgress("Сканирование папки и сборка ISO...") { report ->
                val cnt = repo.importFolderTree(treeUri, hintSystem = hint, onProgress = report)
                "Добавлено из папки: $cnt" to hint
            }
        }
    }

    private val pickBiosLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val preferred = selectedConsole
            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    BiosManager.importAnyFromUri(this@MainActivity, uri, preferredSystem = preferred)
                }
                res.onSuccess { installed ->
                    Toast.makeText(this@MainActivity, installed.message, Toast.LENGTH_LONG).show()
                    if (selectedConsole != null && selectedConsole != installed.system) {
                        enterConsoleShell(installed.system)
                    } else {
                        updateShellHeaderAndControllers()
                        updateConsolePickerCounts()
                    }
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
                when {
                    selectedConsole != null -> showConsolePicker()
                    phoneBranchActive -> showModePicker()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        lifecycleScope.launch(Dispatchers.IO) {
            BiosManager.ensureBiosReady(this@MainActivity)
            BiosManager.ensurePs2BiosReady(this@MainActivity)
            withContext(Dispatchers.Main) {
                updateConsolePickerCounts()
                updateShellHeaderAndControllers()
            }
        }

        refreshLibrary()
        loadCatalog()
        showModePicker()
        handleIncomingViewIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingViewIntent(intent)
    }

    private fun handleIncomingViewIntent(srcIntent: Intent?) {
        if (srcIntent?.action != Intent.ACTION_VIEW) return
        val uri = srcIntent.data ?: return
        srcIntent.action = null
        showImportOverlay("Открываем и проверяем файл в IGRUXA...")
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) { repo.importFromViewUri(uri) }
            hideImportOverlay()
            res.onSuccess { outcome ->
                when (outcome) {
                    is RomRepository.ViewImportOutcome.BiosInstalled -> {
                        Toast.makeText(this@MainActivity, outcome.message, Toast.LENGTH_LONG).show()
                        if (ConsoleMirrorHostService.isCurrentlyRunning()) {
                            startActivity(
                                Intent(this@MainActivity, TvServerActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                                    .putExtra(TvServerActivity.EXTRA_OPEN_SYSTEM_ID, outcome.system.id)
                            )
                        } else {
                            enterConsoleShell(outcome.system)
                            updateConsolePickerCounts()
                        }
                    }
                    is RomRepository.ViewImportOutcome.Games -> {
                        refreshLibrary()
                        val first = outcome.entries.firstOrNull()
                        if (first != null) {
                            val msg = if (outcome.entries.size == 1) {
                                "Добавлено: ${first.title} (${first.system.shortTitle})"
                            } else {
                                "Добавлено игр: ${outcome.entries.size} (${first.system.shortTitle})"
                            }
                            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                            if (ConsoleMirrorHostService.isCurrentlyRunning()) {
                                startActivity(
                                    Intent(this@MainActivity, TvServerActivity::class.java)
                                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                                        .putExtra(TvServerActivity.EXTRA_LAUNCH_ROM_ID, first.id)
                                )
                            } else {
                                enterConsoleShell(first.system)
                                switchMainTab(MainTab.MY_GAMES)
                            }
                        }
                    }
                }
            }.onFailure { err ->
                Toast.makeText(
                    this@MainActivity,
                    "Не удалось открыть файл: ${err.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!ConsoleMirrorHostService.isCurrentlyRunning()) {
            RetroHostHelper.consumePendingPs2CrashFallback(this)?.let { msg ->
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }
        refreshLibrary()
        updateConsolePickerCounts()
        updateShellHeaderAndControllers()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (HardwareControllerConfig.isDedicatedPsOrModeKey(event)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                when {
                    selectedConsole != null -> showConsolePicker()
                    phoneBranchActive -> showModePicker()
                }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun buildRootUi(): View {
        val outer = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor(UiKit.BG_CHASSIS))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(UiKit.BG_CHASSIS))
        }

        modeScreen = buildModePickerScreen()
        pickerScreen = buildConsolePickerScreen()
        shellScreen = buildConsoleShellScreen()

        root.addView(modeScreen, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(pickerScreen, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(shellScreen, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        outer.addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        importOverlay = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#CC05070C"))
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            val box = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = UiKit.makeCardDrawable(this@MainActivity, fillHex = UiKit.SURFACE_PANEL, accentHex = UiKit.PS2_CYAN, radiusDp = 12)
                setPadding(UiKit.dp(context, 22), UiKit.dp(context, 18), UiKit.dp(context, 22), UiKit.dp(context, 18))
                addView(ProgressBar(context))
                importStatusText = TextView(context).apply {
                    text = "Импорт..."
                    setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setPadding(0, UiKit.dp(context, 12), 0, 0)
                }
                addView(importStatusText)
            }
            addView(box, FrameLayout.LayoutParams(UiKit.dp(this@MainActivity, 320), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        outer.addView(importOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return outer
    }

    // -------------------------------------------------------------------------
    // WINDOW №1: MODE PICKER (TV HOST vs PHONE LOCAL)
    // -------------------------------------------------------------------------
    private fun buildModePickerScreen(): ScrollView {
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, UiKit.dp(context, 8), 0, UiKit.dp(context, 14))
        }

        content.addView(TextView(this).apply {
            text = "IGRUXA"
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 28f
            letterSpacing = 0.08f
            setTypeface(null, Typeface.BOLD)
        })
        content.addView(TextView(this).apply {
            text = "ВЫБЕРИ РЕЖИМ РАБОТЫ"
            setTextColor(Color.parseColor(UiKit.AMBER))
            textSize = 11f
            letterSpacing = 0.08f
            typeface = Typeface.MONOSPACE
            setPadding(0, UiKit.dp(context, 2), 0, UiKit.dp(context, 16))
        })

        // Choice 1: Play on TV
        val tvCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            background = UiKit.makeCardDrawable(context, fillHex = "#10241D", accentHex = UiKit.EMERALD, radiusDp = 12, focusRing = true)
            setPadding(UiKit.dp(context, 18), UiKit.dp(context, 16), UiKit.dp(context, 16), UiKit.dp(context, 16))
            setOnClickListener {
                startActivity(Intent(this@MainActivity, TvServerActivity::class.java))
            }
        }
        val tvTop = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        tvTop.addView(TextView(this).apply {
            text = "ИГРАТЬ НА ЭКРАНЕ (ТВ)"
            setTextColor(Color.parseColor("#D1FAE5"))
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        tvTop.addView(UiKit.makeHardwareButton(
            this, "ПОДКЛЮЧИТЬ →",
            fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#D1FAE5",
            textSizeSp = 11f, padH = 10, padV = 6
        ).apply { isClickable = false; isFocusable = false })
        tvCard.addView(tvTop)
        tvCard.addView(TextView(this).apply {
            text = "Подключиться к телевизору один раз — меню выбора приставок, каталог и сами игры транслируются на ТВ без обрывов при смене игр. Управлять можно и с телефона, и с пульта/геймпада ТВ."
            setTextColor(Color.parseColor("#A7F3D0"))
            textSize = 12f
            setPadding(0, UiKit.dp(context, 8), 0, 0)
        })
        firstModeCard = tvCard
        content.addView(tvCard, cardMarginParams())

        // Choice 2: Play on Phone (pure local mode, zero TV mentions inside)
        val phoneCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            background = UiKit.makeCardDrawable(context, fillHex = "#111B2E", accentHex = UiKit.SEGA_BLUE, radiusDp = 12, focusRing = true)
            setPadding(UiKit.dp(context, 18), UiKit.dp(context, 16), UiKit.dp(context, 16), UiKit.dp(context, 16))
            setOnClickListener { showConsolePicker() }
        }
        val phoneTop = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        phoneTop.addView(TextView(this).apply {
            text = "ИГРАТЬ НА ТЕЛЕФОНЕ"
            setTextColor(Color.parseColor("#DBEAFE"))
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        phoneTop.addView(UiKit.makeHardwareButton(
            this, "ОТКРЫТЬ →",
            fillHex = "#142038", strokeHex = UiKit.SEGA_BLUE, textHex = "#DBEAFE",
            textSizeSp = 11f, padH = 10, padV = 6
        ).apply { isClickable = false; isFocusable = false })
        phoneCard.addView(phoneTop)
        phoneCard.addView(TextView(this).apply {
            text = "Локальная игра на смартфоне: Dendy 8-Bit, Sega 16-Bit, PS1 и PS2 с сенсорными кнопками или Bluetooth/USB геймпадами."
            setTextColor(Color.parseColor("#BFDBFE"))
            textSize = 12f
            setPadding(0, UiKit.dp(context, 8), 0, 0)
        })
        content.addView(phoneCard, cardMarginParams())

        // Controller & Receiver footer card
        val utilCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.makeCardDrawable(context, fillHex = UiKit.SURFACE_PANEL, accentHex = UiKit.BORDER_ACTIVE, radiusDp = 12)
            setPadding(UiKit.dp(context, 14), UiKit.dp(context, 12), UiKit.dp(context, 14), UiKit.dp(context, 12))
        }
        modeGamepadStatus = TextView(this).apply {
            text = "Геймпад и Порт 1: проверка..."
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, UiKit.dp(context, 10))
        }
        utilCard.addView(modeGamepadStatus)

        val utilRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        utilRow.addView(UiKit.makeHardwareButton(
            this, "Порт 1 / Кнопки геймпада",
            fillHex = "#1E1B4B", strokeHex = UiKit.PS_INDIGO, textHex = "#E0E7FF",
            textSizeSp = 11f, padV = 9
        ).apply {
            setOnClickListener {
                ControllerRemapDialog.show(this@MainActivity, ConsoleSystem.PS1) {
                    updateConsolePickerCounts()
                    updateShellHeaderAndControllers()
                }
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f))

        utilRow.addView(UiKit.makeHardwareButton(
            this, "ТВ-Приёмник",
            fillHex = UiKit.SURFACE_KEY_ALT, strokeHex = UiKit.BORDER_SUBTLE, textHex = UiKit.TEXT_MUTED,
            textSizeSp = 11f, padV = 9
        ).apply {
            setOnClickListener {
                startActivity(Intent(this@MainActivity, TvReceiverActivity::class.java))
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f).apply {
            marginStart = UiKit.dp(this@MainActivity, 8)
        })
        utilCard.addView(utilRow)
        content.addView(utilCard)

        scroll.addView(content)
        return scroll
    }

    // -------------------------------------------------------------------------
    // PHONE BRANCH ONLY: CONSOLE PICKER (8-BIT / 16-BIT / PS1 / PS2) — ZERO TV UI
    // -------------------------------------------------------------------------
    private fun buildConsolePickerScreen(): ScrollView {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            visibility = View.GONE
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 12))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, UiKit.dp(context, 10))
        }
        val backModeBtn = UiKit.makeHardwareButton(
            this, "← Режим",
            fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.BORDER_ACTIVE, textHex = UiKit.TEXT_MAIN,
            textSizeSp = 12f, padH = 11, padV = 8
        ).apply {
            setOnClickListener { showModePicker() }
        }
        val brandCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(context, 10), 0, 0, 0)
        }
        brandCol.addView(TextView(this).apply {
            text = "IGRUXA · НА ТЕЛЕФОНЕ"
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 19f
            letterSpacing = 0.04f
            setTypeface(null, Typeface.BOLD)
        })
        brandCol.addView(TextView(this).apply {
            text = "ВЫБЕРИ ПРИСТАВКУ"
            setTextColor(Color.parseColor(UiKit.SEGA_BLUE))
            textSize = 10f
            letterSpacing = 0.06f
            typeface = Typeface.MONOSPACE
        })
        header.addView(backModeBtn)
        header.addView(brandCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(header)

        val rowGap = UiKit.dp(this, 8)
        val colGap = UiKit.dp(this, 8)

        val (nesCard, nesMeta) = buildConsoleChoiceCard(
            system = ConsoleSystem.NES,
            accentHex = UiKit.NES_RED,
            badgeText = "8-BIT",
            title = "DENDY",
            subtitle = "xBR 3× / CUT3 · 69 игр"
        ) { enterConsoleShell(ConsoleSystem.NES) }
        firstConsoleCard = nesCard
        nesCardMeta = nesMeta

        val (segaCard, segaMeta) = buildConsoleChoiceCard(
            system = ConsoleSystem.SEGA_MD,
            accentHex = UiKit.SEGA_BLUE,
            badgeText = "16-BIT",
            title = "SEGA MD",
            subtitle = "6 кнопок · Hollow Knight"
        ) { enterConsoleShell(ConsoleSystem.SEGA_MD) }
        segaCardMeta = segaMeta

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
            addView(nesCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = colGap
            })
            addView(segaCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
        content.addView(row1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = rowGap
        })

        val (ps1Card, ps1Meta) = buildConsoleChoiceCard(
            system = ConsoleSystem.PS1,
            accentHex = UiKit.PS_INDIGO,
            badgeText = "PS1",
            title = "PS1",
            subtitle = "DualShock · .chd / .cue"
        ) { enterConsoleShell(ConsoleSystem.PS1) }
        ps1CardMeta = ps1Meta

        val (ps2Card, ps2Meta) = buildConsoleChoiceCard(
            system = ConsoleSystem.PS2,
            accentHex = UiKit.PS2_CYAN,
            badgeText = "PS2",
            title = "PS2",
            subtitle = "PCSX2 · .iso / .chd / .zso"
        ) { enterConsoleShell(ConsoleSystem.PS2) }
        ps2CardMeta = ps2Meta

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
            addView(ps1Card, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = colGap
            })
            addView(ps2Card, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
        content.addView(row2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = UiKit.dp(this@MainActivity, 10)
        })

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
            setPadding(0, 0, 0, UiKit.dp(context, 10))
        }
        utilCard.addView(pickerGamepadStatus)
        utilCard.addView(UiKit.makeHardwareButton(
            this, "Порт 1 / Настройка кнопок геймпада",
            fillHex = "#1E1B4B", strokeHex = UiKit.PS_INDIGO, textHex = "#E0E7FF",
            textSizeSp = 12f, padV = 9
        ).apply {
            setOnClickListener {
                ControllerRemapDialog.show(this@MainActivity, ConsoleSystem.PS1) {
                    updateConsolePickerCounts()
                    updateShellHeaderAndControllers()
                }
            }
        })
        content.addView(utilCard)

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
            background = UiKit.makeCardDrawable(context, fillHex = UiKit.SURFACE_PANEL, accentHex = accentHex, radiusDp = 12, focusRing = true)
            setPadding(UiKit.dp(context, 12), UiKit.dp(context, 12), UiKit.dp(context, 10), UiKit.dp(context, 12))
            setOnClickListener { onClick() }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val badge = TextView(this).apply {
            text = badgeText
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 10f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(UiKit.dp(context, 7), UiKit.dp(context, 3), UiKit.dp(context, 7), UiKit.dp(context, 3))
            background = makeSystemTagBg(context, system)
        }
        val titleTv = TextView(this).apply {
            text = title
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 13f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setTypeface(null, Typeface.BOLD)
            setPadding(UiKit.dp(context, 7), 0, 0, 0)
        }
        topRow.addView(badge)
        topRow.addView(titleTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(topRow)

        val metaTv = TextView(this).apply {
            text = "Моих: 0"
            setTextColor(Color.parseColor(accentHex))
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, UiKit.dp(context, 6), 0, 0)
        }
        card.addView(metaTv)

        card.addView(TextView(this).apply {
            text = subtitle
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            textSize = 11f
            setPadding(0, UiKit.dp(context, 3), 0, 0)
        })
        return card to metaTv
    }

    private fun cardMarginParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = UiKit.dp(this@MainActivity, 10) }

    // -------------------------------------------------------------------------
    // PHONE BRANCH ONLY: CONSOLE SHELL — ZERO TV BUTTONS OR MENTIONS
    // -------------------------------------------------------------------------
    private fun buildConsoleShellScreen(): LinearLayout {
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, UiKit.dp(context, 6))
        }
        val backBtn = UiKit.makeHardwareButton(
            this, "← Приставки",
            fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.BORDER_ACTIVE, textHex = UiKit.TEXT_MAIN,
            textSizeSp = 12f, padH = 10, padV = 7
        ).apply {
            setOnClickListener { showConsolePicker() }
        }

        val titleWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiKit.dp(context, 8), 0, 0, 0)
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
            textSize = 15f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setTypeface(null, Typeface.BOLD)
            setPadding(UiKit.dp(context, 8), 0, 0, 0)
        }
        titleWrap.addView(shellConsoleBadge)
        titleWrap.addView(shellConsoleTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        topBar.addView(backBtn)
        topBar.addView(titleWrap, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        shell.addView(topBar)

        val shellActionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val addFileBtn = UiKit.makeHardwareButton(
            this, "+ ФАЙЛ",
            fillHex = "#10241D", strokeHex = UiKit.EMERALD, textHex = "#A7F3D0",
            textSizeSp = 11f, padH = 8, padV = 7
        ).apply {
            setOnClickListener { pickFilesLauncher.launch(arrayOf("*/*")) }
        }
        val addFolderBtn = UiKit.makeHardwareButton(
            this, "+ ПАПКА",
            fillHex = "#0E2235", strokeHex = UiKit.PS2_CYAN, textHex = "#BAE6FD",
            textSizeSp = 11f, padH = 8, padV = 7
        ).apply {
            setOnClickListener { pickFolderLauncher.launch(null) }
        }
        shellBiosBtn = UiKit.makeHardwareButton(
            this, "BIOS",
            fillHex = "#1E1B4B", strokeHex = UiKit.PS_INDIGO, textHex = "#C7D2FE",
            textSizeSp = 11f, padH = 8, padV = 7
        ).apply {
            setOnClickListener {
                if (selectedConsole == ConsoleSystem.PS2) {
                    showPs2BiosDialog()
                } else {
                    showPs1BiosDialog()
                }
            }
        }
        shellActionsRow.addView(addFileBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        shellActionsRow.addView(addFolderBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = UiKit.dp(this@MainActivity, 6)
        })
        shellActionsRow.addView(shellBiosBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f).apply {
            marginStart = UiKit.dp(this@MainActivity, 6)
        })
        shell.addView(shellActionsRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = UiKit.dp(this@MainActivity, 6) })

        ps2ConfigRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        ps2RendererBtn = UiKit.makeHardwareButton(
            this, "Видео: Vulkan",
            fillHex = "#0E2235", strokeHex = UiKit.PS2_CYAN, textHex = "#BAE6FD",
            textSizeSp = 11f, padH = 8, padV = 7
        ).apply {
            setOnClickListener { showPs2RendererDialog() }
        }
        ps2PrefsBtn = UiKit.makeHardwareButton(
            this, "PS2: 1× · Быстрый",
            fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.BORDER_ACTIVE, textHex = UiKit.TEXT_MAIN,
            textSizeSp = 11f, padH = 8, padV = 7
        ).apply {
            setOnClickListener { showPs2PreLaunchSettingsDialog() }
        }
        ps2ConfigRow.addView(ps2RendererBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f))
        ps2ConfigRow.addView(ps2PrefsBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f).apply {
            marginStart = UiKit.dp(this@MainActivity, 6)
        })
        shell.addView(ps2ConfigRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = UiKit.dp(this@MainActivity, 6) })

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
            textSizeSp = 11f, padH = 6, padV = 7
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
            textSizeSp = 11f, padH = 6, padV = 7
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
            textSizeSp = 11f, padH = 6, padV = 7
        ).apply {
            setOnClickListener {
                val sys = selectedConsole ?: ConsoleSystem.NES
                ControllerRemapDialog.show(this@MainActivity, sys) {
                    updateShellHeaderAndControllers()
                    updateConsolePickerCounts()
                }
            }
        }
        padBtnRow.addView(port1CycleBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f))
        padBtnRow.addView(dualShockBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f).apply {
            marginStart = UiKit.dp(this@MainActivity, 6)
        })
        padBtnRow.addView(padRemapBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.95f).apply {
            marginStart = UiKit.dp(this@MainActivity, 6)
        })
        padCard.addView(padBtnRow)
        shell.addView(padCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = UiKit.dp(this@MainActivity, 8) })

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

        catalogBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, UiKit.dp(this@MainActivity, 8), 0, UiKit.dp(this@MainActivity, 4))
        }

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
        ))

        catalogStatusText = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            textSize = 11f
            setPadding(0, UiKit.dp(this@MainActivity, 5), 0, UiKit.dp(this@MainActivity, 2))
        }
        catalogBar.addView(catalogStatusText)
        shell.addView(catalogBar)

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
                text = "Открой «КАТАЛОГ ИГР» и скачай игру в один клик, либо открой ROM/ZIP-файл (.nes, .md, .gen, .chd, .pbp, .cue, .zip) из проводника — он сразу добавится в список."
                setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
                textSize = 13f
                setPadding(0, UiKit.dp(context, 6), 0, UiKit.dp(context, 14))
            }
            addView(emptyStateDesc)
            val emptyBtnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            emptyBtnRow.addView(UiKit.makeHardwareButton(
                context, "Открыть каталог игр",
                fillHex = "#142038", strokeHex = UiKit.SEGA_BLUE, textHex = "#DBEAFE", textSizeSp = 12f
            ).apply {
                setOnClickListener { switchMainTab(MainTab.CATALOG) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            emptyBtnRow.addView(UiKit.makeHardwareButton(
                context, "+ ПАПКА / ISO",
                fillHex = "#0E2235", strokeHex = UiKit.PS2_CYAN, textHex = "#BAE6FD", textSizeSp = 12f
            ).apply {
                setOnClickListener { pickFolderLauncher.launch(null) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f).apply {
                marginStart = UiKit.dp(context, 8)
            })
            emptyBiosBtn = UiKit.makeHardwareButton(
                context, "Выбрать BIOS (.bin / .zip)",
                fillHex = "#2E1518", strokeHex = UiKit.AMBER, textHex = "#FDE68A", textSizeSp = 12f
            ).apply {
                visibility = View.GONE
                setOnClickListener {
                    if (selectedConsole == ConsoleSystem.PS2) {
                        showPs2BiosDialog()
                    } else {
                        showPs1BiosDialog()
                    }
                }
            }
            addView(emptyBtnRow)
            addView(emptyBiosBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiKit.dp(context, 8) })
        }
        shell.addView(emptyState, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = UiKit.dp(this@MainActivity, 8) })

        localAdapter = RomAdapter(
            onPlayPhone = { rom -> launchPhone(rom) },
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
            onDownloadOrPlay = { game -> handleCatalogAction(game) }
        )

        recyclerView = RecyclerView(this).apply {
            id = View.generateViewId()
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = localAdapter
            itemAnimator = null
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            setPadding(0, UiKit.dp(this@MainActivity, 4), 0, UiKit.dp(this@MainActivity, 8))
            clipToPadding = false
        }
        searchInput.nextFocusDownId = recyclerView.id
        shell.addView(recyclerView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        updateNavStyles()
        return shell
    }

    private fun syncMainScreenFocusLock() {
        modeScreen.descendantFocusability = if (modeScreen.visibility == View.VISIBLE) {
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        } else {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        pickerScreen.descendantFocusability = if (pickerScreen.visibility == View.VISIBLE) {
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        } else {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        shellScreen.descendantFocusability = if (shellScreen.visibility == View.VISIBLE) {
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        } else {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
    }

    private fun showModePicker() {
        phoneBranchActive = false
        selectedConsole = null
        modeScreen.visibility = View.VISIBLE
        pickerScreen.visibility = View.GONE
        shellScreen.visibility = View.GONE
        syncMainScreenFocusLock()
        updateConsolePickerCounts()
        if (::firstModeCard.isInitialized) {
            firstModeCard.post { firstModeCard.requestFocus() }
        }
    }

    private fun showConsolePicker() {
        phoneBranchActive = true
        selectedConsole = null
        modeScreen.visibility = View.GONE
        pickerScreen.visibility = View.VISIBLE
        shellScreen.visibility = View.GONE
        syncMainScreenFocusLock()
        updateConsolePickerCounts()
        firstConsoleCard.post { firstConsoleCard.requestFocus() }
    }

    private fun enterConsoleShell(system: ConsoleSystem) {
        phoneBranchActive = true
        selectedConsole = system
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_LAST_CONSOLE, system.id).apply()
        modeScreen.visibility = View.GONE
        pickerScreen.visibility = View.GONE
        shellScreen.visibility = View.VISIBLE
        syncMainScreenFocusLock()

        searchQuery = ""
        searchInput.setText("")
        searchInput.hint = when (system) {
            ConsoleSystem.NES -> "Поиск Dendy: Contra, Battle City, Mario, Chip 'n Dale..."
            ConsoleSystem.SEGA_MD -> "Поиск Sega: Mortal Kombat, Sonic, Hollow Knight, Streets of Rage..."
            ConsoleSystem.PS1 -> "Поиск PS1: Tekken 3, Resident Evil, Silent Hill, Diablo..."
            ConsoleSystem.PS2 -> "Поиск PS2: .iso / .chd / .zso / .cso..."
        }
        emptyStateDesc.text = when (system) {
            ConsoleSystem.PS2 -> "Открой «КАТАЛОГ ИГР» и скачай игру PS2, либо открой свой образ (.iso, .chd, .zso, .cso, .bin, .zip) из проводника — игра добавится в список."
            ConsoleSystem.PS1 -> "Открой «КАТАЛОГ ИГР» и скачай игру PS1 в один клик, либо открой файл (.chd, .pbp, .cue, .bin, .iso, .zip) из проводника — он сразу добавится в список."
            ConsoleSystem.SEGA_MD -> "Открой «КАТАЛОГ ИГР» и скачай игру Sega в один клик, либо открой файл (.md, .gen, .smd, .bin, .zip) из проводника — он сразу добавится в список."
            ConsoleSystem.NES -> "Открой «КАТАЛОГ ИГР» и скачай игру Dendy в один клик, либо открой файл (.nes, .fds, .zip) из проводника — он сразу добавится в список."
        }

        updateShellHeaderAndControllers()
        val hasLocal = allLocalRoms.any { it.system == system }
        switchMainTab(if (hasLocal) MainTab.MY_GAMES else MainTab.CATALOG)
    }

    private fun updateConsolePickerCounts() {
        val pads = HardwareControllerConfig.getConnectedControllers()
        val p1 = HardwareControllerConfig.getPort1Priority(this)
        val padSummary = if (pads.isNotEmpty()) {
            "Подключён геймпад: ${pads.joinToString(", ")} · ${p1.shortLabel}"
        } else {
            "${p1.shortLabel} · Внешний BT/USB геймпад не обнаружен"
        }
        if (::modeGamepadStatus.isInitialized) {
            modeGamepadStatus.text = padSummary
        }
        if (!::nesCardMeta.isInitialized) return
        val nesLocal = allLocalRoms.count { it.system == ConsoleSystem.NES }
        val mdLocal = allLocalRoms.count { it.system == ConsoleSystem.SEGA_MD }
        val ps1Local = allLocalRoms.count { it.system == ConsoleSystem.PS1 }
        val ps2Local = allLocalRoms.count { it.system == ConsoleSystem.PS2 }
        val nesCat = allCatalogGames.count { it.system == ConsoleSystem.NES }
        val mdCat = allCatalogGames.count { it.system == ConsoleSystem.SEGA_MD }
        val ps1Cat = allCatalogGames.count { it.system == ConsoleSystem.PS1 }
        val ps2Cat = allCatalogGames.count { it.system == ConsoleSystem.PS2 }
        nesCardMeta.text = "Моих: $nesLocal · Каталог: ${if (nesCat > 0) nesCat else 69}"
        segaCardMeta.text = "Моих: $mdLocal · Каталог: ${if (mdCat > 0) mdCat else 105}"
        val bios = BiosManager.getStatus(this)
        ps1CardMeta.text = "Моих: $ps1Local · Каталог: ${if (ps1Cat > 0) ps1Cat else 73}\n${bios.shortLabel()}"
        if (::ps2CardMeta.isInitialized) {
            val effPs2Cat = if (ps2Cat > 0) ps2Cat else 37
            val ps2Bios = BiosManager.getPs2Status(this)
            val rend = RetroHostHelper.shortPs2RendererLabel(RetroHostHelper.getPs2Renderer(this), this)
            val biosTag = if (ps2Bios.hasBios) "BIOS ✓" else "нужен BIOS"
            ps2CardMeta.text = "Моих: $ps2Local · Каталог: $effPs2Cat\n$rend · $biosTag"
        }
        pickerGamepadStatus.text = padSummary
    }

    private fun updateShellHeaderAndControllers() {
        val sys = selectedConsole ?: return
        shellConsoleBadge.text = sys.badge
        shellConsoleBadge.background = makeSystemTagBg(this, sys)
        shellConsoleTitle.text = sys.displayName

        if (sys == ConsoleSystem.PS1 || sys == ConsoleSystem.PS2) {
            shellBiosBtn.visibility = View.VISIBLE
            if (sys == ConsoleSystem.PS2) {
                val st = BiosManager.getPs2Status(this)
                shellBiosBtn.text = st.compactLabel()
                UiKit.styleHardwareButton(
                    shellBiosBtn, st.hasBios,
                    accentFill = "#0E2235", accentStroke = UiKit.PS2_CYAN, accentText = "#BAE6FD",
                    idleFill = "#2E1518", idleStroke = UiKit.AMBER, idleText = "#FDE68A"
                )
            } else {
                shellBiosBtn.text = BiosManager.getStatus(this).shortLabel()
                UiKit.styleHardwareButton(
                    shellBiosBtn, true,
                    accentFill = "#1E1B4B", accentStroke = UiKit.PS_INDIGO, accentText = "#C7D2FE"
                )
            }
            dualShockBtn.visibility = View.VISIBLE
            val ds = HardwareControllerConfig.isPs1DualShockEnabled(this)
            dualShockBtn.text = if (ds) "DualShock ✓" else "Digital Pad"
            UiKit.styleHardwareButton(
                dualShockBtn, ds,
                accentFill = "#1E1B4B", accentStroke = UiKit.PS_INDIGO, accentText = "#E0E7FF"
            )
        } else {
            shellBiosBtn.visibility = View.GONE
            dualShockBtn.visibility = View.GONE
        }

        if (sys == ConsoleSystem.PS2) {
            ps2ConfigRow.visibility = View.VISIBLE
            val rend = RetroHostHelper.getPs2Renderer(this)
            val resScale = RetroHostHelper.getPs2ResScale(this)
            val speedMode = RetroHostHelper.getPs2SpeedMode(this)
            ps2RendererBtn.text = "Видео: ${RetroHostHelper.shortPs2RendererLabel(rend, this)}"
            val resBadge = RetroHostHelper.compactPs2ResBadge(resScale, this)
            ps2PrefsBtn.text = "PS2: $resBadge · ${RetroHostHelper.shortPs2SpeedLabel(speedMode)}"
            if (::emptyBiosBtn.isInitialized) {
                val ps2HasBios = BiosManager.getPs2Status(this).hasBios
                emptyBiosBtn.visibility = if (ps2HasBios) View.GONE else View.VISIBLE
                emptyBiosBtn.text = "Выбрать PS2 BIOS (.bin / .rom / .zip)"
            }
        } else {
            ps2ConfigRow.visibility = View.GONE
            if (::emptyBiosBtn.isInitialized) {
                emptyBiosBtn.visibility = View.GONE
            }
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
        catalogBar.visibility = if (tab == MainTab.CATALOG) View.VISIBLE else View.GONE
        recyclerView.adapter = if (tab == MainTab.MY_GAMES) localAdapter else catalogAdapter
        updateNavStyles()
        renderActiveList()
        if (tab == MainTab.CATALOG && allCatalogGames.isEmpty()) {
            loadCatalog()
        }
    }

    private fun updateNavStyles() {
        if (!::navMyGames.isInitialized) return
        val activeStroke = when (selectedConsole) {
            ConsoleSystem.NES -> UiKit.NES_RED
            ConsoleSystem.PS1 -> UiKit.PS_INDIGO
            ConsoleSystem.PS2 -> UiKit.PS2_CYAN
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
    }

    private fun showImportOverlay(text: String) {
        if (!::importOverlay.isInitialized) return
        importStatusText.text = text
        importOverlay.visibility = View.VISIBLE
    }

    private fun hideImportOverlay() {
        if (::importOverlay.isInitialized) importOverlay.visibility = View.GONE
    }

    private fun runImportWithProgress(
        initialMsg: String,
        worker: (report: (String) -> Unit) -> Pair<String, ConsoleSystem?>
    ) {
        showImportOverlay(initialMsg)
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    worker { msg ->
                        runOnUiThread {
                            if (::importStatusText.isInitialized) importStatusText.text = msg
                        }
                    }
                }
            }
            hideImportOverlay()
            res.onSuccess { (doneMsg, targetSys) ->
                refreshLibrary()
                if (targetSys != null && selectedConsole != targetSys) {
                    enterConsoleShell(targetSys)
                } else {
                    switchMainTab(MainTab.MY_GAMES)
                }
                Toast.makeText(this@MainActivity, doneMsg, Toast.LENGTH_LONG).show()
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, "Ошибка импорта: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun refreshLibrary() {
        allLocalRoms = repo.listRoms()
        updateConsolePickerCounts()
        updateShellHeaderAndControllers()
        renderActiveList()
    }

    private fun loadCatalog() {
        if (::catalogStatusText.isInitialized) {
            catalogStatusText.text = "Загружаем каталог..."
        }
        lifecycleScope.launch {
            val res = GameCatalogClient.fetchCatalog(this@MainActivity, CatalogSource.GITHUB_CATALOG, null)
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
            .let { dlg -> if (!isFinishing && !isDestroyed) runCatching { dlg.show() } }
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
            .let { urlDlg -> if (!isFinishing && !isDestroyed) runCatching { urlDlg.show() } }
    }

    private fun showPs2BiosDialog() {
        val status = BiosManager.getPs2Status(this)
        val info = buildString {
            appendLine("Папка BIOS: files/system/pcsx2/bios/")
            appendLine("Состояние: ${if (status.hasBios) status.files.joinToString(", ") else "PS2 BIOS не установлен (обязателен для PCSX2)"}")
            if (!status.lastAutoMessage.isNullOrBlank()) {
                appendLine("Последнее действие: ${status.lastAutoMessage}")
            }
            append("\nПодходит любой оригинальный PS2 BIOS (.bin / .rom 4–8 МБ, например scph39001.bin или scph70012.bin, или .zip-архив).")
        }

        val actions = arrayOf(
            "Автопоиск BIOS в Download / PCSX2 / AetherSX2",
            "Выбрать .bin / .rom / .zip PS2 BIOS на телефоне",
            "Скачать PS2 BIOS по прямой ссылке (URL)",
            "Очистить PS2 BIOS"
        )
        AlertDialog.Builder(this)
            .setTitle("PS2 (PCSX2) BIOS Менеджер")
            .setMessage(info)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> {
                        lifecycleScope.launch(Dispatchers.IO) {
                            val st = BiosManager.ensurePs2BiosReady(this@MainActivity)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(this@MainActivity, st.lastAutoMessage ?: st.shortLabel(), Toast.LENGTH_LONG).show()
                                updateShellHeaderAndControllers()
                                updateConsolePickerCounts()
                            }
                        }
                    }
                    1 -> pickBiosLauncher.launch(arrayOf("*/*"))
                    2 -> promptPs2BiosUrlDialog()
                    3 -> {
                        BiosManager.clearPs2Bios(this)
                        updateShellHeaderAndControllers()
                        updateConsolePickerCounts()
                    }
                }
            }
            .setNegativeButton("Закрыть", null)
            .let { dlg -> if (!isFinishing && !isDestroyed) runCatching { dlg.show() } }
    }

    private fun showPs2RendererDialog() {
        val current = RetroHostHelper.getPs2Renderer(this)
        val profile = RetroHostHelper.getPs2DeviceProfile(this)
        val recLabel = RetroHostHelper.shortPs2RendererLabel(profile.recommendedRenderer)
        val options = listOf(
            RetroHostHelper.DarkMenuOption(
                label = "Авто (Под устройство · реком. $recLabel)",
                subtitle = "Автоподбор под ${profile.gpuName.ifBlank { "GPU устройства" }} + авто-переключение при сбое",
                accentHex = UiKit.PS2_CYAN,
                selected = current == "Auto"
            ) {
                RetroHostHelper.setPs2Renderer(this, "Auto")
                updateShellHeaderAndControllers()
                updateConsolePickerCounts()
                Toast.makeText(
                    this,
                    "PS2 видео: ${RetroHostHelper.shortPs2RendererLabel("Auto", this)}",
                    Toast.LENGTH_SHORT
                ).show()
            },
            RetroHostHelper.DarkMenuOption(
                label = "Vulkan (Быстрый на GPU)",
                subtitle = "Быстрый аппаратный рендер с zero-copy на Adreno / Mali",
                accentHex = UiKit.PS2_CYAN,
                selected = current == "Vulkan"
            ) {
                RetroHostHelper.setPs2Renderer(this, "Vulkan")
                updateShellHeaderAndControllers()
                updateConsolePickerCounts()
                Toast.makeText(this, "PS2 видео: Vulkan", Toast.LENGTH_SHORT).show()
            },
            RetroHostHelper.DarkMenuOption(
                label = "OpenGL (Стабильный аппаратный)",
                subtitle = "Надёжный аппаратный запасной вариант, если Vulkan вылетает в игре",
                accentHex = UiKit.EMERALD,
                selected = current == "OpenGL"
            ) {
                RetroHostHelper.setPs2Renderer(this, "OpenGL")
                updateShellHeaderAndControllers()
                updateConsolePickerCounts()
                Toast.makeText(this, "PS2 видео: OpenGL", Toast.LENGTH_SHORT).show()
            },
            RetroHostHelper.DarkMenuOption(
                label = "Software (Программный CPU)",
                subtitle = "Безопасный режим на CPU без аппаратного GPU (если артефакты/вылеты)",
                accentHex = UiKit.AMBER,
                selected = current == "Software (SW)" || current == "Software (HW)"
            ) {
                RetroHostHelper.setPs2Renderer(this, "Software (SW)")
                updateShellHeaderAndControllers()
                updateConsolePickerCounts()
                Toast.makeText(this, "PS2 видео: Software", Toast.LENGTH_SHORT).show()
            }
        )
        val focusIdx = options.indexOfFirst { it.selected }.coerceAtLeast(0)
        RetroHostHelper.showDarkActionDialog(
            context = this,
            title = "Видеодвижок PS2 (до запуска)",
            subtitle = "Профиль: ${RetroHostHelper.formatPs2ProfileSummary(this)}",
            accentHex = UiKit.PS2_CYAN,
            options = options,
            initialFocusIndex = focusIdx
        )
    }

    private fun showPs2PreLaunchSettingsDialog() {
        val curRes = RetroHostHelper.getPs2ResScale(this)
        val curSpeed = RetroHostHelper.getPs2SpeedMode(this)
        val curFilter = RetroHostHelper.getPs2Filter(this)
        val curWs = RetroHostHelper.isPs2Widescreen(this)
        val opts = listOf(
            RetroHostHelper.DarkMenuOption(
                label = "Разрешение: ${RetroHostHelper.shortPs2ResLabel(curRes, this)}",
                subtitle = "Нажми для выбора: Авто, 1× (480p), 2× (720p), 3× (1080p), 4× (2K) … 8× (5K)",
                accentHex = UiKit.PS2_CYAN
            ) {
                var picked = false
                RetroHostHelper.showPs2ResPickerDialog(
                    context = this,
                    current = curRes,
                    onChosen = { chosen ->
                        picked = true
                        RetroHostHelper.setPs2ResScale(this, chosen)
                        updateShellHeaderAndControllers()
                        showPs2PreLaunchSettingsDialog()
                    },
                    onDismiss = {
                        if (!picked) showPs2PreLaunchSettingsDialog()
                    }
                )
            },
            RetroHostHelper.DarkMenuOption(
                label = "Скорость / Точность: ${RetroHostHelper.shortPs2SpeedLabel(curSpeed)}",
                subtitle = "Авто (безопасный старт + адаптивный FPS) → Быстрый → Баланс → Точный",
                accentHex = UiKit.EMERALD
            ) {
                RetroHostHelper.setPs2SpeedMode(this, RetroHostHelper.nextPs2SpeedMode(curSpeed))
                updateShellHeaderAndControllers()
                showPs2PreLaunchSettingsDialog()
            },
            RetroHostHelper.DarkMenuOption(
                label = "Фильтр текстур: ${RetroHostHelper.shortPs2FilterLabel(curFilter)}",
                subtitle = "Нажми, чтобы переключить PS2 → Чётко → Билин.",
                accentHex = UiKit.SEGA_BLUE
            ) {
                RetroHostHelper.setPs2Filter(this, RetroHostHelper.nextPs2Filter(curFilter))
                updateShellHeaderAndControllers()
                showPs2PreLaunchSettingsDialog()
            },
            RetroHostHelper.DarkMenuOption(
                label = if (curWs) "Широкий экран 16:9: Вкл ✓" else "Широкий экран 16:9: Выкл (4:3)",
                subtitle = "Патч соотношения сторон PCSX2",
                accentHex = UiKit.AMBER,
                selected = curWs
            ) {
                RetroHostHelper.setPs2Widescreen(this, !curWs)
                updateShellHeaderAndControllers()
                showPs2PreLaunchSettingsDialog()
            }
        )
        RetroHostHelper.showDarkActionDialog(
            context = this,
            title = "Настройки PS2 (PCSX2)",
            subtitle = "Профиль: ${RetroHostHelper.formatPs2ProfileSummary(this)}",
            accentHex = UiKit.PS2_CYAN,
            options = opts
        )
    }

    private fun promptPs2BiosUrlDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setText(BiosManager.getPs2CustomBiosUrl(this@MainActivity))
            hint = "https://.../scph39001.bin или ps2_bios.zip"
        }
        AlertDialog.Builder(this)
            .setTitle("Скачать PS2 BIOS по URL")
            .setView(input)
            .setPositiveButton("Скачать") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isBlank()) return@setPositiveButton
                Toast.makeText(this, "Загружаем PS2 BIOS...", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch(Dispatchers.IO) {
                    val res = BiosManager.downloadPs2BiosFromUrl(this@MainActivity, url)
                    withContext(Dispatchers.Main) {
                        res.onSuccess { msg ->
                            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                            updateShellHeaderAndControllers()
                            updateConsolePickerCounts()
                        }.onFailure { err ->
                            Toast.makeText(this@MainActivity, "Ошибка PS2 BIOS: ${err.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .let { urlDlg -> if (!isFinishing && !isDestroyed) runCatching { urlDlg.show() } }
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

    private fun handleCatalogAction(game: CatalogGame) {
        if (game.category != "bios") {
            val existing = findDownloadedMatch(game)
            if (existing != null) {
                launchPhone(existing)
                return
            }
        }
        if (downloadingId != null) {
            Toast.makeText(this, "Дождись окончания текущей загрузки", Toast.LENGTH_SHORT).show()
            return
        }
        val expectedBytes = game.sizeBytes
        if (expectedBytes > 0L) {
            val required = if (game.fileName.lowercase().endsWith(".zip")) {
                expectedBytes * 2L + 96L * 1024L * 1024L
            } else {
                expectedBytes + 96L * 1024L * 1024L
            }
            val spaceErr = runCatching { repo.checkFreeSpaceForBytes(required) }.exceptionOrNull()
            if (spaceErr != null) {
                catalogStatusText.text = spaceErr.message
                Toast.makeText(this, spaceErr.message, Toast.LENGTH_LONG).show()
                return
            }
        }

        downloadingId = game.id
        downloadPercent = 0
        catalogAdapter.notifyProgress(game.id)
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
                        catalogAdapter.notifyProgress(game.id)
                    }
                }
            }

            dlRes.onSuccess { downloadedFile ->
                if (game.category == "bios") {
                    val biosRes = withContext(Dispatchers.IO) {
                        try {
                            if (game.system == ConsoleSystem.PS2) {
                                BiosManager.installPs2FromFile(this@MainActivity, downloadedFile)
                            } else {
                                BiosManager.installFromFile(this@MainActivity, downloadedFile)
                            }
                        } finally {
                            downloadedFile.delete()
                        }
                    }
                    val finishedId = downloadingId
                    downloadingId = null
                    catalogAdapter.notifyProgress(finishedId)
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
                    launchPhone(entry)
                }.onFailure { err ->
                    val failedId = downloadingId
                    downloadingId = null
                    catalogAdapter.notifyProgress(failedId)
                    catalogStatusText.text = "Ошибка импорта: ${err.message}"
                    Toast.makeText(this@MainActivity, "Ошибка ROM: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }.onFailure { err ->
                tmpFile.delete()
                val failedId = downloadingId
                downloadingId = null
                catalogAdapter.notifyProgress(failedId)
                catalogStatusText.text = "Ошибка сети: ${err.message}"
                Toast.makeText(this@MainActivity, "Ошибка скачивания: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun launchPhone(rom: RomEntry) {
        if (rom.system == ConsoleSystem.PS2) {
            RetroHostHelper.consumePendingPs2CrashFallback(this)?.let { msg ->
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                updateShellHeaderAndControllers()
                updateConsolePickerCounts()
            }
            lifecycleScope.launch {
                val st = withContext(Dispatchers.IO) { BiosManager.ensurePs2BiosReady(this@MainActivity) }
                if (!st.hasBios) {
                    Toast.makeText(
                        this@MainActivity,
                        "Для PS2 (PCSX2) нужен файл BIOS (.bin / .rom 4 МБ)",
                        Toast.LENGTH_LONG
                    ).show()
                    showPs2BiosDialog()
                    return@launch
                }
                startActivity(
                    Intent(this@MainActivity, EmulationActivity::class.java)
                        .putExtra(EmulationActivity.EXTRA_ROM_ID, rom.id)
                )
            }
            return
        }
        startActivity(
            Intent(this, EmulationActivity::class.java)
                .putExtra(EmulationActivity.EXTRA_ROM_ID, rom.id)
        )
    }

    private fun accentFor(sys: ConsoleSystem): String = when (sys) {
        ConsoleSystem.NES -> UiKit.NES_RED
        ConsoleSystem.SEGA_MD -> UiKit.SEGA_BLUE
        ConsoleSystem.PS1 -> UiKit.PS_INDIGO
        ConsoleSystem.PS2 -> UiKit.PS2_CYAN
    }

    private fun fillFor(sys: ConsoleSystem): String = when (sys) {
        ConsoleSystem.NES -> "#2C1416"
        ConsoleSystem.SEGA_MD -> "#132038"
        ConsoleSystem.PS1 -> "#1E1B4B"
        ConsoleSystem.PS2 -> "#0B293D"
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
        private val onDelete: (RomEntry) -> Unit
    ) : RecyclerView.Adapter<RomAdapter.Holder>() {

        private var items: List<RomEntry> = emptyList()

        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long = items[position].id.hashCode().toLong()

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
                ctx, "ИГРАТЬ ▶",
                fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#D1FAE5",
                textSizeSp = 12f, padV = 8
            )
            val delBtn = UiKit.makeHardwareButton(
                ctx, "×",
                fillHex = UiKit.SURFACE_KEY_ALT, strokeHex = UiKit.BORDER_SUBTLE, textHex = UiKit.TEXT_MUTED,
                textSizeSp = 14f, padH = 0, padV = 7
            )

            btnRow.addView(playBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            btnRow.addView(delBtn, LinearLayout.LayoutParams(UiKit.dp(ctx, 42), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = UiKit.dp(ctx, 8)
            })
            card.addView(btnRow)

            return Holder(card, badge, title, subtitle, playBtn, delBtn)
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
            holder.delBtn.setOnClickListener { onDelete(item) }
        }

        override fun getItemCount(): Int = items.size
    }

    private inner class CatalogAdapter(
        private val isDownloaded: (CatalogGame) -> Boolean,
        private val isDownloading: (CatalogGame) -> Boolean,
        private val getProgress: () -> Int,
        private val onDownloadOrPlay: (CatalogGame) -> Unit
    ) : RecyclerView.Adapter<CatalogAdapter.Holder>() {

        private var items: List<CatalogGame> = emptyList()

        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long = items[position].id.hashCode().toLong()

        fun notifyProgress(gameId: String?) {
            if (gameId == null) return
            recyclerView.post {
                if (isFinishing || isDestroyed || recyclerView.isComputingLayout) return@post
                val idx = items.indexOfFirst { it.id == gameId }
                if (idx >= 0) runCatching { notifyItemChanged(idx, "progress") }
            }
        }

        override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
            if (payloads.contains("progress")) {
                val game = items[position]
                bindButtonState(holder, game)
                return
            }
            super.onBindViewHolder(holder, position, payloads)
        }

        private fun bindButtonState(holder: Holder, game: CatalogGame) {
            val downloaded = isDownloaded(game)
            val loading = isDownloading(game)
            val isBios = game.category == "bios"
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
                    holder.actionBtn.text = "ИГРАТЬ ▶"
                    UiKit.styleHardwareButton(holder.actionBtn, true, "#133528", UiKit.EMERALD, "#D1FAE5")
                }
                else -> {
                    holder.actionBtn.text = "СКАЧАТЬ И ИГРАТЬ"
                    UiKit.styleHardwareButton(holder.actionBtn, true, UiKit.SURFACE_KEY, UiKit.BORDER_ACTIVE, UiKit.TEXT_MAIN)
                }
            }
        }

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
            val actionBtn: TextView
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

            val actionBtn = UiKit.makeHardwareButton(ctx, "СКАЧАТЬ", textSizeSp = 12f, padV = 8)
            card.addView(actionBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))

            return Holder(card, badge, title, meta, desc, actionBtn)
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

            bindButtonState(holder, game)

            holder.actionBtn.setOnClickListener { onDownloadOrPlay(game) }
        }

        override fun getItemCount(): Int = items.size
    }
}
