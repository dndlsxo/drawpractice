package com.drawpractice.app

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/** 앱 이름. 내보낸 그림이 저장되는 사진 폴더 이름으로도 쓴다 */
const val APP_NAME = "끄적"

// ---------- 디자인 C1: 어두운 바탕 + 유리 도크 + 파란 강조색 ----------
const val C_BG = 0xFF121215.toInt()          // 화면 바탕 (책상)
const val C_GLASS = 0xF22C2C30.toInt()       // 유리 패널 (흐림 대신 살짝 비치는 판)
const val C_GLASS_SOLID = 0xFF2C2C30.toInt() // 큰 패널 (레이어 창 등)
const val C_GLASS_POP = 0xFA2C2C30.toInt()   // 팝업 메뉴는 거의 불투명 (뒤 그림이 글자를 가리지 않게)
const val C_GLASS_EDGE = 0x29FFFFFF          // 유리 테두리
const val C_FILL = 0x3D767680                // 보조 버튼·칸 바탕
const val C_ROW = 0x14FFFFFF                 // 목록 줄 바탕
const val C_DIVIDER = 0x2EFFFFFF
/** 강조(선택됨): 지금 색에 맞춰 바뀜 */
val C_ACTIVE: Int get() = Tint.accent
const val C_DANGER = 0xFFFF453A.toInt()
const val C_TEXT = 0xFFF2F2F7.toInt()
const val C_TEXT2 = 0xFFAEAEB2.toInt()
const val C_DISABLED = 0xFF8E8E93.toInt()
const val C_FOLDER = 0xFFFFD60A.toInt()
// 예전 이름 (다른 화면 코드 호환)
const val C_BAR = C_GLASS
const val C_BTN = 0xFF3A3A3E.toInt()

fun Context.dp(v: Float): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dp(v: Int): Int = dp(v.toFloat())

fun roundBg(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
        if (stroke > 0) setStroke(stroke, strokeColor)
    }

fun ovalBg(color: Int): GradientDrawable = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }

/** 누르면 물결이 퍼지는 바탕 */
fun ripple(content: Drawable?, mask: Drawable?): RippleDrawable =
    RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, mask)

/**
 * 지금 색으로 물드는 유리 (디자인 F: D3 색 유리 + E1 엄지 바퀴)
 * - base: 유리에 비칠 색 (현재 색을 밝기·채도만 다듬은 것. 무채색이면 은은한 라벤더 회색)
 * - accent: 선택 표시·슬라이더 채움 색
 */
object Tint {
    var base = 0xFF7C5CFF.toInt(); private set
    val accent get() = base
    /** 강조색 위에 올릴 글자·아이콘 색 */
    var onAccent = 0xFFFFFFFF.toInt(); private set
    private var source = 0
    private val views = ArrayList<java.lang.ref.WeakReference<View>>()
    private val listeners = ArrayList<() -> Unit>()

    fun set(color: Int) {
        if (color == source && views.isNotEmpty()) return
        source = color
        val hsl = FloatArray(3)
        rgbToHsl(color, hsl)
        val nb = if (hsl[1] < 0.14f) 0xFF8D86B5.toInt()
            else hslToRgb(hsl[0], hsl[1].coerceIn(0.5f, 0.95f), hsl[2].coerceIn(0.5f, 0.64f))
        if (nb == base && views.isNotEmpty()) return
        base = nb
        onAccent = if (luminance(nb) > 0.5f) 0xFF15131C.toInt() else 0xFFFFFFFF.toInt()
        invalidateAll()
        for (l in listeners.toList()) l()
    }

