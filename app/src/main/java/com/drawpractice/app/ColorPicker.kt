package com.drawpractice.app

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Toast

/** 색조 막대 + 채도/명도 사각형 */
@SuppressLint("ViewConstructor")
class HsvPickerView(context: Context) : View(context) {
    private val hsv = floatArrayOf(0f, 0f, 0f)
    var onChange: ((Int) -> Unit)? = null

    private var svBmp: Bitmap? = null
    private var svHue = -1f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val svRect = RectF()
    private val hueRect = RectF()
    private var dragging = 0

    fun setColor(c: Int) {
        Color.colorToHSV(c, hsv)
        invalidate()
    }

    fun getColor(): Int = Color.HSVToColor(hsv)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (w * 0.72f).toInt())
    }

    private fun layoutRects() {
        val gap = context.dp(12).toFloat()
        val hueW = context.dp(30).toFloat()
        svRect.set(0f, 0f, width - hueW - gap, height.toFloat())
        hueRect.set(width - hueW, 0f, width.toFloat(), height.toFloat())
    }

    private fun ensureSv() {
        val w = svRect.width().toInt().coerceAtLeast(1)
        val h = svRect.height().toInt().coerceAtLeast(1)
        val b = svBmp
        if (b != null && b.width == w && b.height == h && svHue == hsv[0]) return
        // 작은 비트맵에 그린 뒤 늘려서 표시 (빠름)
        val sw = 64; val shh = 64
        val px = IntArray(sw * shh)
        val tmp = floatArrayOf(hsv[0], 0f, 0f)
        for (y in 0 until shh) for (x in 0 until sw) {
            tmp[1] = x / (sw - 1f); tmp[2] = 1f - y / (shh - 1f)
            px[y * sw + x] = Color.HSVToColor(tmp)
        }
        val small = Bitmap.createBitmap(px, sw, shh, Bitmap.Config.ARGB_8888)
        svBmp = Bitmap.createScaledBitmap(small, w, h, true)
        svHue = hsv[0]
    }

    override fun onDraw(canvas: Canvas) {
        layoutRects()
        ensureSv()
        canvas.drawBitmap(svBmp!!, svRect.left, svRect.top, null)
        paint.shader = LinearGradient(
            0f, hueRect.top, 0f, hueRect.bottom,
            intArrayOf(Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED),
            null, Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(hueRect, context.dp(6).toFloat(), context.dp(6).toFloat(), paint)
        paint.shader = null

        val cx = svRect.left + hsv[1] * svRect.width()
        val cy = svRect.top + (1f - hsv[2]) * svRect.height()
        ring.strokeWidth = context.dp(2).toFloat()
        ring.color = Color.WHITE
        canvas.drawCircle(cx, cy, context.dp(9).toFloat(), ring)
        ring.color = Color.BLACK
        canvas.drawCircle(cx, cy, context.dp(11).toFloat(), ring)

        val hy = hueRect.top + hsv[0] / 360f * hueRect.height()
        ring.color = Color.WHITE
        canvas.drawRect(hueRect.left - 3, hy - 4, hueRect.right + 3, hy + 4, ring)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        layoutRects()
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            dragging = if (e.x >= hueRect.left - context.dp(6)) 2 else 1
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_MOVE) {
            if (dragging == 1) {
                hsv[1] = ((e.x - svRect.left) / svRect.width()).coerceIn(0f, 1f)
                hsv[2] = (1f - (e.y - svRect.top) / svRect.height()).coerceIn(0f, 1f)
            } else {
                hsv[0] = ((e.y - hueRect.top) / hueRect.height() * 360f).coerceIn(0f, 359.9f)
            }
            invalidate()
            onChange?.invoke(getColor())
        }
        return true
    }
}

object ColorDialog {

    fun show(context: Context, initial: Int, title: String = "색상", onPick: (Int) -> Unit) {
        val prefs = Prefs(context)
        val palettes = prefs.palettes()
        var paletteIndex = prefs.int("palette_index", 0).coerceIn(0, palettes.size - 1)
        var current = initial or 0xFF000000.toInt()

        val root = context.vbox(16)
        val picker = HsvPickerView(context)
        picker.setColor(current)
        root.addView(picker)

        // 현재 색 / 이전 색 / HEX
        val row = context.hbox()
        row.setPadding(0, context.dp(10), 0, context.dp(6))
        val prev = View(context).apply { background = roundBg(initial or 0xFF000000.toInt(), context.dp(6).toFloat()) }
        val now = View(context).apply { background = roundBg(current, context.dp(6).toFloat()) }
        row.addView(prev, LinearLayout.LayoutParams(context.dp(44), context.dp(32)))
        row.addView(context.label(" → "))
        row.addView(now, LinearLayout.LayoutParams(context.dp(44), context.dp(32)))
        val hex = EditText(context)
        hex.setTextColor(C_TEXT)
        hex.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        hex.setText(String.format("#%06X", current and 0xFFFFFF))
        row.addView(hex, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = context.dp(12) })
        root.addView(row)

