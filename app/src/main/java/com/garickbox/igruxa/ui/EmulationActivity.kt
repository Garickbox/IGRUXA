package com.garickbox.igruxa.ui

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.garickbox.igruxa.core.ConsoleSystem
import com.garickbox.igruxa.core.PadButtons
import com.garickbox.igruxa.gamepad.MultiTouchGamepadView
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import com.swordfish.libretrodroid.GLRetroView

class EmulationActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ROM_ID = "extra_rom_id"
        private const val PREFS = "igruxa_prefs"
        private const val KEY_SHADER = "shader_preset"
        private const val KEY_SEGA_6BTN = "sega_6btn"
        private const val KEY_HAPTICS = "haptics"
        private const val KEY_ALPHA = "pad_alpha"
    }

    private lateinit var repo: RomRepository
    private var rom: RomEntry? = null
    private var retroView: GLRetroView? = null
    private lateinit var rootContainer: LinearLayout
    private lateinit var videoContainer: FrameLayout
    private lateinit var padHost: FrameLayout
    private lateinit var gamepadView: MultiTouchGamepadView

    private var shaderPreset = ShaderPreset.SHARP
    private var sixButtonSega = true
    private var hapticsEnabled = true
    private var padAlpha = 0.78f
    private var fastForward = false
    private var menuVisible = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RetroHostHelper.enableImmersiveFullscreen(this)

        repo = RomRepository(this)
        val romId = intent.getStringExtra(EXTRA_ROM_ID)
        rom = repo.listRoms().firstOrNull { it.id == romId }
        val activeRom = rom
        if (activeRom == null) {
            Toast.makeText(this, "ROM не найден", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        repo.markPlayed(activeRom.id)

        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        shaderPreset = ShaderPreset.fromId(prefs.getString(KEY_SHADER, ShaderPreset.SHARP.id))
        sixButtonSega = prefs.getBoolean(KEY_SEGA_6BTN, true)
        hapticsEnabled = prefs.getBoolean(KEY_HAPTICS, true)
        padAlpha = prefs.getFloat(KEY_ALPHA, 0.78f)

        rootContainer = LinearLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        videoContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        padHost = FrameLayout(this)

        gamepadView = MultiTouchGamepadView(this).apply {
            setSystem(activeRom.system, sixButtonSega)
            hapticsEnabled = this@EmulationActivity.hapticsEnabled
            overlayAlpha = this@EmulationActivity.padAlpha
            onBitmaskChanged = { prev, next ->
                PadButtons.dispatchDelta(prev, next) { action, keyCode ->
                    retroView?.sendKeyEvent(action, keyCode, 0)
                }
            }
            onMenuRequested = { showPauseMenu() }
        }

        val view = RetroHostHelper.createRetroView(
            context = this,
            repo = repo,
            rom = activeRom,
            shaderPreset = shaderPreset,
            sixButtonSega = sixButtonSega,
            scope = lifecycleScope
        )
        retroView = view
        lifecycle.addObserver(view)

        videoContainer.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        )

        setContentView(rootContainer)
        applyOrientationLayout(resources.configuration.orientation)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                showPauseMenu()
            }
        })
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        RetroHostHelper.enableImmersiveFullscreen(this)
        applyOrientationLayout(newConfig.orientation)
    }

    private fun applyOrientationLayout(orientation: Int) {
        rootContainer.removeAllViews()
        videoContainer.removeView(gamepadView)
        padHost.removeView(gamepadView)

        if (orientation == Configuration.ORIENTATION_PORTRAIT) {
            rootContainer.orientation = LinearLayout.VERTICAL
            gamepadView.fullPadMode = true
            rootContainer.addView(
                videoContainer,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.44f)
            )
            padHost.addView(
                gamepadView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            rootContainer.addView(
                padHost,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.56f)
            )
        } else {
            rootContainer.orientation = LinearLayout.VERTICAL
            gamepadView.fullPadMode = false
            rootContainer.addView(
                videoContainer,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            videoContainer.addView(
                gamepadView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
    }

    override fun onPause() {
        super.onPause()
        gamepadView.resetInputState()
        rom?.let { RetroHostHelper.persistSramSafe(retroView, repo, it.id) }
    }

    override fun onDestroy() {
        rom?.let { RetroHostHelper.persistSramSafe(retroView, repo, it.id) }
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!menuVisible && RetroHostHelper.handleHardwareKey(retroView, event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (!menuVisible && RetroHostHelper.handleHardwareMotion(retroView, event)) {
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    private fun showPauseMenu() {
        val activeRom = rom ?: return
        if (menuVisible) return
        menuVisible = true
        gamepadView.resetInputState()

        val items = mutableListOf(
            "▶ Продолжить игру",
            "💾 Сохранить (Слот 1)",
            "📂 Загрузить (Слот 1)",
            "⚡ Ускорение: ${if (fastForward) "ВКЛ (2x)" else "ВЫКЛ (1x)"}",
            "🎨 Шейдер: ${shaderPreset.label}",
            "👁 Прозрачность кнопок: ${(padAlpha * 100).toInt()}%",
            "📳 Вибрация кнопок: ${if (hapticsEnabled) "ВКЛ" else "ВЫКЛ"}",
            "📺 Проецировать эту игру на ТВ",
            "🔄 Перезагрузить приставку",
            "🚪 Выйти в библиотеку"
        )
        if (activeRom.system == ConsoleSystem.SEGA_MD) {
            items.add(4, "🎮 Геймпад Sega: ${if (sixButtonSega) "6 кнопок (A/B/C/X/Y/Z)" else "3 кнопки (A/B/C)"}")
        }

        AlertDialog.Builder(this)
            .setTitle("${activeRom.title} (${activeRom.system.badge})")
            .setItems(items.toTypedArray()) { _, which ->
                val choice = items[which]
                when {
                    choice.startsWith("▶") -> Unit
                    choice.startsWith("💾") -> saveState(1)
                    choice.startsWith("📂") -> loadState(1)
                    choice.startsWith("⚡") -> toggleFastForward()
                    choice.startsWith("🎮") -> toggleSegaButtons()
                    choice.startsWith("🎨") -> cycleShader()
                    choice.startsWith("👁") -> cycleAlpha()
                    choice.startsWith("📳") -> toggleHaptics()
                    choice.startsWith("📺") -> projectCurrentToTv(activeRom)
                    choice.startsWith("🔄") -> retroView?.reset()
                    choice.startsWith("🚪") -> finish()
                }
            }
            .setOnDismissListener {
                menuVisible = false
                RetroHostHelper.enableImmersiveFullscreen(this)
            }
            .show()
    }

    private fun saveState(slot: Int) {
        val activeRom = rom ?: return
        val rv = retroView ?: return
        runCatching {
            val bytes = rv.serializeState()
            repo.getStateFile(activeRom.id, slot).writeBytes(bytes)
            RetroHostHelper.persistSramSafe(rv, repo, activeRom.id)
            Toast.makeText(this, "Сохранено в слот $slot", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "Ошибка сохранения: ${it.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadState(slot: Int) {
        val activeRom = rom ?: return
        val rv = retroView ?: return
        val file = repo.getStateFile(activeRom.id, slot)
        if (!file.exists()) {
            Toast.makeText(this, "Слот $slot пока пуст", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val ok = rv.unserializeState(file.readBytes())
            Toast.makeText(
                this,
                if (ok) "Загружен слот $slot" else "Не удалось загрузить сохранение",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun toggleFastForward() {
        fastForward = !fastForward
        retroView?.frameSpeed = if (fastForward) 2 else 1
    }

    private fun toggleSegaButtons() {
        sixButtonSega = !sixButtonSega
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_SEGA_6BTN, sixButtonSega).apply()
        rom?.let { gamepadView.setSystem(it.system, sixButtonSega) }
        retroView?.setControllerType(
            0,
            if (sixButtonSega) PadButtons.RETRO_DEVICE_MDPAD_6B else PadButtons.RETRO_DEVICE_MDPAD_3B
        )
    }

    private fun cycleShader() {
        val all = ShaderPreset.entries
        shaderPreset = all[(shaderPreset.ordinal + 1) % all.size]
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_SHADER, shaderPreset.id).apply()
        retroView?.shader = shaderPreset.toConfig()
        Toast.makeText(this, shaderPreset.label, Toast.LENGTH_SHORT).show()
    }

    private fun cycleAlpha() {
        padAlpha = when {
            padAlpha < 0.50f -> 0.65f
            padAlpha < 0.72f -> 0.80f
            padAlpha < 0.90f -> 0.95f
            else -> 0.38f
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putFloat(KEY_ALPHA, padAlpha).apply()
        gamepadView.overlayAlpha = padAlpha
    }

    private fun toggleHaptics() {
        hapticsEnabled = !hapticsEnabled
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_HAPTICS, hapticsEnabled).apply()
        gamepadView.hapticsEnabled = hapticsEnabled
    }

    private fun projectCurrentToTv(activeRom: RomEntry) {
        RetroHostHelper.persistSramSafe(retroView, repo, activeRom.id)
        startActivity(
            Intent(this, TvRemoteControllerActivity::class.java)
                .putExtra(TvRemoteControllerActivity.EXTRA_ROM_ID, activeRom.id)
        )
        finish()
    }
}
