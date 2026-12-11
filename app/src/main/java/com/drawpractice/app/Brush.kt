package com.drawpractice.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

// 도장(브러시 끝) 모양
const val STAMP_NONE = 0      // 딱딱한 원(타원)
const val STAMP_SOFT = 1      // 부드러운 원
const val STAMP_PENCIL = 2    // 연필 결
const val STAMP_CHARCOAL = 3  // 목탄·파스텔 거친 결
const val STAMP_CRAYON = 4    // 크레용·색연필 듬성한 결
const val STAMP_BRISTLE = 5   // 붓털 줄무늬
const val STAMP_WET = 6       // 수채화 (가장자리가 진함)
const val STAMP_STAR = 7
const val STAMP_HEART = 8
const val STAMP_SPARKLE = 9
const val STAMP_GRASS = 10
const val STAMP_SQUARE = 11

/**
 * 브러시 설정.
 * flow = 도장 하나의 진하기, spacing = 지름 대비 도장 간격, minRatio = 필압 0일 때 굵기 비율,
 * scatter = 흩뿌림(지름 배수), sizeJitter/angleJitter = 크기·각도 흔들림(0~1),
 * followStroke = 그리는 방향으로 도장 회전, angle = 기본 각도(도), aspect = 납작함(1=원),
 * count = 간격마다 찍는 도장 수, dotScale = 도장 크기 배율(스프레이 점), smudge = 손가락(문지르기)
 */