        var updatingHex = false
        fun setCurrent(c: Int, fromHex: Boolean = false, fromPicker: Boolean = false) {
            current = c or 0xFF000000.toInt()
            now.background = roundBg(current, context.dp(6).toFloat())
            if (!fromPicker) picker.setColor(current)
            if (!fromHex) {
                updatingHex = true
                hex.setText(String.format("#%06X", current and 0xFFFFFF))
                updatingHex = false
            }
        }
        picker.onChange = { setCurrent(it, fromPicker = true) }
        prev.setOnClickListener { setCurrent(initial) }
        hex.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (updatingHex) return
                val t = s?.toString()?.trim()?.removePrefix("#") ?: return
                if (t.length == 6) {
                    val v = t.toLongOrNull(16) ?: return
                    setCurrent((0xFF000000 or v).toInt(), fromHex = true)
                }
            }
        })

        // 최근 색
        val recent = prefs.recentColors()
        if (recent.isNotEmpty()) {
            root.addView(context.label("최근 사용한 색", 12f, 0xFFAAAAAA.toInt()))
            val g = swatchGrid(context, recent, 8) { setCurrent(it) }
            root.addView(g)
        }

        // 팔레트
        val palRow = context.hbox()
        palRow.setPadding(0, context.dp(10), 0, 0)
        val spinner = Spinner(context)
        fun refreshSpinner() {
            spinner.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, palettes.map { it.name })
            spinner.setSelection(paletteIndex)
        }
        refreshSpinner()
        palRow.addView(context.label("팔레트 "))
        palRow.addView(spinner, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(palRow)

        val swatchHolder = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        root.addView(swatchHolder)

        fun refreshSwatches() {
            swatchHolder.removeAllViews()
            val pal = palettes[paletteIndex]
            val g = swatchGrid(context, pal.colors, 8, onLong = { c ->
                pal.colors.remove(c)
                prefs.savePalettes(palettes)
                Toast.makeText(context, "팔레트에서 뺐어요", Toast.LENGTH_SHORT).show()
                swatchHolder.post { refreshSwatches() }
            }) { setCurrent(it) }
            swatchHolder.addView(g)
        }
        refreshSwatches()

        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                paletteIndex = pos
                prefs.put("palette_index", pos)
                refreshSwatches()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        val btns = context.hbox()
        btns.addView(context.toolButton("+ 현재 색 추가") {
            val pal = palettes[paletteIndex]
            if (!pal.colors.contains(current)) pal.colors.add(current)
            prefs.savePalettes(palettes)
            refreshSwatches()
        })
        btns.addView(context.toolButton("새 팔레트") {
            askText(context, "새 팔레트 이름", "팔레트 ${palettes.size + 1}") { name ->
                palettes.add(Prefs.Palette(name, mutableListOf()))
                paletteIndex = palettes.size - 1
                prefs.savePalettes(palettes)
                prefs.put("palette_index", paletteIndex)
                refreshSpinner(); refreshSwatches()
            }
        })
        btns.addView(context.toolButton("이름") {
            askText(context, "팔레트 이름 바꾸기", palettes[paletteIndex].name) { name ->
                palettes[paletteIndex].name = name
                prefs.savePalettes(palettes)
                refreshSpinner()
            }
        })
        btns.addView(context.toolButton("삭제") {
            if (palettes.size <= 1) {
                Toast.makeText(context, "팔레트는 하나 이상 있어야 해요", Toast.LENGTH_SHORT).show()
            } else {
                palettes.removeAt(paletteIndex)
                paletteIndex = 0
                prefs.savePalettes(palettes)
                prefs.put("palette_index", 0)
                refreshSpinner(); refreshSwatches()
            }
        })
        root.addView(btns)
        root.addView(context.label("색을 길게 누르면 팔레트에서 빠져요", 11f, 0xFF999999.toInt()))

        val scroll = ScrollView(context)
        scroll.addView(root)
        AlertDialog.Builder(context)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton("확인") { _, _ ->
                prefs.addRecent(current)
                onPick(current)
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun swatchGrid(
        context: Context, colors: List<Int>, columns: Int,
        onLong: ((Int) -> Unit)? = null, onClick: (Int) -> Unit,
    ): GridLayout {
        val g = GridLayout(context)
        g.columnCount = columns
        val size = context.dp(30)
        for (c in colors.toList()) {
            val v = View(context)
            v.background = roundBg(c, context.dp(5).toFloat(), context.dp(1), 0x55FFFFFF)
            v.setOnClickListener { onClick(c) }
            if (onLong != null) v.setOnLongClickListener { onLong(c); true }
            val lp = GridLayout.LayoutParams()
            lp.width = size; lp.height = size
            lp.setMargins(context.dp(3), context.dp(3), context.dp(3), context.dp(3))
            g.addView(v, lp)
        }
        return g
    }

    fun askText(context: Context, title: String, initial: String, onOk: (String) -> Unit) {
        val et = EditText(context)
        et.setText(initial)
        et.setSelection(initial.length)
        val box = context.vbox(20)
        box.addView(et)
        AlertDialog.Builder(context)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("확인") { _, _ ->
                val t = et.text.toString().trim()
                if (t.isNotEmpty()) onOk(t)
            }
            .setNegativeButton("취소", null)
            .show()
    }
}
