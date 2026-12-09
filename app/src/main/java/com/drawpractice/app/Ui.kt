package com.drawpractice.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/** 앱 이름. 내보낸 그림이 저장되는 사진 폴더 이름으로도 쓴다 */
const val APP_NAME = "선긋기"

const val C_BAR = 0xEE202024.toInt()
const val C_BTN = 0xFF33343A.toInt()
const val C_ACTIVE = 0xFF2F6FDE.toInt()
const val C_TEXT = 0xFFEDEDED.toInt()

fun Context.dp(v: Float): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dp(v: Int): Int = dp(v.toFloat())

fun roundBg(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
        if (stroke > 0) setStroke(stroke, strokeColor)
    }

/** 툴바용 작은 버튼 */
fun Context.toolButton(text: String, onClick: (View) -> Unit): Button {
    val b = Button(this)
    b.text = text
    b.isAllCaps = false
    b.textSize = 13f
    b.setTextColor(C_TEXT)
    b.minWidth = 0; b.minimumWidth = 0
    b.minHeight = 0; b.minimumHeight = 0
    b.setPadding(dp(10), dp(6), dp(10), dp(6))
    b.background = roundBg(C_BTN, dp(8).toFloat())
    b.stateListAnimator = null
    b.setOnClickListener { onClick(it) }
    val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40))
    lp.setMargins(dp(3), dp(3), dp(3), dp(3))
    b.layoutParams = lp
    return b
}

fun Button.setActive(active: Boolean) {
    background = roundBg(if (active) C_ACTIVE else C_BTN, context.dp(8).toFloat())
}

fun Context.label(text: String, size: Float = 14f, color: Int = C_TEXT): TextView =
    TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color)
    }

/** 설정 창용: 제목 + 값 표시 + 슬라이더 */
fun Context.seekRow(
    parent: LinearLayout, title: String, max: Int, value: Int,
    format: (Int) -> String, onChange: (Int) -> Unit,
): SeekBar {
    val head = label("$title: ${format(value)}")
    head.setPadding(0, dp(10), 0, 0)
    parent.addView(head)
    val sb = SeekBar(this)
    sb.max = max
    sb.progress = value
    sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
            head.text = "$title: ${format(p)}"
            onChange(p)
        }
        override fun onStartTrackingTouch(s: SeekBar?) {}
        override fun onStopTrackingTouch(s: SeekBar?) {}
    })
    parent.addView(sb)
    return sb
}

fun Context.checkRow(parent: LinearLayout, title: String, value: Boolean, onChange: (Boolean) -> Unit): CheckBox {
    val cb = CheckBox(this)
    cb.text = title
    cb.setTextColor(C_TEXT)
    cb.isChecked = value
    cb.setOnCheckedChangeListener { _, b -> onChange(b) }
    parent.addView(cb)
    return cb
}

fun Context.vbox(padding: Int = 20): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(padding), dp(padding / 2), dp(padding), dp(padding / 2))
}

fun Context.hbox(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
}

/** 이비스페인트처럼 왼쪽에 세워 두는 세로 슬라이더 (0..1) */
@SuppressLint("ViewConstructor")
class VerticalSlider(context: Context, val title: String) : View(context) {
    var value = 0.5f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var text: String = ""
        set(v) { field = v; invalidate() }
    var onChange: ((Float) -> Unit)? = null

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2A2B30.toInt() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5B8DEF.toInt() }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C_TEXT; textAlign = Paint.Align.CENTER
        textSize = context.dp(11).toFloat()
    }
    private val r = RectF()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val top = context.dp(18).toFloat()
        val bottom = h - context.dp(18)
        val rad = context.dp(8).toFloat()
        r.set(w * 0.2f, top, w * 0.8f, bottom)
        canvas.drawRoundRect(r, rad, rad, track)
        val y = bottom - (bottom - top) * value
        r.set(w * 0.2f, y, w * 0.8f, bottom)
        canvas.drawRoundRect(r, rad, rad, fill)
        canvas.drawText(text, w / 2, top - context.dp(5), txt)
        canvas.drawText(title, w / 2, h - context.dp(4), txt)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val top = context.dp(18).toFloat()
                val bottom = height - context.dp(18).toFloat()
                value = (bottom - e.y) / (bottom - top)
                onChange?.invoke(value)
            }
        }
        return true
    }
}

/** 앱 설정 저장 */
class Prefs(context: Context) {
    val sp: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun float(key: String, def: Float) = sp.getFloat(key, def)
    fun int(key: String, def: Int) = sp.getInt(key, def)
    fun bool(key: String, def: Boolean) = sp.getBoolean(key, def)
    fun str(key: String, def: String) = sp.getString(key, def) ?: def
    fun put(key: String, v: Any) {
        val e = sp.edit()
        when (v) {
            is Float -> e.putFloat(key, v)
            is Int -> e.putInt(key, v)
            is Boolean -> e.putBoolean(key, v)
            is String -> e.putString(key, v)
        }
        e.apply()
    }

    // ---------- 팔레트 (여러 개) ----------
    class Palette(var name: String, val colors: MutableList<Int>)

    fun palettes(): MutableList<Palette> {
        val raw = sp.getString("palettes", null)
        if (raw == null) return mutableListOf(defaultPalette())
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<Palette>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val cs = o.getJSONArray("colors")
                val list = MutableList(cs.length()) { cs.getInt(it) }
                out.add(Palette(o.getString("name"), list))
            }
            if (out.isEmpty()) mutableListOf(defaultPalette()) else out
        } catch (e: Exception) {
            mutableListOf(defaultPalette())
        }
    }

    fun savePalettes(list: List<Palette>) {
        val arr = JSONArray()
        for (p in list) {
            val o = JSONObject()
            o.put("name", p.name)
            o.put("colors", JSONArray(p.colors))
            arr.put(o)
        }
        sp.edit().putString("palettes", arr.toString()).apply()
    }

    fun recentColors(): MutableList<Int> {
        val raw = sp.getString("recent", "") ?: ""
        return raw.split(",").filter { it.isNotBlank() }.mapNotNull { it.toIntOrNull() }.toMutableList()
    }

    fun addRecent(c: Int) {
        val list = recentColors()
        list.remove(c)
        list.add(0, c)
        while (list.size > 12) list.removeAt(list.size - 1)
        sp.edit().putString("recent", list.joinToString(",")).apply()
    }

    private fun defaultPalette() = Palette(
        "기본",
        mutableListOf(
            Color.BLACK, 0xFF444444.toInt(), 0xFF888888.toInt(), 0xFFCCCCCC.toInt(), Color.WHITE,
            0xFFE53935.toInt(), 0xFFFB8C00.toInt(), 0xFFFDD835.toInt(), 0xFF43A047.toInt(),
            0xFF1E88E5.toInt(), 0xFF3949AB.toInt(), 0xFF8E24AA.toInt(), 0xFFD81B60.toInt(),
            // 피부·머리색
            0xFFFFE0CC.toInt(), 0xFFF6C6A8.toInt(), 0xFFE0A07E.toInt(), 0xFFB5764F.toInt(),
            0xFF6B3E26.toInt(), 0xFF3B2A20.toInt(), 0xFFF3D27A.toInt(),
        ),
    )
}
