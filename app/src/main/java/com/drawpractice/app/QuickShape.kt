package com.drawpractice.app

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** 빠른 도형 종류 */
enum class QKind(val label: String, val closed: Boolean) {
    LINE("직선", false), POLYLINE("꺾은선", false), ARC("호", false),
    ELLIPSE("타원", true), TRIANGLE("삼각형", true), QUAD("사각형", true), POLYGON("다각형", true),
}

/**
 * 손잡이로 고칠 수 있는 도형 (문서 좌표)
 * - 점 도형(직선·꺾은선·호·삼각형·사각형·다각형): pts 가 꼭짓점(호는 시작·가운데·끝)
 * - 타원: 중심 (cx, cy), 반지름 rx·ry, 기울기 angle(라디안)
 */
class QShape(var kind: QKind) {
    val pts = ArrayList<PointF>()
    var cx = 0f; var cy = 0f; var rx = 0f; var ry = 0f; var angle = 0f
    /** 그릴 때 쓸 필압 (원래 획의 평균) */
    var pressure = 1f
    /** 안을 채운 도형인지 (도형 도구의 '채우기') */
    var fill = false

    val closed get() = kind.closed

    fun copy(): QShape = QShape(kind).also { s ->
        for (p in pts) s.pts.add(PointF(p.x, p.y))
        s.cx = cx; s.cy = cy; s.rx = rx; s.ry = ry; s.angle = angle
        s.pressure = pressure; s.fill = fill
    }

    val isCircle get() = kind == QKind.ELLIPSE && abs(rx - ry) < 0.5f

    fun label(): String = if (isCircle) "원" else if (kind == QKind.POLYGON) "${pts.size}각형" else kind.label

    fun path(): Path {
        val p = Path()
        when (kind) {
            QKind.ELLIPSE -> {
                p.addOval(RectF(-rx, -ry, rx, ry), Path.Direction.CW)
                val m = Matrix(); m.postRotate(Math.toDegrees(angle.toDouble()).toFloat()); m.postTranslate(cx, cy)
                p.transform(m)
            }
            QKind.ARC -> {
                val a = pts[0]; val b = pts[1]; val c = pts[2]
                val circ = circleThrough(a, b, c)
                if (circ == null) { p.moveTo(a.x, a.y); p.lineTo(c.x, c.y) } else {
                    val (ox, oy, r) = circ
                    val sa = Math.toDegrees(atan2((a.y - oy).toDouble(), (a.x - ox).toDouble())).toFloat()
                    val ma = Math.toDegrees(atan2((b.y - oy).toDouble(), (b.x - ox).toDouble())).toFloat()
                    val ea = Math.toDegrees(atan2((c.y - oy).toDouble(), (c.x - ox).toDouble())).toFloat()
                    // 시작 → 가운데 → 끝을 지나는 방향으로 휘쓸기
                    fun norm(d: Float): Float { var v = d % 360f; if (v < 0) v += 360f; return v }
                    val sweepCw = norm(ea - sa); val midCw = norm(ma - sa)
                    val sweep = if (midCw <= sweepCw) sweepCw else sweepCw - 360f
                    p.arcTo(RectF(ox - r, oy - r, ox + r, oy + r), sa, sweep, true)
                }
            }
            else -> {
                if (pts.isEmpty()) return p
                p.moveTo(pts[0].x, pts[0].y)
                for (i in 1 until pts.size) p.lineTo(pts[i].x, pts[i].y)
                if (closed) p.close()
            }
        }
        return p
    }

    /** 손잡이 위치들 */
    fun handles(): List<PointF> = if (kind == QKind.ELLIPSE) {
        val c = cos(angle); val s = sin(angle)
        listOf(
            PointF(cx + rx * c, cy + rx * s), PointF(cx - rx * c, cy - rx * s),
            PointF(cx - ry * s, cy + ry * c), PointF(cx + ry * s, cy - ry * c),
        )
    } else pts

    /** 손잡이 i 를 (x, y) 로 옮김 */
    fun moveHandle(i: Int, x: Float, y: Float) {
        if (kind == QKind.ELLIPSE) {
            val dx = x - cx; val dy = y - cy
            if (i <= 1) {
                // 긴 축 손잡이: 길이와 기울기를 함께 바꿈
                rx = max(2f, hypot(dx, dy))
                angle = atan2(dy, dx) + (if (i == 1) Math.PI.toFloat() else 0f)
            } else {
                val c = cos(angle); val s = sin(angle)
                ry = max(2f, abs(-dx * s + dy * c))
            }
        } else if (i in pts.indices) pts[i].set(x, y)
    }