    fun onChange(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    fun register(v: View) {
        val it = views.iterator()
        while (it.hasNext()) { val w = it.next().get(); if (w == null) it.remove() else if (w === v) return }
        views.add(java.lang.ref.WeakReference(v))
    }

    fun invalidateAll() {
        val it = views.iterator()
        while (it.hasNext()) { val w = it.next().get(); if (w == null) it.remove() else w.invalidate() }
    }

    fun withAlpha(a: Float): Int = ((a.coerceIn(0f, 1f) * 255).toInt() shl 24) or (base and 0xFFFFFF)

    fun luminance(c: Int): Float {
        fun ch(v: Int): Float { val x = v / 255f; return if (x <= 0.03928f) x / 12.92f else Math.pow(((x + 0.055) / 1.055), 2.4).toFloat() }
        return 0.2126f * ch(Color.red(c)) + 0.7152f * ch(Color.green(c)) + 0.0722f * ch(Color.blue(c))
    }

    fun rgbToHsl(c: Int, out: FloatArray) {
        val r = Color.red(c) / 255f; val g = Color.green(c) / 255f; val b = Color.blue(c) / 255f
        val mx = maxOf(r, g, b); val mn = minOf(r, g, b); val l = (mx + mn) / 2f
        var h = 0f; var s = 0f
        if (mx != mn) {
            val d = mx - mn
            s = if (l > 0.5f) d / (2f - mx - mn) else d / (mx + mn)
            h = when (mx) { r -> (g - b) / d + (if (g < b) 6f else 0f); g -> (b - r) / d + 2f; else -> (r - g) / d + 4f } * 60f
        }
        out[0] = h; out[1] = s; out[2] = l
    }

    fun hslToRgb(h: Float, s: Float, l: Float): Int {
        val c = (1f - Math.abs(2f * l - 1f)) * s
        val x = c * (1f - Math.abs((h / 60f) % 2f - 1f))
        val m = l - c / 2f
        val (r, g, b) = when ((h / 60f).toInt().coerceIn(0, 5)) {
            0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x)
            3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x)
        }
        return Color.rgb(((r + m) * 255).toInt().coerceIn(0, 255), ((g + m) * 255).toInt().coerceIn(0, 255), ((b + m) * 255).toInt().coerceIn(0, 255))
    }
}

/**
 * 유리 뒤에 비칠 그림: 그림 화면을 작게(1/8) 찍어 흐리게 한 것.
 * 유리 판은 자기 화면 위치에 해당하는 부분을 늘려 그려서, 뒤 그림이 흐리게 비쳐 보임
 */
object Backdrop {
    const val SCALE = 8
    var bitmap: android.graphics.Bitmap? = null; private set
    /** 찍은 그림의 화면상 왼쪽 위 */
    var screenX = 0; private set
    var screenY = 0; private set
    var enabled = true

    fun publish(b: android.graphics.Bitmap, sx: Int, sy: Int) {
        bitmap = b; screenX = sx; screenY = sy
        Tint.invalidateAll()
    }

    /** 그림 화면이 사라질 때: 갤러리 등 다른 화면의 유리에 옛 그림이 비치지 않게 */
    fun clear() { bitmap = null; Tint.invalidateAll() }

    /** 작은 그림을 가로·세로 상자 흐림 (반지름 r, 두 번) */
    fun blur(b: android.graphics.Bitmap, r: Int) {
        val w = b.width; val h = b.height
        val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        repeat(2) {
            boxPass(px, tmp, w, h, r, true)
            boxPass(tmp, px, w, h, r, false)
        }
        b.setPixels(px, 0, w, 0, 0, w, h)
    }

    private fun boxPass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horiz: Boolean) {
        val len = if (horiz) w else h; val lines = if (horiz) h else w
        val div = 2 * r + 1
        for (line in 0 until lines) {
            var sa = 0; var sr = 0; var sg = 0; var sb = 0
            fun at(i: Int): Int { val k = i.coerceIn(0, len - 1); return if (horiz) src[line * w + k] else src[k * w + line] }
            for (i in -r..r) { val c = at(i); sa += c ushr 24; sr += (c shr 16) and 0xFF; sg += (c shr 8) and 0xFF; sb += c and 0xFF }
            for (i in 0 until len) {
                val o = if (horiz) line * w + i else i * w + line
                dst[o] = ((sa / div) shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val a = at(i + r + 1); val d = at(i - r)
                sa += (a ushr 24) - (d ushr 24); sr += ((a shr 16) and 0xFF) - ((d shr 16) and 0xFF)
                sg += ((a shr 8) and 0xFF) - ((d shr 8) and 0xFF); sb += (a and 0xFF) - (d and 0xFF)
            }
        }
    }
}