class BrushType(
    val id: String,
    val label: String,
    val category: String,
    val stamp: Int,
    val flow: Float,
    val spacing: Float,
    val minRatio: Float,
    val pressureOpacity: Boolean = false,
    val scatter: Float = 0f,
    val sizeJitter: Float = 0f,
    val angleJitter: Float = 0f,
    val followStroke: Boolean = false,
    val angle: Float = 0f,
    val aspect: Float = 1f,
    val count: Int = 1,
    val dotScale: Float = 1f,
    val smudge: Boolean = false,
    val custom: Boolean = false,
) {
    val name: String get() = id

    /** 실제 그려지는 최대 반경 / (지름/2) */
    val reach: Float get() = max(dotScale, 1f) + scatter * 2f

    fun copy(
        id: String = this.id, label: String = this.label, category: String = this.category, stamp: Int = this.stamp,
        flow: Float = this.flow, spacing: Float = this.spacing, minRatio: Float = this.minRatio,
        pressureOpacity: Boolean = this.pressureOpacity, scatter: Float = this.scatter, sizeJitter: Float = this.sizeJitter,
        angleJitter: Float = this.angleJitter, followStroke: Boolean = this.followStroke, angle: Float = this.angle,
        aspect: Float = this.aspect, count: Int = this.count, dotScale: Float = this.dotScale,
        smudge: Boolean = this.smudge, custom: Boolean = this.custom,
    ) = BrushType(id, label, category, stamp, flow, spacing, minRatio, pressureOpacity, scatter, sizeJitter,
        angleJitter, followStroke, angle, aspect, count, dotScale, smudge, custom)

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("label", label); put("category", category); put("stamp", stamp)
        put("flow", flow.toDouble()); put("spacing", spacing.toDouble()); put("minRatio", minRatio.toDouble())
        put("pressureOpacity", pressureOpacity); put("scatter", scatter.toDouble()); put("sizeJitter", sizeJitter.toDouble())
        put("angleJitter", angleJitter.toDouble()); put("followStroke", followStroke); put("angle", angle.toDouble())
        put("aspect", aspect.toDouble()); put("count", count); put("dotScale", dotScale.toDouble()); put("smudge", smudge)
    }

    override fun equals(other: Any?) = other is BrushType && other.id == id
    override fun hashCode() = id.hashCode()

    companion object {
        private fun f(o: JSONObject, k: String, d: Float) = o.optDouble(k, d.toDouble()).toFloat()

        fun fromJson(o: JSONObject) = BrushType(
            o.getString("id"), o.optString("label", "내 브러시"), "내 브러시", o.optInt("stamp", 0),
            f(o, "flow", 1f), f(o, "spacing", 0.08f), f(o, "minRatio", 0.2f), o.optBoolean("pressureOpacity", false),
            f(o, "scatter", 0f), f(o, "sizeJitter", 0f), f(o, "angleJitter", 0f), o.optBoolean("followStroke", false),
            f(o, "angle", 0f), f(o, "aspect", 1f), o.optInt("count", 1), f(o, "dotScale", 1f),
            o.optBoolean("smudge", false), custom = true,
        )

        // ---------- 기본 브러시 ----------
        private const val PENS = "펜"
        private const val PENCILS = "연필·드로잉"
        private const val PAINT = "페인트"
        private const val FX = "효과·스탬프"

        val PEN = BrushType("PEN", "펜 (G펜)", PENS, STAMP_NONE, 1f, 0.06f, 0.12f)
        val DIP = BrushType("DIP", "딥펜", PENS, STAMP_NONE, 1f, 0.05f, 0.02f)
        val MARKER = BrushType("MARKER", "마커", PENS, STAMP_NONE, 1f, 0.06f, 1f)
        val FINELINER = BrushType("FINELINER", "라이너 (고정 굵기)", PENS, STAMP_NONE, 1f, 0.05f, 1f)
        val BRUSHPEN = BrushType("BRUSHPEN", "붓펜", PENS, STAMP_NONE, 1f, 0.04f, 0.04f, aspect = 0.75f, followStroke = true)
        val CALLI = BrushType("CALLI", "캘리그라피 펜", PENS, STAMP_NONE, 1f, 0.03f, 0.6f, angle = 45f, aspect = 0.22f)
        val BALLPOINT = BrushType("BALLPOINT", "볼펜", PENS, STAMP_NONE, 0.9f, 0.08f, 0.6f, pressureOpacity = true)
        val SOFT = BrushType("SOFT", "부드러운 펜", PENS, STAMP_SOFT, 0.5f, 0.10f, 0.2f)
        val CHISEL = BrushType("CHISEL", "형광펜", PENS, STAMP_SQUARE, 1f, 0.05f, 1f, aspect = 0.35f, angle = 90f)

        val PENCIL = BrushType("PENCIL", "연필", PENCILS, STAMP_PENCIL, 0.55f, 0.12f, 0.35f)
        val PENCIL_HB = BrushType("PENCIL_HB", "HB 연필 (밑그림)", PENCILS, STAMP_PENCIL, 0.35f, 0.12f, 0.5f, pressureOpacity = true)
        val PENCIL_4B = BrushType("PENCIL_4B", "4B 연필 (진하게)", PENCILS, STAMP_PENCIL, 0.8f, 0.1f, 0.3f, pressureOpacity = true)
        val COLOR_PENCIL = BrushType("COLOR_PENCIL", "색연필", PENCILS, STAMP_CRAYON, 0.6f, 0.12f, 0.5f, pressureOpacity = true, angleJitter = 1f)
        val CHARCOAL = BrushType("CHARCOAL", "목탄", PENCILS, STAMP_CHARCOAL, 0.5f, 0.1f, 0.4f, pressureOpacity = true, angleJitter = 1f)
        val CRAYON = BrushType("CRAYON", "크레용", PENCILS, STAMP_CRAYON, 0.85f, 0.1f, 0.7f, angleJitter = 1f)
        val PASTEL = BrushType("PASTEL", "파스텔", PENCILS, STAMP_CHARCOAL, 0.3f, 0.15f, 0.6f, sizeJitter = 0.2f, angleJitter = 1f)
        val SKETCH = BrushType("SKETCH", "스케치 (가는 결)", PENCILS, STAMP_PENCIL, 0.4f, 0.1f, 0.1f, pressureOpacity = true)

        val AIRBRUSH = BrushType("AIRBRUSH", "에어브러시", PAINT, STAMP_SOFT, 0.10f, 0.12f, 0.5f)
        val SOFTBRUSH = BrushType("SOFTBRUSH", "부드러운 브러시 (명암)", PAINT, STAMP_SOFT, 0.3f, 0.1f, 0.3f, pressureOpacity = true)
        val WATERCOLOR = BrushType("WATERCOLOR", "수채화", PAINT, STAMP_WET, 0.22f, 0.1f, 0.4f, pressureOpacity = true, sizeJitter = 0.1f)
        val OIL = BrushType("OIL", "유화 붓", PAINT, STAMP_BRISTLE, 0.9f, 0.05f, 0.3f, followStroke = true)
        val FLAT = BrushType("FLAT", "평붓", PAINT, STAMP_NONE, 0.85f, 0.03f, 0.5f, followStroke = true, angle = 90f, aspect = 0.3f)
        val GOUACHE = BrushType("GOUACHE", "과슈 (불투명 물감)", PAINT, STAMP_NONE, 0.85f, 0.06f, 0.4f, aspect = 0.85f, angleJitter = 0.3f, sizeJitter = 0.1f)
        val HAIR = BrushType("HAIR", "머리카락 결", PAINT, STAMP_BRISTLE, 0.5f, 0.05f, 0.1f, pressureOpacity = true, followStroke = true)
        val SMUDGE = BrushType("SMUDGE", "손가락 (문지르기)", PAINT, STAMP_SOFT, 0.6f, 0.15f, 0.5f, smudge = true)

        val SPRAY = BrushType("SPRAY", "스프레이", FX, STAMP_NONE, 0.9f, 0.3f, 0.6f, scatter = 1f, sizeJitter = 0.5f, count = 8, dotScale = 0.08f)
        val SPLATTER = BrushType("SPLATTER", "물감 튀기기", FX, STAMP_NONE, 0.95f, 0.6f, 0.6f, scatter = 1.4f, sizeJitter = 0.8f, count = 3, dotScale = 0.25f)
        val STIPPLE = BrushType("STIPPLE", "점묘", FX, STAMP_NONE, 1f, 0.8f, 0.8f, scatter = 0.8f, count = 2, dotScale = 0.15f)
        val STAR = BrushType("STAR", "별 스탬프", FX, STAMP_STAR, 1f, 1.2f, 0.6f, scatter = 0.3f, sizeJitter = 0.3f, angleJitter = 0.3f)
        val HEART = BrushType("HEART", "하트 스탬프", FX, STAMP_HEART, 1f, 1.2f, 0.6f, scatter = 0.3f, sizeJitter = 0.3f, angleJitter = 0.2f)
        val SPARKLE = BrushType("SPARKLE", "반짝이", FX, STAMP_SPARKLE, 1f, 0.9f, 0.6f, scatter = 1.2f, sizeJitter = 0.7f, angleJitter = 0.2f)
        val GRASS = BrushType("GRASS", "풀잎", FX, STAMP_GRASS, 0.9f, 0.25f, 0.6f, scatter = 0.4f, sizeJitter = 0.5f, angleJitter = 0.15f)
        val CLOUD = BrushType("CLOUD", "구름", FX, STAMP_SOFT, 0.25f, 0.2f, 0.6f, scatter = 0.6f, sizeJitter = 0.5f, count = 2)

        val builtins: List<BrushType> = listOf(
            PEN, DIP, MARKER, FINELINER, BRUSHPEN, CALLI, BALLPOINT, SOFT, CHISEL,
            PENCIL, PENCIL_HB, PENCIL_4B, COLOR_PENCIL, CHARCOAL, CRAYON, PASTEL, SKETCH,
            AIRBRUSH, SOFTBRUSH, WATERCOLOR, OIL, FLAT, GOUACHE, HAIR, SMUDGE,
            SPRAY, SPLATTER, STIPPLE, STAR, HEART, SPARKLE, GRASS, CLOUD,
        )

        val categories = listOf(PENS, PENCILS, PAINT, FX, "내 브러시")

        fun values(): Array<BrushType> = Brushes.all().toTypedArray()
        fun valueOf(id: String): BrushType = Brushes.byId(id) ?: throw IllegalArgumentException(id)
    }
}