    fun translate(dx: Float, dy: Float) {
        cx += dx; cy += dy
        for (p in pts) p.offset(dx, dy)
    }

    /** 기준점 (ax, ay) 둘레로 배율·회전 */
    fun scaleRotate(ax: Float, ay: Float, scale: Float, rot: Float) {
        val c = cos(rot); val s = sin(rot)
        fun tr(p: PointF) {
            val dx = (p.x - ax) * scale; val dy = (p.y - ay) * scale
            p.set(ax + dx * c - dy * s, ay + dx * s + dy * c)
        }
        for (p in pts) tr(p)
        val cp = PointF(cx, cy); tr(cp); cx = cp.x; cy = cp.y
        rx *= scale; ry *= scale; angle += rot
    }

    /** 도형의 가운데 */
    fun center(): PointF = if (kind == QKind.ELLIPSE) PointF(cx, cy) else {
        val b = RectF(); path().computeBounds(b, true); PointF(b.centerX(), b.centerY())
    }

    /** 반듯하게: 원·직사각형/정사각형·정삼각형·정다각형, 선은 15도 단위로 */
    fun perfect() {
        when (kind) {
            QKind.ELLIPSE -> { val r = (rx + ry) / 2f; rx = r; ry = r }
            QKind.LINE -> {
                val a = pts[0]; val b = pts[1]
                val len = hypot(b.x - a.x, b.y - a.y)
                val ang = snapAngle(atan2(b.y - a.y, b.x - a.x))
                b.set(a.x + len * cos(ang), a.y + len * sin(ang))
            }
            QKind.POLYLINE -> for (i in 1 until pts.size) {
                val a = pts[i - 1]; val b = pts[i]
                val len = hypot(b.x - a.x, b.y - a.y)
                val ang = snapAngle(atan2(b.y - a.y, b.x - a.x))
                val nx = a.x + len * cos(ang); val ny = a.y + len * sin(ang)
                val ddx = nx - b.x; val ddy = ny - b.y
                for (j in i until pts.size) pts[j].offset(ddx, ddy)
            }
            QKind.QUAD -> {
                val (o, ang) = orientedFrame()
                val c = cos(ang); val s = sin(ang)
                var minU = Float.MAX_VALUE; var maxU = -Float.MAX_VALUE; var minV = Float.MAX_VALUE; var maxV = -Float.MAX_VALUE
                for (p in pts) {
                    val u = (p.x - o.x) * c + (p.y - o.y) * s; val v = -(p.x - o.x) * s + (p.y - o.y) * c
                    minU = min(minU, u); maxU = max(maxU, u); minV = min(minV, v); maxV = max(maxV, v)
                }
                var w = maxU - minU; var h = maxV - minV
                if (min(w, h) / max(w, h) > 0.85f) { val m = (w + h) / 2f; w = m; h = m }
                val cu = (minU + maxU) / 2f; val cv = (minV + maxV) / 2f
                val corners = listOf(-1f to -1f, 1f to -1f, 1f to 1f, -1f to 1f)
                for ((k, uv) in corners.withIndex()) {
                    val u = cu + uv.first * w / 2f; val v = cv + uv.second * h / 2f
                    pts[k].set(o.x + u * c - v * s, o.y + u * s + v * c)
                }
            }
            QKind.TRIANGLE, QKind.POLYGON -> {
                val n = pts.size
                val ccx = pts.map { it.x }.average().toFloat(); val ccy = pts.map { it.y }.average().toFloat()
                val r = pts.map { hypot(it.x - ccx, it.y - ccy) }.average().toFloat()
                val a0 = atan2(pts[0].y - ccy, pts[0].x - ccx)
                // 꼭짓점 순서 방향(시계/반시계)을 유지
                val dir = if (signedArea(pts) >= 0) 1f else -1f
                for (k in 0 until n) {
                    val a = a0 + dir * (Math.PI * 2 * k / n).toFloat()
                    pts[k].set(ccx + r * cos(a), ccy + r * sin(a))
                }
            }
            QKind.ARC -> {
                // 가운데 점을 시작·끝의 수직 이등분선 위로 → 대칭인 호
                val a = pts[0]; val c = pts[2]; val b = pts[1]
                val mx = (a.x + c.x) / 2f; val my = (a.y + c.y) / 2f
                val dx = c.x - a.x; val dy = c.y - a.y; val len = hypot(dx, dy)
                if (len > 1f) {
                    val nx = -dy / len; val ny = dx / len
                    val h = (b.x - mx) * nx + (b.y - my) * ny
                    b.set(mx + nx * h, my + ny * h)
                }
            }
        }
    }