/** 유리 패널: 뒤 그림을 흐리게 비추고 + 지금 색으로 물들인 판 + 위쪽 빛 반사선 + 색 테두리 */
class GlassDrawable(private val radius: Float, private val fillColor: Int = C_GLASS) : Drawable() {
    private val base = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f }
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val clip = android.graphics.Path()
    private val loc = IntArray(2)
    private val src = Rect()
    private var alphaMul = 255
    private var lastTint = 0
    /** 판의 어둡기: 보통 유리 / 큰 창 / 팝업 메뉴 */
    private val baseAlpha = when (fillColor) { C_GLASS_SOLID -> 0.74f; C_GLASS_POP -> 0.80f; else -> 0.64f }

    private fun shaders() {
        val b = bounds
        lastTint = Tint.base
        tint.shader = LinearGradient(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(),
            Tint.withAlpha(0.36f), Tint.withAlpha(0.12f), Shader.TileMode.CLAMP)
        shine.shader = LinearGradient(0f, b.top.toFloat(), 0f, b.top + minOf(b.height().toFloat(), 60f),
            intArrayOf(0x70FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        edge.color = Tint.withAlpha(0.6f)
    }

    override fun onBoundsChange(b: Rect) { super.onBoundsChange(b); shaders() }

    override fun draw(canvas: Canvas) {
        if (lastTint != Tint.base) shaders()
        r.set(bounds); val rad = minOf(radius, r.height() / 2, r.width() / 2)
        val host = callback as? View
        host?.let { Tint.register(it) }
        clip.reset(); clip.addRoundRect(r, rad, rad, android.graphics.Path.Direction.CW)
        val bd = Backdrop.bitmap
        var blurred = false
        canvas.save()
        canvas.clipPath(clip)
        if (bd != null && !bd.isRecycled && Backdrop.enabled && host != null && host.isAttachedToWindow) {
            host.getLocationOnScreen(loc)
            val s = Backdrop.SCALE.toFloat()
            val l = (loc[0] + bounds.left - Backdrop.screenX) / s
            val t = (loc[1] + bounds.top - Backdrop.screenY) / s
            src.set(l.toInt(), t.toInt(), (l + bounds.width() / s).toInt() + 1, (t + bounds.height() / s).toInt() + 1)
            if (src.right > 0 && src.bottom > 0 && src.left < bd.width && src.top < bd.height) {
                bmpPaint.alpha = alphaMul
                canvas.drawBitmap(bd, src, bounds, bmpPaint)
                blurred = true
            }
        }
        base.color = Color.argb(((if (blurred) baseAlpha else minOf(0.94f, baseAlpha + 0.22f)) * alphaMul).toInt(), 16, 14, 24)
        canvas.drawRect(r, base)
        tint.alpha = alphaMul
        canvas.drawRect(r, tint)
        canvas.restore()
        r.inset(0.75f, 0.75f)
        edge.alpha = (0.6f * alphaMul).toInt()
        canvas.drawRoundRect(r, rad, rad, edge)
        canvas.drawRoundRect(r, rad, rad, shine)
    }
    override fun getOutline(outline: Outline) {
        outline.setRoundRect(bounds, minOf(radius, bounds.height() / 2f, bounds.width() / 2f))
        outline.alpha = 0.6f
    }
    override fun setAlpha(alpha: Int) { alphaMul = alpha; invalidateSelf() }
    override fun setColorFilter(cf: ColorFilter?) { base.colorFilter = cf }
    @Deprecated("Drawable API")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** 유리 알약/카드 컨테이너 */
fun Context.glassBox(vertical: Boolean = false, radius: Int = 30, pad: Int = 4): LinearLayout =
    LinearLayout(this).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        background = GlassDrawable(dp(radius).toFloat())
        elevation = dp(10).toFloat()
        outlineProvider = ViewOutlineProvider.BACKGROUND
        setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
        isClickable = true
    }

/** 유리 패널 바탕을 기존 뷰에 입힘 */
fun View.glass(radius: Int = 26, opaque: Boolean = true) {
    background = GlassDrawable(context.dp(radius).toFloat(), if (opaque) C_GLASS_SOLID else C_GLASS)
    elevation = context.dp(12).toFloat()
    outlineProvider = ViewOutlineProvider.BACKGROUND
}

fun Context.iconDrawable(res: Int, tint: Int = C_TEXT): Drawable =
    getDrawable(res)!!.mutate().apply { setTint(tint) }

/** 동그란 아이콘 버튼 (설명은 길게 누르면 보이고, 화면 읽기에도 쓰임) */
fun Context.iconButton(res: Int, desc: String, size: Int = 44, onClick: (View) -> Unit): ImageButton =
    ImageButton(this).apply {
        setImageDrawable(iconDrawable(res))
        contentDescription = desc
        tooltipText = desc
        scaleType = ImageView.ScaleType.CENTER
        background = ripple(null, ovalBg(0xFFFFFFFF.toInt()))
        setPadding(0, 0, 0, 0)
        setOnClickListener { onClick(it) }
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

/** 아이콘 버튼 선택 표시: 파란 원 */
fun ImageButton.setActive(active: Boolean) {
    background = if (active) ripple(ovalBg(C_ACTIVE), null) else ripple(null, ovalBg(0xFFFFFFFF.toInt()))
    drawable?.setTint(if (active) Tint.onAccent else C_TEXT)
}

fun ImageButton.setEnabledLook(enabled: Boolean) {
    drawable?.setTint(if (enabled) C_TEXT else C_DISABLED)
}

fun Context.vDivider(h: Int = 24): View = View(this).apply {
    setBackgroundColor(C_DIVIDER)
    layoutParams = LinearLayout.LayoutParams(dp(1), dp(h)).apply { setMargins(dp(4), 0, dp(4), 0) }
}

/** 글자 버튼: 회색 알약 (선택되면 파랑) */
fun Context.toolButton(text: String, onClick: (View) -> Unit): Button {
    val b = Button(this)
    b.text = text
    b.isAllCaps = false
    b.textSize = 14f
    b.setTextColor(C_TEXT)
    b.minWidth = 0; b.minimumWidth = 0
    b.minHeight = 0; b.minimumHeight = 0
    b.setPadding(dp(14), dp(6), dp(14), dp(6))
    b.background = ripple(roundBg(C_FILL, dp(20).toFloat()), null)
    b.stateListAnimator = null
    b.setOnClickListener { onClick(it) }
    val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40))
    lp.setMargins(dp(3), dp(3), dp(3), dp(3))
    b.layoutParams = lp
    return b
}

