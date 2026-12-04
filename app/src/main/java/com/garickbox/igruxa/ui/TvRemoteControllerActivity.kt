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
import com.google.android.material.button.MaterialButton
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
        private const val KEY_LAST_IP = "last_tv_ip"
    }

    private lateinit var repo: RomRepository
    private var romToSend: RomEntry? = null
    private lateinit var gamepadView: MultiTouchGamepadView
    private lateinit var connectOverlay: LinearLayout
    private lateinit var tvListContainer: LinearLayout
    private lateinit var statusText: TextView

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

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0B0E17"))
        }

        gamepadView = MultiTouchGamepadView(this).apply {
            fullPadMode = true
            setSystem(activeSystem, sixButtonSega)
            statusBanner = "Не подключено к ТВ"
            onBitmaskChanged = { _, newMask ->
                sendUdpBitmask(newMask)
            }
            onMenuRequested = { showRemoteMenu() }
        }
        root.addView(
            gamepadView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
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

    private fun buildConnectionPanel(): LinearLayout {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#EB090B11"))
            setPadding(dp(28), dp(20), dp(28), dp(20))
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121622"))
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }

        val title = TextView(this).apply {
            text = if (romToSend != null) {
                "Проецирование на ТВ: ${romToSend!!.title}"
            } else {
                "Беспроводной геймпад для ТВ"
            }
            setTextColor(Color.WHITE)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
        }
        card.addView(title)

        statusText = TextView(this).apply {
            text = "Ищем телевизор с открытой IGRUXA (Режим ТВ) в Wi-Fi сети..."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 13f
            setPadding(0, dp(6), 0, dp(12))
        }
        card.addView(statusText)

        tvListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        card.addView(tvListContainer)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }

        val scanBtn = MaterialButton(this).apply {
            text = "Обновить поиск"
            setOnClickListener { scanForTvs() }
        }
        val manualBtn = MaterialButton(this).apply {
            text = "Ввести IP вручную"
            setOnClickListener { promptManualIp() }
        }
        val closeBtn = MaterialButton(this).apply {
            text = "Назад"
            setOnClickListener { finish() }
        }

        btnRow.addView(scanBtn)
        btnRow.addView(manualBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(10) })
        btnRow.addView(closeBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(10) })

        card.addView(btnRow)
        wrapper.addView(
            card,
            LinearLayout.LayoutParams(
                dp(520),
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
                statusText.text = "ТВ не ответил на broadcast. Убедись, что на ТВ открыт «Режим ТВ», или введи IP вручную."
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
        val btn = MaterialButton(this).apply {
            text = if (romToSend != null) {
                "📺 ${tv.deviceName} (${tv.hostIp}) — Отправить ROM и играть"
            } else {
                "📺 ${tv.deviceName} (${tv.hostIp}) — Подключить геймпад"
            }
            setBackgroundColor(Color.parseColor("#2563EB"))
            setTextColor(Color.WHITE)
            setOnClickListener { connectToTv(tv) }
        }
        tvListContainer.addView(
            btn,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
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
            .setTitle("IP-адрес ТВ (показан на экране ТВ)")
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
        gamepadView.statusBanner = "ТВ: ${tv.hostIp} · Игрок ${playerIndex + 1} · ${activeSystem.badge}"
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
            "▶ Вернуться к геймпаду",
            "🕹 Раскладка: 8-Bit NES / Dendy",
            "🕹 Раскладка: 16-Bit Sega (6 кнопок)",
            "🕹 Раскладка: 16-Bit Sega (3 кнопки)",
            "👤 Игрок: ${playerIndex + 1} (переключить 1/2)",
            "📡 Сменить ТВ / переподключиться",
            "🚪 Закрыть геймпад"
        )
        AlertDialog.Builder(this)
            .setTitle("Геймпад для ТВ (${targetIp ?: "не выбран"})")
            .setItems(options) { _, which ->
                when (which) {
                    1 -> {
                        activeSystem = ConsoleSystem.NES
                        gamepadView.setSystem(activeSystem, false)
                    }
                    2 -> {
                        activeSystem = ConsoleSystem.SEGA_MD
                        sixButtonSega = true
                        gamepadView.setSystem(activeSystem, true)
                    }
                    3 -> {
                        activeSystem = ConsoleSystem.SEGA_MD
                        sixButtonSega = false
                        gamepadView.setSystem(activeSystem, false)
                    }
                    4 -> {
                        sendUdpBitmask(0)
                        playerIndex = if (playerIndex == 0) 1 else 0
                    }
                    5 -> {
                        connectOverlay.visibility = View.VISIBLE
                        scanForTvs()
                    }
                    6 -> finish()
                }
                if (targetIp != null) {
                    gamepadView.statusBanner = "ТВ: $targetIp · Игрок ${playerIndex + 1} · ${activeSystem.badge}"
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
