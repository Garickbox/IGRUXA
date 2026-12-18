package com.garickbox.igruxa2.ui.retro

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.catalog.ConsoleSystem
import com.garickbox.igruxa2.catalog.PadButtons
import com.garickbox.igruxa2.catalog.Ps1Buttons
import com.garickbox.igruxa2.gamepad.MultiTouchGamepadView
import com.garickbox.igruxa2.gamepad.Ps1MultiTouchGamepadView
import com.garickbox.igruxa2.input.Port1Mode
import com.garickbox.igruxa2.input.Port1Priority
import com.garickbox.igruxa2.rom.RetroRomRepository
import com.garickbox.igruxa2.rom.RomEntry
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.LibretroDroid
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

class RetroEmulationActivity : ComponentActivity() {
    private lateinit var repo: RetroRomRepository
    private var rom: RomEntry? = null
    private var retroView: GLRetroView? = null
    private var quickBar: LinearLayout? = null
    private var prevMask = 0
    private var shaderIdx = 0
    private var ffActive = false
    private var muted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = RetroRomRepository(this)
        val activeRom = repo.listRoms().firstOrNull { it.id == intent.getStringExtra(EXTRA_ROM_ID) }
        if (activeRom == null || !activeRom.system.coreAvailable(this)) {
            Toast.makeText(this, if (activeRom == null) "ROM не найден" else "Ядро ${activeRom.system.coreSoName} отсутствует", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        rom = activeRom
        repo.markPlayed(activeRom.id)
        Ps1BiosManager.ensureRegionFallbacks(repo.getSystemDirectory())

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val rv = GLRetroView(this, RetroHostConfig.buildData(this, repo, activeRom, shaderIdx)).also {
            retroView = it
            lifecycle.addObserver(it)
        }
        lifecycleScope.launch {
            rv.getGLRetroErrors().collectLatest { code ->
                runOnUiThread {
                    val msg = when (code) {
                        LibretroDroid.ERROR_LOAD_LIBRARY -> "Отсутствует ядро ${activeRom.system.coreSoName}"
                        LibretroDroid.ERROR_LOAD_GAME -> "Ошибка чтения образа ${activeRom.title}"
                        else -> "Ошибка запуска (код $code)"
                    }
                    Toast.makeText(this@RetroEmulationActivity, msg, Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }
        root.addView(rv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val isTv = (getSystemService(UI_MODE_SERVICE) as? UiModeManager)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        if (!isTv) attachTouchOverlay(root, rv, activeRom.system)

        root.addView(
            TextView(this).apply {
                text = "✿ Меню"
                textSize = 12f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.argb(170, 15, 23, 42))
                setPadding(24, 12, 24, 12)
                setOnClickListener { toggleQuickBar() }
            },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                topMargin = 20; marginEnd = 20
            },
        )

        quickBar = buildQuickBar(rv)
        root.addView(quickBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (quickBar?.visibility == View.VISIBLE) quickBar?.visibility = View.GONE else toggleQuickBar()
            }
        })
    }

    private fun attachTouchOverlay(root: FrameLayout, rv: GLRetroView, system: ConsoleSystem) {
        if (system in setOf(ConsoleSystem.PS1, ConsoleSystem.N64, ConsoleSystem.PSP)) {
            val pad = Ps1MultiTouchGamepadView(this).apply {
                onButtonsChanged = { mask ->
                    val port = if (Port1Priority.current.value == Port1Mode.PHYSICAL_P1_TOUCH_P2) 1 else 0
                    val diff = prevMask xor mask
                    for ((bit, key) in Ps1Buttons.ALL_BITS) {
                        if ((diff and bit) != 0) rv.sendKeyEvent(if ((mask and bit) != 0) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, key, port)
                    }
                    prevMask = mask
                }
                onAnalogChanged = { lx, ly, rx, ry ->
                    val port = if (Port1Priority.current.value == Port1Mode.PHYSICAL_P1_TOUCH_P2) 1 else 0
                    rv.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_LEFT, lx, ly, port)
                    rv.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_RIGHT, rx, ry, port)
                }
                onMenuPressed = { toggleQuickBar() }
            }
            root.addView(pad, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            val pad = MultiTouchGamepadView(this).apply {
                controllerMode = if (system == ConsoleSystem.SEGA_MD || system == ConsoleSystem.SNES || system == ConsoleSystem.ARCADE) {
                    MultiTouchGamepadView.ControllerMode.SEGA_6BTN
                } else {
                    MultiTouchGamepadView.ControllerMode.NES
                }
                onBitmaskChanged = { prev, next ->
                    val port = if (Port1Priority.current.value == Port1Mode.PHYSICAL_P1_TOUCH_P2) 1 else 0
                    PadButtons.dispatchDelta(prev, next) { a, k -> rv.sendKeyEvent(a, k, port) }
                }
                onMenuRequested = { toggleQuickBar() }
            }
            root.addView(pad, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    private fun buildQuickBar(rv: GLRetroView) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.argb(235, 15, 23, 42))
        setPadding(36, 28, 36, 28)
        visibility = View.GONE
        addAction("💾 Сохранить прогресс") { saveSlot(); visibility = View.GONE }
        addAction("📂 Загрузить прогресс") { loadSlot(); visibility = View.GONE }
        addAction("🎨 Сменить шейдер (${RetroHostConfig.shaders[shaderIdx].first})") { cycleShader(); visibility = View.GONE }
        addAction("⚡ Турбо (2×)") { ffActive = !ffActive; rv.frameSpeed = if (ffActive) 2 else 1; visibility = View.GONE }
        addAction("🔇 Звук Вкл/Выкл") { muted = !muted; rv.audioEnabled = !muted; visibility = View.GONE }
        addAction("▶ Продолжить") { visibility = View.GONE }
        addAction("■ Выйти") { saveSram(); finish() }
    }

    private fun LinearLayout.addAction(label: String, onClick: () -> Unit) {
        addView(TextView(context).apply {
            text = label; textSize = 15f; setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(255, 30, 41, 59)); setPadding(32, 18, 32, 18)
            isFocusable = true; isClickable = true; setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 14 })
    }