fun Button.setActive(active: Boolean) {
    background = ripple(roundBg(if (active) C_ACTIVE else C_FILL, context.dp(20).toFloat()), null)
    setTextColor(if (active) Tint.onAccent else C_TEXT)
}

/** 어두운 책상 + 지금 색으로 번지는 빛 (갤러리 바탕) */
class DeskDrawable : Drawable() {
    private val glow = Paint()
    private var key = 0
    override fun draw(canvas: Canvas) {
        canvas.drawColor(C_BG)
        val b = bounds
        if (b.width() == 0) return
        val k = Tint.base xor (b.width() shl 8) xor b.height()
        if (k != key) {
            key = k
            glow.shader = android.graphics.RadialGradient(b.width() * 0.7f, b.height() * 0.18f, maxOf(b.width(), b.height()) * 0.7f,
                Tint.withAlpha(0.22f), 0, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(b, glow)
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("Drawable API")
    override fun getOpacity() = PixelFormat.OPAQUE
}

/** 눈에 띄는 주 버튼 (파란 알약) */
fun Context.primaryButton(text: String, iconRes: Int = 0, onClick: (View) -> Unit): Button =
    toolButton(text, onClick).apply {
        setActive(true)
        textSize = 16f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        if (iconRes != 0) {
            setCompoundDrawablesRelativeWithIntrinsicBounds(iconDrawable(iconRes, Tint.onAccent), null, null, null)
            compoundDrawablePadding = dp(6)
        }
        setPadding(dp(16), 0, dp(20), 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52))
        elevation = dp(6).toFloat()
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
    // 값이 정수 그대로 표시되는 줄은 제목을 눌러 숫자로 직접 입력
    if (format(value) == value.toString() && format(max) == max.toString()) {
        head.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, iconDrawable(R.drawable.ic_edit, C_TEXT2).apply { setBounds(0, 0, dp(16), dp(16)) }, null)
        head.compoundDrawablePadding = dp(6)
        head.contentDescription = "$title 직접 입력"
        head.setOnClickListener {
            NumberInput.show(this, title, "", sb.progress.toFloat(), 0f, max.toFloat(), 0, emptyList()) { v -> sb.progress = v.toInt() }
        }
    }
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

/** 손글씨 글꼴 (앱 이름 '끄적' 두 글자만 들어 있음) */
fun Context.logoTypeface(): Typeface =
    try { Typeface.createFromAsset(assets, "fonts/logo.ttf") } catch (e: Exception) { Typeface.DEFAULT }

/**
 * 숫자 직접 입력 창: 입력칸 + −/+ + 자주 쓰는 값 + 내 즐겨찾기(저장 키가 있을 때)
 * decimals = 소수 자릿수, onLive = 입력하는 동안 미리보기
 */
object NumberInput {
    fun show(
        ctx: Context, title: String, unit: String, value: Float, min: Float, max: Float, decimals: Int,
        presets: List<Float>, favKey: String? = null, onLive: ((Float) -> Unit)? = null, onSet: (Float) -> Unit,
    ) {
        fun fmt(v: Float) = if (decimals <= 0) v.toInt().toString() else {
            val s = String.format(java.util.Locale.US, "%.${decimals}f", v)
            s.trimEnd('0').trimEnd('.')
        }
        val box = ctx.vbox(20)
        val row = ctx.hbox()
        val input = EditText(ctx).apply {
            setText(fmt(value)); selectAll()
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or (if (decimals > 0) android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
            textSize = 24f; setTextColor(C_TEXT); gravity = Gravity.CENTER
            setSelectAllOnFocus(true)
            contentDescription = "$title 값"
        }
        val step = if (decimals > 0 && max <= 20f) 0.5f else 1f
        fun cur(): Float = input.text.toString().toFloatOrNull()?.coerceIn(min, max) ?: value
        fun setV(v: Float) { input.setText(fmt(v.coerceIn(min, max))); input.setSelection(input.text.length) }
        row.addView(ctx.toolButton("−") { setV(cur() - step) }.apply { contentDescription = "줄이기"; textSize = 20f })
        row.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (unit.isNotEmpty()) row.addView(ctx.label(unit, 16f, C_TEXT2).apply { setPadding(ctx.dp(4), 0, ctx.dp(8), 0) })
        row.addView(ctx.toolButton("+") { setV(cur() + step) }.apply { contentDescription = "늘리기"; textSize = 20f })
        box.addView(row)
        box.addView(ctx.label("${fmt(min)}~${fmt(max)}$unit 사이", 12f, C_TEXT2).apply { setPadding(0, ctx.dp(4), 0, ctx.dp(8)) })
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { input.text.toString().toFloatOrNull()?.let { onLive?.invoke(it.coerceIn(min, max)) } }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        fun chipRow(label: String, values: List<Float>, onLong: ((Float) -> Unit)?) {
            if (values.isEmpty()) return
            box.addView(ctx.label(label, 13f, C_TEXT2).apply { setPadding(0, ctx.dp(6), 0, 0) })
            val hs = HorizontalScrollView(ctx); val r = ctx.hbox()
            for (v in values) r.addView(ctx.toolButton(fmt(v) + unit) { setV(v) }.apply {
                if (onLong != null) setOnLongClickListener { onLong(v); true }
            })
            hs.addView(r); box.addView(hs)
        }
        chipRow("자주 쓰는 값", presets, null)
        val prefs = favKey?.let { Prefs(ctx) }
        fun favs(): MutableList<Float> = prefs?.str(favKey!!, "")?.split(',')?.mapNotNull { it.toFloatOrNull() }?.toMutableList() ?: mutableListOf()
        var dialog: AlertDialog? = null
        if (prefs != null) {
            val f = favs()
            chipRow("내 즐겨찾기 (길게 누르면 삭제)", f) { v ->
                val list = favs(); list.remove(v); prefs.put(favKey!!, list.joinToString(","))
                dialog?.dismiss(); show(ctx, title, unit, cur(), min, max, decimals, presets, favKey, onLive, onSet)
            }
            box.addView(ctx.toolButton("현재 값을 즐겨찾기에 추가") {
                val list = favs(); val v = cur()
                if (!list.contains(v)) { list.add(v); list.sort(); while (list.size > 8) list.removeAt(0) }
                prefs.put(favKey!!, list.joinToString(","))
                dialog?.dismiss(); show(ctx, title, unit, v, min, max, decimals, presets, favKey, onLive, onSet)
            })
        }
        dialog = AlertDialog.Builder(ctx).setTitle(title).setView(ScrollView(ctx).apply { addView(box) })
            .setPositiveButton("적용") { _, _ -> onSet(cur()) }
            .setNegativeButton("취소") { _, _ -> onLive?.invoke(value) }
            .create()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }
}

/** 왼쪽 유리 막대에 세워 두는 세로 슬라이더 (0..1): 가는 막대 + 흰 손잡이 + 아래 값 */
@SuppressLint("ViewConstructor")
class VerticalSlider(context: Context, val title: String) : View(context) {
    var value = 0.5f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var text: String = ""
        set(v) { field = v; invalidate(); contentDescription = "$title $v" }
    var onChange: ((Float) -> Unit)? = null
    /** 아래 숫자를 누르면 (직접 입력 창 열기) */
    var onValueTap: (() -> Unit)? = null
    private var tapOnValue = false

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C_TEXT }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); setShadowLayer(context.dp(3).toFloat(), 0f, context.dp(1).toFloat(), 0x66000000) }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C_TEXT2; textAlign = Paint.Align.CENTER
        textSize = context.dp(12).toFloat()
    }
    private val r = RectF()

    init { setLayerType(LAYER_TYPE_SOFTWARE, null); contentDescription = title }

    private fun top() = context.dp(14).toFloat()
    private fun bottom() = height - context.dp(30).toFloat()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val top = top(); val bottom = bottom()
        val tw = context.dp(6).toFloat()
        r.set(w / 2 - tw / 2, top, w / 2 + tw / 2, bottom)
        canvas.drawRoundRect(r, tw / 2, tw / 2, track)
        val y = bottom - (bottom - top) * value
        r.set(w / 2 - tw / 2, y, w / 2 + tw / 2, bottom)
        canvas.drawRoundRect(r, tw / 2, tw / 2, fill)
        canvas.drawCircle(w / 2, y, context.dp(12).toFloat(), knob)
        canvas.drawText(text, w / 2, height - context.dp(8).toFloat(), txt)
        // 숫자를 누를 수 있다는 표시: 짧은 밑줄
        if (onValueTap != null) {
            val tw2 = txt.measureText(text) / 2
            canvas.drawLine(w / 2 - tw2, height - context.dp(4).toFloat(), w / 2 + tw2, height - context.dp(4).toFloat(), txt)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                tapOnValue = onValueTap != null && e.y > bottom() + context.dp(6)
                if (!tapOnValue) {
                    value = (bottom() - e.y) / (bottom() - top())
                    onChange?.invoke(value)
                }
            }
            MotionEvent.ACTION_MOVE -> if (!tapOnValue) {
                value = (bottom() - e.y) / (bottom() - top())
                onChange?.invoke(value)
            }
            MotionEvent.ACTION_UP -> if (tapOnValue) { tapOnValue = false; onValueTap?.invoke() }
        }
        return true
    }
}

