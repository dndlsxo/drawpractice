package com.drawpractice.app

import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/** 픽셀 배열(ARGB, 프리멀티플라이 아님)을 제자리에서 바꾸는 연산. 알파는 유지한다. */
fun interface PixelOp {
    fun apply(px: IntArray, n: Int)
}

/** 보정 종류. 모두 필터(그림에 바로 적용)와 조정 레이어(나중에 바꿀 수 있음) 두 가지로 쓸 수 있다. */
enum class AdjType(val label: String) {
    CURVES("톤 커브"),
    LEVELS("레벨 보정"),
    GRADIENT_MAP("그라데이션 맵"),
    REPLACE_COLOR("색 바꾸기"),
    HSL("색조·채도·명도"),
    BRIGHT_CONTRAST("밝기·대비"),
}

class Adjustment(val type: AdjType, val params: JSONObject) {
    fun copy() = Adjustment(type, JSONObject(params.toString()))
    fun toJson(): JSONObject = JSONObject().put("type", type.name).put("params", JSONObject(params.toString()))

    private var cacheKey: String? = null
    private var cacheOp: PixelOp? = null

    /** 설정값으로 만든 픽셀 연산 (설정이 바뀌지 않았으면 재사용) */
    fun op(): PixelOp {
        val key = params.toString()
        val c = cacheOp
        if (c != null && key == cacheKey) return c
        val o = Adjust.compile(this)
        cacheKey = key; cacheOp = o
        return o
    }

    override fun equals(other: Any?): Boolean =
        other is Adjustment && other.type == type && other.params.toString() == params.toString()

    override fun hashCode(): Int = type.hashCode() * 31 + params.toString().hashCode()

    companion object {
        fun fromJson(o: JSONObject): Adjustment? = try {
            Adjustment(AdjType.valueOf(o.getString("type")), o.optJSONObject("params") ?: JSONObject())
        } catch (e: Exception) { null }

        fun default(t: AdjType): Adjustment {
            val p = JSONObject()
            when (t) {
                AdjType.CURVES -> {
                    val id = JSONArray().put(JSONArray().put(0).put(0)).put(JSONArray().put(255).put(255))
                    p.put("rgb", id); p.put("r", JSONArray(id.toString())); p.put("g", JSONArray(id.toString())); p.put("b", JSONArray(id.toString()))
                }
                AdjType.LEVELS -> {
                    p.put("inBlack", 0); p.put("inWhite", 255); p.put("gamma", 1.0)
                    p.put("outBlack", 0); p.put("outWhite", 255); p.put("channel", "rgb")
                }
                AdjType.GRADIENT_MAP -> p.put("stops", Adjust.gradientPresets[0].second)
                AdjType.REPLACE_COLOR -> {
                    p.put("from", 0xFFFF0000.toInt()); p.put("to", 0xFF0000FF.toInt())
                    p.put("tolerance", 30); p.put("soft", 30)
                }
                AdjType.HSL -> { p.put("hue", 0); p.put("sat", 0); p.put("light", 0) }
                AdjType.BRIGHT_CONTRAST -> { p.put("brightness", 0); p.put("contrast", 0) }
            }
            return Adjustment(t, p)
        }
    }
}

object Adjust {

    val gradientPresets: List<Pair<String, JSONArray>> = listOf(
        "흑백" to stops(0f to 0xFF000000.toInt(), 1f to 0xFFFFFFFF.toInt()),
        "세피아" to stops(0f to 0xFF1E120A.toInt(), 0.5f to 0xFF8C5A32.toInt(), 1f to 0xFFF5E6C8.toInt()),
        "노을" to stops(0f to 0xFF1B0B3A.toInt(), 0.4f to 0xFFB2304A.toInt(), 0.75f to 0xFFF28C38.toInt(), 1f to 0xFFFFF0B0.toInt()),
        "청록·주황" to stops(0f to 0xFF0B2A3A.toInt(), 0.5f to 0xFF3C8C8C.toInt(), 1f to 0xFFFFC27A.toInt()),
        "밤하늘" to stops(0f to 0xFF02030F.toInt(), 0.6f to 0xFF27306E.toInt(), 1f to 0xFFB9D4FF.toInt()),
    )

    private fun stops(vararg s: Pair<Float, Int>): JSONArray {
        val a = JSONArray()
        for ((p, c) in s) a.put(JSONArray().put(p.toDouble()).put(c))
        return a
    }