    private fun toggleQuickBar() {
        quickBar?.visibility = if (quickBar?.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun saveSlot() {
        val active = rom ?: return
        val bytes = retroView?.serializeState() ?: return
        repo.saveStateBytes(active.id, 0, bytes)
        Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show()
    }

    private fun loadSlot() {
        val active = rom ?: return
        val bytes = repo.loadStateBytes(active.id, 0) ?: return Toast.makeText(this, "Нет сохранения", Toast.LENGTH_SHORT).show()
        retroView?.unserializeState(bytes)
    }

    private fun cycleShader() {
        shaderIdx = (shaderIdx + 1) % RetroHostConfig.shaders.size
        retroView?.shader = RetroHostConfig.shaders[shaderIdx].second
        Toast.makeText(this, "Фильтр: ${RetroHostConfig.shaders[shaderIdx].first}", Toast.LENGTH_SHORT).show()
    }

    private fun saveSram() {
        val active = rom ?: return
        retroView?.serializeSRAM()?.let { if (it.isNotEmpty()) repo.saveSram(active.id, it) }
    }

    override fun onPause() {
        saveSram()
        super.onPause()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (quickBar?.visibility == View.VISIBLE) return super.dispatchKeyEvent(event)
        val rv = retroView ?: return super.dispatchKeyEvent(event)
        val isPad = event.isFromSource(InputDevice.SOURCE_GAMEPAD) || event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.isFromSource(InputDevice.SOURCE_DPAD)
        if (isPad && (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP)) {
            if (event.keyCode == KeyEvent.KEYCODE_BUTTON_MODE && event.action == KeyEvent.ACTION_DOWN) { toggleQuickBar(); return true }
            val port = if (Port1Priority.current.value == Port1Mode.TOUCH_P1_PHYSICAL_P2) 1 else 0
            rv.sendKeyEvent(event.action, event.keyCode, port)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        val rv = retroView ?: return super.dispatchGenericMotionEvent(ev)
        val isPad = ev.isFromSource(InputDevice.SOURCE_JOYSTICK) || ev.isFromSource(InputDevice.SOURCE_GAMEPAD)
        if (isPad && ev.action == MotionEvent.ACTION_MOVE) {
            val port = if (Port1Priority.current.value == Port1Mode.TOUCH_P1_PHYSICAL_P2) 1 else 0
            val hx = ev.getAxisValue(MotionEvent.AXIS_HAT_X); val hy = ev.getAxisValue(MotionEvent.AXIS_HAT_Y)
            rv.sendMotionEvent(GLRetroView.MOTION_SOURCE_DPAD, if (abs(hx) > 0.4f) hx else 0f, if (abs(hy) > 0.4f) hy else 0f, port)
            rv.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_LEFT, ev.getAxisValue(MotionEvent.AXIS_X), ev.getAxisValue(MotionEvent.AXIS_Y), port)
            rv.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_RIGHT, ev.getAxisValue(MotionEvent.AXIS_Z), ev.getAxisValue(MotionEvent.AXIS_RZ), port)
            return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    companion object {
        private const val EXTRA_ROM_ID = "rom_id"
        fun launch(context: Context, romId: String) {
            val intent = Intent(context, RetroEmulationActivity::class.java).putExtra(EXTRA_ROM_ID, romId)
            if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }
}