    /** 다른 종류로 바꾸기 (크기·위치·기울기는 유지) */
    fun convert(to: QKind, sides: Int = 5): QShape {
        val (o, ang, hw, hh) = frame()
        val out = QShape(to); out.pressure = pressure; out.fill = fill && to.closed
        val c = cos(ang); val s = sin(ang)
        fun at(u: Float, v: Float) = PointF(o.x + u * c - v * s, o.y + u * s + v * c)
        when (to) {
            QKind.ELLIPSE -> { out.cx = o.x; out.cy = o.y; out.rx = max(2f, hw); out.ry = max(2f, hh); out.angle = ang }
            QKind.QUAD -> { out.pts += listOf(at(-hw, -hh), at(hw, -hh), at(hw, hh), at(-hw, hh)) }
            QKind.TRIANGLE -> { out.pts += listOf(at(0f, -hh), at(hw, hh), at(-hw, hh)) }
            QKind.POLYGON -> for (k in 0 until sides) {
                val a = (-Math.PI / 2 + Math.PI * 2 * k / sides).toFloat()
                out.pts += at(hw * cos(a), hh * sin(a))
            }
            QKind.LINE -> { val e = ends(); out.pts += listOf(e.first, e.second) }
            QKind.POLYLINE -> {
                val e = ends()
                if (kind == QKind.POLYLINE) out.pts += pts.map { PointF(it.x, it.y) }
                else out.pts += listOf(e.first, PointF((e.first.x + e.second.x) / 2f + (e.second.y - e.first.y) * 0.25f, (e.first.y + e.second.y) / 2f - (e.second.x - e.first.x) * 0.25f), e.second)
            }
            QKind.ARC -> {
                val e = ends()
                val mx = (e.first.x + e.second.x) / 2f; val my = (e.first.y + e.second.y) / 2f
                val mid = if (kind == QKind.ARC) PointF(pts[1].x, pts[1].y)
                    else PointF(mx + (e.second.y - e.first.y) * 0.3f, my - (e.second.x - e.first.x) * 0.3f)
                out.pts += listOf(e.first, mid, e.second)
            }
        }
        return out
    }

    /** 선 계열의 양 끝 (닫힌 도형은 가로 지름) */
    private fun ends(): Pair<PointF, PointF> = when (kind) {
        QKind.LINE, QKind.POLYLINE, QKind.ARC -> PointF(pts.first().x, pts.first().y) to PointF(pts.last().x, pts.last().y)
        else -> { val (o, ang, hw, _) = frame(); val c = cos(ang); val s = sin(ang)
            PointF(o.x - hw * c, o.y - hw * s) to PointF(o.x + hw * c, o.y + hw * s) }
    }

    private data class Frame(val o: PointF, val ang: Float, val hw: Float, val hh: Float)

    /** 가운데·기울기·반폭·반높이 */
    private fun frame(): Frame {
        if (kind == QKind.ELLIPSE) return Frame(PointF(cx, cy), angle, rx, ry)
        val (o, ang) = orientedFrame()
        val c = cos(ang); val s = sin(ang)
        var minU = Float.MAX_VALUE; var maxU = -Float.MAX_VALUE; var minV = Float.MAX_VALUE; var maxV = -Float.MAX_VALUE
        for (p in pts) {
            val u = (p.x - o.x) * c + (p.y - o.y) * s; val v = -(p.x - o.x) * s + (p.y - o.y) * c
            minU = min(minU, u); maxU = max(maxU, u); minV = min(minV, v); maxV = max(maxV, v)
        }
        val cu = (minU + maxU) / 2f; val cv = (minV + maxV) / 2f
        val center = PointF(o.x + cu * c - cv * s, o.y + cu * s + cv * c)
        return Frame(center, ang, max(2f, (maxU - minU) / 2f), max(2f, (maxV - minV) / 2f))
    }

