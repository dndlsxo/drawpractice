package com.drawpractice.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 벡터 레이어의 선 하나. 점은 (x, y, 필압) 세 개씩 이어 붙인 배열.
 * 선을 바꾸는 함수들은 모두 새 객체를 돌려준다(실행 취소를 위해 원본은 그대로).
 */
class VStroke(
    val pts: FloatArray,
    val color: Int,
    val size: Float,
    val opacity: Float,
    val type: BrushType,
    val usePressure: Boolean,
) {
    val count get() = pts.size / 3

    fun bounds(): RectF {
        val r = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        for (i in 0 until count) {
            val x = pts[i * 3]; val y = pts[i * 3 + 1]
            r.left = min(r.left, x); r.top = min(r.top, y); r.right = max(r.right, x); r.bottom = max(r.bottom, y)
        }
        val pad = size / 2f + 2f
        r.inset(-pad, -pad)
        return r
    }

    fun translated(dx: Float, dy: Float): VStroke {
        val p = pts.copyOf()
        for (i in 0 until count) { p[i * 3] += dx; p[i * 3 + 1] += dy }
        return VStroke(p, color, size, opacity, type, usePressure)
    }

    fun scaled(s: Float, cx: Float, cy: Float): VStroke {
        val p = pts.copyOf()
        for (i in 0 until count) {
            p[i * 3] = cx + (p[i * 3] - cx) * s
            p[i * 3 + 1] = cy + (p[i * 3 + 1] - cy) * s
        }
        return VStroke(p, color, max(0.5f, size * s), opacity, type, usePressure)
    }

    fun mirroredX(cx: Float): VStroke {
        val p = pts.copyOf()
        for (i in 0 until count) p[i * 3] = 2 * cx - p[i * 3]
        return VStroke(p, color, size, opacity, type, usePressure)
    }

    fun withColor(c: Int) = VStroke(pts, c, size, opacity, type, usePressure)
    fun withSize(s: Float) = VStroke(pts, color, s, opacity, type, usePressure)

    /** (x, y)에서 선까지의 가장 가까운 거리 */
    fun distanceTo(x: Float, y: Float): Float {
        var best = Float.MAX_VALUE
        if (count == 1) return hypot(x - pts[0], y - pts[1])
        for (i in 0 until count - 1) {
            val ax = pts[i * 3]; val ay = pts[i * 3 + 1]
            val bx = pts[i * 3 + 3]; val by = pts[i * 3 + 4]
            val dx = bx - ax; val dy = by - ay
            val l2 = dx * dx + dy * dy
            val t = if (l2 < 1e-6f) 0f else (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0f, 1f)
            best = min(best, hypot(x - (ax + dx * t), y - (ay + dy * t)))
        }
        return best
    }

    fun toJson(): JSONObject = JSONObject().apply {
        val a = JSONArray()
        for (v in pts) a.put(Math.round(v * 100) / 100.0)
        put("p", a); put("c", color); put("s", size.toDouble()); put("o", opacity.toDouble())
        put("t", type.name); put("pr", usePressure)
    }

    companion object {
        fun fromJson(o: JSONObject): VStroke {
            val a = o.getJSONArray("p")
            val p = FloatArray(a.length()) { a.getDouble(it).toFloat() }
            val t = try { BrushType.valueOf(o.optString("t", "PEN")) } catch (e: Exception) { BrushType.PEN }
            return VStroke(p, o.optInt("c"), o.optDouble("s", 8.0).toFloat(), o.optDouble("o", 1.0).toFloat(), t, o.optBoolean("pr", true))
        }

        fun listToJson(list: List<VStroke>): JSONArray = JSONArray().apply { for (s in list) put(s.toJson()) }
        fun listFromJson(a: JSONArray): MutableList<VStroke> = MutableList(a.length()) { fromJson(a.getJSONObject(it)) }
    }
}

/** 벡터 선들을 레이어 비트맵에 그려 넣는다 (브러시 도장 간격 방식은 일반 획과 같음) */
object VectorRenderer {
    private val dab = DabPainter()

    fun renderAll(target: Bitmap, strokes: List<VStroke>) {
        target.eraseColor(0)
        val c = Canvas(target)
        for (s in strokes) renderStroke(c, s, target.width, target.height)
    }

    fun renderStroke(c: Canvas, s: VStroke, w: Int, h: Int) {
        if (s.count == 0) return
        if (s.opacity >= 0.999f) {
            replay(c, s, 0f, 0f)
            return
        }
        // 선 하나 안에서는 겹쳐도 진해지지 않도록 따로 그린 뒤 불투명도를 한 번만 적용
        val b = s.bounds()
        if (!b.intersect(0f, 0f, w.toFloat(), h.toFloat())) return
        val bw = max(1, b.width().toInt() + 2); val bh = max(1, b.height().toInt() + 2)
        val tmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        replay(Canvas(tmp), s, -b.left, -b.top)
        val p = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = (s.opacity * 255).toInt().coerceIn(0, 255) }
        c.drawBitmap(tmp, b.left, b.top, p)
        tmp.recycle()
    }

    private fun diameter(s: VStroke, p: Float): Float =
        if (!s.usePressure) s.size else s.size * (s.type.minRatio + (1f - s.type.minRatio) * p)

    private fun replay(c: Canvas, s: VStroke, ox: Float, oy: Float) {
        val pts = s.pts
        val flow = s.type.flow
        var lx = pts[0] + ox; var ly = pts[1] + oy; var lp = pts[2]
        dab.dab(c, s.type, -1, lx, ly, diameter(s, lp), s.color, flow)
        var leftover = 0f
        for (i in 1 until s.count) {
            val x = pts[i * 3] + ox; val y = pts[i * 3 + 1] + oy; val p = pts[i * 3 + 2]
            val dx = x - lx; val dy = y - ly
            val dist = hypot(dx, dy)
            if (dist < 0.01f) { lp = p; continue }
            var pos = max(0.4f, diameter(s, lp) * s.type.spacing) - leftover
            var last = -leftover
            while (pos <= dist) {
                val f = pos / dist
                val pp = lp + (p - lp) * f
                dab.dab(c, s.type, -1, lx + dx * f, ly + dy * f, diameter(s, pp), s.color, flow)
                last = pos
                pos += max(0.4f, diameter(s, pp) * s.type.spacing)
            }
            leftover = dist - last
            lx = x; ly = y; lp = p
        }
    }
}
