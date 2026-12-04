package com.garickbox.igruxa.ui

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.garickbox.igruxa.core.ConsoleSystem
import com.garickbox.igruxa.core.PadButtons
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.GLRetroViewData
import com.swordfish.libretrodroid.ShaderConfig
import com.swordfish.libretrodroid.Variable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

enum class ShaderPreset(val id: String, val label: String) {
    SHARP("sharp", "Чёткий пиксель"),
    CRT("crt", "ЭЛТ (CRT)"),
    DEFAULT("default", "Сглаживание");

    fun toConfig(): ShaderConfig = when (this) {
        SHARP -> ShaderConfig.Sharp
        CRT -> ShaderConfig.CRT
        DEFAULT -> ShaderConfig.Default
    }

    companion object {
        fun fromId(id: String?): ShaderPreset =
            entries.firstOrNull { it.id == id } ?: SHARP
    }
}

object RetroHostHelper {

    fun createRetroView(
        context: Context,
        repo: RomRepository,
        rom: RomEntry,
        shaderPreset: ShaderPreset,
        sixButtonSega: Boolean,
        scope: CoroutineScope
    ): GLRetroView {
        val sramFile = repo.getSramFile(rom.id)
        val savedSram = if (sramFile.exists()) runCatching { sramFile.readBytes() }.getOrNull() else null

        val variables = when (rom.system) {
            ConsoleSystem.NES -> arrayOf(
                Variable("fceumm_nospritelimit", "enabled"),
                Variable("fceumm_overclocking", "disabled")
            )
            ConsoleSystem.SEGA_MD -> arrayOf(
                Variable("genesis_plus_gx_pad_type", if (sixButtonSega) "6button" else "3button")
            )
        }

        val data = GLRetroViewData(context).apply {
            coreFilePath = rom.system.coreSoName
            gameFilePath = rom.filePath
            systemDirectory = repo.getSystemDirectory().absolutePath
            savesDirectory = repo.getSavesDirectory().absolutePath
            saveRAMState = savedSram
            shader = shaderPreset.toConfig()
            this.variables = variables
            preferLowLatencyAudio = true
            rumbleEventsEnabled = false
        }

        val retroView = GLRetroView(context, data)
        scope.launch {
            retroView.getGLRetroEvents().collectLatest { evt ->
                if (evt is GLRetroView.GLRetroEvents.SurfaceCreated && rom.system == ConsoleSystem.SEGA_MD) {
                    runCatching {
                        retroView.setControllerType(
                            0,
                            if (sixButtonSega) PadButtons.RETRO_DEVICE_MDPAD_6B else PadButtons.RETRO_DEVICE_MDPAD_3B
                        )
                    }
                }
            }
        }
        return retroView
    }

    /**
     * MUST only be called BEFORE super.onPause() / before GL thread stops or core is destroyed.
     */
    fun persistSramSafe(retroView: GLRetroView?, repo: RomRepository, romId: String) {
        val rv = retroView ?: return
        if (!rv.isAttachedToWindow) return
        runCatching {
            val bytes = rv.serializeSRAM()
            if (bytes.isNotEmpty()) {
                repo.getSramFile(romId).writeBytes(bytes)
            }
        }
    }

    fun prepareCutoutFullscreen(activity: Activity) {
        val win = activity.window ?: return
        runCatching {
            win.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            win.statusBarColor = Color.TRANSPARENT
            win.navigationBarColor = Color.TRANSPARENT
            win.setBackgroundDrawable(ColorDrawable(Color.BLACK))
            WindowCompat.setDecorFitsSystemWindows(win, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                win.attributes = win.attributes.apply {
                    layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    } else {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
            }
        }
    }

    fun enableImmersiveFullscreen(activity: Activity) {
        val win = activity.window ?: return
        prepareCutoutFullscreen(activity)
        val decor = win.decorView
        val hideAction = {
            runCatching {
                val controller = WindowCompat.getInsetsController(win, decor)
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
        decor.post { hideAction() }
        decor.postDelayed({ hideAction() }, 180L)
    }

    fun handleHardwareKey(retroView: GLRetroView?, event: KeyEvent): Boolean {
        if (retroView == null) return false
        val code = event.keyCode
        val mapped = when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> KeyEvent.KEYCODE_DPAD_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT
            KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_BUTTON_A
            KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BUTTON_B
            KeyEvent.KEYCODE_BUTTON_X -> KeyEvent.KEYCODE_BUTTON_X
            KeyEvent.KEYCODE_BUTTON_Y -> KeyEvent.KEYCODE_BUTTON_Y
            KeyEvent.KEYCODE_BUTTON_L1 -> KeyEvent.KEYCODE_BUTTON_L1
            KeyEvent.KEYCODE_BUTTON_R1 -> KeyEvent.KEYCODE_BUTTON_R1
            KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> KeyEvent.KEYCODE_BUTTON_START
            KeyEvent.KEYCODE_BUTTON_SELECT -> KeyEvent.KEYCODE_BUTTON_SELECT
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> KeyEvent.KEYCODE_BUTTON_A
            else -> return false
        }
        val port = ((event.device?.controllerNumber ?: 1) - 1).coerceIn(0, 1)
        retroView.sendKeyEvent(event.action, mapped, port)
        return true
    }

    fun handleHardwareMotion(retroView: GLRetroView?, event: MotionEvent): Boolean {
        if (retroView == null) return false
        if ((event.source and InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK &&
            (event.source and InputDevice.SOURCE_DPAD) != InputDevice.SOURCE_DPAD
        ) {
            return false
        }
        val port = ((event.device?.controllerNumber ?: 1) - 1).coerceIn(0, 1)
        val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        val stickX = event.getAxisValue(MotionEvent.AXIS_X)
        val stickY = event.getAxisValue(MotionEvent.AXIS_Y)

        val finalX = when {
            abs(hatX) > 0.4f -> hatX
            abs(stickX) > 0.4f -> stickX
            else -> 0f
        }
        val finalY = when {
            abs(hatY) > 0.4f -> hatY
            abs(stickY) > 0.4f -> stickY
            else -> 0f
        }
        retroView.sendMotionEvent(GLRetroView.MOTION_SOURCE_DPAD, finalX, finalY, port)
        return true
    }
}
