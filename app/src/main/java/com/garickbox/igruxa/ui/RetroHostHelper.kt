package com.garickbox.igruxa.ui

import android.content.Context
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.app.Activity
import android.os.Build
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
    SHARP("sharp", "Чёткий пиксель (Sharp)"),
    CRT("crt", "ЭЛТ-телевизор (CRT)"),
    DEFAULT("default", "Сглаживание (Default)");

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

    fun persistSramSafe(retroView: GLRetroView?, repo: RomRepository, romId: String) {
        if (retroView == null) return
        runCatching {
            val bytes = retroView.serializeSRAM()
            if (bytes.isNotEmpty()) {
                repo.getSramFile(romId).writeBytes(bytes)
            }
        }
    }

    fun enableImmersiveFullscreen(activity: Activity) {
        val win = activity.window ?: return
        win.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val decor = win.decorView
        decor.post {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    win.insetsController?.let { controller ->
                        controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                        controller.systemBarsBehavior =
                            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    }
                } else {
                    @Suppress("DEPRECATION")
                    decor.systemUiVisibility = (
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            or View.SYSTEM_UI_FLAG_FULLSCREEN
                            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        )
                }
            }
        }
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
