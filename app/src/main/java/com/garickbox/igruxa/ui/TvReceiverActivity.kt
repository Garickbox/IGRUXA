package com.garickbox.igruxa.ui

import android.graphics.Color
import android.graphics.Typeface
import android.net.wifi.WifiManager
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.garickbox.igruxa.core.PadButtons
import com.garickbox.igruxa.net.ManagedSocketLoop
import com.garickbox.igruxa.net.TvProjectionProtocol
import com.garickbox.igruxa.net.TvServerHealth
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import com.swordfish.libretrodroid.GLRetroView
import java.io.Closeable

class TvReceiverActivity : AppCompatActivity() {

    private lateinit var repo: RomRepository
    private lateinit var rootLayout: FrameLayout
    private lateinit var videoContainer: FrameLayout
    private lateinit var waitingLayout: LinearLayout
    private lateinit var hudBadge: TextView
    private lateinit var ipInfoText: TextView
    private lateinit var serverHealthText: TextView

    private var retroView: GLRetroView? = null
    private var currentRom: RomEntry? = null
    private var shaderPreset = ShaderPreset.DEFAULT
    private var tvRenderScale = TvRenderScale.P720
    private var multicastLock: WifiManager.MulticastLock? = null

    private var discoveryLoop: ManagedSocketLoop? = null
    private var tcpLoop: ManagedSocketLoop? = null
    private var udpLoop: ManagedSocketLoop? = null
    private var nsdRegistration: Closeable? = null

    @Volatile
    private var health = TvServerHealth()
    @Volatile
    private var lastSenderIp: String? = null
    private val remoteMasks = IntArray(2)
    private var menuVisible = false
    private var sramSavedThisPause = false

    private val pickLocalRomLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            repo.importFromUri(uri)
                .onSuccess { launchRomOnTv(it) }
                .onFailure {
                    Toast.makeText(this, "Ошибка ROM: ${it.message}", Toast.LENGTH_LONG).show()
                }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = RomRepository(this)
        val prefs = getSharedPreferences("igruxa_prefs", MODE_PRIVATE)
        shaderPreset = ShaderPreset.fromId(
            prefs.getString("tv_shader_preset_v2", ShaderPreset.DEFAULT.id),
            ShaderPreset.DEFAULT
        )
        tvRenderScale = TvRenderScale.fromId(
            prefs.getString("tv_render_scale_v1", TvRenderScale.P720.id),
            TvRenderScale.P720
        )
        multicastLock = TvProjectionProtocol.acquireMulticastLock(this)
        RetroHostHelper.prepareCutoutFullscreen(this)

        rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor(UiKit.BG_CHASSIS))
        }
        videoContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        rootLayout.addView(
            videoContainer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        waitingLayout = buildWaitingScreen()
        rootLayout.addView(
            waitingLayout,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        hudBadge = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            background = UiKit.makeCardDrawable(this@TvReceiverActivity, fillHex = UiKit.SURFACE_PANEL, radiusDp = 6)
            setPadding(UiKit.dp(context, 12), UiKit.dp(context, 6), UiKit.dp(context, 12), UiKit.dp(context, 6))
            textSize = 11f
            visibility = View.GONE
        }
        rootLayout.addView(
            hudBadge,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                topMargin = UiKit.dp(this@TvReceiverActivity, 12)
                marginEnd = UiKit.dp(this@TvReceiverActivity, 16)
            }
        )

        setContentView(rootLayout)
        RetroHostHelper.enableImmersiveFullscreen(this)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (currentRom != null) {
                    showTvPauseMenu()
                } else {
                    finish()
                }
            }
        })

        startNetworkReceivers()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            RetroHostHelper.enableImmersiveFullscreen(this)
        }
    }

    private fun buildWaitingScreen(): LinearLayout {
        val ips = TvProjectionProtocol.getLocalIpv4Addresses()
        val ipText = if (ips.isEmpty()) "Wi-Fi / LAN не подключён" else ips.joinToString("  /  ")

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor(UiKit.BG_CHASSIS))
            setPadding(UiKit.dp(context, 36), UiKit.dp(context, 24), UiKit.dp(context, 36), UiKit.dp(context, 24))

            addView(TextView(context).apply {
                text = "IGRUXA · РЕЖИМ ЭКРАНА ТВ"
                setTextColor(Color.parseColor(UiKit.NES_RED))
                textSize = 13f
                letterSpacing = 0.08f
                setTypeface(null, Typeface.BOLD)
            })

            addView(TextView(context).apply {
                text = "Ожидание подключения телефона по Wi-Fi"
                setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
                textSize = 24f
                setTypeface(null, Typeface.BOLD)
                setPadding(0, UiKit.dp(context, 8), 0, UiKit.dp(context, 8))
            })

            ipInfoText = TextView(context).apply {
                text = "IP телевизора: $ipText"
                setTextColor(Color.parseColor(UiKit.AMBER))
                textSize = 20f
                typeface = Typeface.MONOSPACE
                setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 6))
            }
            addView(ipInfoText)

            serverHealthText = TextView(context).apply {
                text = "Запуск сетевых портов..."
                setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
                textSize = 12f
                typeface = Typeface.MONOSPACE
                setPadding(0, 0, 0, UiKit.dp(context, 14))
            }
            addView(serverHealthText)

            addView(TextView(context).apply {
                text = "1. Открой IGRUXA на телефоне в этой же Wi-Fi сети\n" +
                    "2. Нажми «НА ТВ» у игры или «ПУЛЬТ ТВ»\n" +
                    "3. Если роутер режет поиск, введи IP $ipText вручную"
                setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, UiKit.dp(context, 20))
            })

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }

            val pickRomBtn = UiKit.makeHardwareButton(
                context, "Выбрать ROM с ТВ",
                fillHex = "#142038", strokeHex = UiKit.SEGA_BLUE, textHex = "#DBEAFE",
                padH = 14, padV = 11
            ).apply {
                setOnClickListener { pickLocalRomLauncher.launch(arrayOf("*/*")) }
            }
            row.addView(pickRomBtn)

            row.addView(UiKit.makeHardwareButton(
                context, "Перезапустить сеть",
                padH = 14, padV = 11
            ).apply {
                setOnClickListener {
                    refreshIpBanner()
                    startNetworkReceivers()
                    Toast.makeText(this@TvReceiverActivity, "Сетевые порты перезапущены", Toast.LENGTH_SHORT).show()
                }
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = UiKit.dp(this@TvReceiverActivity, 10) })

            row.addView(UiKit.makeHardwareButton(
                context, "Назад",
                padH = 14, padV = 11
            ).apply {
                setOnClickListener { finish() }
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = UiKit.dp(this@TvReceiverActivity, 10) })

            addView(row)
            pickRomBtn.post { pickRomBtn.requestFocus() }
        }
    }

    private fun refreshIpBanner() {
        val ips = TvProjectionProtocol.getLocalIpv4Addresses()
        val ipText = if (ips.isEmpty()) "Wi-Fi / LAN не подключён" else ips.joinToString("  /  ")
        ipInfoText.text = "IP телевизора: $ipText"
    }

    private fun updateHealthDisplay() {
        val h = health
        runOnUiThread {
            val allOk = h.discoveryOk && h.tcpOk && h.udpOk
            val parts = listOf(
                "Поиск(${TvProjectionProtocol.DISCOVERY_PORT}): ${if (h.discoveryOk) "OK" else "..."}",
                "ROM(${TvProjectionProtocol.TCP_CONTROL_PORT}): ${if (h.tcpOk) "OK" else "..."}",
                "Пульт(${TvProjectionProtocol.UDP_INPUT_PORT}): ${if (h.udpOk) "OK" else "..."}",
                "mDNS: ${if (h.nsdOk) "OK" else "—"}"
            ).joinToString(" · ")
            serverHealthText.text = if (h.lastError != null && !allOk) {
                "$parts\n⚠ ${h.lastError}"
            } else {
                parts
            }
            serverHealthText.setTextColor(
                Color.parseColor(
                    when {
                        allOk -> UiKit.EMERALD
                        h.lastError != null -> UiKit.AMBER
                        else -> UiKit.TEXT_MUTED
                    }
                )
            )
        }
    }

    private fun stopNetworkReceivers() {
        runCatching { discoveryLoop?.close() }
        runCatching { tcpLoop?.close() }
        runCatching { udpLoop?.close() }
        runCatching { nsdRegistration?.close() }
        discoveryLoop = null
        tcpLoop = null
        udpLoop = null
        nsdRegistration = null
    }

    private fun startNetworkReceivers() {
        stopNetworkReceivers()
        health = TvServerHealth()
        updateHealthDisplay()

        discoveryLoop = TvProjectionProtocol.startDiscoveryResponder { ok, err ->
            health = health.copy(discoveryOk = ok, lastError = err ?: health.lastError)
            updateHealthDisplay()
        }

        tcpLoop = TvProjectionProtocol.startTcpRomServer(
            onStatus = { ok, err ->
                health = health.copy(tcpOk = ok, lastError = err ?: health.lastError)
                updateHealthDisplay()
            },
            onRomReceived = { fileName, bytes ->
                repo.importBytes(fileName, bytes)
                    .onSuccess { imported ->
                        runOnUiThread { launchRomOnTv(imported) }
                    }
                    .onFailure { err ->
                        runOnUiThread {
                            Toast.makeText(
                                this,
                                "Не удалось загрузить ROM с телефона: ${err.message}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
            }
        )

        udpLoop = TvProjectionProtocol.startUdpInputServer(
            onStatus = { ok, err ->
                health = health.copy(udpOk = ok, lastError = err ?: health.lastError)
                updateHealthDisplay()
            },
            onInputFrame = { frame, senderIp ->
                if (frame.playerIndex in 0..1) {
                    val idx = frame.playerIndex
                    val prev = remoteMasks[idx]
                    val next = frame.bitmask
                    if (prev != next) {
                        remoteMasks[idx] = next
                        val rv = retroView
                        if (rv != null && !menuVisible) {
                            PadButtons.dispatchDelta(prev, next) { action, keyCode ->
                                rv.sendKeyEvent(action, keyCode, idx)
                            }
                        }
                    }
                    if (!senderIp.isNullOrBlank() && senderIp != lastSenderIp && currentRom != null) {
                        lastSenderIp = senderIp
                        runOnUiThread {
                            hudBadge.text = "Телефон подключён ($senderIp)"
                            hudBadge.visibility = View.VISIBLE
                        }
                    }
                }
            }
        )

        nsdRegistration = TvProjectionProtocol.registerNsdService(this) { ok ->
            health = health.copy(nsdOk = ok)
            updateHealthDisplay()
        }
    }

    private fun launchRomOnTv(rom: RomEntry) {
        currentRom?.let { RetroHostHelper.persistSramSafe(retroView, repo, it.id) }
        sramSavedThisPause = false
        retroView?.let { old ->
            lifecycle.removeObserver(old)
            runCatching { old.onPause() }
            videoContainer.removeView(old)
        }
        remoteMasks.fill(0)
        lastSenderIp = null
        currentRom = rom
        repo.markPlayed(rom.id)
        waitingLayout.visibility = View.GONE

        com.garickbox.igruxa.core.HardwareControllerConfig.resetActivePorts()
        val newView = RetroHostHelper.createRetroView(
            context = this,
            repo = repo,
            rom = rom,
            shaderPreset = shaderPreset,
            sixButtonSega = true,
            scope = lifecycleScope
        )
        retroView = newView
        lifecycle.addObserver(newView)
        RetroHostHelper.attachSurfaceScaleListener(newView) { tvRenderScale }
        videoContainer.addView(
            newView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        )
        val ips = TvProjectionProtocol.getLocalIpv4Addresses().firstOrNull() ?: "LAN"
        hudBadge.text = "${rom.title} · IP: $ips"
        hudBadge.visibility = View.VISIBLE
        Toast.makeText(this, "Запущено на ТВ: ${rom.title}", Toast.LENGTH_SHORT).show()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val rom = currentRom
        if (rom != null && !menuVisible) {
            if (event.keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_DOWN) {
                showTvPauseMenu()
                return true
            }
            if (RetroHostHelper.handleHardwareKey(this, retroView, rom.system, event) { showTvPauseMenu() }) {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val rom = currentRom
        if (rom != null && !menuVisible && RetroHostHelper.handleHardwareMotion(this, retroView, rom.system, event) { showTvPauseMenu() }) {
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    private fun showTvPauseMenu() {
        val rom = currentRom ?: return
        if (menuVisible) return
        menuVisible = true
        if (!sramSavedThisPause) {
            RetroHostHelper.persistSramSafe(retroView, repo, rom.id)
            sramSavedThisPause = true
        }
        retroView?.onPause()

        var openingSubDialog = false
        val resumeGame = {
            menuVisible = false
            sramSavedThisPause = false
            retroView?.onResume()
            RetroHostHelper.enableImmersiveFullscreen(this)
        }

        val options = listOf(
            RetroHostHelper.DarkMenuOption(
                label = "Продолжить игру",
                selected = true,
                onClick = { resumeGame() }
            ),
            RetroHostHelper.DarkMenuOption(
                label = "Фильтр ТВ-экрана: ${shaderPreset.label.substringBefore(" (")}",
                subtitle = shaderPreset.description,
                onClick = {
                    openingSubDialog = true
                    showTvShaderPicker { resumeGame() }
                }
            ),
            RetroHostHelper.DarkMenuOption(
                label = "Разрешение шейдера ТВ: ${tvRenderScale.shortLabel}",
                subtitle = tvRenderScale.description,
                onClick = {
                    openingSubDialog = true
                    showTvScalePicker { resumeGame() }
                }
            ),
            RetroHostHelper.DarkMenuOption(
                label = "Настроить кнопки геймпада (BT / USB)",
                accentHex = UiKit.AMBER,
                onClick = {
                    openingSubDialog = true
                    ControllerRemapDialog.show(this, rom.system) {
                        resumeGame()
                    }
                }
            ),
            RetroHostHelper.DarkMenuOption(
                label = "Сохранить игру (Слот 1)",
                onClick = {
                    runCatching {
                        retroView?.serializeState()?.let { repo.getStateFile(rom.id, 1).writeBytes(it) }
                        Toast.makeText(this, "Сохранено в слот 1", Toast.LENGTH_SHORT).show()
                    }
                    resumeGame()
                }
            ),
            RetroHostHelper.DarkMenuOption(
                label = "Загрузить игру (Слот 1)",
                onClick = {
                    val file = repo.getStateFile(rom.id, 1)
                    if (file.exists()) {
                        retroView?.unserializeState(file.readBytes())
                        Toast.makeText(this, "Загружен слот 1", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "Слот 1 пуст", Toast.LENGTH_SHORT).show()
                    }
                    resumeGame()
                }
            ),
            RetroHostHelper.DarkMenuOption(
                label = "Перезагрузить приставку",
                onClick = {
                    retroView?.reset()
                    resumeGame()
                }
            ),
            RetroHostHelper.DarkMenuOption(
                label = "Выйти в меню",
                accentHex = UiKit.NES_RED,
                onClick = {
                    menuVisible = false
                    finish()
                }
            )
        )

        RetroHostHelper.showDarkActionDialog(
            context = this,
            title = "${rom.title} · Экран ТВ",
            subtitle = "Управление меню с пульта ТВ или геймпада",
            accentHex = if (rom.system == com.garickbox.igruxa.core.ConsoleSystem.NES) UiKit.NES_RED else UiKit.SEGA_BLUE,
            options = options,
            initialFocusIndex = 0,
            onDismiss = {
                if (!openingSubDialog && menuVisible && !isFinishing && !isDestroyed) {
                    resumeGame()
                }
            }
        )
    }

    private fun showTvShaderPicker(onDone: () -> Unit) {
        RetroHostHelper.showShaderPickerDialog(
            context = this,
            title = "Фильтр для большого ТВ",
            current = shaderPreset,
            onChosen = { chosen ->
                shaderPreset = chosen
                getSharedPreferences("igruxa_prefs", MODE_PRIVATE)
                    .edit()
                    .putString("tv_shader_preset_v2", chosen.id)
                    .apply()
                retroView?.shader = chosen.toConfig()
            },
            onDismiss = onDone
        )
    }

    private fun showTvScalePicker(onDone: () -> Unit) {
        RetroHostHelper.showTvScalePickerDialog(
            context = this,
            current = tvRenderScale,
            onChosen = { chosen ->
                tvRenderScale = chosen
                getSharedPreferences("igruxa_prefs", MODE_PRIVATE)
                    .edit()
                    .putString("tv_render_scale_v1", chosen.id)
                    .apply()
                RetroHostHelper.applySurfaceResolution(retroView, chosen)
            },
            onDismiss = onDone
        )
    }

    override fun onResume() {
        super.onResume()
        sramSavedThisPause = false
        refreshIpBanner()
        RetroHostHelper.enableImmersiveFullscreen(this)
    }

    override fun onPause() {
        if (!sramSavedThisPause) {
            currentRom?.let { RetroHostHelper.persistSramSafe(retroView, repo, it.id) }
            sramSavedThisPause = true
        }
        super.onPause()
    }

    override fun onDestroy() {
        stopNetworkReceivers()
        runCatching { multicastLock?.release() }
        super.onDestroy()
    }
}