/** 색 버튼 안의 동그라미: 바깥 흰 테두리 + 현재 색 */
class ColorDot(context: Context) : View(context) {
    var color: Int = 0xFF000000.toInt()
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val rad = minOf(width, height) / 2f - context.dp(2)
        p.style = Paint.Style.FILL; p.color = color
        canvas.drawCircle(cx, cy, rad - context.dp(3), p)
        p.style = Paint.Style.STROKE; p.strokeWidth = context.dp(2.5f).toFloat(); p.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(cx, cy, rad, p)
    }
}

/** 유리 팝업 메뉴: 아이콘 + 글자 줄 목록 */
object GlassMenu {
    class Item(val icon: Int, val label: String, val danger: Boolean = false, val checked: Boolean = false, val action: () -> Unit)

    fun show(anchor: View, items: List<Item>, title: String? = null, gravity: Int = Gravity.END) {
        val ctx = anchor.context
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(ctx.dp(8), ctx.dp(8), ctx.dp(8), ctx.dp(8)) }
        val popup = PopupWindow(ctx)
        if (title != null) box.addView(ctx.label(title, 13f, C_TEXT2).apply { setPadding(ctx.dp(12), ctx.dp(4), ctx.dp(12), ctx.dp(6)) })
        for (it in items) {
            val row = ctx.hbox()
            row.setPadding(ctx.dp(12), 0, ctx.dp(16), 0)
            row.background = ripple(null, roundBg(0xFFFFFFFF.toInt(), ctx.dp(14).toFloat()))
            val color = if (it.danger) C_DANGER else C_TEXT
            row.addView(ImageView(ctx).apply { setImageDrawable(ctx.iconDrawable(it.icon, color)) }, LinearLayout.LayoutParams(ctx.dp(24), ctx.dp(24)))
            row.addView(ctx.label(it.label, 15f, color).apply { setPadding(ctx.dp(12), 0, ctx.dp(8), 0) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (it.checked) row.addView(ImageView(ctx).apply { setImageDrawable(ctx.iconDrawable(R.drawable.ic_check, C_ACTIVE)) }, LinearLayout.LayoutParams(ctx.dp(20), ctx.dp(20)))
            row.contentDescription = it.label
            row.setOnClickListener { _ -> popup.dismiss(); it.action() }
            box.addView(row, LinearLayout.LayoutParams(ctx.dp(280), ctx.dp(48)))
        }
        val scroll = ScrollView(ctx).apply { addView(box); isVerticalScrollBarEnabled = false }
        popup.contentView = scroll
        popup.setBackgroundDrawable(GlassDrawable(ctx.dp(24).toFloat(), C_GLASS_POP))
        popup.elevation = ctx.dp(16).toFloat()
        popup.isFocusable = true
        popup.isOutsideTouchable = true
        popup.width = ViewGroup.LayoutParams.WRAP_CONTENT
        val maxH = (ctx.resources.displayMetrics.heightPixels * 0.75f).toInt()
        box.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        popup.height = minOf(box.measuredHeight, maxH)
        popup.showAsDropDown(anchor, 0, ctx.dp(8), gravity)
    }
}

/** 유리 팝업 격자: 큰 아이콘 칸 (도구 전체) */
object GlassGrid {
    class Tile(val icon: Int, val label: String, val active: Boolean = false, val action: () -> Unit)

