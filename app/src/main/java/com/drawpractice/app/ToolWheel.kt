package com.drawpractice.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 엄지 바퀴 (디자인 F): 도구 8칸이 둥글게, 가운데에 지금 색·브러시·되돌리기, 바깥 호에 최근 색.
 * - 바퀴 판을 끌면 왼쪽 아래 ↔ 오른쪽 아래로 옮겨지고, 아래 가운데에 놓으면 막대로 바뀜
 * - 칸을 길게 누르면 그 칸의 도구를 바꿀 수 있음
 */
@SuppressLint("ViewConstructor")
class ToolWheel(ctx: Context) : FrameLayout(ctx) {

    enum class Corner { BOTTOM_RIGHT, BOTTOM_LEFT }

    class Slot(val id: String, val icon: Int, val label: String)

    /** 바퀴 전체 크기 (바깥 최근 색 호까지) */
    val sizePx = ctx.dp(380)
    private val c = sizePx / 2f
    private val ringR = ctx.dp(150).toFloat()
    private val slotR = ctx.dp(98).toFloat()
    private val dotR = ctx.dp(172).toFloat()

    var corner = Corner.BOTTOM_RIGHT
        set(v) { field = v; requestLayout() }

    var onSlot: (Slot, View) -> Unit = { _, _ -> }
    var onSlotLong: (Int, View) -> Unit = { _, _ -> }
    var onColor: (View) -> Unit = {}
    var onColorLong: (View) -> Unit = {}
    var onRecent: (Int) -> Unit = {}
    /** 끌어서 놓았을 때: 새 귀퉁이, 또는 null = 막대로 바꾸기 */
    var onMoved: (Corner?) -> Unit = {}

    private val ring = Ring(ctx)
    private val hub = Hub(ctx)
    private val slotButtons = ArrayList<ImageButton>()
    private var slots: List<Slot> = emptyList()
    private val dots = ArrayList<View>()
    private var recent: List<Int> = emptyList()
    private val colorBtn = View(ctx)
    private val label = TextView(ctx)
    val undoBtn: ImageButton = ctx.iconButton(R.drawable.ic_undo, "되돌리기", 30) {}
    val redoBtn: ImageButton = ctx.iconButton(R.drawable.ic_redo, "다시 하기", 30) {}