    fun compile(a: Adjustment): PixelOp {
        val p = a.params
        return when (a.type) {
            AdjType.CURVES -> {
                val m = curveLut(points(p.optJSONArray("rgb")))
                val r = curveLut(points(p.optJSONArray("r")))
                val g = curveLut(points(p.optJSONArray("g")))
                val b = curveLut(points(p.optJSONArray("b")))
                lutOp(IntArray(256) { m[r[it]] }, IntArray(256) { m[g[it]] }, IntArray(256) { m[b[it]] })
            }
            AdjType.LEVELS -> {
                val lut = levelsLut(
                    p.optInt("inBlack", 0), p.optInt("inWhite", 255), p.optDouble("gamma", 1.0).toFloat(),
                    p.optInt("outBlack", 0), p.optInt("outWhite", 255),
                )
                val id = IntArray(256) { it }
                when (p.optString("channel", "rgb")) {
                    "r" -> lutOp(lut, id, id)
                    "g" -> lutOp(id, lut, id)
                    "b" -> lutOp(id, id, lut)
                    else -> lutOp(lut, lut, lut)
                }
            }
            AdjType.GRADIENT_MAP -> {
                val map = gradientLut(p.optJSONArray("stops") ?: gradientPresets[0].second)
                PixelOp { px, n ->
                    for (i in 0 until n) {
                        val c = px[i]
                        val l = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                        px[i] = (c and 0xFF000000.toInt()) or (map[l] and 0xFFFFFF)
                    }
                }
            }
            AdjType.REPLACE_COLOR -> replaceColorOp(
                p.optInt("from"), p.optInt("to"), p.optInt("tolerance", 30), p.optInt("soft", 30),
            )
            AdjType.HSL -> hslOp(p.optInt("hue", 0), p.optInt("sat", 0), p.optInt("light", 0))
            AdjType.BRIGHT_CONTRAST -> {
                val br = p.optInt("brightness", 0) * 255f / 200f
                val ct = p.optInt("contrast", 0) / 100f
                val k = if (ct >= 0) 1f / max(0.01f, 1f - ct * 0.99f) else 1f + ct
                val lut = IntArray(256) { (((it - 127.5f) * k + 127.5f + br).toInt()).coerceIn(0, 255) }
                lutOp(lut, lut, lut)
            }
        }
    }

    private fun lutOp(r: IntArray, g: IntArray, b: IntArray) = PixelOp { px, n ->
        for (i in 0 until n) {
            val c = px[i]
            px[i] = (c and 0xFF000000.toInt()) or (r[(c shr 16) and 0xFF] shl 16) or (g[(c shr 8) and 0xFF] shl 8) or b[c and 0xFF]
        }
    }

    fun points(a: JSONArray?): List<Pair<Float, Float>> {
        if (a == null || a.length() < 2) return listOf(0f to 0f, 255f to 255f)
        val out = ArrayList<Pair<Float, Float>>()
        for (i in 0 until a.length()) {
            val p = a.getJSONArray(i)
            out.add(p.getDouble(0).toFloat() to p.getDouble(1).toFloat())
        }
        return out.sortedBy { it.first }
    }

    /** 단조 3차 보간(Fritsch–Carlson)으로 0..255 → 0..255 표를 만든다 */
    fun curveLut(ptsIn: List<Pair<Float, Float>>): IntArray {
        val pts = ptsIn.sortedBy { it.first }.distinctBy { it.first.toInt() }
        val n = pts.size
        val lut = IntArray(256)
        if (n < 2) { for (i in 0..255) lut[i] = i; return lut }
        val xs = FloatArray(n) { pts[it].first }
        val ys = FloatArray(n) { pts[it].second }
        val d = FloatArray(n - 1) { (ys[it + 1] - ys[it]) / max(1e-3f, xs[it + 1] - xs[it]) }
        val m = FloatArray(n)
        m[0] = d[0]; m[n - 1] = d[n - 2]
        for (i in 1 until n - 1) m[i] = if (d[i - 1] * d[i] <= 0) 0f else (d[i - 1] + d[i]) / 2f
        for (i in 0 until n - 1) {
            if (d[i] == 0f) { m[i] = 0f; m[i + 1] = 0f; continue }
            val a = m[i] / d[i]; val b = m[i + 1] / d[i]
            val s = a * a + b * b
            if (s > 9f) { val t = 3f / kotlin.math.sqrt(s); m[i] = t * a * d[i]; m[i + 1] = t * b * d[i] }
        }
        for (x in 0..255) {
            val fx = x.toFloat()
            val y = when {
                fx <= xs[0] -> ys[0]
                fx >= xs[n - 1] -> ys[n - 1]
                else -> {
                    var k = 0
                    while (k < n - 2 && fx > xs[k + 1]) k++
                    val h = xs[k + 1] - xs[k]
                    val t = (fx - xs[k]) / h
                    val t2 = t * t; val t3 = t2 * t
                    (2 * t3 - 3 * t2 + 1) * ys[k] + (t3 - 2 * t2 + t) * h * m[k] +
                        (-2 * t3 + 3 * t2) * ys[k + 1] + (t3 - t2) * h * m[k + 1]
                }
            }
            lut[x] = (y + 0.5f).toInt().coerceIn(0, 255)
        }
        return lut
    }