    /** 점 도형의 기준 방향: 가장 긴 변의 방향 (닫힌 도형) / 시작→끝 (열린 도형) */
    private fun orientedFrame(): Pair<PointF, Float> {
        val o = PointF(pts.map { it.x }.average().toFloat(), pts.map { it.y }.average().toFloat())
        if (!closed) {
            val a = pts.first(); val b = pts.last()
            return o to atan2(b.y - a.y, b.x - a.x)
        }
        var best = 0f; var ang = 0f
        for (i in pts.indices) {
            val a = pts[i]; val b = pts[(i + 1) % pts.size]
            val l = hypot(b.x - a.x, b.y - a.y)
            if (l > best) { best = l; ang = atan2(b.y - a.y, b.x - a.x) }
        }
        // 기울기는 -45~45도 사이로 (가로로 긴 쪽이 u 축)
        val q = (Math.PI / 2).toFloat()
        while (ang > q / 2) ang -= q
        while (ang < -q / 2) ang += q
        return o to ang
    }

    companion object {
        fun snapAngle(a: Float): Float {
            val step = Math.toRadians(15.0).toFloat()
            return (a / step).roundToInt() * step
        }

        fun signedArea(p: List<PointF>): Float {
            var s = 0f
            for (i in p.indices) { val a = p[i]; val b = p[(i + 1) % p.size]; s += a.x * b.y - b.x * a.y }
            return s / 2f
        }

        /** 세 점을 지나는 원 (중심 x, y, 반지름) — 한 줄이면 null */
        fun circleThrough(a: PointF, b: PointF, c: PointF): Triple<Float, Float, Float>? {
            val d = 2f * (a.x * (b.y - c.y) + b.x * (c.y - a.y) + c.x * (a.y - b.y))
            if (abs(d) < 1e-3f) return null
            val a2 = a.x * a.x + a.y * a.y; val b2 = b.x * b.x + b.y * b.y; val c2 = c.x * c.x + c.y * c.y
            val ux = (a2 * (b.y - c.y) + b2 * (c.y - a.y) + c2 * (a.y - b.y)) / d
            val uy = (a2 * (c.x - b.x) + b2 * (a.x - c.x) + c2 * (b.x - a.x)) / d
            val r = hypot(a.x - ux, a.y - uy)
            if (r > 1e5f) return null
            return Triple(ux, uy, r)
        }
    }
}

/** 손으로 그린 획 → 가장 가까운 도형 */
object QuickShapeRecognizer {

    /** pts = (x, y, 필압) 반복. 알아볼 수 없으면 null */
    fun recognize(raw: FloatArray): QShape? {
        val n0 = raw.size / 3
        if (n0 < 4) return null
        val src = ArrayList<PointF>(n0)
        var pSum = 0f
        for (i in 0 until n0) {
            val p = PointF(raw[i * 3], raw[i * 3 + 1])
            pSum += raw[i * 3 + 2]
            if (src.isEmpty() || hypot(p.x - src.last().x, p.y - src.last().y) > 0.5f) src.add(p)
        }
        if (src.size < 3) return null
        val pressure = (pSum / n0).coerceIn(0.05f, 1f)
        val b = RectF(src[0].x, src[0].y, src[0].x, src[0].y)
        for (p in src) b.union(p.x, p.y)
        val diag = hypot(b.width(), b.height())
        val len = length(src)
        if (len < 12f || diag < 8f) return null
        val first = src.first(); val last = src.last()
        val gap = hypot(last.x - first.x, last.y - first.y)
        val closed = gap < 0.22f * diag && len > 1.6f * diag

        val shape = if (!closed) recognizeOpen(src, len) else recognizeClosed(src, diag)
        shape?.pressure = pressure
        return shape
    }

    private fun recognizeOpen(src: List<PointF>, len: Float): QShape? {
        val a = src.first(); val c = src.last()
        val chord = hypot(c.x - a.x, c.y - a.y)
        val maxDev = src.maxOf { distToSegment(it, a, c) }
        if (chord > 4f && maxDev < max(3f, 0.06f * chord)) {
            return QShape(QKind.LINE).apply { pts += listOf(PointF(a.x, a.y), PointF(c.x, c.y)) }
        }
        val simp = douglasPeucker(src, max(3f, 0.05f * len))
        // 부드럽게 휜 획이면 호
        val mid = pointAtFraction(src, 0.5f)
        val circ = QShape.circleThrough(a, mid, c)
        if (circ != null) {
            val (ox, oy, r) = circ
            val res = src.map { abs(hypot(it.x - ox, it.y - oy) - r) }.average().toFloat() / r
            if (res < 0.05f && simp.size >= 3 && r < len * 3f) {
                return QShape(QKind.ARC).apply { pts += listOf(PointF(a.x, a.y), mid, PointF(c.x, c.y)) }
            }
        }
        if (simp.size in 3..8 && polylineFits(src, simp, len)) {
            return QShape(QKind.POLYLINE).apply { for (p in simp) pts += PointF(p.x, p.y) }
        }
        return null
    }