/** 기본 브러시 + 직접 만든 브러시('내 브러시') 관리 */
object Brushes {
    private val customs = mutableListOf<BrushType>()
    private var loaded = false

    fun all(): List<BrushType> = BrushType.builtins + customs
    fun byId(id: String): BrushType? = all().firstOrNull { it.id == id }
    fun customs(): List<BrushType> = customs.toList()

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        customs.clear()
        try {
            val a = JSONArray(Prefs(ctx).str("customBrushes", "[]"))
            for (i in 0 until a.length()) customs.add(BrushType.fromJson(a.getJSONObject(i)))
        } catch (_: Exception) {
        }
    }

    private fun save(ctx: Context) {
        val a = JSONArray()
        for (b in customs) a.put(b.toJson())
        Prefs(ctx).put("customBrushes", a.toString())
    }

    /** 같은 id가 있으면 덮어쓰고, 없으면 추가 */
    fun putCustom(ctx: Context, b: BrushType) {
        load(ctx)
        val i = customs.indexOfFirst { it.id == b.id }
        if (i >= 0) customs[i] = b else customs.add(b)
        save(ctx)
    }

    fun deleteCustom(ctx: Context, id: String) {
        load(ctx)
        customs.removeAll { it.id == id }
        save(ctx)
    }
}