    fun show(anchor: View, title: String, tiles: List<Tile>, columns: Int = 4) {
        val ctx = anchor.context
        val popup = PopupWindow(ctx)
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(ctx.dp(16), ctx.dp(14), ctx.dp(16), ctx.dp(16)) }
        box.addView(ctx.label(title, 17f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setPadding(ctx.dp(4), 0, 0, ctx.dp(10))
        })
        val grid = GridLayout(ctx).apply { columnCount = columns }
        val cell = ctx.dp(96)
        for (t in tiles) {
            val v = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                background = ripple(roundBg(if (t.active) C_ACTIVE else 0x2E767680, ctx.dp(18).toFloat()), null)
                contentDescription = t.label
            }
            v.addView(ImageView(ctx).apply { setImageDrawable(ctx.iconDrawable(t.icon)) }, LinearLayout.LayoutParams(ctx.dp(26), ctx.dp(26)))
            v.addView(ctx.label(t.label, 12f).apply { gravity = Gravity.CENTER; setPadding(ctx.dp(2), ctx.dp(6), ctx.dp(2), 0); maxLines = 1 })
            v.setOnClickListener { popup.dismiss(); t.action() }
            val lp = GridLayout.LayoutParams().apply { width = cell; height = ctx.dp(80); setMargins(ctx.dp(4), ctx.dp(4), ctx.dp(4), ctx.dp(4)) }
            grid.addView(v, lp)
        }
        box.addView(grid)
        popup.contentView = box
        popup.setBackgroundDrawable(GlassDrawable(ctx.dp(30).toFloat(), C_GLASS_POP))
        popup.elevation = ctx.dp(16).toFloat()
        popup.isFocusable = true
        popup.isOutsideTouchable = true
        box.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        popup.width = box.measuredWidth
        popup.height = box.measuredHeight
        // 앵커(도크 버튼) 위쪽 가운데에 띄움
        val loc = IntArray(2); anchor.getLocationInWindow(loc)
        val x = loc[0] + anchor.width / 2 - box.measuredWidth / 2
        val y = loc[1] - box.measuredHeight - ctx.dp(16)
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY, maxOf(ctx.dp(8), x), maxOf(ctx.dp(8), y))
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
