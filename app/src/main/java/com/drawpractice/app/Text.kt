package com.drawpractice.app

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.InputType
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.max

/** 텍스트 레이어 설정. matrix는 글자를 캔버스에 놓는 위치·크기·회전. */
class TextSpec(
    val text: String,
    val size: Float,
    val color: Int,
    val font: Int,
    val bold: Boolean,
    val vertical: Boolean,
    val outline: Float,
    val outlineColor: Int,
    val matrix: FloatArray,
) {
    fun withMatrix(m: Matrix): TextSpec {
        val v = FloatArray(9); m.getValues(v)
        return TextSpec(text, size, color, font, bold, vertical, outline, outlineColor, v)
    }

    fun matrix(): Matrix = Matrix().apply { setValues(matrix) }

    fun toJson(): JSONObject = JSONObject().apply {
        put("text", text); put("size", size.toDouble()); put("color", color); put("font", font); put("bold", bold)
        put("vertical", vertical); put("outline", outline.toDouble()); put("outlineColor", outlineColor)
        put("matrix", JSONArray().apply { for (f in matrix) put(f.toDouble()) })
    }

    override fun equals(other: Any?) = other is TextSpec && other.toJson().toString() == toJson().toString()
    override fun hashCode() = toJson().toString().hashCode()

    companion object {
        val fonts = listOf("기본 고딕", "명조(세리프)", "고정폭", "둥근 손글씨풍")

        fun fromJson(o: JSONObject): TextSpec {
            val a = o.optJSONArray("matrix")
            val m = FloatArray(9) { if (a != null && a.length() == 9) a.getDouble(it).toFloat() else if (it % 4 == 0) 1f else 0f }
            return TextSpec(
                o.optString("text"), o.optDouble("size", 80.0).toFloat(), o.optInt("color", Color.BLACK), o.optInt("font", 0),
                o.optBoolean("bold", false), o.optBoolean("vertical", false), o.optDouble("outline", 0.0).toFloat(),
                o.optInt("outlineColor", Color.WHITE), m,
            )
        }

        fun typeface(font: Int, bold: Boolean): Typeface {
            val base = when (font) {
                1 -> Typeface.SERIF
                2 -> Typeface.MONOSPACE
                3 -> Typeface.create("casual", Typeface.NORMAL)
                else -> Typeface.SANS_SERIF
            }
            return Typeface.create(base, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
    }
}

object TextRender {

    private fun paints(s: TextSpec): Pair<TextPaint, TextPaint?> {
        val fill = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = s.color; textSize = s.size; typeface = TextSpec.typeface(s.font, s.bold)
        }
        val stroke = if (s.outline > 0f) TextPaint(fill).apply {
            color = s.outlineColor; style = Paint.Style.STROKE; strokeWidth = s.outline * 2f; strokeJoin = Paint.Join.ROUND
        } else null
        return fill to stroke
    }

    /** 글자 덩어리의 크기 (변환 전, 왼쪽 위가 (0,0)) */
    fun localBounds(s: TextSpec): RectF {
        val (fill, _) = paints(s)
        val pad = s.outline + 2f
        return if (s.vertical) {
            val lines = s.text.split("\n")
            val colW = s.size * 1.15f
            val maxChars = lines.maxOfOrNull { it.length } ?: 1
            RectF(-pad, -pad, lines.size * colW + pad, maxChars * s.size * 1.1f + pad)
        } else {
            val w = s.text.split("\n").maxOfOrNull { fill.measureText(it) } ?: 0f
            val layout = layout(s.text, fill, max(1, ceil(w).toInt()))
            RectF(-pad, -pad, w + pad, layout.height + pad)
        }
    }

    private fun layout(t: String, p: TextPaint, w: Int): StaticLayout =
        StaticLayout.Builder.obtain(t, 0, t.length, p, w).setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()

    /** 변환 없이 (0,0)부터 글자를 그린다 */
    fun drawLocal(c: Canvas, s: TextSpec) {
        val (fill, stroke) = paints(s)
        if (s.vertical) {
            val lines = s.text.split("\n")
            val colW = s.size * 1.15f
            lines.forEachIndexed { col, line ->
                // 세로쓰기: 오른쪽 열부터 왼쪽으로
                val x = (lines.size - 1 - col) * colW + colW / 2f
                line.forEachIndexed { i, ch ->
                    val str = ch.toString()
                    val y = (i + 1) * s.size * 1.1f - s.size * 0.2f
                    val w = fill.measureText(str)
                    stroke?.let { c.drawText(str, x - w / 2f, y, it) }
                    c.drawText(str, x - w / 2f, y, fill)
                }
            }
        } else {
            val w = s.text.split("\n").maxOfOrNull { fill.measureText(it) } ?: 0f
            val width = max(1, ceil(w).toInt())
            if (stroke != null) layout(s.text, stroke, width).draw(c)
            layout(s.text, fill, width).draw(c)
        }
    }

    /** 레이어 비트맵을 지우고 설정대로 글자를 다시 그린다 */
    fun renderInto(target: Bitmap, s: TextSpec) {
        target.eraseColor(0)
        val c = Canvas(target)
        c.concat(s.matrix())
        drawLocal(c, s)
    }

    /** 변환용: 글자만 담은 작은 비트맵과, 그 비트맵을 원래 자리에 놓는 행렬 */
    fun floating(s: TextSpec): Pair<Bitmap, Matrix> {
        val b = localBounds(s)
        val bmp = Bitmap.createBitmap(max(1, ceil(b.width()).toInt()), max(1, ceil(b.height()).toInt()), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.translate(-b.left, -b.top)
        drawLocal(c, s)
        val m = s.matrix()
        m.preTranslate(b.left, b.top)
        return bmp to m
    }

    /** 위 floating 행렬을 다시 글자 행렬로 (작은 비트맵의 왼쪽 위 여백만큼 되돌림) */
    fun specMatrixFromFloating(s: TextSpec, floatingMatrix: Matrix): Matrix {
        val b = localBounds(s)
        val m = Matrix(floatingMatrix)
        m.preTranslate(-b.left, -b.top)
        return m
    }
}

object TextUi {
    /** 글자 입력 창. 확인하면 새 설정을 돌려준다 (위치 행렬은 호출한 쪽이 정함) */
    fun dialog(act: Activity, initial: TextSpec?, defaultColor: Int, onOk: (TextSpec) -> Unit) {
        val box = act.vbox(16)
        val et = EditText(act)
        et.setText(initial?.text ?: "")
        et.hint = "글자를 입력하세요 (줄바꿈 가능)"
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        et.minLines = 2
        et.setTextColor(C_TEXT)
        box.addView(et)
        var size = initial?.size ?: 80f
        var color = initial?.color ?: defaultColor
        var font = initial?.font ?: 0
        var bold = initial?.bold ?: false
        var vertical = initial?.vertical ?: false
        var outline = initial?.outline ?: 0f
        var outlineColor = initial?.outlineColor ?: Color.WHITE

        act.seekRow(box, "글자 크기", 495, (size - 5).toInt().coerceIn(0, 495), { "${it + 5}px" }) { size = (it + 5).toFloat() }
        val fontBtn = act.toolButton("글꼴: ${TextSpec.fonts[font]}") {}
        fontBtn.setOnClickListener {
            AlertDialog.Builder(act).setItems(TextSpec.fonts.toTypedArray()) { _, w -> font = w; fontBtn.text = "글꼴: ${TextSpec.fonts[w]}" }.show()
        }
        box.addView(fontBtn)
        act.checkRow(box, "굵게", bold) { bold = it }
        act.checkRow(box, "세로쓰기 (만화 말풍선용)", vertical) { vertical = it }
        val colorRow = act.hbox()
        val sw = View(act).apply { background = roundBg(color, act.dp(6).toFloat(), act.dp(1), Color.WHITE) }
        colorRow.addView(act.label("글자 색 "))
        colorRow.addView(sw, LinearLayout.LayoutParams(act.dp(44), act.dp(30)))
        sw.setOnClickListener { ColorDialog.show(act, color, "글자 색") { c -> color = c; sw.background = roundBg(c, act.dp(6).toFloat(), act.dp(1), Color.WHITE) } }
        val osw = View(act).apply { background = roundBg(outlineColor, act.dp(6).toFloat(), act.dp(1), Color.WHITE) }
        colorRow.addView(act.label("   외곽선 색 "))
        colorRow.addView(osw, LinearLayout.LayoutParams(act.dp(44), act.dp(30)))
        osw.setOnClickListener { ColorDialog.show(act, outlineColor, "외곽선 색") { c -> outlineColor = c; osw.background = roundBg(c, act.dp(6).toFloat(), act.dp(1), Color.WHITE) } }
        box.addView(colorRow)
        act.seekRow(box, "외곽선 두께", 40, outline.toInt(), { if (it == 0) "없음" else "${it}px" }) { outline = it.toFloat() }
        box.addView(act.label("만든 뒤에는 변형 도구로 위치·크기·회전을 바꿀 수 있고, 레이어 창의 '텍스트 편집'으로 글자를 고칠 수 있어요.", 11f, 0xFF999999.toInt()))
        val sv = ScrollView(act); sv.addView(box)
        AlertDialog.Builder(act).setTitle(if (initial == null) "텍스트 넣기" else "텍스트 편집").setView(sv)
            .setPositiveButton("확인") { _, _ ->
                val t = et.text.toString()
                if (t.isNotBlank()) onOk(TextSpec(t, size, color, font, bold, vertical, outline, outlineColor,
                    initial?.matrix ?: FloatArray(9) { if (it % 4 == 0) 1f else 0f }))
            }
            .setNegativeButton("취소", null)
            .show()
    }
}
