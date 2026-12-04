package com.garickbox.igruxa.ui

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.garickbox.igruxa.core.ConsoleSystem
import com.garickbox.igruxa.gamepad.MultiTouchGamepadView
import com.garickbox.igruxa.net.DiscoveredTv
import com.garickbox.igruxa.net.TvProjectionProtocol
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors

class TvRemoteControllerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ROM_ID = "extra_rom_id"
        private const val PREFS = "igruxa_tv_prefs"
        private const val MAIN_PREFS = "igruxa_prefs"
        private const val KEY_LAST_IP = "last_tv_ip"
    }

    private lateinit var repo: RomRepository
    private var romToSend: RomEntry? = null
    private lateinit var gamepadView: MultiTouchGamepadView
    private lateinit var connectOverlay: LinearLayout
    private lateinit var tvListContainer: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var editToolbar: LinearLayout
    private lateinit var editSelectedText: TextView

    private val udpExecutor = Executors.newSingleThreadExecutor()
    private var udpSocket: DatagramSocket? = null
    private var targetIp: String? = null
    private var targetUdpPort: Int = TvProjectionProtocol.UDP_INPUT_PORT
    private var targetAddress: InetAddress? = null
    private var playerIndex: Int = 0
    private var activeSystem: ConsoleSystem = ConsoleSystem.NES
    private var sixButtonSega: Boolean = true
    private var heartbeatJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        repo = RomRepository(this)
        val romId = intent.getStringExtra(EXTRA_ROM_ID)
        romToSend = repo.listRoms().firstOrNull { it.id == romId }
        activeSystem = romToSend?.system ?: ConsoleSystem.NES

        RetroHostHelper.prepareCutoutFullscreen(this)

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor(UiKit.BG_CHASSIS))
        }

        val hapticsLvl = getSharedPreferences(MAIN_PREFS, MODE_PRIVATE).getInt("haptics_level", 2).coerceIn(0, 3)

        gamepadView = MultiTouchGamepadView(this).apply {
            fullPadMode = true
            hapticsLevel = hapticsLvl
            setSystem(activeSystem, sixButtonSega)
            statusBanner = "Не подключено к ТВ"
            onBitmaskChanged = { _, newMask ->
                sendUdpBitmask(newMask)
            }
            onMenuRequested = { showRemoteMenu() }
            onEditRequested = {
                editToolbar.visibility = View.VISIBLE
                gamepadView.enterEditMode()
            }
            onEditSelectionChanged = { label, scale ->
                editSelectedText.text = "$label · ${(scale * 100).toInt()}%"
            }
        }
        root.addView(
            gamepadView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        editToolbar = buildEditToolbar()
        root.addView(
            editToolbar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = UiKit.dp(this@TvRemoteControllerActivity, 10)
            }
        )

        connectOverlay = buildConnectionPanel()
        root.addView(
            connectOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(root)
        RetroHostHelper.enableImmersiveFullscreen(this)
        udpExecutor.execute {
            runCatching { udpSocket = DatagramSocket() }
        }

        startHeartbeat()
        scanForTvs()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            RetroHostHelper.enableImmersiveFullscreen(this)
        }
    }

    private fun buildEditToolbar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = UiKit.makeCardDrawable(this@TvRemoteControllerActivity, accentHex = UiKit.AMBER)
            setPadding(UiKit.dp(context, 12), UiKit.dp(context, 6), UiKit.dp(context, 10), UiKit.dp(context, 6))
        }
        editSelectedText = TextView(this).apply {
            text = "Крестовина · 100%"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            setPadding(UiKit.dp(context, 6), 0, UiKit.dp(context, 10), 0)
        }
        val shrinkBtn = UiKit.makeHardwareButton(this, "−", padH = 12, padV = 6, textSizeSp = 14f).apply {
            setOnClickListener { gamepadView.adjustSelectedScale(-0.08f) }
        }
        val growBtn = UiKit.makeHardwareButton(this, "+", padH = 12, padV = 6, textSizeSp = 14f).apply {
            setOnClickListener { gamepadView.adjustSelectedScale(+0.08f) }
        }
        val resetBtn = UiKit.makeHardwareButton(
            this, "Сброс",
            fillHex = UiKit.SURFACE_KEY_ALT, textHex = UiKit.TEXT_MUTED,
            padH = 10, padV = 6, textSizeSp = 12f
        ).apply {
            setOnClickListener { gamepadView.resetCustomLayout() }
        }
        val doneBtn = UiKit.makeHardwareButton(
            this, "Готово",
            fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#A7F3D0",
            padH = 12, padV = 6, textSizeSp = 12f
        ).apply {
            setOnClickListener {
                gamepadView.exitEditMode(save = true)
                editToolbar.visibility = View.GONE
            }
        }

        bar.addView(editSelectedText)
        bar.addView(shrinkBtn)
        bar.addView(growBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@TvRemoteControllerActivity, 6) })
        bar.addView(resetBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@TvRemoteControllerActivity, 8) })
        bar.addView(doneBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@TvRemoteControllerActivity, 6) })
        return bar
    }

    private fun buildConnectionPanel(): LinearLayout {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#EB090B11"))
            setPadding(UiKit.dp(context, 28), UiKit.dp(context, 20), UiKit.dp(context, 28), UiKit.dp(context, 20))
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.makeCardDrawable(this@TvRemoteControllerActivity, accentHex = UiKit.SEGA_BLUE)
            setPadding(UiKit.dp(context, 20), UiKit.dp(context, 18), UiKit.dp(context, 20), UiKit.dp(context, 18))
        }

        val title = TextView(this).apply {
            text = if (romToSend != null) {
                "Отправка на ТВ: ${romToSend!!.title}"
            } else {
                "Беспроводной геймпад для ТВ"
            }
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
        }
        card.addView(title)

        statusText = TextView(this).apply {
            text = "Ищем ТВ с открытой IGRUXA в Wi-Fi сети..."
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            textSize = 12f
            setPadding(0, UiKit.dp(context, 6), 0, UiKit.dp(context, 12))
        }
        card.addView(statusText)

        tvListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        card.addView(tvListContainer)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(context, 12), 0, 0)
        }

        val scanBtn = UiKit.makeHardwareButton(this, "Обновить").apply {
            setOnClickListener { scanForTvs() }
        }
        val manualBtn = UiKit.makeHardwareButton(this, "Ввести IP вручную").apply {
            setOnClickListener { promptManualIp() }
        }
        val closeBtn = UiKit.makeHardwareButton(
            this, "Назад",
            fillHex = UiKit.SURFACE_KEY_ALT, textHex = UiKit.TEXT_MUTED
        ).apply {
            setOnClickListener { finish() }
        }

        btnRow.addView(scanBtn)
        btnRow.addView(manualBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@TvRemoteControllerActivity, 8) })
        btnRow.addView(closeBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@TvRemoteControllerActivity, 8) })

        card.addView(btnRow)
        wrapper.addView(
            card,
            LinearLayout.LayoutParams(
                UiKit.dp(this, 520),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        return wrapper
    }

    private fun scanForTvs() {
        statusText.text = "Поиск ТВ по Wi-Fi..."
        tvListContainer.removeAllViews()
        val lastIp = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_LAST_IP, null)

        lifecycleScope.launch {
            val found = TvProjectionProtocol.discoverTvs(1400)
            tvListContainer.removeAllViews()

            if (found.isEmpty()) {
                statusText.text = "ТВ не найден. Открой «ЭКРАН ТВ» в IGRUXA на телевизоре или введи IP вручную."
                if (!lastIp.isNullOrBlank()) {
                    addTvButton(DiscoveredTv(lastIp, "Последний ТВ ($lastIp)"))
                }
            } else {
                statusText.text = "Найдено устройств: ${found.size}. Нажми для подключения:"
                for (tv in found) {
                    addTvButton(tv)
                }
            }
        }
    }

    private fun addTvButton(tv: DiscoveredTv) {
        val label = if (romToSend != null) {
            "${tv.deviceName} (${tv.hostIp}) — Отправить ROM и играть"
        } else {
            "${tv.deviceName} (${tv.hostIp}) — Подключить геймпад"
        }
        val btn = UiKit.makeHardwareButton(
            this, label,
            fillHex = "#142038", strokeHex = UiKit.SEGA_BLUE, textHex = "#DBEAFE", padV = 11
        ).apply {
            setOnClickListener { connectToTv(tv) }
        }
        tvListContainer.addView(
            btn,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiKit.dp(this@TvRemoteControllerActivity, 8) }
        )
    }

    private fun promptManualIp() {
        val lastIp = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_LAST_IP, "192.168.1.")
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(lastIp)
            hint = "Например: 192.168.1.45"
        }
        AlertDialog.Builder(this)
            .setTitle("IP-адрес ТВ (указан на экране ТВ)")
            .setView(input)
            .setPositiveButton("Подключить") { _, _ ->
                val ip = input.text.toString().trim()
                if (ip.isNotEmpty()) {
                    connectToTv(DiscoveredTv(ip, "ТВ $ip"))
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun connectToTv(tv: DiscoveredTv) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_LAST_IP, tv.hostIp).apply()
        val rom = romToSend
        if (rom != null) {
            statusText.text = "Отправка ${rom.title} на ${tv.hostIp}..."
            lifecycleScope.launch {
                val bytes = withContext(Dispatchers.IO) { File(rom.filePath).readBytes() }
                val res = TvProjectionProtocol.sendRomToTv(tv.hostIp, rom.fileName, bytes, tv.tcpPort)
                res.onSuccess {
                    activateController(tv)
                }.onFailure { err ->
                    statusText.text = "Ошибка отправки на ТВ: ${err.message}"
                    Toast.makeText(
                        this@TvRemoteControllerActivity,
                        "Не удалось отправить ROM: ${err.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        } else {
            activateController(tv)
        }
    }

    private fun activateController(tv: DiscoveredTv) {
        targetIp = tv.hostIp
        targetUdpPort = tv.udpPort
        udpExecutor.execute {
            targetAddress = runCatching { InetAddress.getByName(tv.hostIp) }.getOrNull()
        }
        connectOverlay.visibility = View.GONE
        gamepadView.statusBanner = "ТВ: ${tv.hostIp} · ИГРОК ${playerIndex + 1} · ${activeSystem.badge}"
        sendUdpBitmask(0)
    }

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = lifecycleScope.launch {
            while (isActive) {
                if (targetAddress != null) {
                    sendUdpBitmask(gamepadView.getCurrentMask())
                }
                delay(40)
            }
        }
    }

    private fun sendUdpBitmask(mask: Int) {
        val addr = targetAddress ?: return
        val sock = udpSocket ?: return
        val payload = TvProjectionProtocol.encodeInputPacket(playerIndex, activeSystem, mask)
        udpExecutor.execute {
            runCatching {
                sock.send(DatagramPacket(payload, payload.size, addr, targetUdpPort))
            }
        }
    }

    private fun showRemoteMenu() {
        gamepadView.resetInputState()
        val options = arrayOf(
            "Вернуться к геймпаду",
            "Настроить расположение кнопок",
            "Раскладка: 8-Bit Dendy / NES",
            "Раскладка: 16-Bit Sega (6 кнопок)",
            "Раскладка: 16-Bit Sega (3 кнопки)",
            "Игрок: ${playerIndex + 1} (сменить 1 / 2)",
            "Переподключиться к ТВ",
            "Выйти в библиотеку"
        )
        AlertDialog.Builder(this)
            .setTitle("Геймпад для ТВ (${targetIp ?: "не выбран"})")
            .setItems(options) { _, which ->
                when (which) {
                    1 -> {
                        editToolbar.visibility = View.VISIBLE
                        gamepadView.enterEditMode()
                    }
                    2 -> {
                        activeSystem = ConsoleSystem.NES
                        gamepadView.setSystem(activeSystem, false)
                    }
                    3 -> {
                        activeSystem = ConsoleSystem.SEGA_MD
                        sixButtonSega = true
                        gamepadView.setSystem(activeSystem, true)
                    }
                    4 -> {
                        activeSystem = ConsoleSystem.SEGA_MD
                        sixButtonSega = false
                        gamepadView.setSystem(activeSystem, false)
                    }
                    5 -> {
                        sendUdpBitmask(0)
                        playerIndex = if (playerIndex == 0) 1 else 0
                    }
                    6 -> {
                        connectOverlay.visibility = View.VISIBLE
                        scanForTvs()
                    }
                    7 -> finish()
                }
                if (targetIp != null) {
                    gamepadView.statusBanner = "ТВ: $targetIp · ИГРОК ${playerIndex + 1} · ${activeSystem.badge}"
                }
            }
            .setOnDismissListener {
                RetroHostHelper.enableImmersiveFullscreen(this)
            }
            .show()
    }

    override fun onDestroy() {
        heartbeatJob?.cancel()
        sendUdpBitmask(0)
        udpExecutor.execute {
            runCatching { udpSocket?.close() }
        }
        udpExecutor.shutdown()
        super.onDestroy()
    }
}
