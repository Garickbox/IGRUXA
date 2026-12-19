package com.garickbox.igruxa2.ui.retro

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.garickbox.igruxa2.remoteplay.TvBufferMode
import com.garickbox.igruxa2.remoteplay.TvQualityPreset
import com.garickbox.igruxa2.remoteplay.TvStreamQuality
import com.garickbox.igruxa2.ui.remoteplay.PhoneScreenMode
import com.garickbox.igruxa2.ui.remoteplay.PhoneStreamState
import com.garickbox.igruxa2.ui.remoteplay.QRCodeGenerator

class RetroTvQrOverlay(
    context: Context,
    private val onQualityChanged: (TvQualityPreset, Int, TvBufferMode) -> Unit,
    private val onPhoneModeChanged: (PhoneScreenMode) -> Unit,
    private val onRequestAudio: () -> Unit,
    private val onStop: () -> Unit,
) : FrameLayout(context) {
    private val qrImage: ImageView
    private val statusText: TextView
    private val audioText: TextView
    private val audioBtn: TextView
    private val uriText: TextView
    private val presetRow: LinearLayout
    private val modeRow: LinearLayout
    private var currentUri: String? = null
    private var lastQrUri: String? = null

    init {
        setBackgroundColor(Color.argb(196, 2, 6, 23))
        visibility = View.GONE
        isClickable = true
        isFocusable = true
        setOnClickListener { hide() }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(36, 26, 36, 26)
            background = GradientDrawable().apply {
                setColor(Color.argb(248, 15, 22, 35))
                cornerRadius = 32f
                setStroke(3, Color.parseColor("#14B8A6"))
            }
            isClickable = true
        }

        card.addView(TextView(context).apply {
            text = "📺 На ТВ (QR) · Настройки"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 8)
        })

        statusText = TextView(context).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#5EEAD4"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 4)
        }
        card.addView(statusText)

        audioText = TextView(context).apply {
            text = "Звук на ТВ: ожидание разрешения"
            textSize = 11f
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 10)
        }
        card.addView(audioText)

        val presetScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        presetRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        presetScroll.addView(presetRow)
        card.addView(presetScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = 10
        })

        modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        card.addView(modeRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = 12
        })

        qrImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.WHITE)
            setPadding(8, 8, 8, 8)
        }
        card.addView(qrImage, LinearLayout.LayoutParams(260, 260).apply { bottomMargin = 8 })

        uriText = TextView(context).apply {
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#5EEAD4"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 12)
        }
        card.addView(uriText)

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        audioBtn = makeChip("🔊 Звук", "#0E7490") { onRequestAudio() }
        actions.addView(audioBtn, marginLp(6))
        actions.addView(makeChip("Копировать", "#334155") {
            val u = currentUri ?: return@makeChip
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("igruxa-tv", u))
            Toast.makeText(context, "Ссылка скопирована", Toast.LENGTH_SHORT).show()
        }, marginLp(6))
        actions.addView(makeChip("Свернуть", "#0284C7") { hide() }, marginLp(6))
        actions.addView(makeChip("Стоп", "#7F1D1D") {
            onStop()
            hide()
        }, marginLp(6))
        card.addView(actions)

        val scroll = ScrollView(context).apply { addView(card) }
        addView(scroll, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
            setMargins(32, 18, 32, 18)
        })
        refreshChips()
    }

    fun show(uri: String?, status: String, audioStatus: String) {
        update(uri, status, audioStatus)
        visibility = View.VISIBLE
        requestFocus()
    }

    fun update(uri: String?, status: String, audioStatus: String) {
        currentUri = uri
        statusText.text = status
        audioText.text = audioStatus
        audioBtn.visibility = if (audioStatus.contains("48 kHz")) View.GONE else View.VISIBLE
        uriText.text = uri.orEmpty()
        if (uri != null && uri != lastQrUri) {
            lastQrUri = uri
            qrImage.setImageBitmap(QRCodeGenerator.generateBitmap(uri, 360))
        }
        qrImage.visibility = if (uri != null) View.VISIBLE else View.GONE
        refreshChips()
    }

    fun hide() {
        visibility = View.GONE
    }

    fun handlePadKey(keyCode: Int): Boolean {
        if (visibility != View.VISIBLE) return false
        return when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                hide(); true
            }
            else -> false
        }
    }

    private fun refreshChips() {
        TvStreamQuality.ensureLoaded(context)
        val curPreset = TvStreamQuality.presetState.value
        val curFps = TvStreamQuality.fpsState.intValue
        val curBuf = TvStreamQuality.bufferState.value
        val curMode = PhoneStreamState.mode.value

        presetRow.removeAllViews()
        TvQualityPreset.entries.forEach { p ->
            val bg = if (p == curPreset) "#0E7490" else "#1E293B"
            presetRow.addView(makeChip(p.label, bg) {
                onQualityChanged(p, curFps, curBuf)
                refreshChips()
            }, marginLp(5))
        }
        presetRow.addView(makeChip("${curFps} FPS", "#334155") {
            val nextFps = if (curFps == 60) 30 else 60
            onQualityChanged(curPreset, nextFps, curBuf)
            refreshChips()
        }, marginLp(5))

        modeRow.removeAllViews()
        TvBufferMode.entries.forEach { b ->
            val bg = if (b == curBuf) "#0F766E" else "#1E293B"
            modeRow.addView(makeChip(b.label, bg) {
                onQualityChanged(curPreset, curFps, b)
                refreshChips()
            }, marginLp(5))
        }
        PhoneScreenMode.entries.forEach { m ->
            val bg = if (m == curMode) "#1D4ED8" else "#1E293B"
            modeRow.addView(makeChip(m.shortLabel, bg) {
                PhoneStreamState.mode.value = m
                onPhoneModeChanged(m)
                refreshChips()
            }, marginLp(5))
        }
    }

    private fun makeChip(label: String, colorHex: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        textSize = 11f
        setTextColor(Color.WHITE)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(22, 12, 22, 12)
        background = GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = 18f
            setStroke(1, Color.parseColor("#475569"))
        }
        setOnClickListener { onClick() }
    }

    private fun marginLp(m: Int) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { setMargins(m, 0, m, 0) }
}
