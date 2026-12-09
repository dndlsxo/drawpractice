package com.drawpractice.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** 필터 미리보기 계산을 백그라운드에서, 마지막 요청만 반영 */
class PreviewRunner(private val cv: CanvasView) {
    private val exec = Executors.newSingleThreadExecutor()
    @Volatile private var gen = 0

    fun request(make: () -> IntArray) {
        val g = ++gen
        exec.execute {
            if (g != gen) return@execute
            val px = try { make() } catch (e: Throwable) { return@execute }
            if (g != gen) return@execute
            cv.post { if (g == gen) cv.showFilterPreview(px) }
        }
    }

    fun shutdown() { gen++; exec.shutdown() }
}

/** 히스토그램(밝기 분포) */
@SuppressLint("ViewConstructor")
class HistogramView(context: Context, private val bins: IntArray) : View(context) {
    private val p = Paint().apply { color = 0x66FFFFFF }
    override fun onDraw(canvas: Canvas) {
        val mx = max(1, bins.maxOrNull() ?: 1)
        val w = width.toFloat(); val h = height.toFloat()
        for (i in 0..255) {
            val bh = h * bins[i] / mx
            canvas.drawRect(i * w / 256f, h - bh, (i + 1) * w / 256f, h, p)
        }
    }

    companion object {
        fun binsOf(px: IntArray, step: Int = 7): IntArray {
            val b = IntArray(256)
            var i = 0
            while (i < px.size) {
                val c = px[i]
                if ((c ushr 24) > 0) b[(((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8]++
                i += step
            }
            return b
        }
    }
}

/** 톤 커브 편집기: 눌러서 점 추가, 끌어서 이동, 위·아래 밖으로 끌어내면 삭제 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class CurveView(context: Context, private val bins: IntArray?) : View(context) {
    val channels = linkedMapOf(
        "rgb" to mutableListOf(0f to 0f, 255f to 255f),
        "r" to mutableListOf(0f to 0f, 255f to 255f),
        "g" to mutableListOf(0f to 0f, 255f to 255f),
        "b" to mutableListOf(0f to 0f, 255f to 255f),
    )
    var channel = "rgb"
        set(v) { field = v; sel = -1; invalidate() }
    var onChange: (() -> Unit)? = null
    private var sel = -1
    private val grid = Paint().apply { color = 0x33FFFFFF; strokeWidth = 1f }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hist = Paint().apply { color = 0x22FFFFFF }

    override fun onMeasure(w: Int, h: Int) {
        val s = MeasureSpec.getSize(w)
        setMeasuredDimension(s, (s * 0.8f).toInt())
    }

    private fun px(x: Float) = x / 255f * width
    private fun py(y: Float) = height - y / 255f * height
    private fun vx(x: Float) = (x / width * 255f).coerceIn(0f, 255f)
    private fun vy(y: Float) = ((height - y) / height * 255f).coerceIn(0f, 255f)

    private fun colorOf(ch: String) = when (ch) {
        "r" -> 0xFFFF5A5A.toInt(); "g" -> 0xFF5AD25A.toInt(); "b" -> 0xFF5A8CFF.toInt(); else -> Color.WHITE
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0xFF1A1A1E.toInt())
        if (bins != null) {
            val mx = max(1, bins.maxOrNull() ?: 1)
            for (i in 0..255) canvas.drawRect(i * width / 256f, height - height * bins[i].toFloat() / mx, (i + 1) * width / 256f, height.toFloat(), hist)
        }
        for (k in 1..3) {
            canvas.drawLine(width * k / 4f, 0f, width * k / 4f, height.toFloat(), grid)
            canvas.drawLine(0f, height * k / 4f, width.toFloat(), height * k / 4f, grid)
        }
        canvas.drawLine(0f, height.toFloat(), width.toFloat(), 0f, grid)
        val pts = channels[channel]!!
        val lut = Adjust.curveLut(pts)
        val path = Path()
        for (x in 0..255) {
            val X = px(x.toFloat()); val Y = py(lut[x].toFloat())
            if (x == 0) path.moveTo(X, Y) else path.lineTo(X, Y)
        }
        line.color = colorOf(channel)
        canvas.drawPath(path, line)
        pts.forEachIndexed { i, (x, y) ->
            dot.color = if (i == sel) 0xFFFFD54F.toInt() else colorOf(channel)
            canvas.drawCircle(px(x), py(y), if (i == sel) 14f else 10f, dot)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val pts = channels[channel]!!
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                sel = pts.indices.minByOrNull { hypot(px(pts[it].first) - e.x, py(pts[it].second) - e.y) } ?: -1
                if (sel >= 0 && hypot(px(pts[sel].first) - e.x, py(pts[sel].second) - e.y) > 40f) {
                    val nx = vx(e.x)
                    if (pts.none { abs(it.first - nx) < 4f }) {
                        pts.add(nx to vy(e.y)); pts.sortBy { it.first }
                        sel = pts.indexOfFirst { it.first == nx }
                        onChange?.invoke()
                    } else sel = -1
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> if (sel >= 0) {
                val endpoint = sel == 0 || sel == pts.size - 1
                val lo = if (sel > 0) pts[sel - 1].first + 2f else 0f
                val hi = if (sel < pts.size - 1) pts[sel + 1].first - 2f else 255f
                val nx = if (endpoint) pts[sel].first else vx(e.x).coerceIn(lo, hi)
                pts[sel] = nx to vy(e.y)
                onChange?.invoke(); invalidate()
            }
            MotionEvent.ACTION_UP -> {
                if (sel > 0 && sel < pts.size - 1 && (e.y < -60 || e.y > height + 60)) {
                    pts.removeAt(sel); sel = -1; onChange?.invoke(); invalidate()
                }
            }
        }
        return true
    }

    fun load(p: org.json.JSONObject) {
        for (ch in channels.keys) {
            val list = Adjust.points(p.optJSONArray(ch))
            channels[ch] = list.toMutableList()
        }
        invalidate()
    }

    fun store(p: org.json.JSONObject) {
        for ((ch, list) in channels) {
            val a = JSONArray()
            for ((x, y) in list.sortedBy { it.first }) a.put(JSONArray().put(x.toDouble()).put(y.toDouble()))
            p.put(ch, a)
        }
    }

    fun resetChannel() {
        channels[channel] = mutableListOf(0f to 0f, 255f to 255f); sel = -1; invalidate(); onChange?.invoke()
    }
}

/** 그라데이션 맵 색 막대: 아래 삼각형을 눌러 선택, 좌우로 끌어 위치 이동 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class GradientBar(context: Context) : View(context) {
    class Stop(var pos: Float, var color: Int)
    val stops = mutableListOf<Stop>()
    var sel = 0
    var onChange: (() -> Unit)? = null
    var onSelect: (() -> Unit)? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), context.dp(70))

    private val barH get() = height * 0.55f
    private val pad get() = context.dp(14).toFloat()

    override fun onDraw(canvas: Canvas) {
        val s = stops.sortedBy { it.pos }
        if (s.size >= 2) {
            p.shader = LinearGradient(pad, 0f, width - pad, 0f, s.map { it.color }.toIntArray(), s.map { it.pos }.toFloatArray(), Shader.TileMode.CLAMP)
        } else { p.shader = null; p.color = s.firstOrNull()?.color ?: Color.BLACK }
        canvas.drawRect(RectF(pad, 0f, width - pad, barH), p)
        p.shader = null
        stops.forEachIndexed { i, st ->
            val x = pad + st.pos * (width - 2 * pad)
            val path = Path().apply {
                moveTo(x, barH + 2); lineTo(x - 14, barH + 26); lineTo(x + 14, barH + 26); close()
            }
            mark.style = Paint.Style.FILL; mark.color = st.color
            canvas.drawPath(path, mark)
            mark.style = Paint.Style.STROKE; mark.strokeWidth = if (i == sel) 5f else 2f
            mark.color = if (i == sel) 0xFFFFD54F.toInt() else Color.WHITE
            canvas.drawPath(path, mark)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val w = width - 2 * pad
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val i = stops.indices.minByOrNull { abs(pad + stops[it].pos * w - e.x) } ?: return true
                sel = i; onSelect?.invoke(); invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (sel in stops.indices) {
                    stops[sel].pos = ((e.x - pad) / w).coerceIn(0f, 1f)
                    onChange?.invoke(); invalidate()
                }
            }
        }
        return true
    }

    fun load(a: JSONArray) {
        stops.clear()
        for (i in 0 until a.length()) {
            val o = a.getJSONArray(i); stops.add(Stop(o.getDouble(0).toFloat(), o.getInt(1)))
        }
        sel = 0; invalidate()
    }

    fun toJson(): JSONArray {
        val a = JSONArray()
        for (s in stops.sortedBy { it.pos }) a.put(JSONArray().put(s.pos.toDouble()).put(s.color))
        return a
    }
}

object FilterUi {

    /** 보정 종류별 편집 화면. onChange는 값이 바뀔 때마다 호출. */
    private fun buildEditor(act: Activity, adj: Adjustment, bins: IntArray?, currentColor: Int, onChange: () -> Unit): View {
        val box = act.vbox(12)
        val p = adj.params
        fun channelRadio(onPick: (String) -> Unit, initial: String) {
            val g = RadioGroup(act); g.orientation = RadioGroup.HORIZONTAL
            listOf("rgb" to "RGB", "r" to "빨강", "g" to "초록", "b" to "파랑").forEachIndexed { i, (k, label) ->
                val rb = RadioButton(act); rb.text = label; rb.id = 5000 + i; rb.setTextColor(C_TEXT)
                g.addView(rb); if (k == initial) g.check(rb.id)
            }
            g.setOnCheckedChangeListener { _, id -> onPick(listOf("rgb", "r", "g", "b")[id - 5000]) }
            box.addView(g)
        }
        when (adj.type) {
            AdjType.CURVES -> {
                val cvw = CurveView(act, bins)
                cvw.load(p)
                cvw.onChange = { cvw.store(p); onChange() }
                channelRadio({ cvw.channel = it }, "rgb")
                box.addView(cvw)
                box.addView(act.label("빈 곳을 누르면 점이 생기고, 점을 위·아래 밖으로 끌어내면 지워져요.", 11f, 0xFF999999.toInt()))
                box.addView(act.toolButton("이 채널 초기화") { cvw.resetChannel() })
            }
            AdjType.LEVELS -> {
                channelRadio({ p.put("channel", it); onChange() }, p.optString("channel", "rgb"))
                if (bins != null) box.addView(HistogramView(act, bins), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, act.dp(80)))
                act.seekRow(box, "입력 검정", 254, p.optInt("inBlack", 0), { "$it" }) { p.put("inBlack", it); onChange() }
                act.seekRow(box, "입력 흰색", 254, p.optInt("inWhite", 255) - 1, { "${it + 1}" }) { p.put("inWhite", it + 1); onChange() }
                act.seekRow(box, "중간톤(감마)", 290, ((p.optDouble("gamma", 1.0) - 0.1) * 100).toInt(), { String.format("%.2f", 0.1 + it / 100.0) }) {
                    p.put("gamma", 0.1 + it / 100.0); onChange()
                }
                act.seekRow(box, "출력 검정", 255, p.optInt("outBlack", 0), { "$it" }) { p.put("outBlack", it); onChange() }
                act.seekRow(box, "출력 흰색", 255, p.optInt("outWhite", 255), { "$it" }) { p.put("outWhite", it); onChange() }
            }
            AdjType.GRADIENT_MAP -> {
                val bar = GradientBar(act)
                bar.load(p.optJSONArray("stops") ?: Adjust.gradientPresets[0].second)
                fun sync() { p.put("stops", bar.toJson()); onChange() }
                bar.onChange = { sync() }
                val presets = act.hbox()
                for ((name, arr) in Adjust.gradientPresets) presets.addView(act.toolButton(name) { bar.load(JSONArray(arr.toString())); sync() })
                val ps = android.widget.HorizontalScrollView(act); ps.addView(presets)
                box.addView(ps)
                box.addView(bar)
                val ops = act.hbox()
                ops.addView(act.toolButton("선택한 색 바꾸기") {
                    val st = bar.stops.getOrNull(bar.sel) ?: return@toolButton
                    ColorDialog.show(act, st.color) { c -> st.color = c; bar.invalidate(); sync() }
                })
                ops.addView(act.toolButton("+ 색 추가") {
                    val s = bar.stops.sortedBy { it.pos }
                    var gapPos = 0.5f; var gap = -1f
                    for (i in 0 until s.size - 1) if (s[i + 1].pos - s[i].pos > gap) { gap = s[i + 1].pos - s[i].pos; gapPos = (s[i].pos + s[i + 1].pos) / 2 }
                    val lut = Adjust.gradientLut(bar.toJson())
                    bar.stops.add(GradientBar.Stop(gapPos, lut[(gapPos * 255).toInt()]))
                    bar.sel = bar.stops.size - 1; bar.invalidate(); sync()
                })
                ops.addView(act.toolButton("삭제") {
                    if (bar.stops.size > 2) { bar.stops.removeAt(bar.sel); bar.sel = 0; bar.invalidate(); sync() }
                })
                box.addView(ops)
                box.addView(act.label("어두운 곳 → 왼쪽 색, 밝은 곳 → 오른쪽 색으로 바뀌어요.", 11f, 0xFF999999.toInt()))
            }
            AdjType.REPLACE_COLOR -> {
                fun swatchRow(title: String, key: String) {
                    val r = act.hbox()
                    r.addView(act.label("$title "))
                    val sw = View(act)
                    sw.background = roundBg(p.optInt(key), act.dp(6).toFloat(), act.dp(1), Color.WHITE)
                    r.addView(sw, LinearLayout.LayoutParams(act.dp(48), act.dp(32)))
                    r.addView(act.toolButton("고르기") {
                        ColorDialog.show(act, p.optInt(key)) { c -> p.put(key, c); sw.background = roundBg(c, act.dp(6).toFloat(), act.dp(1), Color.WHITE); onChange() }
                    })
                    r.addView(act.toolButton("현재 색") {
                        p.put(key, currentColor); sw.background = roundBg(currentColor, act.dp(6).toFloat(), act.dp(1), Color.WHITE); onChange()
                    })
                    box.addView(r)
                }
                swatchRow("바꿀 색", "from")
                swatchRow("새 색", "to")
                act.seekRow(box, "허용 범위", 100, p.optInt("tolerance", 30), { "$it" }) { p.put("tolerance", it); onChange() }
                act.seekRow(box, "경계 부드럽게", 100, p.optInt("soft", 30), { "$it" }) { p.put("soft", it); onChange() }
                box.addView(act.label("같은 색 계열의 밝은·어두운 부분까지 함께, 명암은 그대로 두고 색만 바꿔요. 스포이드로 집은 색을 '현재 색'으로 넣으면 편해요.", 11f, 0xFF999999.toInt()))
            }
            AdjType.HSL -> {
                act.seekRow(box, "색조", 360, p.optInt("hue", 0) + 180, { "${it - 180}°" }) { p.put("hue", it - 180); onChange() }
                act.seekRow(box, "채도", 200, p.optInt("sat", 0) + 100, { "${it - 100}" }) { p.put("sat", it - 100); onChange() }
                act.seekRow(box, "명도", 200, p.optInt("light", 0) + 100, { "${it - 100}" }) { p.put("light", it - 100); onChange() }
            }
            AdjType.BRIGHT_CONTRAST -> {
                act.seekRow(box, "밝기", 200, p.optInt("brightness", 0) + 100, { "${it - 100}" }) { p.put("brightness", it - 100); onChange() }
                act.seekRow(box, "대비", 200, p.optInt("contrast", 0) + 100, { "${it - 100}" }) { p.put("contrast", it - 100); onChange() }
            }
        }
        return box
    }

    /** 캔버스가 보이도록 오른쪽에 붙고 뒤를 어둡게 하지 않는 창 */
    private fun sideDialog(act: Activity, b: AlertDialog.Builder): AlertDialog {
        val d = b.create()
        d.setOnShowListener {
            d.window?.let { w ->
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                w.setGravity(Gravity.END or Gravity.TOP)
                w.setLayout(act.dp(420), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
        }
        return d
    }

    private fun scroll(act: Activity, v: View): ScrollView {
        val s = ScrollView(act)
        s.addView(v)
        s.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, act.dp(520))
        return s
    }

    /** 필터: 현재 레이어에 바로 적용 (실시간 미리보기). '조정 레이어로'를 누르면 나중에 고칠 수 있게 추가 */
    fun openFilter(act: Activity, cv: CanvasView, type: AdjType) {
        val layer = cv.beginFilterPreview() ?: return
        val w = layer.bitmap.width; val h = layer.bitmap.height
        val original = IntArray(w * h)
        layer.bitmap.getPixels(original, 0, w, 0, 0, w, h)
        val runner = PreviewRunner(cv)
        val adj = Adjustment.default(type)
        val bins = HistogramView.binsOf(original)
        fun update() {
            val op = Adjust.compile(adj.copy())
            runner.request { original.copyOf().also { op.apply(it, it.size) } }
        }
        val editor = buildEditor(act, adj, bins, cv.color) { update() }
        update()
        var done = false
        val dlg = sideDialog(act, AlertDialog.Builder(act).setTitle("필터: ${type.label}").setView(scroll(act, editor))
            .setPositiveButton("적용") { _, _ ->
                done = true; runner.shutdown()
                // 마지막 미리보기가 반영되도록 동기 계산
                val px = original.copyOf(); Adjust.compile(adj).apply(px, px.size)
                cv.showFilterPreview(px)
                cv.endFilterPreview(true)
            }
            .setNeutralButton("조정 레이어로") { _, _ ->
                done = true; runner.shutdown()
                cv.endFilterPreview(false)
                cv.addAdjustmentLayer(adj.copy())
            }
            .setNegativeButton("취소", null))
        dlg.setOnDismissListener { if (!done) { runner.shutdown(); cv.endFilterPreview(false) } }
        dlg.show()
    }

    fun openClouds(act: Activity, cv: CanvasView) {
        val layer = cv.beginFilterPreview() ?: return
        val w = layer.bitmap.width; val h = layer.bitmap.height
        val original = IntArray(w * h)
        layer.bitmap.getPixels(original, 0, w, 0, 0, w, h)
        val runner = PreviewRunner(cv)
        var scale = (max(w, h) / 6).coerceIn(20, 1000)
        var detail = 5
        var seed = (System.currentTimeMillis() % 100000).toInt()
        var colorA = cv.color or 0xFF000000.toInt()
        var colorB = Color.WHITE
        fun compute(): IntArray {
            val out = Adjust.clouds(w, h, scale.toFloat(), detail, seed, colorA, colorB)
            if (layer.alphaLock) for (i in out.indices) out[i] = (original[i] and 0xFF000000.toInt()) or (out[i] and 0xFFFFFF)
            return out
        }
        fun update() = runner.request { compute() }
        val box = act.vbox(12)
        act.seekRow(box, "덩어리 크기", 980, scale - 20, { "${it + 20}px" }) { scale = it + 20; update() }
        act.seekRow(box, "자세함", 7, detail - 1, { "${it + 1}" }) { detail = it + 1; update() }
        val row = act.hbox()
        val swA = View(act).apply { background = roundBg(colorA, act.dp(6).toFloat(), act.dp(1), Color.WHITE) }
        val swB = View(act).apply { background = roundBg(colorB, act.dp(6).toFloat(), act.dp(1), Color.WHITE) }
        row.addView(act.label("색 "))
        row.addView(swA, LinearLayout.LayoutParams(act.dp(44), act.dp(30)))
        row.addView(act.label(" ~ "))
        row.addView(swB, LinearLayout.LayoutParams(act.dp(44), act.dp(30)))
        swA.setOnClickListener { ColorDialog.show(act, colorA) { c -> colorA = c; swA.background = roundBg(c, act.dp(6).toFloat(), act.dp(1), Color.WHITE); update() } }
        swB.setOnClickListener { ColorDialog.show(act, colorB) { c -> colorB = c; swB.background = roundBg(c, act.dp(6).toFloat(), act.dp(1), Color.WHITE); update() } }
        row.addView(act.toolButton("다른 모양") { seed++; update() })
        box.addView(row)
        box.addView(act.label(if (layer.alphaLock) "알파 잠금이 켜져 있어서 그려진 부분에만 구름이 들어가요." else "현재 레이어 전체가 구름으로 채워져요. 그린 부분에만 넣으려면 알파 잠금을 켜세요.", 11f, 0xFF999999.toInt()))
        update()
        var done = false
        val dlg = sideDialog(act, AlertDialog.Builder(act).setTitle("필터: 구름").setView(box)
            .setPositiveButton("적용") { _, _ ->
                done = true; runner.shutdown()
                cv.showFilterPreview(compute())
                cv.endFilterPreview(true)
            }
            .setNegativeButton("취소", null))
        dlg.setOnDismissListener { if (!done) { runner.shutdown(); cv.endFilterPreview(false) } }
        dlg.show()
    }

    /** 조정 레이어 설정 고치기 */
    fun editAdjustmentLayer(act: Activity, cv: CanvasView, layer: Layer, undoIfCancel: Boolean = false) {
        val before = layer.adjust?.copy() ?: return
        val adj = before.copy()
        val thumb = cv.thumbnail(256)
        val px = IntArray(thumb.width * thumb.height)
        thumb.getPixels(px, 0, thumb.width, 0, 0, thumb.width, thumb.height)
        val bins = HistogramView.binsOf(px, 1)
        val editor = buildEditor(act, adj, bins, cv.color) { cv.previewAdjustment(layer, adj.copy()) }
        var done = false
        val dlg = sideDialog(act, AlertDialog.Builder(act).setTitle("조정 레이어: ${adj.type.label}").setView(scroll(act, editor))
            .setPositiveButton("확인") { _, _ -> done = true; cv.commitAdjustment(layer, before, adj.copy()) }
            .setNegativeButton("취소", null))
        dlg.setOnDismissListener {
            if (!done) {
                cv.previewAdjustment(layer, before)
                if (undoIfCancel) cv.undo()
            }
        }
        dlg.show()
    }

    fun newAdjustmentLayer(act: Activity, cv: CanvasView) {
        val types = AdjType.values()
        AlertDialog.Builder(act).setTitle("조정 레이어 추가")
            .setItems(types.map { it.label }.toTypedArray()) { _, w ->
                val l = cv.addAdjustmentLayer(Adjustment.default(types[w]))
                editAdjustmentLayer(act, cv, l, undoIfCancel = true)
            }.show()
    }

    /** 상단 '필터' 버튼 메뉴 */
    fun filterMenu(act: Activity, cv: CanvasView) {
        val items = AdjType.values().map { it.label }.toMutableList()
        items.add("구름")
        items.add("조정 레이어 추가…")
        AlertDialog.Builder(act).setTitle("필터 (현재 레이어에 적용)")
            .setItems(items.toTypedArray()) { _, w ->
                val types = AdjType.values()
                when {
                    w < types.size -> openFilter(act, cv, types[w])
                    w == types.size -> openClouds(act, cv)
                    else -> newAdjustmentLayer(act, cv)
                }
            }.show()
    }

    @Suppress("unused")
    private fun dummy(t: TextView) = t
}
