package com.garickbox.igruxa.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.garickbox.igruxa.core.ConsoleSystem
import com.garickbox.igruxa.core.GamepadSlot
import com.garickbox.igruxa.core.HardwareControllerConfig

object ControllerRemapDialog {

    fun show(
        context: Context,
        initialSystem: ConsoleSystem = ConsoleSystem.NES,
        onClosed: (() -> Unit)? = null
    ) {
        var currentSys = initialSystem
        var liveDiagTextView: TextView? = null

        val dialog = object : Dialog(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    val isCtrl = HardwareControllerConfig.isRealControllerDevice(event.device) ||
                        KeyEvent.isGamepadButton(event.keyCode)
                    if (isCtrl) {
                        val tok = HardwareControllerConfig.eventToBindToken(event.keyCode, event.scanCode)
                        val mapped = HardwareControllerConfig.resolveKey(context, currentSys, event.keyCode, event.scanCode)
                        val mappedLabel = when (mapped) {
                            null -> "не назначена"
                            HardwareControllerConfig.KEY_MENU_ACTION -> "ПАУЗА / МЕНЮ"
                            else -> HardwareControllerConfig.formatKeyName(mapped)
                        }
                        val port = HardwareControllerConfig.resolvePlayerPort(event.device) + 1
                        val devName = event.device?.name ?: "USB/BT"
                        liveDiagTextView?.text =
                            "Сигнал: ${HardwareControllerConfig.formatKeyName(tok)} " +
                            "(code=${event.keyCode}, scan=${event.scanCode}) -> $mappedLabel · Игрок $port [$devName]"
                    }
                }
                return super.dispatchKeyEvent(event)
            }
        }
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.makeCardDrawable(
                context,
                accentHex = UiKit.SEGA_BLUE,
                fillHex = UiKit.SURFACE_PANEL,
                strokeHex = UiKit.BORDER_ACTIVE,
                radiusDp = 10
            )
            setPadding(UiKit.dp(context, 16), UiKit.dp(context, 14), UiKit.dp(context, 16), UiKit.dp(context, 14))
        }

        val connected = HardwareControllerConfig.getConnectedControllers()
        val connText = if (connected.isEmpty()) {
            "Внешний геймпад не обнаружен (подключи по Bluetooth или USB)"
        } else {
            "Подключён: ${connected.joinToString(", ")}"
        }

        container.addView(TextView(context).apply {
            text = "Настройка геймпада (Bluetooth / USB)"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
        })

        container.addView(TextView(context).apply {
            text = "$connText\nВыбери действие и нажми «Назначить», затем любую кнопку геймпада."
            textSize = 11f
            setTextColor(Color.parseColor(if (connected.isEmpty()) UiKit.TEXT_MUTED else UiKit.EMERALD))
            setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 6))
        })

        val liveDiag = TextView(context).apply {
            text = "Тест кнопок: нажми любую кнопку на геймпаде, чтобы увидеть её код"
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor(UiKit.AMBER))
            background = UiKit.makeCardDrawable(context, fillHex = UiKit.SURFACE_KEY_ALT, radiusDp = 6)
            setPadding(UiKit.dp(context, 10), UiKit.dp(context, 6), UiKit.dp(context, 10), UiKit.dp(context, 6))
        }
        liveDiagTextView = liveDiag
        container.addView(liveDiag, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = UiKit.dp(context, 8) })

        val sysRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val nesTab = UiKit.makeHardwareButton(context, "8-Bit Dendy", textSizeSp = 12f, padV = 7)
        val segaTab = UiKit.makeHardwareButton(context, "16-Bit Sega", textSizeSp = 12f, padV = 7)
        sysRow.addView(nesTab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sysRow.addView(segaTab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = UiKit.dp(context, 8)
        })
        container.addView(sysRow)

        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, UiKit.dp(context, 10), 0, UiKit.dp(context, 6))
        }
        val scroll = ScrollView(context).apply {
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            addView(listContainer)
        }
        container.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        fun refreshList(focusSlotIndex: Int = 0) {
            UiKit.styleHardwareButton(nesTab, currentSys == ConsoleSystem.NES, "#2C1416", UiKit.NES_RED, "#FCA5A5")
            UiKit.styleHardwareButton(segaTab, currentSys == ConsoleSystem.SEGA_MD, "#132038", UiKit.SEGA_BLUE, "#BFDBFE")

            listContainer.removeAllViews()
            val gap = UiKit.dp(context, 6)
            val slots = HardwareControllerConfig.slotsFor(currentSys)
            var btnToFocus: View? = null

            for ((idx, slot) in slots.withIndex()) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = UiKit.makeCardDrawable(context, fillHex = UiKit.SURFACE_KEY_ALT, radiusDp = 6)
                    setPadding(UiKit.dp(context, 10), UiKit.dp(context, 8), UiKit.dp(context, 10), UiKit.dp(context, 8))
                }
                val infoCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                infoCol.addView(TextView(context).apply {
                    text = slot.title
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
                })
                val boundCode = HardwareControllerConfig.getBoundPhysicalKey(context, currentSys, slot)
                infoCol.addView(TextView(context).apply {
                    text = "${HardwareControllerConfig.formatKeyName(boundCode)} · ${slot.hint}"
                    textSize = 10f
                    setTextColor(Color.parseColor(UiKit.AMBER))
                })

                val bindBtn = UiKit.makeHardwareButton(
                    context, "Назначить",
                    textSizeSp = 11f, padH = 10, padV = 7
                ).apply {
                    setOnClickListener {
                        promptKeyCapture(context, currentSys, slot) { captured ->
                            liveDiag.text = "Назначено: ${slot.title} -> ${HardwareControllerConfig.formatKeyName(captured)}"
                            refreshList(idx)
                        }
                    }
                }
                if (idx == focusSlotIndex) {
                    btnToFocus = bindBtn
                }
                row.addView(infoCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(bindBtn)
                listContainer.addView(row, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = gap })
            }
            btnToFocus?.let { target ->
                target.post { target.requestFocus() }
            }
        }

        nesTab.setOnClickListener {
            currentSys = ConsoleSystem.NES
            refreshList(0)
        }
        segaTab.setOnClickListener {
            currentSys = ConsoleSystem.SEGA_MD
            refreshList(0)
        }

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(context, 8), 0, 0)
        }
        val resetBtn = UiKit.makeHardwareButton(
            context, "Сброс по умолчанию",
            fillHex = UiKit.SURFACE_KEY_ALT, textHex = UiKit.TEXT_MUTED, textSizeSp = 12f
        ).apply {
            setOnClickListener {
                HardwareControllerConfig.resetBindings(context, currentSys)
                refreshList(0)
                Toast.makeText(context, "Настройки геймпада сброшены", Toast.LENGTH_SHORT).show()
            }
        }
        val closeBtn = UiKit.makeHardwareButton(
            context, "Готово",
            fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#D1FAE5", textSizeSp = 12f
        ).apply {
            setOnClickListener { dialog.dismiss() }
        }
        footer.addView(resetBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f))
        footer.addView(closeBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f).apply {
            marginStart = UiKit.dp(context, 8)
        })
        container.addView(footer)

        refreshList(0)

        dialog.setContentView(container)
        val dm = context.resources.displayMetrics
        val w = (dm.widthPixels * 0.90f).toInt().coerceAtMost(UiKit.dp(context, 560))
        val h = (dm.heightPixels * 0.85f).toInt().coerceAtMost(UiKit.dp(context, 580))
        dialog.window?.setLayout(w, h)
        dialog.setOnDismissListener { onClosed?.invoke() }
        dialog.show()
    }

    private fun promptKeyCapture(
        context: Context,
        system: ConsoleSystem,
        slot: GamepadSlot,
        onBound: (capturedToken: Int) -> Unit
    ) {
        var boundHandled = false
        val captureDialog = object : Dialog(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    val code = event.keyCode
                    // Let TV remote Back / Escape cancel safely
                    if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                        dismiss()
                        return true
                    }
                    val isFromController = HardwareControllerConfig.isRealControllerDevice(event.device) ||
                        KeyEvent.isGamepadButton(code)
                    if (!isFromController &&
                        (code == KeyEvent.KEYCODE_DPAD_CENTER ||
                            code == KeyEvent.KEYCODE_ENTER ||
                            code == KeyEvent.KEYCODE_NUMPAD_ENTER)
                    ) {
                        dismiss()
                        return true
                    }
                    val token = HardwareControllerConfig.eventToBindToken(code, event.scanCode)
                    if (token == 0) {
                        return true
                    }
                    if (!boundHandled) {
                        boundHandled = true
                        HardwareControllerConfig.setBinding(context, system, slot.id, token)
                        Toast.makeText(
                            context,
                            "${slot.title} -> ${HardwareControllerConfig.formatKeyName(token)}",
                            Toast.LENGTH_SHORT
                        ).show()
                        dismiss()
                        onBound(token)
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }
        captureDialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        captureDialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = UiKit.makeCardDrawable(
                context,
                accentHex = UiKit.AMBER,
                fillHex = UiKit.SURFACE_PANEL,
                strokeHex = UiKit.AMBER,
                radiusDp = 10
            )
            setPadding(UiKit.dp(context, 20), UiKit.dp(context, 18), UiKit.dp(context, 20), UiKit.dp(context, 18))

            addView(TextView(context).apply {
                text = "Нажми кнопку на геймпаде"
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            })
            addView(TextView(context).apply {
                text = "Для действия: ${slot.title}\n(или Назад на пульте для отмены)"
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(UiKit.AMBER))
                setPadding(0, UiKit.dp(context, 6), 0, UiKit.dp(context, 14))
            })
            addView(UiKit.makeHardwareButton(context, "Отмена", fillHex = UiKit.SURFACE_KEY_ALT, textHex = UiKit.TEXT_MUTED).apply {
                isFocusable = false
                setOnClickListener { captureDialog.dismiss() }
            })
        }

        captureDialog.setContentView(card)
        captureDialog.show()
    }
}