object Stamps {
    private const val S = 128

    private fun alpha8(n: Int, f: (x: Float, y: Float, rnd: Random) -> Float, seed: Int = 1): Bitmap {
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ALPHA_8)
        val px = ByteArray(n * n)
        val rnd = Random(seed)
        val c = (n - 1) / 2f
        for (y in 0 until n) for (x in 0 until n) {
            val a = f((x - c) / c, (y - c) / c, rnd).coerceIn(0f, 1f)
            px[y * n + x] = (a * 255f).toInt().toByte()
        }
        b.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(px))
        return b
    }

    private fun shape(n: Int, draw: (Canvas, Paint, Float) -> Unit): Bitmap {
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ALPHA_8)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        draw(c, p, n.toFloat())
        return b
    }

    private fun smooth(t: Float) = t * t * (3f - 2f * t)

    /** 가장자리로 갈수록 흐려지는 원 (ALPHA_8 → 그릴 때 Paint 색이 쓰임) */
    val soft: Bitmap by lazy {
        alpha8(S, { x, y, _ -> val d = sqrt(x * x + y * y); if (d >= 1f) 0f else smooth(1f - d) })
    }

    val pencil: Array<Bitmap> by lazy {
        Array(4) { seed ->
            alpha8(64, { x, y, r ->
                val d = sqrt(x * x + y * y)
                if (d >= 1f) 0f else (if (d > 0.8f) (1f - d) / 0.2f else 1f) * (0.25f + 0.75f * r.nextFloat())
            }, seed * 7919 + 13)
        }
    }

    val charcoal: Array<Bitmap> by lazy {
        Array(4) { seed ->
            val blot = Random(seed + 99)
            val holes = List(10) { Triple(blot.nextFloat() * 2 - 1, blot.nextFloat() * 2 - 1, 0.1f + blot.nextFloat() * 0.25f) }
            alpha8(64, { x, y, r ->
                val d = sqrt(x * x + y * y)
                val edge = 0.75f + 0.25f * sin(atan2(y, x) * 5f + seed)
                if (d >= edge) 0f else {
                    var a = 0.35f + 0.65f * r.nextFloat()
                    for ((hx, hy, hr) in holes) if (hypot(x - hx, y - hy) < hr) a *= 0.35f
                    a
                }
            }, seed * 31 + 7)
        }
    }

    val crayon: Array<Bitmap> by lazy {
        Array(4) { seed ->
            alpha8(64, { x, y, r ->
                val d = sqrt(x * x + y * y)
                if (d >= 0.95f) 0f else if (r.nextFloat() < 0.45f) 0f else 0.6f + 0.4f * r.nextFloat()
            }, seed * 131 + 3)
        }
    }

    /** 가로 줄무늬 붓털: 그리는 방향으로 돌리면 결이 획을 따라감 */
    val bristle: Array<Bitmap> by lazy {
        Array(3) { seed ->
            val rnd = Random(seed + 500)
            val lines = List(14) { Pair(rnd.nextFloat() * 1.8f - 0.9f, 0.4f + rnd.nextFloat() * 0.6f) }
            alpha8(64, { x, y, _ ->
                if (x * x + y * y >= 1f) 0f else {
                    var a = 0f
                    for ((ly, la) in lines) { val dd = kotlin.math.abs(y - ly); if (dd < 0.06f) a = max(a, la * (1f - dd / 0.06f)) }
                    a * (1f - kotlin.math.abs(x) * 0.3f)
                }
            })
        }
    }

    val wet: Bitmap by lazy {
        alpha8(S, { x, y, _ ->
            val d = sqrt(x * x + y * y)
            if (d >= 1f) 0f else {
                val rim = if (d > 0.7f) smooth(1f - (d - 0.7f) / 0.3f) else 1f
                (0.45f + 0.55f * smooth(((d - 0.4f) / 0.5f).coerceIn(0f, 1f))) * rim
            }
        })
    }

    private fun starPath(cx: Float, cy: Float, ro: Float, ri: Float, n: Int): Path {
        val p = Path()
        for (i in 0 until n * 2) {
            val r = if (i % 2 == 0) ro else ri
            val a = (PI * i / n - PI / 2).toFloat()
            val x = cx + cos(a) * r; val y = cy + sin(a) * r
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        p.close()
        return p
    }

    val star: Bitmap by lazy { shape(S) { c, p, n -> c.drawPath(starPath(n / 2, n / 2, n * 0.48f, n * 0.2f, 5), p) } }
    val sparkle: Bitmap by lazy { shape(S) { c, p, n -> c.drawPath(starPath(n / 2, n / 2, n * 0.49f, n * 0.07f, 4), p) } }
    val heart: Bitmap by lazy {
        shape(S) { c, p, n ->
            val path = Path()
            path.moveTo(n * 0.5f, n * 0.9f)
            path.cubicTo(n * 0.05f, n * 0.6f, n * 0.05f, n * 0.15f, n * 0.5f, n * 0.32f)
            path.cubicTo(n * 0.95f, n * 0.15f, n * 0.95f, n * 0.6f, n * 0.5f, n * 0.9f)
            c.drawPath(path, p)
        }
    }
    val grass: Bitmap by lazy {
        shape(S) { c, p, n ->
            val path = Path()
            path.moveTo(n * 0.44f, n); path.quadTo(n * 0.45f, n * 0.4f, n * 0.58f, 0f)
            path.quadTo(n * 0.52f, n * 0.45f, n * 0.56f, n); path.close()
            c.drawPath(path, p)
        }
    }
    val square: Bitmap by lazy { shape(S) { c, p, n -> c.drawRect(n * 0.04f, n * 0.04f, n * 0.96f, n * 0.96f, p) } }
}