    /** 꺾은선으로 볼 만큼 곧은 구간 + 뚜렷한 꺾임인지 (부드러운 곡선은 아님) */
    private fun polylineFits(src: List<PointF>, simp: List<PointF>, len: Float): Boolean {
        var sum = 0f
        for (p in src) {
            var best = Float.MAX_VALUE
            for (i in 1 until simp.size) best = min(best, distToSegment(p, simp[i - 1], simp[i]))
            sum += best
        }
        if (sum / src.size > max(1.5f, 0.015f * len)) return false
        for (i in 1 until simp.size - 1) {
            val a = simp[i - 1]; val b = simp[i]; val c = simp[i + 1]
            val v1x = b.x - a.x; val v1y = b.y - a.y; val v2x = c.x - b.x; val v2y = c.y - b.y
            val cosT = (v1x * v2x + v1y * v2y) / (hypot(v1x, v1y) * hypot(v2x, v2y) + 1e-3f)
            if (cosT > 0.9f) return false    // 25도보다 덜 꺾이면 곡선으로 봄
        }
        return true
    }

    private fun recognizeClosed(src: List<PointF>, diag: Float): QShape? {
        val samples = resample(src, 72)
        // 타원 맞추기 (주성분 방향)
        val mx = samples.map { it.x }.average().toFloat(); val my = samples.map { it.y }.average().toFloat()
        var sxx = 0f; var syy = 0f; var sxy = 0f
        for (p in samples) { val dx = p.x - mx; val dy = p.y - my; sxx += dx * dx; syy += dy * dy; sxy += dx * dy }
        val ang = 0.5f * atan2(2f * sxy, sxx - syy)
        val c = cos(ang); val s = sin(ang)
        var su = 0f; var sv = 0f
        for (p in samples) { val dx = p.x - mx; val dy = p.y - my; val u = dx * c + dy * s; val v = -dx * s + dy * c; su += u * u; sv += v * v }
        val rx = sqrt(2f * su / samples.size); val ry = sqrt(2f * sv / samples.size)
        if (rx < 2f || ry < 1f) return null
        var ellRes = 0f
        for (p in samples) {
            val dx = p.x - mx; val dy = p.y - my; val u = dx * c + dy * s; val v = -dx * s + dy * c
            ellRes += abs(sqrt((u / rx) * (u / rx) + (v / ry) * (v / ry)) - 1f)
        }
        ellRes /= samples.size

        // 다각형: 닫힌 획의 꼭짓점 찾기
        val corners = closedCorners(samples, 0.06f * diag)
        val meanR = samples.map { hypot(it.x - mx, it.y - my) }.average().toFloat()
        var polyRes = Float.MAX_VALUE
        if (corners.size in 3..8) {
            var sum = 0f
            for (p in samples) {
                var best = Float.MAX_VALUE
                for (i in corners.indices) best = min(best, distToSegment(p, corners[i], corners[(i + 1) % corners.size]))
                sum += best
            }
            polyRes = sum / samples.size / max(1f, meanR)
        }

        val usePoly = corners.size in 3..8 && polyRes < 0.07f && polyRes < ellRes * 0.8f && !(corners.size >= 6 && ellRes < 0.1f)
        if (usePoly) {
            val kind = when (corners.size) { 3 -> QKind.TRIANGLE; 4 -> QKind.QUAD; else -> QKind.POLYGON }
            val sh = QShape(kind); for (p in corners) sh.pts += PointF(p.x, p.y)
            // 거의 직각인 사각형은 바로 직사각형으로
            if (kind == QKind.QUAD && nearlyRect(corners)) sh.perfect()
            return sh
        }
        if (ellRes > 0.13f) return null
        val sh = QShape(QKind.ELLIPSE)
        sh.cx = mx; sh.cy = my; sh.rx = rx; sh.ry = ry; sh.angle = ang
        if (min(rx, ry) / max(rx, ry) > 0.88f) sh.perfect()
        return sh
    }

