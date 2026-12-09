package com.drawpractice.app

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max

/**
 * 화면 위에 띄워 두는 참고 이미지 창 + 제스처 드로잉 타이머.
 * 머리줄을 끌어 옮기고, 오른쪽 아래 ◢ 를 끌어 크기를 바꾼다.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class ReferencePanel(context: Context, private val onPickImages: () -> Unit, private val onClose: () -> Unit) :
    LinearLayout(context) {

    private val images = mutableListOf<Uri>()
    private var index = 0
    private val image = ImageView(context)
    private val countText = context.label("사진 없음", 12f)
    private val timerText = context.label("", 20f, 0xFFFFD54F.toInt())
    private val startBtn: android.widget.Button
    private val intervalBtn: android.widget.Button
    private val handler = Handler(Looper.getMainLooper())
    private var intervalSec = 60
    private var remainingMs = 60_000L
    private var running = false
    private var lastTick = 0L
    private var gray = false
    private var mirror = false
    private var shuffle = false
    private var tone: ToneGenerator? = null

    private val intervals = listOf(30, 45, 60, 90, 120, 300, 600, 0)
    private fun intervalLabel(s: Int) = when {
        s == 0 -> "시간 제한 없음"
        s < 60 -> "${s}초"
        s % 60 == 0 -> "${s / 60}분"
        else -> "${s / 60}분 ${s % 60}초"
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            remainingMs -= now - lastTick
            lastTick = now
            if (remainingMs <= 0) {
                beep()
                if (images.size > 1 && index < images.size - 1) {
                    showIndex(index + 1)
                    remainingMs = intervalSec * 1000L
                } else {
                    running = false
                    remainingMs = 0
                    startBtn.text = "▶ 시작"
                }
            }
            updateTimerText()
            if (running) handler.postDelayed(this, 200)
        }
    }

    init {
        orientation = VERTICAL
        background = roundBg(0xF0202024.toInt(), context.dp(10).toFloat(), context.dp(1), 0x55FFFFFF)
        setPadding(context.dp(6), context.dp(4), context.dp(6), context.dp(6))
        isClickable = true

        // 머리줄 (끌어서 이동)
        val header = context.hbox()
        header.addView(context.label("✥ 참고", 13f), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(timerText)
        val close = context.label("✕", 18f)
        close.setPadding(context.dp(14), 0, context.dp(4), 0)
        close.setOnClickListener { stop(); onClose() }
        header.addView(close)
        var downX = 0f; var downY = 0f; var startX = 0f; var startY = 0f
        header.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = x; startY = y }
                MotionEvent.ACTION_MOVE -> {
                    x = startX + e.rawX - downX
                    y = startY + e.rawY - downY
                }
            }
            true
        }
        addView(header)

        // 이미지 + 크기 조절 손잡이
        val frame = FrameLayout(context)
        image.scaleType = ImageView.ScaleType.FIT_CENTER
        image.setBackgroundColor(0xFF111111.toInt())
        frame.addView(image, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val grip = context.label("◢", 22f, 0xAAFFFFFF.toInt())
        grip.gravity = Gravity.CENTER
        var gw = 0; var gh = 0
        grip.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; gw = width; gh = frame.height }
                MotionEvent.ACTION_MOVE -> {
                    val lp = layoutParams
                    lp.width = max(context.dp(220), (gw + e.rawX - downX).toInt())
                    layoutParams = lp
                    val flp = frame.layoutParams
                    flp.height = max(context.dp(120), (gh + e.rawY - downY).toInt())
                    frame.layoutParams = flp
                }
            }
            true
        }
        frame.addView(grip, FrameLayout.LayoutParams(context.dp(36), context.dp(36), Gravity.END or Gravity.BOTTOM))
        image.setOnClickListener { if (images.isEmpty()) onPickImages() }
        addView(frame, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(300)))

        // 조작 버튼
        val row1 = context.hbox()
        row1.addView(context.toolButton("사진 선택") { onPickImages() })
        row1.addView(context.toolButton("◀") { if (images.isNotEmpty()) { showIndex(index - 1); resetTime() } })
        row1.addView(context.toolButton("▶") { if (images.isNotEmpty()) { showIndex(index + 1); resetTime() } })
        row1.addView(countText)
        addView(row1)

        val row2 = context.hbox()
        intervalBtn = context.toolButton(intervalLabel(intervalSec)) { chooseInterval() }
        startBtn = context.toolButton("▶ 시작") { toggle() }
        row2.addView(intervalBtn)
        row2.addView(startBtn)
        row2.addView(context.toolButton("⋯") { options() })
        addView(row2)
        updateTimerText()
    }

    fun setImages(uris: List<Uri>) {
        images.clear()
        images.addAll(if (shuffle) uris.shuffled() else uris)
        showIndex(0)
        resetTime()
    }

    private fun showIndex(i: Int) {
        if (images.isEmpty()) {
            image.setImageDrawable(null); countText.text = "사진 없음"; return
        }
        index = i.coerceIn(0, images.size - 1)
        countText.text = "  ${index + 1} / ${images.size}"
        val uri = images[index]
        Thread {
            val bmp = decode(uri)
            post { if (images.getOrNull(index) == uri) image.setImageBitmap(bmp) }
        }.start()
    }

    private fun decode(uri: Uri): Bitmap? = try {
        val src = ImageDecoder.createSource(context.contentResolver, uri)
        ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            val w = info.size.width; val h = info.size.height
            val m = max(w, h)
            if (m > 1600) {
                val r = 1600f / m
                decoder.setTargetSize((w * r).toInt().coerceAtLeast(1), (h * r).toInt().coerceAtLeast(1))
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } catch (e: Exception) { null }

    private fun applyLook() {
        if (gray) {
            val cm = ColorMatrix(); cm.setSaturation(0f)
            image.colorFilter = ColorMatrixColorFilter(cm)
        } else image.colorFilter = null
        image.scaleX = if (mirror) -1f else 1f
    }

    private fun options() {
        val items = arrayOf(
            (if (gray) "✓ " else "") + "흑백으로 보기 (명암 연습)",
            (if (mirror) "✓ " else "") + "좌우 반전해서 보기",
            (if (shuffle) "✓ " else "") + "다음에 고를 때 순서 섞기",
        )
        AlertDialog.Builder(context).setItems(items) { _, w ->
            when (w) {
                0 -> gray = !gray
                1 -> mirror = !mirror
                2 -> shuffle = !shuffle
            }
            applyLook()
        }.show()
    }

    private fun chooseInterval() {
        val labels = intervals.map { intervalLabel(it) }.toTypedArray()
        AlertDialog.Builder(context)
            .setTitle("한 장당 시간")
            .setSingleChoiceItems(labels, intervals.indexOf(intervalSec)) { d, w ->
                intervalSec = intervals[w]
                intervalBtn.text = intervalLabel(intervalSec)
                resetTime()
                d.dismiss()
            }.show()
    }

    private fun resetTime() {
        remainingMs = intervalSec * 1000L
        updateTimerText()
    }

    private fun toggle() {
        if (intervalSec == 0) return
        if (running) {
            running = false
            startBtn.text = "▶ 계속"
        } else {
            if (remainingMs <= 0) {
                if (images.isNotEmpty() && index >= images.size - 1) showIndex(0)
                resetTime()
            }
            running = true
            lastTick = System.currentTimeMillis()
            startBtn.text = "⏸ 멈춤"
            handler.post(tick)
        }
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tick)
        tone?.release(); tone = null
    }

    private fun updateTimerText() {
        if (intervalSec == 0) { timerText.text = ""; return }
        val s = ((remainingMs + 999) / 1000).coerceAtLeast(0)
        timerText.text = String.format("%d:%02d  ", s / 60, s % 60)
        timerText.setTextColor(if (s <= 5 && running) 0xFFFF6E6E.toInt() else 0xFFFFD54F.toInt())
    }

    private fun beep() {
        try {
            if (tone == null) tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70)
            tone?.startTone(ToneGenerator.TONE_PROP_BEEP2, 250)
        } catch (_: Exception) {
        }
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    @Suppress("unused")
    private fun hint(): TextView = context.label("")
}
