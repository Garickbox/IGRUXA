package com.garickbox.igruxa.ui

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.garickbox.igruxa.core.ConsoleSystem
import com.garickbox.igruxa.core.HardwareControllerConfig
import com.garickbox.igruxa.core.PadButtons
import com.garickbox.igruxa.core.Ps1Buttons
import com.garickbox.igruxa.gamepad.MultiTouchGamepadView
import com.garickbox.igruxa.gamepad.Ps1MultiTouchGamepadView
import com.garickbox.igruxa.net.DiscoveredTv
import com.garickbox.igruxa.net.TvProjectionProtocol
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import com.garickbox.igruxa.service.ConsoleMirrorHostService
import com.garickbox.igruxa.service.MirrorHostStatus
import com.swordfish.libretrodroid.GLRetroView
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class TvMirrorControllerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ROM_ID = "extra_rom_id"
        const val EXTRA_HOST_IP = "extra_host_ip"
        const val EXTRA_HOST_PORT = "extra_host_port"
        const val EXTRA_HOST_NAME = "extra_host_name"
        const val EXTRA_PROJ_CODE = "extra_proj_code"
        const val EXTRA_PROJ_DATA = "extra_proj_data"
        private const val TV_PREFS = "igruxa_tv_prefs"
        private const val KEY_LAST_IP = "last_tv_ip"
        private const val KEY_LAST_NAME = "last_tv_name"
    }

    private lateinit var repo: RomRepository
    private var activeRom: RomEntry? = null

    private lateinit var rootFrame: FrameLayout
    private lateinit var padHolder: FrameLayout
    private lateinit var connectOverlay: LinearLayout
    private lateinit var tvListContainer: LinearLayout
    private lateinit var connectStatusText: TextView

    private lateinit var topPanel: LinearLayout
    private lateinit var titleBadge: TextView
    private lateinit var statsBadge: TextView
    private lateinit var padStatusBadge: TextView
    private lateinit var editToolbar: LinearLayout
    private lateinit var editSelectedText: TextView
    private lateinit var editAlphaBtn: TextView
    private lateinit var chargerOverlay: FrameLayout
    private lateinit var chargerStatsView: TextView

    private var classicPad: MultiTouchGamepadView? = null
    private var ps1Pad: Ps1MultiTouchGamepadView? = null

    private var pendingTv: DiscoveredTv? = null
    private var prevTouchMask = 0
    private var prevPs1Mask = 0
    private var currentShader = ShaderPreset.XBR2
    private var padAlpha = 0.78f
    private var sixButtonSega = true
    private var dualShockMode = true
    private var menuOpen = false
    private var oledChargerMode = false
    private var editToolbarAtTop = false
    private var currentStatus = MirrorHostStatus()
    private var errorShown = false

    private val audioProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val tv = pendingTv
        val rom = activeRom
        if (tv != null && rom != null) {
            launchMirrorService(rom, tv.hostIp, tv.tcpPort, tv.deviceName, res.resultCode, res.data)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = RomRepository(this)
        val romId = intent.getStringExtra(EXTRA_ROM_ID).orEmpty()
        activeRom = repo.listRoms().firstOrNull { it.id == romId }
        val rom = activeRom
        if (rom == null && !ConsoleMirrorHostService.isCurrentlyRunning()) {
            Toast.makeText(this, "Игра не найдена", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val prefs = getSharedPreferences("igruxa_prefs", MODE_PRIVATE)
        currentShader = ShaderPreset.fromId(prefs.getString("tv_shader_preset_v4", ShaderPreset.XBR2.id), ShaderPreset.XBR2)
        padAlpha = prefs.getFloat("pad_alpha", 0.78f).coerceIn(0.25f, 1.0f)
        sixButtonSega = prefs.getBoolean("sega_6btn", true)
        dualShockMode = HardwareControllerConfig.isPs1DualShockEnabled(this)

        HardwareControllerConfig.resetActivePorts()
        RetroHostHelper.prepareCutoutFullscreen(this)
        buildUi(rom?.system ?: ConsoleMirrorHostService.status.value.system)
        RetroHostHelper.enableImmersiveFullscreen(this)

        lifecycleScope.launch {
            ConsoleMirrorHostService.status.collectLatest { st ->
                currentStatus = st
                dualShockMode = st.dualShockMode
                sixButtonSega = st.sixButtonSega
                currentShader = st.shaderPreset
                if (st.title.isNotBlank()) {
                    titleBadge.text = "${st.system.badge} · ${st.title} → ${st.hostName}"
                }
                val audioTag = if (st.hasAudio) "Звук ТВ ✓" else "Видео"
                val pingTag = if (st.rttMs > 0) " · ${st.rttMs} мс" else ""
                statsBadge.text = if (st.fps > 0) {
                    "${st.fps} FPS · ${String.format("%.1f", st.kbps / 1000.0)} Мбит$pingTag · $audioTag"
                } else {
                    st.statusText
                }
                chargerStatsView.text =
                    "РЕЖИМ ЗАРЯДКИ (OLED 0%)\n\n" +
                        "${st.title.ifBlank { "IGRUXA Стрим" }} → ${st.hostName}\n" +
                        "${if (st.fps > 0) "${st.fps} FPS$pingTag · " else ""}$audioTag\n\n" +
                        "Геймпад активен · Home не прервёт игру\n" +
                        "Двойной тап по экрану — вернуть пульт"
                if (st.errorMessage != null && !st.running && !errorShown) {
                    errorShown = true
                    statsBadge.text = st.errorMessage
                    statsBadge.setTextColor(Color.parseColor(UiKit.NES_RED))
                    Toast.makeText(this@TvMirrorControllerActivity, st.errorMessage, Toast.LENGTH_LONG).show()
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    classicPad?.editMode == true -> stopEditMode(save = true)
                    ps1Pad?.editMode == true -> stopEditMode(save = true)
                    oledChargerMode -> setOledChargerMode(false)
                    connectOverlay.visibility == View.VISIBLE -> finish()
                    else -> openMirrorMenu()
                }
            }
        })

        handleIntentOrPromptTv(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntentOrPromptTv(intent)
    }

    private fun handleIntentOrPromptTv(src: Intent) {
        if (ConsoleMirrorHostService.isCurrentlyRunning()) {
            connectOverlay.visibility = View.GONE
            return
        }
        val hostIp = src.getStringExtra(EXTRA_HOST_IP).orEmpty()
        val rom = activeRom ?: return
        if (hostIp.isNotBlank()) {
            val port = src.getIntExtra(EXTRA_HOST_PORT, TvProjectionProtocol.TCP_CONTROL_PORT)
            val name = src.getStringExtra(EXTRA_HOST_NAME) ?: "Android TV"
            val code = src.getIntExtra(EXTRA_PROJ_CODE, Activity.RESULT_CANCELED)
            @Suppress("DEPRECATION")
            val data: Intent? = src.getParcelableExtra(EXTRA_PROJ_DATA)
            launchMirrorService(rom, hostIp, port, name, code, data)
        } else {
            connectOverlay.visibility = View.VISIBLE
            scanForTvs()
        }
    }

    private fun launchMirrorService(
        rom: RomEntry,
        hostIp: String,
        hostPort: Int,
        hostName: String,
        projCode: Int,
        projData: Intent?
    ) {
        connectOverlay.visibility = View.GONE
        errorShown = false
        statsBadge.setTextColor(Color.parseColor(UiKit.EMERALD))
        titleBadge.text = "${rom.system.badge} · ${rom.title} → $hostName"
        statsBadge.text = "Запуск кодека H.264..."
        val svcIntent = Intent(this, ConsoleMirrorHostService::class.java).apply {
            action = ConsoleMirrorHostService.ACTION_START
            putExtra(ConsoleMirrorHostService.EXTRA_ROM_ID, rom.id)
            putExtra(ConsoleMirrorHostService.EXTRA_HOST_IP, hostIp)
            putExtra(ConsoleMirrorHostService.EXTRA_HOST_PORT, hostPort)
            putExtra(ConsoleMirrorHostService.EXTRA_HOST_NAME, hostName)
            putExtra(ConsoleMirrorHostService.EXTRA_PROJ_CODE, projCode)
            if (projData != null) {
                putExtra(ConsoleMirrorHostService.EXTRA_PROJ_DATA, projData)
            }
        }
        ContextCompat.startForegroundService(this, svcIntent)
    }

    private fun buildUi(system: ConsoleSystem) {
        rootFrame = FrameLayout(this).apply { setBackgroundColor(Color.parseColor(UiKit.BG_CHASSIS)) }
        padHolder = FrameLayout(this).apply { setBackgroundColor(Color.parseColor(UiKit.BG_CHASSIS)) }
        rootFrame.addView(
            padHolder,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        mountGamepadForSystem(system)

        topPanel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiKit.dp(context, 12), UiKit.dp(context, 4), UiKit.dp(context, 12), UiKit.dp(context, 4))
        }
        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleBadge = TextView(this).apply {
            text = activeRom?.let { "${it.system.badge} · ${it.title}" } ?: "IGRUXA Сервер"
            textSize = 12f
            isSingleLine = true
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
        }
        statsBadge = TextView(this).apply {
            text = "Подготовка трансляции..."
            textSize = 10f
            isSingleLine = true
            setTextColor(Color.parseColor(UiKit.EMERALD))
        }
        padStatusBadge = TextView(this).apply {
            textSize = 10f
            isSingleLine = true
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
        }
        infoCol.addView(titleBadge)
        infoCol.addView(statsBadge)
        infoCol.addView(padStatusBadge)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
        }
        val gap = UiKit.dp(this, 6)
        btnRow.addView(
            UiKit.makeHardwareButton(this, "OLED", "#090D16", UiKit.EMERALD, textSizeSp = 10f, padH = 9, padV = 5).apply {
                setOnClickListener { setOledChargerMode(true) }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = gap }
        )
        btnRow.addView(
            UiKit.makeHardwareButton(this, "Меню", UiKit.SURFACE_KEY, system.accentHex, textSizeSp = 10f, padH = 10, padV = 5).apply {
                setOnClickListener { openMirrorMenu() }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = gap }
        )
        btnRow.addView(
            UiKit.makeHardwareButton(this, "Стоп", "#2E1518", UiKit.NES_RED, textSizeSp = 10f, padH = 9, padV = 5).apply {
                setOnClickListener { stopAndExit() }
            }
        )
        topPanel.addView(infoCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topPanel.addView(btnRow)
        rootFrame.addView(
            topPanel,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        )

        editToolbar = buildEditToolbar()
        rootFrame.addView(
            editToolbar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = UiKit.dp(this@TvMirrorControllerActivity, 10) }
        )

        chargerOverlay = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            isClickable = true
            isFocusable = true
        }
        chargerStatsView = TextView(this).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#475569"))
            setPadding(UiKit.dp(context, 24), UiKit.dp(context, 24), UiKit.dp(context, 24), UiKit.dp(context, 24))
        }
        chargerOverlay.addView(
            chargerStatsView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )
        val doubleTapDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                setOledChargerMode(false)
                return true
            }
        })
        chargerOverlay.setOnTouchListener { _, ev ->
            doubleTapDetector.onTouchEvent(ev)
            true
        }
        rootFrame.addView(
            chargerOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        connectOverlay = buildTvConnectOverlay(system)
        rootFrame.addView(
            connectOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        setContentView(rootFrame)
    }

    private fun mountGamepadForSystem(system: ConsoleSystem) {
        padHolder.removeAllViews()
        val hapticsLvl = getSharedPreferences("igruxa_prefs", MODE_PRIVATE).getInt("haptics_level", 2).coerceIn(0, 3)
        if (system == ConsoleSystem.PS1 || system == ConsoleSystem.PS2) {
            classicPad = null
            ps1Pad = Ps1MultiTouchGamepadView(this).apply {
                hapticsLevel = hapticsLvl
                overlayAlpha = padAlpha
                analogVisible = dualShockMode
                onButtonsChanged = { mask ->
                    val host = ConsoleMirrorHostService.activeHost
                    val port = HardwareControllerConfig.resolveTouchPort(this@TvMirrorControllerActivity)
                    val diff = prevPs1Mask xor mask
                    if (diff != 0 && host != null) {
                        for ((bit, keyCode) in Ps1Buttons.ALL_BITS) {
                            if ((diff and bit) != 0) {
                                val down = (mask and bit) != 0
                                host.sendKeyEvent(if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, keyCode, port)
                            }
                        }
                    }
                    prevPs1Mask = mask
                }
                onAnalogChanged = { lx, ly, rx, ry ->
                    val port = HardwareControllerConfig.resolveTouchPort(this@TvMirrorControllerActivity)
                    ConsoleMirrorHostService.activeHost?.let { host ->
                        host.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_LEFT, lx, ly, port)
                        host.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_RIGHT, rx, ry, port)
                    }
                }
                onAnalogTogglePressed = {
                    val ds = ConsoleMirrorHostService.activeHost?.toggleDualShockMode() ?: !dualShockMode
                    dualShockMode = ds
                    analogVisible = ds
                    Toast.makeText(
                        this@TvMirrorControllerActivity,
                        if (ds) "DualShock (Аналог)" else "PS1 Digital",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                onMenuPressed = { openMirrorMenu() }
                onEditRequested = { startEditMode() }
                onEditSelectionChanged = { label, scale ->
                    editSelectedText.text = "$label · ${(scale * 100).toInt()}%"
                }
            }.also { view ->
                padHolder.addView(
                    view,
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                )
            }
        } else {
            ps1Pad = null
            classicPad = MultiTouchGamepadView(this).apply {
                fullPadMode = true
                hapticsLevel = hapticsLvl
                overlayAlpha = padAlpha
                setSystem(system, sixButtonSega)
                onBitmaskChanged = { prev, next ->
                    val host = ConsoleMirrorHostService.activeHost
                    if (host != null) {
                        val port = HardwareControllerConfig.resolveTouchPort(this@TvMirrorControllerActivity)
                        PadButtons.dispatchDelta(prev, next) { action, keyCode ->
                            host.sendKeyEvent(action, keyCode, port)
                        }
                    }
                }
                onMenuRequested = { openMirrorMenu() }
                onEditRequested = { startEditMode() }
                onEditSelectionChanged = { label, scale ->
                    editSelectedText.text = "$label · ${(scale * 100).toInt()}%"
                }
            }.also { view ->
                padHolder.addView(
                    view,
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                )
            }
        }
    }

    private fun buildTvConnectOverlay(system: ConsoleSystem): LinearLayout {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#EB090B11"))
            setPadding(UiKit.dp(context, 24), UiKit.dp(context, 16), UiKit.dp(context, 24), UiKit.dp(context, 16))
            visibility = View.GONE
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.makeCardDrawable(this@TvMirrorControllerActivity, accentHex = system.accentHex)
            setPadding(UiKit.dp(context, 18), UiKit.dp(context, 16), UiKit.dp(context, 18), UiKit.dp(context, 16))
        }
        card.addView(TextView(this).apply {
            text = activeRom?.let { "Трансляция на ТВ: ${it.title}" } ?: "Подключение к ТВ"
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
        })
        connectStatusText = TextView(this).apply {
            text = "Ищем телевизор по Wi-Fi (UDP + mDNS + скан подсети)..."
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            textSize = 12f
            setPadding(0, UiKit.dp(context, 6), 0, UiKit.dp(context, 10))
        }
        card.addView(connectStatusText)

        tvListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(tvListContainer)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(context, 10), 0, 0)
        }
        btnRow.addView(UiKit.makeHardwareButton(this, "Обновить").apply {
            setOnClickListener { scanForTvs() }
        })
        btnRow.addView(UiKit.makeHardwareButton(this, "Ввести IP").apply {
            setOnClickListener { promptManualIp() }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@TvMirrorControllerActivity, 8) })
        btnRow.addView(UiKit.makeHardwareButton(
            this, "Отмена", fillHex = UiKit.SURFACE_KEY_ALT, textHex = UiKit.TEXT_MUTED
        ).apply {
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@TvMirrorControllerActivity, 8) })

        card.addView(btnRow)
        wrapper.addView(
            card,
            LinearLayout.LayoutParams(UiKit.dp(this, 500), ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        return wrapper
    }

    private fun scanForTvs() {
        connectStatusText.text = "Поиск телевизора в Wi-Fi сети..."
        tvListContainer.removeAllViews()
        val lastIp = getSharedPreferences(TV_PREFS, MODE_PRIVATE).getString(KEY_LAST_IP, null)
        val lastName = getSharedPreferences(TV_PREFS, MODE_PRIVATE).getString(KEY_LAST_NAME, "Android TV") ?: "Android TV"

        lifecycleScope.launch {
            val found = TvProjectionProtocol.discoverTvs(
                context = this@TvMirrorControllerActivity,
                lastKnownIp = lastIp,
                timeoutMs = 2200
            )
            tvListContainer.removeAllViews()
            if (found.isEmpty()) {
                val myIps = TvProjectionProtocol.getLocalIpv4Addresses().joinToString(", ").ifBlank { "нет Wi-Fi" }
                connectStatusText.text = "ТВ не найден (Wi-Fi телефона: $myIps). Открой IGRUXA на ТВ или введи IP вручную."
                if (!lastIp.isNullOrBlank()) {
                    addTvCandidate(DiscoveredTv(lastIp, "Прошлый ТВ: $lastName"))
                }
            } else {
                connectStatusText.text = "Найдено ТВ: ${found.size}. Выбери телевизор:"
                for (tv in found) {
                    addTvCandidate(tv)
                }
            }
        }
    }

    private fun addTvCandidate(tv: DiscoveredTv) {
        val btn = UiKit.makeHardwareButton(
            this,
            "${tv.deviceName} (${tv.hostIp}) · Подключить",
            fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#D1FAE5", padV = 11
        ).apply {
            setOnClickListener { onTvSelected(tv) }
        }
        tvListContainer.addView(
            btn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = UiKit.dp(this@TvMirrorControllerActivity, 8) }
        )
    }

    private fun promptManualIp() {
        val lastIp = getSharedPreferences(TV_PREFS, MODE_PRIVATE).getString(KEY_LAST_IP, "192.168.1.")
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(lastIp)
            hint = "Например: 192.168.1.45"
        }
        AlertDialog.Builder(this)
            .setTitle("IP-адрес ТВ (показан на экране ТВ)")
            .setView(input)
            .setPositiveButton("Подключить") { _, _ ->
                val ip = input.text.toString().trim()
                if (ip.isNotEmpty()) {
                    lifecycleScope.launch {
                        val tv = TvProjectionProtocol.pingTvTcp(ip, TvProjectionProtocol.TCP_CONTROL_PORT, 1500)
                            ?: DiscoveredTv(ip, "Android TV ($ip)")
                        onTvSelected(tv)
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun onTvSelected(tv: DiscoveredTv) {
        val rom = activeRom ?: return
        getSharedPreferences(TV_PREFS, MODE_PRIVATE).edit()
            .putString(KEY_LAST_IP, tv.hostIp)
            .putString(KEY_LAST_NAME, tv.deviceName)
            .apply()

        val opts = mutableListOf<RetroHostHelper.DarkMenuOption>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            opts.add(
                RetroHostHelper.DarkMenuOption(
                    label = "Стрим 60 FPS + Звук на ТВ ★",
                    subtitle = "Игра идёт на телефоне · Видео и звук на ТВ · Телек не нагружается!",
                    accentHex = UiKit.EMERALD
                ) {
                    pendingTv = tv
                    val mpm = getSystemService(MediaProjectionManager::class.java)
                    if (mpm != null) {
                        audioProjectionLauncher.launch(mpm.createScreenCaptureIntent())
                    } else {
                        launchMirrorService(rom, tv.hostIp, tv.tcpPort, tv.deviceName, Activity.RESULT_CANCELED, null)
                    }
                }
            )
        }
        opts.add(
            RetroHostHelper.DarkMenuOption(
                label = "Стрим 60 FPS (Видео без диалога звука)",
                subtitle = "Мгновенный старт · Звук остаётся на телефоне / Bluetooth-колонке",
                accentHex = UiKit.SEGA_BLUE
            ) {
                launchMirrorService(rom, tv.hostIp, tv.tcpPort, tv.deviceName, Activity.RESULT_CANCELED, null)
            }
        )
        if (rom.system != ConsoleSystem.PS1) {
            opts.add(
                RetroHostHelper.DarkMenuOption(
                    label = "Передать картридж на ТВ (${rom.formattedSize()})",
                    subtitle = "Обычный режим без видеопотока — телефон только как Wi-Fi пульт",
                    accentHex = UiKit.AMBER
                ) {
                    startActivity(
                        Intent(this, TvRemoteControllerActivity::class.java)
                            .putExtra(TvRemoteControllerActivity.EXTRA_ROM_ID, rom.id)
                    )
                    finish()
                }
            )
        }

        RetroHostHelper.showDarkActionDialog(
            context = this,
            title = "${tv.deviceName} (${tv.hostIp})",
            subtitle = "Телефон = Сервер (${rom.system.badge}) · Телевизор = Лёгкий клиент",
            accentHex = rom.system.accentHex,
            options = opts
        )
    }

    private fun buildEditToolbar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = UiKit.makeCardDrawable(this@TvMirrorControllerActivity, accentHex = UiKit.AMBER)
            setPadding(UiKit.dp(context, 12), UiKit.dp(context, 6), UiKit.dp(context, 10), UiKit.dp(context, 6))
        }
        editSelectedText = TextView(this).apply {
            text = "D-PAD · 100%"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            setPadding(UiKit.dp(context, 6), 0, UiKit.dp(context, 10), 0)
        }
        val shrinkBtn = UiKit.makeHardwareButton(this, "−", padH = 12, padV = 6, textSizeSp = 14f).apply {
            setOnClickListener {
                classicPad?.adjustSelectedScale(-0.08f)
                ps1Pad?.adjustSelectedScale(-0.08f)
            }
        }
        val growBtn = UiKit.makeHardwareButton(this, "+", padH = 12, padV = 6, textSizeSp = 14f).apply {
            setOnClickListener {
                classicPad?.adjustSelectedScale(+0.08f)
                ps1Pad?.adjustSelectedScale(+0.08f)
            }
        }
        editAlphaBtn = UiKit.makeHardwareButton(
            this, "Прозр: ${(padAlpha * 100).roundToInt()}%",
            fillHex = "#142038", strokeHex = UiKit.SEGA_BLUE, textHex = "#DBEAFE", padH = 9, padV = 6, textSizeSp = 11f
        ).apply {
            setOnClickListener { cyclePadAlpha() }
        }
        val resetBtn = UiKit.makeHardwareButton(
            this, "Сброс",
            fillHex = UiKit.SURFACE_KEY_ALT, textHex = UiKit.TEXT_MUTED, padH = 10, padV = 6, textSizeSp = 12f
        ).apply {
            setOnClickListener {
                classicPad?.resetCustomLayout()
                ps1Pad?.resetCustomLayout()
            }
        }
        val flipBtn = UiKit.makeHardwareButton(
            this, "⇅",
            fillHex = UiKit.SURFACE_KEY_ALT, textHex = UiKit.AMBER, padH = 10, padV = 6, textSizeSp = 13f
        ).apply {
            setOnClickListener {
                editToolbarAtTop = !editToolbarAtTop
                val lp = (editToolbar.layoutParams as? FrameLayout.LayoutParams) ?: return@setOnClickListener
                lp.gravity = (if (editToolbarAtTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
                lp.topMargin = if (editToolbarAtTop) UiKit.dp(this@TvMirrorControllerActivity, 10) else 0
                lp.bottomMargin = if (editToolbarAtTop) 0 else UiKit.dp(this@TvMirrorControllerActivity, 10)
                editToolbar.layoutParams = lp
            }
        }
        val doneBtn = UiKit.makeHardwareButton(
            this, "Готово",
            fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#A7F3D0", padH = 12, padV = 6, textSizeSp = 12f
        ).apply {
            setOnClickListener { stopEditMode(save = true) }
        }
        bar.addView(editSelectedText)
        bar.addView(shrinkBtn)
        bar.addView(growBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@TvMirrorControllerActivity, 5) })
        bar.addView(editAlphaBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@TvMirrorControllerActivity, 6) })
        bar.addView(resetBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@TvMirrorControllerActivity, 6) })
        bar.addView(flipBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@TvMirrorControllerActivity, 5) })
        bar.addView(doneBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@TvMirrorControllerActivity, 6) })
        return bar
    }

    private fun cyclePadAlpha() {
        val steps = floatArrayOf(0.25f, 0.40f, 0.55f, 0.70f, 0.85f, 1.0f)
        val curPct = (padAlpha * 100).roundToInt()
        val next = steps.firstOrNull { (it * 100).roundToInt() > curPct + 3 } ?: steps.first()
        padAlpha = next
        getSharedPreferences("igruxa_prefs", MODE_PRIVATE).edit().putFloat("pad_alpha", padAlpha).apply()
        classicPad?.overlayAlpha = padAlpha
        ps1Pad?.overlayAlpha = padAlpha
        if (::editAlphaBtn.isInitialized) {
            editAlphaBtn.text = "Прозр: ${(padAlpha * 100).roundToInt()}%"
        }
    }

    private fun startEditMode() {
        topPanel.visibility = View.GONE
        editToolbar.visibility = View.VISIBLE
        classicPad?.enterEditMode()
        ps1Pad?.enterEditMode()
        Toast.makeText(this, "Перетаскивай кнопки · два пальца или +/− размер", Toast.LENGTH_SHORT).show()
    }

    private fun stopEditMode(save: Boolean) {
        classicPad?.exitEditMode(save)
        ps1Pad?.exitEditMode(save)
        editToolbar.visibility = View.GONE
        topPanel.visibility = View.VISIBLE
    }

    private fun setOledChargerMode(enable: Boolean) {
        oledChargerMode = enable
        chargerOverlay.visibility = if (enable) View.VISIBLE else View.GONE
        window.attributes = window.attributes.apply {
            screenBrightness = if (enable) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        if (enable) {
            Toast.makeText(this, "OLED 0%: 2× тап чтобы вернуть экран", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshGamepadBadge() {
        val pads = HardwareControllerConfig.getConnectedControllers()
        val portMode = HardwareControllerConfig.getPort1Priority(this).shortLabel
        if (pads.isNotEmpty()) {
            padStatusBadge.text = "Геймпады (${pads.size}): ${pads.joinToString(", ")} · $portMode"
            padStatusBadge.setTextColor(Color.parseColor(UiKit.EMERALD))
        } else {
            padStatusBadge.text = "Сенсорный геймпад · $portMode"
            padStatusBadge.setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
        }
        classicPad?.overlayAlpha = padAlpha
        ps1Pad?.overlayAlpha = padAlpha
    }

    private fun openMirrorMenu() {
        if (menuOpen) return
        menuOpen = true
        val host = ConsoleMirrorHostService.activeHost
        val sys = activeRom?.system ?: currentStatus.system
        var openingSub = false

        val opts = mutableListOf(
            RetroHostHelper.DarkMenuOption("Продолжить игру", accentHex = UiKit.EMERALD) {},
            RetroHostHelper.DarkMenuOption(
                "Режим зарядки (OLED Чёрный экран)",
                subtitle = "Гасит экран телефона, сохраняя физический геймпад и стрим",
                accentHex = UiKit.SEGA_BLUE
            ) { setOledChargerMode(true) },
            RetroHostHelper.DarkMenuOption("Быстрое сохранение (Слот 1–3)", accentHex = UiKit.EMERALD) {
                openingSub = true
                showSlotDialog(isSave = true)
            },
            RetroHostHelper.DarkMenuOption("Быстрая загрузка (Слот 1–3)", accentHex = UiKit.SEGA_BLUE) {
                openingSub = true
                showSlotDialog(isSave = false)
            },
            RetroHostHelper.DarkMenuOption(
                "Фильтр картинки: ${DaisyQuickMenuOverlay.shortFilterName(currentShader, sys)}",
                subtitle = "xBR 2× / CUT3 / 2× NEON HD / CRT",
                accentHex = UiKit.AMBER
            ) {
                openingSub = true
                RetroHostHelper.showShaderPickerDialog(
                    context = this,
                    title = "Фильтр картинки на ТВ",
                    current = currentShader,
                    isTv = true,
                    onChosen = { preset ->
                        currentShader = preset
                        host?.applyShaderPreset(preset)
                    },
                    onDismiss = { menuOpen = false }
                )
            },
            RetroHostHelper.DarkMenuOption(
                HardwareControllerConfig.getPort1Priority(this).label,
                subtitle = "Нажмите для переключения приоритета Порта 1 или настройки кнопок",
                accentHex = UiKit.EMERALD
            ) {
                openingSub = true
                ControllerRemapDialog.show(this, sys) {
                    refreshGamepadBadge()
                    menuOpen = false
                }
            },
            RetroHostHelper.DarkMenuOption("Макет экранных кнопок", accentHex = UiKit.AMBER) {
                startEditMode()
            },
            RetroHostHelper.DarkMenuOption(
                "Прозрачность макета: ${(padAlpha * 100).roundToInt()}%",
                subtitle = "Нажмите для переключения (25% — 100%)",
                accentHex = UiKit.SEGA_BLUE
            ) {
                cyclePadAlpha()
                Toast.makeText(this, "Прозрачность: ${(padAlpha * 100).roundToInt()}%", Toast.LENGTH_SHORT).show()
            }
        )

        if (sys == ConsoleSystem.PS1) {
            opts.add(
                RetroHostHelper.DarkMenuOption(
                    if (dualShockMode) "PS1 Контроллер: DualShock Analog ✓" else "PS1 Контроллер: Digital ✓"
                ) {
                    val ds = host?.toggleDualShockMode() ?: !dualShockMode
                    dualShockMode = ds
                    ps1Pad?.analogVisible = ds
                }
            )
            if (currentStatus.discCount > 1) {
                opts.add(
                    RetroHostHelper.DarkMenuOption(
                        "Сменить диск PS1 (${currentStatus.currentDisc}/${currentStatus.discCount})",
                        accentHex = UiKit.PS_INDIGO
                    ) {
                        openingSub = true
                        val discOpts = (1..currentStatus.discCount).map { num ->
                            RetroHostHelper.DarkMenuOption("Диск $num", selected = num == currentStatus.currentDisc) {
                                host?.changeDisk(num - 1)
                            }
                        }
                        RetroHostHelper.showDarkActionDialog(
                            context = this,
                            title = "Выбор диска PS1",
                            accentHex = UiKit.PS_INDIGO,
                            options = discOpts,
                            onDismiss = { menuOpen = false }
                        )
                    }
                )
            }
        } else if (sys == ConsoleSystem.SEGA_MD) {
            opts.add(
                RetroHostHelper.DarkMenuOption(
                    if (sixButtonSega) "Sega Геймпад: 6 кнопок ✓" else "Sega Геймпад: 3 кнопки ✓"
                ) {
                    val six = host?.toggleSegaButtons() ?: !sixButtonSega
                    sixButtonSega = six
                    classicPad?.setSystem(ConsoleSystem.SEGA_MD, six)
                }
            )
        }

        opts.add(
            RetroHostHelper.DarkMenuOption("Сбросить приставку (Reset)") {
                host?.resetConsole()
            }
        )
        opts.add(
            RetroHostHelper.DarkMenuOption("Остановить стрим и выйти", accentHex = UiKit.NES_RED) {
                stopAndExit()
            }
        )

        RetroHostHelper.showDarkActionDialog(
            context = this,
            title = currentStatus.title.ifBlank { activeRom?.title ?: "Стрим на ТВ" },
            subtitle = "Телефон = Сервер (${sys.badge}) · Home не прерывает игру",
            accentHex = sys.accentHex,
            options = opts,
            onDismiss = { if (!openingSub) menuOpen = false }
        )
    }

    private fun showSlotDialog(isSave: Boolean) {
        val host = ConsoleMirrorHostService.activeHost
        val opts = (1..3).map { slot ->
            RetroHostHelper.DarkMenuOption(if (isSave) "Сохранить в Слот $slot" else "Загрузить Слот $slot") {
                if (isSave) {
                    host?.saveStateSlot(slot) { ok ->
                        runOnUiThread {
                            Toast.makeText(this, if (ok) "Сохранено в слот $slot" else "Ошибка сохранения", Toast.LENGTH_SHORT).show()
                        }
                    }
                } else {
                    host?.loadStateSlot(slot) { ok ->
                        runOnUiThread {
                            Toast.makeText(this, if (ok) "Загружен слот $slot" else "Слот $slot пуст", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
        RetroHostHelper.showDarkActionDialog(
            context = this,
            title = if (isSave) "Сохранить на телефоне" else "Загрузить с телефона",
            accentHex = if (isSave) UiKit.EMERALD else UiKit.SEGA_BLUE,
            options = opts,
            onDismiss = { menuOpen = false }
        )
    }

    private fun stopAndExit() {
        ConsoleMirrorHostService.activeHost?.stopMirrorAndExit()
        finish()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val host = ConsoleMirrorHostService.activeHost
        val sys = activeRom?.system ?: currentStatus.system
        if (!menuOpen && host != null &&
            RetroHostHelper.handleHardwareKeyCallback(
                context = this,
                system = sys,
                event = event,
                onKey = { action, code, port -> host.sendKeyEvent(action, code, port) },
                onPauseCombo = { openMirrorMenu() }
            )
        ) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val host = ConsoleMirrorHostService.activeHost
        val sys = activeRom?.system ?: currentStatus.system
        if (!menuOpen && host != null &&
            RetroHostHelper.handleHardwareMotionCallback(
                context = this,
                system = sys,
                event = event,
                dualShockMode = dualShockMode,
                onMotion = { source, x, y, port -> host.sendMotionEvent(source, x, y, port) },
                onKey = { action, code, port -> host.sendKeyEvent(action, code, port) },
                onPauseCombo = { openMirrorMenu() }
            )
        ) {
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) RetroHostHelper.enableImmersiveFullscreen(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        RetroHostHelper.enableImmersiveFullscreen(this)
    }

    override fun onResume() {
        super.onResume()
        refreshGamepadBadge()
    }

    override fun onPause() {
        ConsoleMirrorHostService.activeHost?.saveSramNow()
        super.onPause()
    }
}