    private fun nearlyRect(c: List<PointF>): Boolean {
        for (i in c.indices) {
            val a = c[(i + 3) % 4]; val b = c[i]; val d = c[(i + 1) % 4]
            val v1x = a.x - b.x; val v1y = a.y - b.y; val v2x = d.x - b.x; val v2y = d.y - b.y
            val cosA = (v1x * v2x + v1y * v2y) / (hypot(v1x, v1y) * hypot(v2x, v2y) + 1e-3f)
            if (abs(cosA) > 0.2f) return false   // 약 ±12도
        }
        return true
    }

    /** 닫힌 획의 꼭짓점: 가운데에서 가장 먼 점부터 시작해 더글러스-포이커 */
    private fun closedCorners(s: List<PointF>, eps: Float): List<PointF> {
        val mx = s.map { it.x }.average().toFloat(); val my = s.map { it.y }.average().toFloat()
        var far = 0; var fd = -1f
        for ((i, p) in s.withIndex()) { val d = hypot(p.x - mx, p.y - my); if (d > fd) { fd = d; far = i } }
        val ring = ArrayList<PointF>(s.size + 1)
        for (k in s.indices) ring.add(s[(far + k) % s.size])
        ring.add(s[far])
        // 시작점에서 가장 먼 점으로 둘로 나눠 각각 단순화
        var opp = 0; var od = -1f
        for ((i, p) in ring.withIndex()) { val d = hypot(p.x - ring[0].x, p.y - ring[0].y); if (d > od) { od = d; opp = i } }
        val a = douglasPeucker(ring.subList(0, opp + 1), eps)
        val b = douglasPeucker(ring.subList(opp, ring.size), eps)
        val out = ArrayList<PointF>()
        out.addAll(a.dropLast(1)); out.addAll(b.dropLast(1))
        // 거의 일직선인 꼭짓점 빼기
        var changed = true
        while (changed && out.size > 3) {
            changed = false
            for (i in out.indices) {
                val p = out[(i - 1 + out.size) % out.size]; val q = out[i]; val r = out[(i + 1) % out.size]
                val v1x = p.x - q.x; val v1y = p.y - q.y; val v2x = r.x - q.x; val v2y = r.y - q.y
                val cosA = (v1x * v2x + v1y * v2y) / (hypot(v1x, v1y) * hypot(v2x, v2y) + 1e-3f)
                if (cosA < -0.94f) { out.removeAt(i); changed = true; break }   // 약 160도보다 평평
            }
        }
        return out
    }

    // ---------- 기하 도우미 ----------
    fun length(p: List<PointF>): Float { var s = 0f; for (i in 1 until p.size) s += hypot(p[i].x - p[i - 1].x, p[i].y - p[i - 1].y); return s }

    fun distToSegment(p: PointF, a: PointF, b: PointF): Float {
        val dx = b.x - a.x; val dy = b.y - a.y
        val l2 = dx * dx + dy * dy
        if (l2 < 1e-6f) return hypot(p.x - a.x, p.y - a.y)
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / l2).coerceIn(0f, 1f)
        return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
    }

    fun douglasPeucker(p: List<PointF>, eps: Float): List<PointF> {
        if (p.size < 3) return p.toList()
        var idx = 0; var dmax = 0f
        val a = p.first(); val b = p.last()
        for (i in 1 until p.size - 1) { val d = distToSegment(p[i], a, b); if (d > dmax) { dmax = d; idx = i } }
        return if (dmax > eps) {
            val l = douglasPeucker(p.subList(0, idx + 1), eps)
            val r = douglasPeucker(p.subList(idx, p.size), eps)
            l.dropLast(1) + r
        } else listOf(a, b)
    }

    fun pointAtFraction(p: List<PointF>, f: Float): PointF {
        val target = length(p) * f
        var acc = 0f
        for (i in 1 until p.size) {
            val d = hypot(p[i].x - p[i - 1].x, p[i].y - p[i - 1].y)
            if (acc + d >= target) { val t = if (d > 0) (target - acc) / d else 0f; return PointF(p[i - 1].x + (p[i].x - p[i - 1].x) * t, p[i - 1].y + (p[i].y - p[i - 1].y) * t) }
            acc += d
        }
        return PointF(p.last().x, p.last().y)
    }

    fun resample(p: List<PointF>, n: Int): List<PointF> = (0 until n).map { pointAtFraction(p, it / n.toFloat()) }
}