    fun levelsLut(inB: Int, inW: Int, gamma: Float, outB: Int, outW: Int): IntArray {
        val lo = inB.coerceIn(0, 254); val hi = inW.coerceIn(lo + 1, 255)
        val g = gamma.coerceIn(0.1f, 9.99f)
        return IntArray(256) {
            var t = ((it - lo).toFloat() / (hi - lo)).coerceIn(0f, 1f)
            t = t.pow(1f / g)
            (outB + t * (outW - outB) + 0.5f).toInt().coerceIn(0, 255)
        }
    }

    fun gradientLut(stops: JSONArray): IntArray {
        val s = ArrayList<Pair<Float, Int>>()
        for (i in 0 until stops.length()) {
            val o = stops.getJSONArray(i)
            s.add(o.getDouble(0).toFloat().coerceIn(0f, 1f) to o.getInt(1))
        }
        s.sortBy { it.first }
        if (s.isEmpty()) s.add(0f to 0xFF000000.toInt())
        return IntArray(256) { i ->
            val t = i / 255f
            when {
                t <= s.first().first -> s.first().second
                t >= s.last().first -> s.last().second
                else -> {
                    var k = 0
                    while (k < s.size - 2 && t > s[k + 1].first) k++
                    val (p0, c0) = s[k]; val (p1, c1) = s[k + 1]
                    lerpColor(c0, c1, ((t - p0) / max(1e-4f, p1 - p0)).coerceIn(0f, 1f))
                }
            }
        }
    }

