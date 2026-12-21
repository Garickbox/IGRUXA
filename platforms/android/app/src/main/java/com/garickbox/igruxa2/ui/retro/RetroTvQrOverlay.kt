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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.garickbox.igruxa2.remoteplay.TvBufferMode
import com.garickbox.igruxa2.remoteplay.TvQualityPreset
import com.garickbox.igruxa2.remoteplay.TvStreamQuality
import com.garickbox.igruxa2.ui.remoteplay.PhoneScreenMode
import com.garickbox.igruxa2.ui.remoteplay.PhoneStreamState
import com.garickbox.igruxa2.ui.remoteplay.QRCodeGenerator
import kotlin.math.min
import kotlin.math.roundToInt

// igruxa_ui_v12: dp layout, scrollable chip/action rows, cutout insets, real audioActive flag, visibility callback.
class RetroTvQrOverlay(
    context: Context,
    private val onQualityChanged: (TvQualityPreset, Int, TvBufferMode) -> Unit,
    private val onPhoneModeChanged: (PhoneScreenMode) -> Unit,
    private val onRequestAudio: () -> Unit,
    private val onStop: () -> Unit,
    private val onVisibilityChanged: (Boolean) -> Unit = {},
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

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()

    init {
        setBackgroundColor(Color.argb(204, 2, 6, 23))
        visibility = View.GONE
        isClickable = true
        isFocusable = true
        setOnClickListener { hide() }

        ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(
                bars.left.coerceAtLeast(dp(12)),
                bars.top.coerceAtLeast(dp(10)),
                bars.right.coerceAtLeast(dp(12)),
                bars.bottom.coerceAtLeast(dp(10)),
            )
            insets
        }

        val dm = context.resources.displayMetrics
        val maxCardW = (dm.widthPixels * 0.90f).toInt().coerceIn(dp(280), dp(540))
        val qrSizePx = (min(dm.widthPixels, dm.heightPixels) * 0.34f).toInt().coerceIn(dp(170), dp(240))

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
            background = GradientDrawable().apply {
                setColor(Color.argb(248, 15, 22, 35))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1).coerceAtLeast(2), Color.parseColor("#14B8A6"))
            }
            isClickable = true
        }

        card.addView(TextView(context).apply {
            text = "📺 На ТВ (QR) · Настройки"
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(4))
        })

        statusText = TextView(context).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#5EEAD4"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(2))
        }
        card.addView(statusText)

        audioText = TextView(context).apply {
            text = "Звук на ТВ: ожидание разрешения"
            textSize = 11f
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(8))
        }
        card.addView(audioText)

        val presetScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        presetRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        presetScroll.addView(presetRow)
        card.addView(presetScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        })

        val modeScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        modeScroll.addView(modeRow)
        card.addView(modeScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })

        qrImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.WHITE)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        card.addView(qrImage, LinearLayout.LayoutParams(qrSizePx, qrSizePx).apply { bottomMargin = dp(6) })

        uriText = TextView(context).apply {
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#5EEAD4"))
            gravity = Gravity.CENTER
            maxLines = 2
            setPadding(0, 0, 0, dp(10))
        }
        card.addView(uriText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val actionsScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        audioBtn = makeChip("🔊 Звук", "#0E7490") { onRequestAudio() }
        actions.addView(audioBtn, marginLp(dp(4)))
        actions.addView(makeChip("Копировать", "#334155") {
            val u = currentUri ?: return@makeChip
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("igruxa-tv", u))
            Toast.makeText(context, "Ссылка скопирована", Toast.LENGTH_SHORT).show()
        }, marginLp(dp(4)))
        actions.addView(makeChip("Свернуть", "#0284C7") { hide() }, marginLp(dp(4)))
        actions.addView(makeChip("Стоп", "#7F1D1D") {
            onStop()
            hide()
        }, marginLp(dp(4)))
        actionsScroll.addView(actions)
        card.addView(actionsScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            addView(card, ViewGroup.LayoutParams(maxCardW, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        addView(scroll, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        refreshChips()
    }

    fun show(uri: String?, status: String, audioStatus: String, audioActive: Boolean = false) {
        update(uri, status, audioStatus, audioActive)
        if (visibility != View.VISIBLE) {
            visibility = View.VISIBLE
            requestFocus()
            onVisibilityChanged(true)
        }
    }

    fun update(uri: String?, status: String, audioStatus: String, audioActive: Boolean = false) {
        currentUri = uri
        statusText.text = status
        audioText.text = audioStatus
        audioBtn.visibility = if (audioActive) View.GONE else View.VISIBLE
        uriText.text = uri.orEmpty()
        if (uri != null && uri != lastQrUri) {
            lastQrUri = uri
            qrImage.setImageBitmap(QRCodeGenerator.generateBitmap(uri, 420))
        }
        qrImage.visibility = if (uri != null) View.VISIBLE else View.GONE
        refreshChips()
    }

    fun hide() {
        if (visibility != View.VISIBLE) return
        visibility = View.GONE
        onVisibilityChanged(false)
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
            }, marginLp(dp(3)))
        }
        presetRow.addView(makeChip("${curFps} FPS", "#334155") {
            val nextFps = if (curFps == 60) 30 else 60
            onQualityChanged(curPreset, nextFps, curBuf)
            refreshChips()
        }, marginLp(dp(3)))

        modeRow.removeAllViews()
        TvBufferMode.entries.forEach { b ->
            val bg = if (b == curBuf) "#0F766E" else "#1E293B"
            modeRow.addView(makeChip(b.label, bg) {
                onQualityChanged(curPreset, curFps, b)
                refreshChips()
            }, marginLp(dp(3)))
        }
        PhoneScreenMode.entries.forEach { m ->
            val bg = if (m == curMode) "#1D4ED8" else "#1E293B"
            modeRow.addView(makeChip(m.shortLabel, bg) {
                PhoneStreamState.mode.value = m
                onPhoneModeChanged(m)
                refreshChips()
            }, marginLp(dp(3)))
        }
    }

    private fun makeChip(label: String, colorHex: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        textSize = 11f
        maxLines = 1
        setTextColor(Color.WHITE)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(11), dp(7), dp(11), dp(7))
        background = GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = dp(10).toFloat()
            setStroke(1, Color.parseColor("#475569"))
        }
        setOnClickListener { onClick() }
    }

    private fun marginLp(m: Int) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { setMargins(m, 0, m, 0) }
}