    init {
        clipChildren = false
        clipToPadding = false
        addView(ring, LayoutParams((ringR * 2).toInt(), (ringR * 2).toInt()))
        addView(hub, LayoutParams(ctx.dp(104), ctx.dp(104)))
        colorBtn.contentDescription = "색"
        colorBtn.tooltipText = "색 고르기 (길게 누르면 자세한 색 창)"
        colorBtn.setOnClickListener { onColor(it) }
        colorBtn.setOnLongClickListener { onColorLong(it); true }
        hub.addView(colorBtn, LayoutParams(ctx.dp(30), ctx.dp(30), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = ctx.dp(14) })
        label.textSize = 12f
        label.setTextColor(0xFFFFFFFF.toInt())
        label.gravity = Gravity.CENTER
        label.setSingleLine()
        hub.addView(label, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dp(18), Gravity.CENTER).apply { topMargin = ctx.dp(4) })
        val row = android.widget.LinearLayout(ctx).apply { gravity = Gravity.CENTER }
        for (b in listOf(undoBtn, redoBtn)) {
            b.layoutParams = android.widget.LinearLayout.LayoutParams(ctx.dp(34), ctx.dp(30))
            row.addView(b)
        }
        hub.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dp(30), Gravity.BOTTOM).apply { bottomMargin = ctx.dp(8) })
        setColor(0xFF000000.toInt())
    }

    fun setSlots(list: List<Slot>) {
        slots = list
        for (b in slotButtons) removeView(b)
        slotButtons.clear()
        list.forEachIndexed { i, s ->
            val b = context.iconButton(s.icon, s.label, 52) { v -> onSlot(s, v) }
            b.setOnLongClickListener { v -> onSlotLong(i, v); true }
            b.layoutParams = LayoutParams(context.dp(52), context.dp(52))
            b.outlineProvider = null
            b.elevation = context.dp(16).toFloat()
            slotButtons.add(b)
            addView(b)
        }
        requestLayout()
    }

    fun slotView(id: String): View? = slots.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { slotButtons[it] }

    /** 선택된 칸 표시 (지금 색으로 빛남) */
    fun setActive(ids: Set<String>) {
        slots.forEachIndexed { i, s ->
            val b = slotButtons[i]
            val on = s.id in ids
            if (on) {
                b.background = ripple(GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(Tint.accent); setStroke(context.dp(2), 0xD9FFFFFF.toInt())
                }, null)
                b.drawable?.setTint(Tint.onAccent)
                b.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                b.elevation = context.dp(22).toFloat()
                b.outlineSpotShadowColor = Tint.accent
                b.outlineAmbientShadowColor = Tint.accent
            } else {
                b.background = ripple(null, ovalBg(0xFFFFFFFF.toInt()))
                b.drawable?.setTint(C_TEXT)
                // 바퀴 판(높이 12dp)보다 위에 있어야 보이고 눌림. 그림자는 없이
                b.outlineProvider = null
                b.elevation = context.dp(16).toFloat()
            }
        }
    }

    fun setColor(color: Int) {
        colorBtn.background = ripple(GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(color or 0xFF000000.toInt()); setStroke(context.dp(2), 0xFFFFFFFF.toInt())
        }, ovalBg(0xFFFFFFFF.toInt()))
        colorBtn.elevation = context.dp(6).toFloat()
        colorBtn.outlineSpotShadowColor = Tint.accent
        colorBtn.outlineAmbientShadowColor = Tint.accent
        hub.invalidate(); ring.invalidate()
    }

    fun setLabel(text: String) { label.text = text }

    fun setRecent(colors: List<Int>) {
        recent = colors.take(6)
        for (d in dots) removeView(d)
        dots.clear()
        recent.forEachIndexed { i, col ->
            val d = View(context)
            d.contentDescription = "최근 색 ${i + 1}"
            d.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(col or 0xFF000000.toInt()); setStroke(context.dp(2), 0xFFFFFFFF.toInt())
            }
            d.elevation = context.dp(16).toFloat()
            d.setOnClickListener { onRecent(i) }
            d.layoutParams = LayoutParams(context.dp(26), context.dp(26))
            dots.add(d); addView(d)
        }
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(MeasureSpec.makeMeasureSpec(sizePx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(sizePx, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        fun place(v: View, x: Float, y: Float) {
            val w = v.measuredWidth; val h = v.measuredHeight
            v.layout((x - w / 2f).toInt(), (y - h / 2f).toInt(), (x - w / 2f).toInt() + w, (y - h / 2f).toInt() + h)
        }
        place(ring, c, c)
        place(hub, c, c)
        slotButtons.forEachIndexed { k, v ->
            val a = Math.toRadians(-90.0 + k * 360.0 / maxOf(1, slotButtons.size))
            place(v, c + slotR * cos(a).toFloat(), c + slotR * sin(a).toFloat())
        }
        // 최근 색 호: 화면 안쪽(위·가운데 쪽)으로
        val start = if (corner == Corner.BOTTOM_RIGHT) 180.0 else 0.0
        val step = if (corner == Corner.BOTTOM_RIGHT) 16.5 else -16.5
        dots.forEachIndexed { k, v ->
            val a = Math.toRadians(start + k * step)
            place(v, c + dotR * cos(a).toFloat(), c + dotR * sin(a).toFloat())
        }
    }

    /** 원 밖(투명한 귀퉁이)을 누르면 그림으로 넘김 */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            val d = hypot(e.x - c, e.y - c)
            if (d > ringR + context.dp(4)) {
                // 최근 색 점 위가 아니면 받지 않음
                val onDot = dots.any { e.x >= it.left && e.x <= it.right && e.y >= it.top && e.y <= it.bottom }
                if (!onDot) return false
            }
        }
        return super.dispatchTouchEvent(e)
    }

    // ---------- 바퀴 판 (유리 + 칸 나눔 선, 끌어서 옮기기) ----------
    private inner class Ring(ctx: Context) : View(ctx) {
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x24FFFFFF; strokeWidth = ctx.dp(1).toFloat() }
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var downX = 0f; private var downY = 0f; private var dragging = false

        init {
            background = GlassDrawable(ringR)
            elevation = ctx.dp(12).toFloat()
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            contentDescription = "도구 바퀴 (끌어서 옮기기)"
        }

        override fun onDraw(canvas: Canvas) {
            val r = width / 2f
            val n = maxOf(1, slotButtons.size)
            for (k in 0 until n) {
                val a = Math.toRadians(-90.0 + (k + 0.5) * 360.0 / n)
                val ca = cos(a).toFloat(); val sa = sin(a).toFloat()
                canvas.drawLine(r + ca * context.dp(56), r + sa * context.dp(56), r + ca * (r - context.dp(6)), r + sa * (r - context.dp(6)), line)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val wheel = this@ToolWheel
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; dragging = false; return true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && hypot(dx, dy) > slop * 2) dragging = true
                    if (dragging) { wheel.translationX = dx; wheel.translationY = dy }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        val p = wheel.parent as? View
                        val cx = wheel.left + wheel.translationX + wheel.width / 2f
                        val cy = wheel.top + wheel.translationY + wheel.height / 2f
                        wheel.translationX = 0f; wheel.translationY = 0f
                        if (p != null) {
                            val toBar = cy > p.height - context.dp(150) && cx > p.width * 0.3f && cx < p.width * 0.7f
                            onMoved(if (toBar) null else if (cx < p.width / 2f) Corner.BOTTOM_LEFT else Corner.BOTTOM_RIGHT)
                        }
                    }
                    dragging = false
                }
            }
            return true
        }
    }

    // ---------- 가운데 (지금 색으로 물든 둥근 판) ----------
    private inner class Hub(ctx: Context) : FrameLayout(ctx) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dp(1).toFloat() }
        init { setWillNotDraw(false); elevation = ctx.dp(14).toFloat(); Tint.register(this) }
        override fun onDraw(canvas: Canvas) {
            val r = width / 2f
            // 어두운 바탕 위에 색 빛
            fill.shader = null; fill.color = 0xEB0E0C16.toInt()
            canvas.drawCircle(r, r, r, fill)
            fill.shader = RadialGradient(r, r * 0.7f, r, Tint.withAlpha(0.55f), Tint.withAlpha(0f), Shader.TileMode.CLAMP)
            canvas.drawCircle(r, r, r, fill)
            edge.color = Tint.withAlpha(0.8f)
            canvas.drawCircle(r, r, r - edge.strokeWidth, edge)
        }
    }
}
