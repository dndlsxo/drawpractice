package com.drawpractice.app

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 색 고리 (디자인 F3): 바퀴 가운데 색을 누르면 바퀴 둘레가 색상 고리로 펼쳐지고,
 * 안쪽 사각형에서 밝기·진하기를 고름. 바깥을 누르거나 '완료'를 누르면 닫힘.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class ColorRing(
    private val act: Activity,
    centerX: Float, centerY: Float,
    private val original: Int,
    recent: List<Int>,
    private val onLive: (Int) -> Unit,
    private val onDone: (Int) -> Unit,
    private val onMore: () -> Unit,
) : FrameLayout(act) {

    private val hsv = FloatArray(3)
    private val outerR = act.dp(198).toFloat()
    private val innerR = act.dp(162).toFloat()
    private val sq = act.dp(180).toFloat()
    private var cx = centerX
    private var cy = centerY
    private var mode = 0  // 1 고리, 2 사각형
    private val disc = View(act)
    private val card: LinearLayout
    private val newSwatch = View(act)
    private val hexText = TextView(act)

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val sqPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFFFFFFF.toInt() }
    private val knobFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x66000000 }
    private val sqRect = RectF()
    var current = original or 0xFF000000.toInt(); private set

    init {
        Color.colorToHSV(current, hsv)
        setWillNotDraw(false)
        contentDescription = "색 고리"
        disc.background = GlassDrawable(act.dp(150).toFloat(), C_GLASS_SOLID)
        disc.elevation = act.dp(10).toFloat()
        addView(disc, LayoutParams(act.dp(300), act.dp(300)))

        card = act.glassBox(vertical = true, radius = 20, pad = 12)
        card.gravity = Gravity.START
        val top = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL }
        newSwatch.contentDescription = "새 색"
        top.addView(newSwatch, LinearLayout.LayoutParams(act.dp(44), act.dp(44)))
        val old = View(act).apply {
            contentDescription = "원래 색 (누르면 되돌림)"
            background = GradientDrawable().apply { setColor(original or 0xFF000000.toInt()); cornerRadius = act.dp(12).toFloat() }
            setOnClickListener { setColor(original, true) }
        }
        top.addView(old, LinearLayout.LayoutParams(act.dp(44), act.dp(44)).apply { leftMargin = act.dp(8) })
        val txt = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(act.dp(10), 0, 0, 0) }
        hexText.textSize = 15f; hexText.setTextColor(0xFFFFFFFF.toInt())
        txt.addView(hexText)
        txt.addView(act.label("새 색 · 원래 색", 12f, 0xFFECE8FF.toInt()))
        top.addView(txt)
        card.addView(top)
        val dots = LinearLayout(act).apply { setPadding(0, act.dp(10), 0, act.dp(10)) }
        val palette = (recent + listOf(0xFF2A2A30.toInt(), 0xFFFFFFFF.toInt(), 0xFFC9D2DE.toInt(), 0xFFFFE3CF.toInt(), 0xFFF4B183.toInt(), 0xFFFF7A59.toInt(), 0xFF3B4A6B.toInt()))
            .map { it or 0xFF000000.toInt() }.distinct().take(8)
        for (c in palette) {
            dots.addView(View(act).apply {
                contentDescription = "팔레트 색"
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c); setStroke(act.dp(2), 0xFFFFFFFF.toInt()) }
                setOnClickListener { setColor(c, true) }
            }, LinearLayout.LayoutParams(act.dp(26), act.dp(26)).apply { rightMargin = act.dp(6) })
        }
        card.addView(dots)
        val btns = LinearLayout(act).apply { gravity = Gravity.END }
        btns.addView(act.toolButton("자세히") { finish(false); onMore() })
        btns.addView(act.toolButton("완료") { finish(true) }.apply { setActive(true); setTextColor(Tint.onAccent) })
        card.addView(btns)
        addView(card, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        updateViews()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        // 고리가 화면 밖으로 잘리지 않게 가운데를 안쪽으로
        val m = outerR + act.dp(8)
        cx = cx.coerceIn(m, maxOf(m, width - m)); cy = cy.coerceIn(m, maxOf(m, height - m))
        disc.layout((cx - disc.measuredWidth / 2).toInt(), (cy - disc.measuredHeight / 2).toInt(),
            (cx + disc.measuredWidth / 2).toInt(), (cy + disc.measuredHeight / 2).toInt())
        // 카드는 고리의 화면 안쪽 위에
        val cw = card.measuredWidth; val ch = card.measuredHeight
        var x = if (cx > width / 2f) cx - outerR - cw + act.dp(40) else cx + outerR - act.dp(40)
        var y = cy - outerR - ch / 2f + act.dp(40)
        x = x.coerceIn(act.dp(12).toFloat(), (width - cw - act.dp(12)).toFloat())
        y = y.coerceIn(act.dp(12).toFloat(), (height - ch - act.dp(12)).toFloat())
        card.layout(x.toInt(), y.toInt(), x.toInt() + cw, y.toInt() + ch)
        sqRect.set(cx - sq / 2, cy - sq / 2, cx + sq / 2, cy + sq / 2)
    }

    override fun onDraw(canvas: Canvas) {}

    override fun dispatchDraw(canvas: Canvas) {
        // 고리
        val w = outerR - innerR
        ringPaint.strokeWidth = w
        ringPaint.shader = SweepGradient(cx, cy, intArrayOf(
            0xFFFF0000.toInt(), 0xFFFFFF00.toInt(), 0xFF00FF00.toInt(), 0xFF00FFFF.toInt(),
            0xFF0000FF.toInt(), 0xFFFF00FF.toInt(), 0xFFFF0000.toInt()), null)
        canvas.drawCircle(cx, cy, (outerR + innerR) / 2, ringPaint)
        shadow.strokeWidth = act.dp(1).toFloat()
        canvas.drawCircle(cx, cy, outerR, shadow); canvas.drawCircle(cx, cy, innerR, shadow)
        super.dispatchDraw(canvas)
        // 사각형: 가로 = 진하기, 세로 = 밝기
        val hue = Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f))
        val rad = act.dp(24).toFloat()
        sqPaint.shader = LinearGradient(sqRect.left, 0f, sqRect.right, 0f, 0xFFFFFFFF.toInt(), hue, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(sqRect, rad, rad, sqPaint)
        sqPaint.shader = LinearGradient(0f, sqRect.top, 0f, sqRect.bottom, 0x00000000, 0xFF000000.toInt(), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(sqRect, rad, rad, sqPaint)
        // 손잡이
        val a = Math.toRadians(hsv[0].toDouble())
        val hx = cx + (outerR + innerR) / 2 * cos(a).toFloat(); val hy = cy + (outerR + innerR) / 2 * sin(a).toFloat()
        drawKnob(canvas, hx, hy, hue, act.dp(14).toFloat())
        drawKnob(canvas, sqRect.left + hsv[1] * sq, sqRect.top + (1 - hsv[2]) * sq, current, act.dp(11).toFloat())
    }

    private fun drawKnob(c: Canvas, x: Float, y: Float, fill: Int, r: Float) {
        knobFill.color = fill; c.drawCircle(x, y, r, knobFill)
        shadow.strokeWidth = act.dp(5).toFloat(); c.drawCircle(x, y, r, shadow)
        knob.strokeWidth = act.dp(3).toFloat(); c.drawCircle(x, y, r, knob)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val d = hypot(e.x - cx, e.y - cy)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode = when {
                    sqRect.contains(e.x, e.y) -> 2
                    d >= innerR - act.dp(10) && d <= outerR + act.dp(14) -> 1
                    d < act.dp(150) -> 0
                    else -> { finish(true); return true }
                }
                track(e.x, e.y)
            }
            MotionEvent.ACTION_MOVE -> track(e.x, e.y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> mode = 0
        }
        return true
    }

    private fun track(x: Float, y: Float) {
        when (mode) {
            1 -> {
                var h = Math.toDegrees(atan2((y - cy).toDouble(), (x - cx).toDouble())).toFloat()
                if (h < 0) h += 360f
                hsv[0] = h
                // 무채색에서 고리를 돌리면 바로 색이 보이게
                if (hsv[1] < 0.15f) hsv[1] = 0.8f
                if (hsv[2] < 0.2f) hsv[2] = 0.85f
            }
            2 -> {
                hsv[1] = ((x - sqRect.left) / sq).coerceIn(0f, 1f)
                hsv[2] = (1f - (y - sqRect.top) / sq).coerceIn(0f, 1f)
            }
            else -> return
        }
        current = Color.HSVToColor(hsv)
        updateViews()
        onLive(current)
        invalidate()
    }

    fun setColor(c: Int, live: Boolean) {
        current = c or 0xFF000000.toInt()
        Color.colorToHSV(current, hsv)
        updateViews(); invalidate()
        if (live) onLive(current)
    }

    private fun updateViews() {
        newSwatch.background = GradientDrawable().apply {
            setColor(this@ColorRing.current); cornerRadius = act.dp(12).toFloat(); setStroke(act.dp(2), 0xFFFFFFFF.toInt())
        }
        hexText.text = String.format("#%06X", current and 0xFFFFFF)
    }

    private var finished = false
    fun finish(keep: Boolean) {
        if (finished) return
        finished = true
        (parent as? android.view.ViewGroup)?.removeView(this)
        if (keep) onDone(current) else onLive(original)
    }
}
