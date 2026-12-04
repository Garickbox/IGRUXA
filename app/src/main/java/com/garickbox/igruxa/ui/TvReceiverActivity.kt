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
import com.garickbox.igruxa.core.ConsoleSystem
import com.garickbox.igruxa.core.PadButtons
import com.garickbox.igruxa.net.TvProjectionProtocol
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import com.google.android.material.button.MaterialButton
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
    private var shaderPreset = ShaderPreset.SHARP
    private var multicastLock: WifiManager.MulticastLock? = null

    @Volatile
    private var running = true
    private val remoteMasks = IntArray(2)
    private var menuVisible = false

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
        RetroHostHelper.enableImmersiveFullscreen(this)
        repo = RomRepository(this)
        multicastLock = TvProjectionProtocol.acquireMulticastLock(this)

        rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#090B11"))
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
            setTextColor(Color.parseColor("#94A3B8"))
            setBackgroundColor(Color.parseColor("#99090B11"))
            setPadding(dp(12), dp(6), dp(12), dp(6))
            textSize = 12f
            visibility = View.GONE
        }
        rootLayout.addView(
            hudBadge,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                topMargin = dp(12)
                marginEnd = dp(16)
            }
        )

        setContentView(rootLayout)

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

    private fun buildWaitingScreen(): LinearLayout {
        val ips = TvProjectionProtocol.getLocalIpv4Addresses()
        val ipText = if (ips.isEmpty()) "Wi-Fi не подключён" else ips.joinToString("  /  ")

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#090B11"))
            setPadding(dp(36), dp(24), dp(36), dp(24))

            addView(TextView(context).apply {
                text = "IGRUXA · РЕЖИМ ТВ-ПРИЁМНИКА"
                setTextColor(Color.parseColor("#FF3D2E"))
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
            })

            addView(TextView(context).apply {
                text = "Жду подключения телефона по Wi-Fi"
                setTextColor(Color.WHITE)
                textSize = 26f
                setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(8), 0, dp(8))
            })

            addView(TextView(context).apply {
                text = "IP этого ТВ: $ipText"
                setTextColor(Color.parseColor("#F59E0B"))
                textSize = 20f
                typeface = Typeface.MONOSPACE
                setPadding(0, dp(4), 0, dp(16))
            })

            addView(TextView(context).apply {
                text = "1. Открой IGRUXA на телефоне (в той же Wi-Fi сети)\n" +
                    "2. Нажми «На ТВ» у любой игры (или «Геймпад для ТВ»)\n" +
                    "3. Игра сразу запустится здесь, а телефон станет беспроводным мультитач-геймпадом!"
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 15f
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(22))
            })

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }

            row.addView(MaterialButton(context).apply {
                text = "Выбрать ROM прямо на ТВ"
                isFocusable = true
                isFocusableInTouchMode = false
                setOnClickListener { pickLocalRomLauncher.launch(arrayOf("*/*")) }
            })

            row.addView(MaterialButton(context).apply {
                text = "Назад в меню"
                isFocusable = true
                setOnClickListener { finish() }
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(14) })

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
                        // check loop flag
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
        if (currentRom != null && !menuVisible) {
            if (event.keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_DOWN) {
                showTvPauseMenu()
                return true
            }
            if (RetroHostHelper.handleHardwareKey(retroView, event)) {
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

        val items = arrayOf(
            "▶ Продолжить игру",
            "💾 Сохранить (Слот 1)",
            "📂 Загрузить (Слот 1)",
            "🎨 Шейдер: ${shaderPreset.label}",
            "🔄 Перезагрузить",
            "📺 Вернуться к экрану ожидания"
        )
        AlertDialog.Builder(this)
            .setTitle("${rom.title} (ТВ-приёмник)")
            .setItems(items) { _, which ->
                when (which) {
                    1 -> runCatching {
                        retroView?.serializeState()?.let { repo.getStateFile(rom.id, 1).writeBytes(it) }
                    }
                    2 -> {
                        val file = repo.getStateFile(rom.id, 1)
                        if (file.exists()) {
                            retroView?.unserializeState(file.readBytes())
                        }
                    }
                    3 -> {
                        val all = ShaderPreset.entries
                        shaderPreset = all[(shaderPreset.ordinal + 1) % all.size]
                        retroView?.shader = shaderPreset.toConfig()
                    }
                    4 -> retroView?.reset()
                    5 -> finish()
                }
            }
            .setOnDismissListener {
                menuVisible = false
                RetroHostHelper.enableImmersiveFullscreen(this)
            }
            .show()
    }

    override fun onPause() {
        super.onPause()
        currentRom?.let { RetroHostHelper.persistSramSafe(retroView, repo, it.id) }
    }

    override fun onDestroy() {
        running = false
        currentRom?.let { RetroHostHelper.persistSramSafe(retroView, repo, it.id) }
        runCatching { multicastLock?.release() }
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