/** 도장 하나 찍기 (크기·각도·흩뿌림 흔들림 포함) */
class DabPainter {
    private val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stamp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()
    var rnd = Random(1)

    /**
     * diameter는 캔버스 픽셀 단위, dirDeg는 그리는 방향(도).
     * stampOverride ≥ 0 이면 브러시 모양 대신 그 모양을 씀(지우개).
     */
    fun dab(
        c: Canvas, type: BrushType, stampOverride: Int, x: Float, y: Float, diameter: Float,
        color: Int, alpha: Float, dirDeg: Float = 0f,
    ) {
        val a = (alpha.coerceIn(0f, 1f) * 255f).toInt()
        if (a <= 0) return
        val override = stampOverride >= 0
        val n = if (override) 1 else type.count.coerceIn(1, 32)
        for (k in 0 until n) {
            var d = max(diameter, 0.7f)
            var px = x; var py = y
            var ang = 0f
            var aspect = 1f
            var st = stampOverride
            if (!override) {
                st = type.stamp
                if (type.sizeJitter > 0f) d *= 1f - type.sizeJitter * rnd.nextFloat()
                if (type.scatter > 0f) {
                    val rr = diameter * type.scatter * sqrt(rnd.nextFloat())
                    val th = rnd.nextFloat() * 2f * PI.toFloat()
                    px += cos(th) * rr; py += sin(th) * rr
                }
                d = max(d * type.dotScale, 0.7f)
                ang = type.angle + (if (type.followStroke) dirDeg else 0f) +
                    (if (type.angleJitter > 0f) (rnd.nextFloat() * 2f - 1f) * 180f * type.angleJitter else 0f)
                aspect = type.aspect.coerceIn(0.05f, 1f)
            }
            val r = d / 2f
            val rotated = ang != 0f && (aspect < 1f || st != STAMP_NONE)
            if (rotated) { c.save(); c.rotate(ang, px, py) }
            if (st == STAMP_NONE) {
                circle.color = color; circle.alpha = a
                if (aspect >= 1f) c.drawCircle(px, py, r, circle)
                else c.drawOval(px - r, py - r * aspect, px + r, py + r * aspect, circle)
            } else {
                stamp.color = color; stamp.alpha = a
                dst.set(px - r, py - r * aspect, px + r, py + r * aspect)
                val bmp = when (st) {
                    STAMP_SOFT -> Stamps.soft
                    STAMP_PENCIL -> Stamps.pencil[rnd.nextInt(4)]
                    STAMP_CHARCOAL -> Stamps.charcoal[rnd.nextInt(4)]
                    STAMP_CRAYON -> Stamps.crayon[rnd.nextInt(4)]
                    STAMP_BRISTLE -> Stamps.bristle[rnd.nextInt(3)]
                    STAMP_WET -> Stamps.wet
                    STAMP_STAR -> Stamps.star
                    STAMP_HEART -> Stamps.heart
                    STAMP_SPARKLE -> Stamps.sparkle
                    STAMP_GRASS -> Stamps.grass
                    STAMP_SQUARE -> Stamps.square
                    else -> Stamps.soft
                }
                c.drawBitmap(bmp, null, dst, stamp)
            }
            if (rotated) c.restore()
        }
    }
}