    fun lerpColor(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = (((a shr s) and 0xFF) + (((b shr s) and 0xFF) - ((a shr s) and 0xFF)) * t).toInt().coerceIn(0, 255)
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    // ---------- HSV (빠른 버전) ----------
    /** out: h(0..360), s(0..1), v(0..1) */
    fun rgbToHsv(r: Int, g: Int, b: Int, out: FloatArray) {
        val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
        val d = (mx - mn).toFloat()
        var h = 0f
        if (d > 0f) {
            h = when (mx) {
                r -> 60f * (((g - b) / d) % 6f)
                g -> 60f * ((b - r) / d + 2f)
                else -> 60f * ((r - g) / d + 4f)
            }
            if (h < 0f) h += 360f
        }
        out[0] = h
        out[1] = if (mx == 0) 0f else d / mx
        out[2] = mx / 255f
    }

    fun hsvToRgb(h0: Float, s: Float, v: Float): Int {
        val h = ((h0 % 360f) + 360f) % 360f
        val c = v * s
        val x = c * (1 - abs((h / 60f) % 2f - 1))
        val m = v - c
        val (r, g, b) = when {
            h < 60 -> Triple(c, x, 0f)
            h < 120 -> Triple(x, c, 0f)
            h < 180 -> Triple(0f, c, x)
            h < 240 -> Triple(0f, x, c)
            h < 300 -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return (((r + m) * 255f + 0.5f).toInt().coerceIn(0, 255) shl 16) or
            (((g + m) * 255f + 0.5f).toInt().coerceIn(0, 255) shl 8) or
            ((b + m) * 255f + 0.5f).toInt().coerceIn(0, 255)
    }

    private fun hslOp(hue: Int, sat: Int, light: Int) = PixelOp { px, n ->
        val hsv = FloatArray(3)
        val sk = 1f + sat / 100f
        val lk = light / 100f
        for (i in 0 until n) {
            val c = px[i]
            if ((c ushr 24) == 0) continue
            rgbToHsv((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF, hsv)
            var rgb = hsvToRgb(hsv[0] + hue, (hsv[1] * sk).coerceIn(0f, 1f), hsv[2])
            if (lk != 0f) rgb = lerpColor(rgb or 0xFF000000.toInt(), if (lk > 0) -1 else 0xFF000000.toInt(), abs(lk)) and 0xFFFFFF
            px[i] = (c and 0xFF000000.toInt()) or (rgb and 0xFFFFFF)
        }
    }

    private fun replaceColorOp(from: Int, to: Int, tolerance: Int, soft: Int): PixelOp {
        val fh = FloatArray(3); val th = FloatArray(3)
        rgbToHsv((from shr 16) and 0xFF, (from shr 8) and 0xFF, from and 0xFF, fh)
        rgbToHsv((to shr 16) and 0xFF, (to shr 8) and 0xFF, to and 0xFF, th)
        val tol = tolerance / 100f * 255f
        val sft = max(1f, soft / 100f * 255f)
        val dh = th[0] - fh[0]
        val sk = if (fh[1] > 0.02f) th[1] / fh[1] else 1f
        val sAdd = if (fh[1] <= 0.02f) th[1] else 0f
        val vk = if (fh[2] > 0.02f) th[2] / fh[2] else 1f
        val fr = (from shr 16) and 0xFF; val fg = (from shr 8) and 0xFF; val fb = from and 0xFF
        // 유채색이면 '색조'로 고른다 → 같은 색의 밝은/어두운 명암까지 함께 바뀜
        val byHue = fh[1] > 0.15f
        return PixelOp { px, n ->
            val hsv = FloatArray(3)
            for (i in 0 until n) {
                val c = px[i]
                if ((c ushr 24) == 0) continue
                val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
                rgbToHsv(r, g, b, hsv)
                val dist = if (byHue) {
                    if (hsv[1] < 0.08f || hsv[2] < 0.06f) 999f
                    else {
                        var dh0 = abs(hsv[0] - fh[0]); if (dh0 > 180f) dh0 = 360f - dh0
                        dh0 / 180f * 255f + abs(hsv[1] - fh[1]) * 60f
                    }
                } else max(abs(r - fr), max(abs(g - fg), abs(b - fb))).toFloat()
                val w = when {
                    dist <= tol -> 1f
                    dist >= tol + sft -> 0f
                    else -> 1f - (dist - tol) / sft
                }
                if (w <= 0f) continue
                val nc = hsvToRgb(hsv[0] + dh, (hsv[1] * sk + sAdd).coerceIn(0f, 1f), (hsv[2] * vk).coerceIn(0f, 1f))
                val mixed = if (w >= 1f) nc else lerpColor(c or 0xFF000000.toInt(), nc or 0xFF000000.toInt(), w)
                px[i] = (c and 0xFF000000.toInt()) or (mixed and 0xFFFFFF)
            }
        }
    }

    /** 비트맵 전체에 연산 적용. opacity < 1 이면 원본과 섞는다. */
    fun applyToBitmap(bmp: Bitmap, op: PixelOp, opacity: Float = 1f) {
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        if (opacity >= 0.999f) {
            op.apply(px, px.size)
        } else {
            val orig = px.copyOf()
            op.apply(px, px.size)
            for (i in px.indices) px[i] = (orig[i] and 0xFF000000.toInt()) or (lerpColor(orig[i], px[i], opacity) and 0xFFFFFF)
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
    }

    // ---------- 구름 필터 ----------

    /**
     * 프랙탈 노이즈 구름을 만든다. scale = 큰 덩어리 크기(픽셀), detail = 겹치는 단계 수.
     * 결과는 colorA(어두운 곳) ~ colorB(밝은 곳) 사이 색.
     */
    fun clouds(w: Int, h: Int, scale: Float, detail: Int, seed: Int, colorA: Int, colorB: Int): IntArray {
        val g = 256
        val rnd = Random(seed)
        val grid = FloatArray(g * g) { rnd.nextFloat() }
        fun noise(x: Float, y: Float): Float {
            val xi = floor(x).toInt(); val yi = floor(y).toInt()
            val tx = x - xi; val ty = y - yi
            val sx = tx * tx * (3 - 2 * tx); val sy = ty * ty * (3 - 2 * ty)
            val x0 = xi and (g - 1); val y0 = yi and (g - 1)
            val x1 = (x0 + 1) and (g - 1); val y1 = (y0 + 1) and (g - 1)
            val a = grid[y0 * g + x0]; val b = grid[y0 * g + x1]
            val c = grid[y1 * g + x0]; val d = grid[y1 * g + x1]
            val top = a + (b - a) * sx; val bot = c + (d - c) * sx
            return top + (bot - top) * sy
        }
        val octaves = detail.coerceIn(1, 8)
        var norm = 0f; var amp = 1f
        for (o in 0 until octaves) { norm += amp; amp *= 0.5f }
        val lut = IntArray(256) { lerpColor(colorA, colorB, it / 255f) }
        val out = IntArray(w * h)
        val inv = 1f / max(4f, scale)
        for (y in 0 until h) for (x in 0 until w) {
            var v = 0f; var a = 1f; var f = inv
            for (o in 0 until octaves) {
                v += noise(x * f + o * 17.3f, y * f + o * 31.7f) * a
                a *= 0.5f; f *= 2f
            }
            out[y * w + x] = lut[((v / norm) * 255f).toInt().coerceIn(0, 255)]
        }
        return out
    }
}
