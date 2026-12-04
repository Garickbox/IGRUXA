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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.garickbox.igruxa.core.PadButtons
import com.garickbox.igruxa.net.TvProjectionProtocol
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import com.swordfish.libretrodroid.GLRetroView
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.SocketTimeoutException

class TvReceiverActivity : AppCompatActivity() {

    private lateinit var repo: RomRepository
    private lateinit var rootLayout: FrameLayout
    private lateinit var videoContainer: FrameLayout
    private lateinit var waitingLayout: LinearLayout
    private lateinit var hudBadge: TextView

    private var retroView: GLRetroView? = null
    private var currentRom: RomEntry? = null
    private var shaderPreset = ShaderPreset.CUT2
    private var multicastLock: WifiManager.MulticastLock? = null

    @Volatile
    private var running = true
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
        shaderPreset = ShaderPreset.fromId(
            getSharedPreferences("igruxa_prefs", MODE_PRIVATE).getString("tv_shader_preset", ShaderPreset.CUT2.id),
            ShaderPreset.CUT2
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
        val ipText = if (ips.isEmpty()) "Wi-Fi не подключён" else ips.joinToString("  /  ")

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

            addView(TextView(context).apply {
                text = "IP: $ipText"
                setTextColor(Color.parseColor(UiKit.AMBER))
                textSize = 19f
                typeface = Typeface.MONOSPACE
                setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 16))
            })

            addView(TextView(context).apply {
                text = "1. Открой IGRUXA на телефоне в этой же Wi-Fi сети\n" +
                    "2. Нажми «НА ТВ» у любой игры (или «ПУЛЬТ ТВ»)\n" +
                    "3. Картинка пойдёт на этот экран, а телефон станет геймпадом"
                setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, UiKit.dp(context, 22))
            })

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }

            row.addView(UiKit.makeHardwareButton(
                context, "Выбрать ROM с этого ТВ",
                fillHex = "#142038", strokeHex = UiKit.SEGA_BLUE, textHex = "#DBEAFE",
                padH = 16, padV = 11
            ).apply {
                setOnClickListener { pickLocalRomLauncher.launch(arrayOf("*/*")) }
            })

            row.addView(UiKit.makeHardwareButton(
                context, "Назад",
                padH = 16, padV = 11
            ).apply {
                setOnClickListener { finish() }
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = UiKit.dp(this@TvReceiverActivity, 14) })

            addView(row)
        }
    }

    private fun startNetworkReceivers() {
        TvProjectionProtocol.startDiscoveryResponder { running }

        TvProjectionProtocol.startTcpRomServer(
            isAlive = { running },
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

        Thread {
            var socket: DatagramSocket? = null
            runCatching {
                socket = DatagramSocket(TvProjectionProtocol.UDP_INPUT_PORT).apply {
                    reuseAddress = true
                    soTimeout = 500
                }
                val buf = ByteArray(64)
                while (running) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket!!.receive(packet)
                        val frame = TvProjectionProtocol.decodeInputPacket(packet.data, packet.length)
                        if (frame != null && frame.playerIndex in 0..1) {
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
                            if (hudBadge.visibility != View.VISIBLE && currentRom != null) {
                                runOnUiThread {
                                    hudBadge.text = "Телефон подключён (${packet.address.hostAddress})"
                                    hudBadge.visibility = View.VISIBLE
                                }
                            }
                        }
                    } catch (_: SocketTimeoutException) {
                        // poll running flag
                    }
                }
            }
            runCatching { socket?.close() }
        }.apply {
            name = "igruxa-udp-input"
            isDaemon = true
            start()
        }
    }

    private fun launchRomOnTv(rom: RomEntry) {
        currentRom?.let { RetroHostHelper.persistSramSafe(retroView, repo, it.id) }
        sramSavedThisPause = false
        retroView?.let { old ->
            lifecycle.removeObserver(old)
            videoContainer.removeView(old)
        }
        remoteMasks.fill(0)
        currentRom = rom
        repo.markPlayed(rom.id)
        waitingLayout.visibility = View.GONE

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
        if (currentRom != null && !menuVisible && RetroHostHelper.handleHardwareMotion(retroView, event)) {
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

        val items = arrayOf(
            "Продолжить игру",
            "Фильтр ТВ-экрана: ${shaderPreset.label}",
            "Настроить геймпад PS5 / Bluetooth",
            "Сохранить (Слот 1)",
            "Загрузить (Слот 1)",
            "Перезагрузить",
            "Выйти в меню"
        )
        AlertDialog.Builder(this)
            .setTitle("${rom.title} (Экран ТВ)")
            .setItems(items) { _, which ->
                when (which) {
                    1 -> showTvShaderPicker()
                    2 -> ControllerRemapDialog.show(this, rom.system) {
                        RetroHostHelper.enableImmersiveFullscreen(this)
                    }
                    3 -> runCatching {
                        retroView?.serializeState()?.let { repo.getStateFile(rom.id, 1).writeBytes(it) }
                    }
                    4 -> {
                        val file = repo.getStateFile(rom.id, 1)
                        if (file.exists()) {
                            retroView?.unserializeState(file.readBytes())
                        }
                    }
                    5 -> retroView?.reset()
                    6 -> finish()
                }
            }
            .setOnDismissListener {
                menuVisible = false
                sramSavedThisPause = false
                RetroHostHelper.enableImmersiveFullscreen(this)
            }
            .show()
    }

    private fun showTvShaderPicker() {
        val all = ShaderPreset.entries
        val labels = all.map { "${it.label}\n${it.description}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Фильтр для большого ТВ")
            .setItems(labels) { _, which ->
                val chosen = all[which]
                shaderPreset = chosen
                getSharedPreferences("igruxa_prefs", MODE_PRIVATE)
                    .edit()
                    .putString("tv_shader_preset", chosen.id)
                    .apply()
                retroView?.shader = chosen.toConfig()
            }
            .setOnDismissListener {
                RetroHostHelper.enableImmersiveFullscreen(this)
            }
            .show()
    }

    override fun onResume() {
        super.onResume()
        sramSavedThisPause = false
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
        running = false
        runCatching { multicastLock?.release() }
        super.onDestroy()
    }
}