/** 점 목록(x, y, 필압)으로 획 하나를 다시 그린다. 벡터 선·브러시 미리보기에 씀. */
object StrokeReplay {
    fun diameter(type: BrushType, size: Float, usePressure: Boolean, p: Float): Float =
        if (!usePressure) size else size * (type.minRatio + (1f - type.minRatio) * p)

    fun replay(c: Canvas, dab: DabPainter, type: BrushType, pts: FloatArray, size: Float, usePressure: Boolean,
               color: Int, seed: Int, ox: Float = 0f, oy: Float = 0f) {
        val count = pts.size / 3
        if (count == 0) return
        dab.rnd = Random(seed)
        fun alpha(p: Float) = if (type.pressureOpacity) type.flow * (0.15f + 0.85f * p) else type.flow
        var lx = pts[0] + ox; var ly = pts[1] + oy; var lp = pts[2]
        var dir = 0f
        dab.dab(c, type, -1, lx, ly, diameter(type, size, usePressure, lp), color, alpha(lp), dir)
        var leftover = 0f
        for (i in 1 until count) {
            val x = pts[i * 3] + ox; val y = pts[i * 3 + 1] + oy; val p = pts[i * 3 + 2]
            val dx = x - lx; val dy = y - ly
            val dist = hypot(dx, dy)
            if (dist < 0.01f) { lp = p; continue }
            dir = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
            var pos = max(0.4f, diameter(type, size, usePressure, lp) * type.spacing) - leftover
            var last = -leftover
            while (pos <= dist) {
                val f = pos / dist
                val pp = lp + (p - lp) * f
                dab.dab(c, type, -1, lx + dx * f, ly + dy * f, diameter(type, size, usePressure, pp), color, alpha(pp), dir)
                last = pos
                pos += max(0.4f, diameter(type, size, usePressure, pp) * type.spacing)
            }
            leftover = dist - last
            lx = x; ly = y; lp = p
        }
    }

    /** 브러시 고르기 창의 미리보기 (S자 곡선, 필압이 약→강→약) */
    fun preview(type: BrushType, w: Int, h: Int, color: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        b.eraseColor(0xFFFFFFFF.toInt())
        val c = Canvas(b)
        val n = 60
        val pts = FloatArray(n * 3)
        for (i in 0 until n) {
            val t = i / (n - 1f)
            pts[i * 3] = w * (0.08f + 0.84f * t)
            pts[i * 3 + 1] = h * (0.5f + 0.28f * sin(t * 2f * PI.toFloat()))
            pts[i * 3 + 2] = sin(t * PI.toFloat()).coerceAtLeast(0.15f)
        }
        val size = h * (if (type.dotScale < 1f || type.scatter > 0.5f) 0.5f else 0.28f)
        if (type.smudge) {
            // 문지르기는 색을 번지게 하는 브러시라 회색 띠로 표시
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = 0xFF999999.toInt(); strokeWidth = h * 0.25f; style = Paint.Style.STROKE; alpha = 120 }
            c.drawLine(w * 0.1f, h * 0.5f, w * 0.9f, h * 0.5f, p)
        }
        replay(c, DabPainter(), type, pts, size, true, color, 7)
        return b
    }
}
