package com.drawpractice.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

enum class Tool { BRUSH, ERASER, FILL, LASSO_FILL, LASSO_ERASE, SHAPE, PICKER, VECTOR_EDIT, SELECT, TEXT }
enum class SelectShape(val label: String) { RECT("사각형"), LASSO("올가미"), WAND("자동 선택 (같은 색 영역)") }
enum class GuideType(val label: String) { NONE("끄기"), GRID("격자"), ISO("등각 격자 (아이소메트릭)"), PERSP1("1점 투시"), PERSP2("2점 투시") }
enum class Symmetry(val label: String) { NONE("없음"), MIRROR_X("좌우 대칭"), MIRROR_Y("상하 대칭"), QUAD("4방향 대칭"), RADIAL("방사 대칭") }
enum class ShapeType(val label: String) { LINE("직선"), RECT("사각형"), ELLIPSE("타원") }

@SuppressLint("ViewConstructor")
class CanvasView(context: Context) : View(context) {

    interface Listener {
        fun onHistoryChanged()
        fun onLayersChanged()
        fun onColorPicked(color: Int)
        fun onModified()
        fun onMessage(text: String) {}
        fun onVectorSelection(count: Int) {}
        fun onPlaybackChanged(playing: Boolean) {}
        fun onSelectionChanged(has: Boolean) {}
        fun onTransformChanged(active: Boolean) {}
        fun onTextRequest(x: Float, y: Float) {}
        fun onShapeEditChanged(active: Boolean) {}
        fun onToggleUi() {}
        fun onGuideEditChanged(active: Boolean) {}
    }

    var listener: Listener? = null
    lateinit var doc: Doc
        private set
    val history = History()

    // ---------- 도구 상태 ----------
    var tool = Tool.BRUSH
        set(v) { if (v != field && shapeEdit != null) finishShapeEdit(); field = v; lassoPath.reset(); invalidate() }
    var brushType = BrushType.PEN
        set(v) { field = v; restyleShape() }
    var brushSize = 10f
        set(v) { field = v; restyleShape() }
    var brushOpacity = 1f
        set(v) { field = v; restyleShape() }
    var eraserSize = 40f
        set(v) { field = v; restyleShape() }
    var eraserOpacity = 1f
        set(v) { field = v; restyleShape() }
    var eraserSoft = false
    var color = Color.BLACK
        set(v) { field = v; restyleShape() }
    var stabilization = 0.25f
    var stylusOnly = true
    var pressureSize = true
    /** 필압 세기 0..1: 클수록 살짝 누를 때 더 가늘어짐 (필압 곡선의 휘는 정도) */
    var pressureStrength = 0.5f
    /** 펜을 가만히 누르고 있으면 스포이드 */
    var holdToPick = true

    /** S펜 필압 → 곡선을 거친 필압 (세기 0이면 그대로) */
    fun shapePressure(raw: Float): Float {
        val g = 1f + 1.6f * pressureStrength.coerceIn(0f, 1f)
        return raw.coerceIn(0.02f, 1f).toDouble().pow(g.toDouble()).toFloat().coerceIn(0.03f, 1f)
    }
    var pressureOpacity = false
    var symmetry = Symmetry.NONE
        set(v) { field = v; invalidate() }
    var radialCount = 6
    var shapeType = ShapeType.LINE
    var shapeFill = false
    var fillTolerance = 25
    /** 채우기 틈 메우기 (선 사이 틈을 몇 픽셀까지 막고 채울지, 0 = 끔) */
    var fillGapClose = 0
    /** 자동 선택 허용 범위 */
    var wandTolerance = 25
    /** 채우기 경계를 모든 레이어 기준으로 찾음 (선화와 색칠 레이어가 따로일 때 자연스러움) */
    var fillReferenceAll = true
    var flipped = false
        set(v) { field = v; updateMatrix() }
    /** 저장 중에는 그리기 잠금 */
    var inputLocked = false

    // ---------- 타일 합성 ----------
    private val T = 256
    private val AP = 1
    private val tileSrc = Rect()
    private val tileDst = RectF()
    /** 화면 맞춤 때 비워 둘 가장자리(툴바 자리) */
    val fitInsets = Rect()
    private var cols = 0
    private var rows = 0
    private lateinit var tiles: Array<Bitmap>
    private lateinit var tileCanvases: Array<Canvas>
    private lateinit var tempA: Bitmap
    private lateinit var tempB: Bitmap
    private lateinit var tempS: Bitmap
    private lateinit var strokeBmp: Bitmap
    private lateinit var strokeCanvas: Canvas
    private var ready = false

    private val layerPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val layerPaint2 = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dstInPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val srcPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
    private val clearPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    private val strokePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    // 안티에일리어싱을 끄면 타일 가장자리가 반투명하게 섞이지 않아 경계선이 생기지 않음
    private val tilePaint = Paint().apply { isAntiAlias = false; isFilterBitmap = true }
    private val dab = DabPainter()

    // ---------- 화면 변환 ----------
    private val baseMatrix = Matrix()
    private val viewMatrix = Matrix()
    private val inverse = Matrix()
    private var fitted = false

    // ---------- 입력 ----------
    private enum class Mode { NONE, DRAW, PAN, GESTURE, GESTURE_END, PATH, PICK, VEDIT, TF, SHAPE, GUIDE }
    private var mode = Mode.NONE
    private var drawPointerId = -1
    private var strokeIsEraser = false
    private var stroking = false
    private val strokeDirty = RectF()
    private val frameDirty = RectF()
    private var sx = 0f; private var sy = 0f; private var sp = 0f
    private var lx = 0f; private var ly = 0f; private var lp = 0f
    private var leftover = 0f
    private var rawX = 0f; private var rawY = 0f; private var rawP = 1f
    private var curStroke: StrokeStyle? = null

    private val gStart0 = FloatArray(2)
    private val gStart1 = FloatArray(2)
    private val gStartMatrix = Matrix()
    private var panLastX = 0f; private var panLastY = 0f
    private var tapStartTime = 0L
    private var tapMaxPointers = 0
    private var tapMoved = false
    private val tapDownX = FloatArray(5)
    private val tapDownY = FloatArray(5)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    // 올가미/도형
    private val lassoPath = Path()
    private var pathStartX = 0f; private var pathStartY = 0f
    private var pathEndX = 0f; private var pathEndY = 0f

    // 커서
    private var hoverX = Float.NaN
    private var hoverY = Float.NaN

    private val overlayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0x9933AAFF.toInt()
    }
    private val borderPaint = Paint().apply { color = 0x66000000; style = Paint.Style.FILL }
    private val tmpPts = FloatArray(2)

    private class StrokeStyle(
        val type: BrushType,
        val stampOverride: Int,
        val size: Float,
        val opacity: Float,
        val color: Int,
        val erase: Boolean,
        val usePressureSize: Boolean,
        val usePressureOpacity: Boolean,
        val symmetric: Boolean,
    )

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    // =====================================================================
    // 문서 연결
    // =====================================================================

    fun setDocument(d: Doc) {
        doc = d
        d.ensureCurrent()
        cols = (d.width + T - 1) / T
        rows = (d.height + T - 1) / T
        tiles = Array(cols * rows) { i ->
            val tx = i % cols; val ty = i / cols
            val w = min(T, d.width - tx * T)
            val h = min(T, d.height - ty * T)
            // 가장자리 1픽셀씩 이웃 타일 내용을 더 담아 둠 → 확대/축소 시 타일 경계선이 보이지 않음
            Bitmap.createBitmap(w + 2 * AP, h + 2 * AP, Bitmap.Config.ARGB_8888)
        }
        tileCanvases = Array(tiles.size) { Canvas(tiles[it]) }
        tempA = Bitmap.createBitmap(T + 2 * AP, T + 2 * AP, Bitmap.Config.ARGB_8888)
        tempB = Bitmap.createBitmap(T + 2 * AP, T + 2 * AP, Bitmap.Config.ARGB_8888)
        tempS = Bitmap.createBitmap(T + 2 * AP, T + 2 * AP, Bitmap.Config.ARGB_8888)
        strokeBmp = Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ARGB_8888)
        strokeCanvas = Canvas(strokeBmp)
        ready = true
        history.clear()
        recompositeAll()
        if (width > 0) fitToView()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (ready && (!fitted || oldw == 0)) fitToView() else updateMatrix()
    }

    fun fitToView() {
        if (!ready || width == 0) return
        val aw = (width - fitInsets.left - fitInsets.right).coerceAtLeast(width / 2)
        val ah = (height - fitInsets.top - fitInsets.bottom).coerceAtLeast(height / 2)
        val s = min(aw * 0.95f / doc.width, ah * 0.95f / doc.height)
        baseMatrix.reset()
        baseMatrix.setScale(s, s)
        baseMatrix.postTranslate(fitInsets.left + (aw - doc.width * s) / 2f, fitInsets.top + (ah - doc.height * s) / 2f)
        fitted = true
        updateMatrix()
    }

    private fun updateMatrix() {
        viewMatrix.set(baseMatrix)
        if (flipped) viewMatrix.postScale(-1f, 1f, width / 2f, height / 2f)
        viewMatrix.invert(inverse)
        invalidate()
    }

    /** 캔버스 좌표 → 화면 좌표 (테스트용) */
    fun docToView(x: Float, y: Float): FloatArray {
        val p = floatArrayOf(x, y)
        viewMatrix.mapPoints(p)
        return p
    }

    private fun currentScale(m: Matrix = baseMatrix): Float {
        val v = FloatArray(9)
        m.getValues(v)
        return hypot(v[Matrix.MSCALE_X], v[Matrix.MSKEW_Y])
    }

    // =====================================================================
    // 합성
    // =====================================================================

    fun recompositeAll() {
        if (!ready) return
        for (i in tiles.indices) composeTile(i)
        invalidate()
    }

    fun recomposite(r: RectF) {
        if (!ready) return
        // 이웃 타일의 가장자리 여백(AP)까지 갱신되도록 1픽셀 넓힘
        val x0 = max(0, floor((r.left - AP) / T).toInt())
        val y0 = max(0, floor((r.top - AP) / T).toInt())
        val x1 = min(cols - 1, floor((r.right + AP - 0.001f) / T).toInt())
        val y1 = min(rows - 1, floor((r.bottom + AP - 0.001f) / T).toInt())
        if (x1 < x0 || y1 < y0) return
        for (ty in y0..y1) for (tx in x0..x1) composeTile(ty * cols + tx)
        invalidate()
    }

    private fun composeTile(i: Int) {
        val tx = i % cols; val ty = i / cols
        composeRegion(tileCanvases[i], tiles[i], tx * T - AP, ty * T - AP, tempA, tempB, tempS, true)
    }

    /**
     * (x0, y0)에서 시작하는 영역을 c(=target 비트맵)에 합성한다. c는 영역의 왼쪽 위가 (0,0)인 캔버스.
     * 임시 비트맵들은 영역보다 크거나 같아야 한다.
     */
    private fun composeRegion(c: Canvas, target: Bitmap, x0: Int, y0: Int, ta: Bitmap, tb: Bitmap, ts: Bitmap, withBg: Boolean) {
        val fx = x0.toFloat(); val fy = y0.toFloat()
        c.save()
        c.translate(-fx, -fy)
        if (withBg) c.drawColor(doc.bgColor, PorterDuff.Mode.SRC) else c.drawColor(0, PorterDuff.Mode.CLEAR)
        if (doc.anim.enabled) {
            composeAnim(c, x0, y0, ts)
            c.restore()
            return
        }
        composeItems(c, target, doc.layers.filter { it.parent == null }, x0, y0, ta, tb, ts, 0)
        c.restore()
        if (target.width > T + 2 * AP) pool.clear()
    }

    /** 폴더 합성용 임시 비트맵 (크기·깊이별로 재사용) */
    private val pool = HashMap<String, Bitmap>()
    private fun poolBitmap(k: Int, w: Int, h: Int): Bitmap {
        val key = "$k:$w:$h"
        val b = pool.getOrPut(key) { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }
        b.eraseColor(0)
        return b
    }

    /**
     * 같은 단계의 레이어들(아래→위)을 c(=target)에 합성한다. c는 이미 (-x0,-y0) 이동돼 있다.
     * 폴더는 안의 레이어를 따로 합성한 뒤 폴더의 불투명도·합성 모드로 얹는다.
     */
    private fun composeItems(c: Canvas, target: Bitmap, items: List<Layer>, x0: Int, y0: Int,
                             ta: Bitmap, tb: Bitmap, ts: Bitmap, depth: Int) {
        val fx = x0.toFloat(); val fy = y0.toFloat()
        val cA = Canvas(ta); val cB = Canvas(tb)
        var li = 0
        while (li < items.size) {
            val base = items[li]
            var end = li + 1
            while (end < items.size && items[end].clipping && !items[end].isFolder) end++
            if (base.visible && base.opacity > 0f) {
                val adj = adjustFor(base)
                if (base.isFolder) {
                    val w = target.width; val h = target.height
                    val fb = poolBitmap(depth * 3 + 10, w, h)
                    val fa = poolBitmap(depth * 3 + 11, w, h)
                    val fbb = poolBitmap(depth * 3 + 12, w, h)
                    val fc = Canvas(fb)
                    fc.save(); fc.translate(-fx, -fy)
                    composeItems(fc, fb, childrenOf(base), x0, y0, fa, fbb, ts, depth + 1)
                    fc.restore()
                    c.drawBitmap(fb, fx, fy, paintFor(layerPaint, base))
                } else if (adj != null) {
                    // 조정 레이어: 지금까지 합성된 아래 그림 전체에 보정 적용
                    Adjust.applyToBitmap(target, adj.op(), base.opacity)
                } else if (end == li + 1) {
                    renderLayer(c, base, paintFor(layerPaint, base), x0, y0, ts)
                } else {
                    ta.eraseColor(0)
                    cA.save(); cA.translate(-fx, -fy)
                    renderLayer(cA, base, null, x0, y0, ts)
                    for (j in li + 1 until end) {
                        val clip = items[j]
                        if (!clip.visible || clip.opacity <= 0f) continue
                        val cadj = adjustFor(clip)
                        if (cadj != null) {
                            // 클리핑된 조정 레이어: 바로 아래 묶음에만 보정
                            Adjust.applyToBitmap(ta, cadj.op(), clip.opacity)
                            continue
                        }
                        tb.eraseColor(0)
                        cB.save(); cB.translate(-fx, -fy)
                        renderLayer(cB, clip, null, x0, y0, ts)
                        cB.drawBitmap(ta, fx, fy, dstInPaint)
                        cB.restore()
                        cA.drawBitmap(tb, fx, fy, paintFor(layerPaint2, clip))
                    }
                    cA.restore()
                    c.drawBitmap(ta, fx, fy, paintFor(layerPaint, base))
                }
            }
            li = end
        }
    }

    /** 미리보기 중인 조정값이 있으면 그것을, 아니면 레이어의 조정값 */
    private fun adjustFor(l: Layer): Adjustment? = l.adjust

    private val onionPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** 애니메이션 모드: 배경 + 앞뒤 프레임(어니언 스킨) + 현재 프레임만 */
    private fun composeAnim(c: Canvas, x0: Int, y0: Int, ts: Bitmap) {
        val a = doc.anim
        val frames = doc.frames()
        if (a.bgLayer && doc.layers.size > 1) {
            val bg = doc.layers[0]
            if (bg.visible && !bg.isAdjust) renderLayer(c, bg, paintFor(layerPaint, bg), x0, y0, ts)
        }
        var idx = frames.indexOf(doc.current)
        if (idx < 0) idx = 0
        if (a.onionOpacity > 0f) {
            for (k in a.onionBefore downTo 1) {
                val f = frames.getOrNull(idx - k) ?: continue
                drawOnion(c, f, 0xFFE0405A.toInt(), a.onionOpacity * (1f - (k - 1f) / (a.onionBefore + 1f)))
            }
            for (k in a.onionAfter downTo 1) {
                val f = frames.getOrNull(idx + k) ?: continue
                drawOnion(c, f, 0xFF2E9E5B.toInt(), a.onionOpacity * (1f - (k - 1f) / (a.onionAfter + 1f)))
            }
        }
        val cur = frames.getOrNull(idx) ?: return
        if (cur.visible && !cur.isAdjust && !cur.isFolder) renderLayer(c, cur, paintFor(layerPaint, cur), x0, y0, ts)
    }

    private fun drawOnion(c: Canvas, l: Layer, tint: Int, alpha: Float) {
        if (!l.visible || l.isAdjust || l.isFolder) return
        onionPaint.colorFilter = android.graphics.PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN)
        onionPaint.alpha = (alpha * 255).toInt().coerceIn(0, 255)
        c.drawBitmap(l.bitmap, 0f, 0f, onionPaint)
    }

    private fun paintFor(p: Paint, l: Layer): Paint {
        p.alpha = (l.opacity * 255f).toInt().coerceIn(0, 255)
        p.blendMode = Blends.mode(l.blend)
        return p
    }

    // ---------- 필터 미리보기 (레이어 대신 보여 줄 비트맵) ----------
    private var previewLayer: Layer? = null
    private var previewBitmap: Bitmap? = null

    private fun bitmapOf(l: Layer): Bitmap = if (previewLayer === l) previewBitmap ?: l.bitmap else l.bitmap

    private val tfPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    private fun renderLayer(c: Canvas, l: Layer, paint: Paint?, x0: Int, y0: Int, ts: Bitmap) {
        val tf = transforming && l === tfLayer
        if ((stroking && l === doc.current) || tf) {
            ts.eraseColor(0)
            val cs = Canvas(ts)
            cs.translate(-x0.toFloat(), -y0.toFloat())
            cs.drawBitmap(bitmapOf(l), 0f, 0f, null)
            if (tf) tfFloat?.let { cs.drawBitmap(it, tfMatrix, tfPaint) }
            else {
                val sel = selection
                if (sel != null && !smudging) { cs.save(); cs.clipPath(sel) }
                cs.drawBitmap(strokeBmp, 0f, 0f, strokePaintFor(l))
                if (sel != null && !smudging) cs.restore()
            }
            c.drawBitmap(ts, x0.toFloat(), y0.toFloat(), paint)
        } else {
            c.drawBitmap(bitmapOf(l), 0f, 0f, paint)
        }
    }

    private fun strokePaintFor(l: Layer): Paint {
        val st = curStroke
        val erase = st?.erase ?: false
        strokePaint.alpha = (((st?.opacity) ?: 1f) * 255f).toInt().coerceIn(0, 255)
        strokePaint.blendMode = when {
            erase -> BlendMode.DST_OUT
            l.alphaLock -> BlendMode.SRC_ATOP
            else -> BlendMode.SRC_OVER
        }
        return strokePaint
    }

    /** 배경 포함/제외 전체 합성 이미지 */
    fun flatten(withBg: Boolean = true): Bitmap {
        val out = Bitmap.createBitmap(doc.width, doc.height, Bitmap.Config.ARGB_8888)
        val ta = Bitmap.createBitmap(doc.width, doc.height, Bitmap.Config.ARGB_8888)
        val tb = Bitmap.createBitmap(doc.width, doc.height, Bitmap.Config.ARGB_8888)
        val ts = Bitmap.createBitmap(doc.width, doc.height, Bitmap.Config.ARGB_8888)
        composeRegion(Canvas(out), out, 0, 0, ta, tb, ts, withBg)
        ta.recycle(); tb.recycle(); ts.recycle()
        return out
    }

    /** 애니메이션 프레임 하나를 (배경 레이어 포함) scale 배율로 합성 */
    fun renderFrame(frame: Layer, scale: Float, withBg: Boolean = true): Bitmap {
        val w = max(1, (doc.width * scale).toInt()); val h = max(1, (doc.height * scale).toInt())
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        if (withBg) c.drawColor(doc.bgColor)
        c.scale(w.toFloat() / doc.width, h.toFloat() / doc.height)
        val p = Paint(Paint.FILTER_BITMAP_FLAG)
        if (doc.anim.bgLayer && doc.layers.size > 1 && doc.layers[0] !== frame) {
            val bg = doc.layers[0]
            if (bg.visible && !bg.isAdjust) c.drawBitmap(bg.bitmap, 0f, 0f, paintFor(p, bg))
        }
        if (frame.visible && !frame.isAdjust) c.drawBitmap(frame.bitmap, 0f, 0f, paintFor(Paint(Paint.FILTER_BITMAP_FLAG), frame))
        return out
    }

    /** 갤러리용 작은 미리보기 (합성된 타일을 줄여서 그림) */
    fun thumbnail(maxSide: Int): Bitmap {
        val s = maxSide.toFloat() / max(doc.width, doc.height)
        val w = max(1, (doc.width * s).toInt()); val h = max(1, (doc.height * s).toInt())
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.scale(s, s)
        val p = Paint().apply { isAntiAlias = false; isFilterBitmap = true }
        for (i in tiles.indices) drawTile(c, i, p)
        return out
    }

    fun compositePixel(x: Int, y: Int): Int {
        if (x < 0 || y < 0 || x >= doc.width || y >= doc.height) return color
        val tx = x / T; val ty = y / T
        return tiles[ty * cols + tx].getPixel(x - tx * T + AP, y - ty * T + AP)
    }

    // =====================================================================
    // 그리기 표시
    // =====================================================================

    /**
     * 타일 하나를 그린다. 오른쪽·아래에 이웃 타일이 있으면 가장자리 여백(AP)만큼 겹쳐 그려서
     * 축소·회전된 화면에서 타일 사이에 가는 줄(틈)이 생기지 않게 한다. (뒤에 그리는 타일이 겹친 부분을 덮음)
     */
    private fun drawTile(c: Canvas, i: Int, p: Paint) {
        val b = tiles[i]
        val tx = i % cols; val ty = i / cols
        val w = b.width - 2 * AP; val h = b.height - 2 * AP
        val ex = if (tx < cols - 1) AP else 0
        val ey = if (ty < rows - 1) AP else 0
        tileSrc.set(AP, AP, AP + w + ex, AP + h + ey)
        tileDst.set((tx * T).toFloat(), (ty * T).toFloat(), (tx * T + w + ex).toFloat(), (ty * T + h + ey).toFloat())
        c.drawBitmap(b, tileSrc, tileDst, p)
    }

    override fun onDraw(canvas: Canvas) {
        drawDesk(canvas)
        if (!capturing) scheduleBackdrop()
        if (!ready) return
        val sc = currentScale()
        canvas.save()
        canvas.concat(viewMatrix)
        canvas.drawRect(3f / sc, 3f / sc, doc.width + 6f / sc, doc.height + 6f / sc, borderPaint)

        // 화면에 보이는 타일만 그리기
        val vr = RectF(0f, 0f, width.toFloat(), height.toFloat())
        inverse.mapRect(vr)
        val x0 = max(0, floor(vr.left / T).toInt())
        val y0 = max(0, floor(vr.top / T).toInt())
        val x1 = min(cols - 1, floor(vr.right / T).toInt())
        val y1 = min(rows - 1, floor(vr.bottom / T).toInt())
        tilePaint.isFilterBitmap = sc < 2.5f
        if (playing && playFrames.isNotEmpty()) {
            playDst.set(0f, 0f, doc.width.toFloat(), doc.height.toFloat())
            canvas.drawBitmap(playFrames[playIdx.coerceIn(0, playFrames.size - 1)], null, playDst, playPaint)
            canvas.restore()
            return
        }
        for (ty in y0..y1) for (tx in x0..x1) drawTile(canvas, ty * cols + tx, tilePaint)
        if (tool == Tool.VECTOR_EDIT) drawVectorSelection(canvas, sc)

        // 대칭 자 안내선
        if (symmetry != Symmetry.NONE && (tool == Tool.BRUSH || tool == Tool.ERASER)) {
            guidePaint.strokeWidth = 2f / sc
            val cx = doc.width / 2f; val cy = doc.height / 2f
            when (symmetry) {
                Symmetry.MIRROR_X -> canvas.drawLine(cx, 0f, cx, doc.height.toFloat(), guidePaint)
                Symmetry.MIRROR_Y -> canvas.drawLine(0f, cy, doc.width.toFloat(), cy, guidePaint)
                Symmetry.QUAD -> {
                    canvas.drawLine(cx, 0f, cx, doc.height.toFloat(), guidePaint)
                    canvas.drawLine(0f, cy, doc.width.toFloat(), cy, guidePaint)
                }
                Symmetry.RADIAL -> {
                    val len = max(doc.width, doc.height).toFloat()
                    for (k in 0 until radialCount) {
                        val a = (Math.PI * 2 * k / radialCount - Math.PI / 2).toFloat()
                        canvas.drawLine(cx, cy, cx + cos(a) * len, cy + sin(a) * len, guidePaint)
                    }
                }
                else -> {}
            }
        }

        // 올가미·도형 미리보기
        if (mode == Mode.PATH) {
            overlayPaint.strokeWidth = 2f / sc
            overlayPaint.color = if (tool == Tool.LASSO_ERASE) 0xFFFF5555.toInt() else 0xFF3399FF.toInt()
            overlayPaint.pathEffect = DashPathEffect(floatArrayOf(8f / sc, 6f / sc), 0f)
            val rectSel = tool == Tool.SELECT && selectShape == SelectShape.RECT
            canvas.drawPath(if (tool == Tool.SHAPE || rectSel) shapePath(rectSel) else lassoPath, overlayPaint)
            overlayPaint.pathEffect = null
        }
        drawSelection(canvas, sc)
        if (transforming) drawTransformHandles(canvas, sc)
        drawGuides(canvas, sc)
        shapeEdit?.let { drawShapeHandles(canvas, sc, it) }

        // 브러시 크기 커서 (펜이 화면 위에 떠 있을 때)
        if (!hoverX.isNaN() && (tool == Tool.BRUSH || tool == Tool.ERASER)) {
            val size = if (tool == Tool.ERASER) eraserSize else brushSize
            overlayPaint.strokeWidth = 1.5f / sc
            overlayPaint.color = 0xAA888888.toInt()
            canvas.drawCircle(hoverX, hoverY, max(size / 2f, 2f / sc), overlayPaint)
        }
        canvas.restore()
    }

    // =====================================================================
    // 입력
    // =====================================================================

    private fun isPen(e: MotionEvent, idx: Int): Boolean {
        val t = e.getToolType(idx)
        return t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER
    }

    private fun toDoc(x: Float, y: Float): FloatArray {
        tmpPts[0] = x; tmpPts[1] = y
        inverse.mapPoints(tmpPts)
        return tmpPts
    }

    /** 플립된 화면에서도 제스처 방향이 자연스럽도록 좌우 반전을 되돌린 화면 좌표 */
    private fun unflipX(x: Float) = if (flipped) width - x else x

    override fun onHoverEvent(e: MotionEvent): Boolean {
        if (!ready) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                val p = toDoc(e.x, e.y)
                hoverX = p[0]; hoverY = p[1]
                invalidate()
            }
            MotionEvent.ACTION_HOVER_EXIT -> {
                hoverX = Float.NaN; invalidate()
            }
        }
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!ready) return false
        val action = e.actionMasked
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                hoverX = Float.NaN
                tapStartTime = SystemClock.uptimeMillis()
                tapMaxPointers = 1
                tapMoved = false
                tapDownX[0] = e.x; tapDownY[0] = e.y
                val pen = isPen(e, 0)
                if (inputLocked) { mode = Mode.GESTURE_END; return true }
                if (guideEditing) {
                    val g = guideHitTest(e.x, e.y)
                    if (g >= 0) {
                        guideDrag = g; drawPointerId = e.getPointerId(0); mode = Mode.GUIDE; return true
                    }
                    if (pen || !stylusOnly) { mode = Mode.GESTURE_END; return true }
                }
                if (shapeEdit != null) {
                    val hit = shapeHitTest(e.x, e.y)
                    if (hit != SH_NONE) {
                        val p = toDoc(e.x, e.y)
                        beginShapeDrag(hit, p[0], p[1])
                        drawPointerId = e.getPointerId(0); mode = Mode.SHAPE
                        return true
                    }
                    if (pen || !stylusOnly) finishShapeEdit()
                }
                if (pen || !stylusOnly || (transforming && tfHitTest(e.x, e.y) != 0)) {
                    startPointerAction(e, 0, pen)
                } else {
                    mode = Mode.PAN
                    panLastX = unflipX(e.x); panLastY = e.y
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = e.actionIndex
                val cnt = e.pointerCount
                tapMaxPointers = max(tapMaxPointers, cnt)
                if (idx < 5) { tapDownX[idx] = e.getX(idx); tapDownY[idx] = e.getY(idx) }
                val drawingWithPen = (mode == Mode.DRAW || mode == Mode.PATH || mode == Mode.PICK || mode == Mode.VEDIT || mode == Mode.TF || mode == Mode.SHAPE) &&
                    drawPointerId >= 0 && e.findPointerIndex(drawPointerId) >= 0 &&
                    isPen(e, e.findPointerIndex(drawPointerId))
                uiHandler.removeCallbacks(undoHold)
                if (mode == Mode.SHAPE && shapeDrag == DRAG_HOLD) {
                    // 펜을 누른 채 다른 손가락을 대면 반듯한 도형으로
                    shapePerfectDuringHold()
                } else if (drawingWithPen) {
                    // 펜으로 그리는 중 닿은 손바닥은 무시
                } else {
                    uiHandler.removeCallbacks(holdPick)
                    uiHandler.removeCallbacks(shapeHold)
                    if (mode == Mode.DRAW) cancelStroke()
                    if (mode == Mode.PATH) { lassoPath.reset(); invalidate() }
                    if (mode == Mode.SHAPE) shapeDrag = 0
                    if (mode == Mode.PICK) endLoupe()
                    if (cnt >= 2) startGesture(e)
                    if (cnt == 2 && !tapMoved && mode == Mode.GESTURE) {
                        undoHoldDelay = 220L
                        uiHandler.postDelayed(undoHold, 650)
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tapMoved) {
                    for (i in 0 until min(e.pointerCount, 5)) {
                        if (hypot(e.getX(i) - tapDownX[i], e.getY(i) - tapDownY[i]) > touchSlop * 1.5f) tapMoved = true
                    }
                    if (tapMoved) { uiHandler.removeCallbacks(holdPick); uiHandler.removeCallbacks(undoHold) }
                }
                when (mode) {
                    Mode.GUIDE -> {
                        val idx = e.findPointerIndex(drawPointerId)
                        if (idx >= 0) { val p = toDoc(e.getX(idx), e.getY(idx)); moveGuidePoint(p[0], p[1]) }
                    }
                    Mode.DRAW, Mode.PATH, Mode.PICK, Mode.VEDIT, Mode.TF, Mode.SHAPE -> {
                        val idx = e.findPointerIndex(drawPointerId)
                        if (idx >= 0) moveDraw(e, idx)
                    }
                    Mode.PAN -> {
                        val x = unflipX(e.getX(0)); val y = e.getY(0)
                        baseMatrix.postTranslate(x - panLastX, y - panLastY)
                        panLastX = x; panLastY = y
                        updateMatrix()
                    }
                    Mode.GESTURE -> if (e.pointerCount >= 2) moveGesture(e)
                    else -> {}
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val pid = e.getPointerId(e.actionIndex)
                uiHandler.removeCallbacks(undoHold)
                if ((mode == Mode.DRAW || mode == Mode.PATH || mode == Mode.PICK || mode == Mode.VEDIT || mode == Mode.TF || mode == Mode.SHAPE || mode == Mode.GUIDE) && pid == drawPointerId) {
                    finishPointerAction(e, e.actionIndex)
                    mode = Mode.GESTURE_END
                } else if (mode == Mode.GESTURE) {
                    if (e.pointerCount - 1 < 2) mode = Mode.GESTURE_END else startGesture(e, skip = e.actionIndex)
                }
            }
            MotionEvent.ACTION_UP -> {
                uiHandler.removeCallbacks(holdPick)
                uiHandler.removeCallbacks(shapeHold)
                uiHandler.removeCallbacks(undoHold)
                when (mode) {
                    Mode.DRAW, Mode.PATH, Mode.PICK, Mode.VEDIT, Mode.TF, Mode.SHAPE, Mode.GUIDE -> finishPointerAction(e, 0)
                    else -> {}
                }
                val elapsed = SystemClock.uptimeMillis() - tapStartTime
                val quick = elapsed < (if (tapMaxPointers >= 4) 500 else 350)
                if (quick && !tapMoved && !undoHoldFired && mode != Mode.DRAW && mode != Mode.VEDIT && mode != Mode.PICK && mode != Mode.PATH &&
                    mode != Mode.TF && mode != Mode.SHAPE && mode != Mode.GUIDE) {
                    if (tapMaxPointers == 2) undo()
                    else if (tapMaxPointers == 3) redo()
                    else if (tapMaxPointers == 4) listener?.onToggleUi()
                }
                undoHoldFired = false
                mode = Mode.NONE
                drawPointerId = -1
            }
            MotionEvent.ACTION_CANCEL -> {
                uiHandler.removeCallbacks(holdPick)
                uiHandler.removeCallbacks(shapeHold)
                uiHandler.removeCallbacks(undoHold)
                undoHoldFired = false
                endLoupe()
                if (mode == Mode.SHAPE) shapeDrag = 0
                if (mode == Mode.DRAW) cancelStroke()
                lassoPath.reset()
                mode = Mode.NONE
                drawPointerId = -1
                invalidate()
            }
        }
        return true
    }

    private fun startPointerAction(e: MotionEvent, idx: Int, pen: Boolean) {
        drawPointerId = e.getPointerId(idx)
        val p = toDoc(e.getX(idx), e.getY(idx))
        val x = p[0]; val y = p[1]
        val sideButton = (e.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
        val eraserTip = e.getToolType(idx) == MotionEvent.TOOL_TYPE_ERASER
        val cur = doc.current
        if (playing) { mode = Mode.GESTURE_END; return }
        if (transforming) {
            val hit = tfHitTest(e.getX(idx), e.getY(idx))
            if (hit == 0) { mode = Mode.GESTURE_END; return }
            tfDown(hit, x, y)
            mode = Mode.TF
            return
        }
        if (tool == Tool.SELECT && selectShape == SelectShape.WAND) {
            pathStartX = x; pathStartY = y
            mode = Mode.PICK; return
        }
        if (tool == Tool.SELECT) {
            lassoPath.reset(); lassoPath.moveTo(x, y)
            pathStartX = x; pathStartY = y; pathEndX = x; pathEndY = y
            mode = Mode.PATH; invalidate(); return
        }
        if (tool == Tool.TEXT) {
            pathStartX = x; pathStartY = y
            mode = Mode.PICK; return
        }
        if (cur.isFolder && tool != Tool.PICKER) {
            listener?.onMessage("폴더에는 그릴 수 없어요. 폴더 안의 레이어를 고르세요")
            mode = Mode.GESTURE_END; return
        }
        if (cur.isText && tool != Tool.PICKER && tool != Tool.VECTOR_EDIT) {
            listener?.onMessage("텍스트 레이어에는 그릴 수 없어요 (레이어 창 → 래스터화 후 가능)")
            mode = Mode.GESTURE_END; return
        }
        if (tool == Tool.VECTOR_EDIT && !eraserTip && !sideButton) {
            mode = Mode.VEDIT
            vectorDown(x, y)
            return
        }
        if (tool != Tool.PICKER && cur.isAdjust) {
            listener?.onMessage("조정 레이어에는 그릴 수 없어요. 다른 레이어를 고르세요")
            mode = Mode.GESTURE_END; return
        }
        if (cur.isVector && (tool == Tool.FILL || tool == Tool.LASSO_FILL || tool == Tool.LASSO_ERASE ||
                (tool == Tool.SHAPE && shapeFill && shapeType != ShapeType.LINE))) {
            listener?.onMessage("벡터 레이어에서는 선(브러시·지우개·도형 테두리)만 쓸 수 있어요")
            mode = Mode.GESTURE_END; return
        }
        when {
            tool == Tool.BRUSH || tool == Tool.ERASER || eraserTip || sideButton -> {
                val erase = tool == Tool.ERASER || eraserTip || sideButton
                val pr = if (pen) shapePressure(e.getPressure(idx)) else 1f
                beginStroke(x, y, pr, erase)
                mode = Mode.DRAW
                if (holdToPick && !erase && !brushType.smudge) {
                    holdPickX = x; holdPickY = y
                    uiHandler.removeCallbacks(holdPick); uiHandler.postDelayed(holdPick, 600)
                }
            }
            tool == Tool.PICKER -> {
                startLoupe(); pickAt(x, y); updateLoupe(x, y); mode = Mode.PICK
            }
            tool == Tool.FILL -> {
                // 탭한 위치에서 손을 뗄 때 채움
                pathStartX = x; pathStartY = y
                mode = Mode.PICK
            }
            else -> {
                lassoPath.reset()
                lassoPath.moveTo(x, y)
                pathStartX = x; pathStartY = y
                pathEndX = x; pathEndY = y
                mode = Mode.PATH
                invalidate()
            }
        }
    }

    private fun moveDraw(e: MotionEvent, idx: Int) {
        val pen = isPen(e, idx)
        when (mode) {
            Mode.DRAW -> {
                for (h in 0 until e.historySize) {
                    val p = toDoc(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h))
                    strokeTo(p[0], p[1], if (pen) shapePressure(e.getHistoricalPressure(idx, h)) else 1f)
                }
                val p = toDoc(e.getX(idx), e.getY(idx))
                strokeTo(p[0], p[1], if (pen) shapePressure(e.getPressure(idx)) else 1f)
                flushDirty()
                armShapeHold()
            }
            Mode.PICK -> if (tool == Tool.PICKER || holdPicking) {
                val p = toDoc(e.getX(idx), e.getY(idx)); pickAt(p[0], p[1]); updateLoupe(p[0], p[1])
            }
            Mode.SHAPE -> {
                val p = toDoc(e.getX(idx), e.getY(idx)); dragShape(p[0], p[1])
            }
            Mode.VEDIT -> {
                val p = toDoc(e.getX(idx), e.getY(idx)); vectorDrag(p[0], p[1])
            }
            Mode.TF -> {
                val p = toDoc(e.getX(idx), e.getY(idx)); tfDrag(p[0], p[1])
            }
            Mode.PATH -> {
                for (h in 0 until e.historySize) {
                    val p = toDoc(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h))
                    lassoPath.lineTo(p[0], p[1])
                }
                val p = toDoc(e.getX(idx), e.getY(idx))
                lassoPath.lineTo(p[0], p[1])
                pathEndX = p[0]; pathEndY = p[1]
                invalidate()
            }
            else -> {}
        }
    }

    private fun finishPointerAction(e: MotionEvent, idx: Int) {
        when (mode) {
            Mode.DRAW -> {
                val pen = isPen(e, idx)
                val p = toDoc(e.getX(idx), e.getY(idx))
                rawX = p[0]; rawY = p[1]
                rawP = if (pen) max(e.getPressure(idx), lp * 0.5f) else 1f
                endStroke()
            }
            Mode.PICK -> {
                if (tool == Tool.FILL && !tapMoved && !holdPicking) floodFill(pathStartX.toInt(), pathStartY.toInt())
                if (tool == Tool.TEXT && !tapMoved && !holdPicking) listener?.onTextRequest(pathStartX, pathStartY)
                if (tool == Tool.SELECT && selectShape == SelectShape.WAND && !tapMoved && !holdPicking) magicWand(pathStartX.toInt(), pathStartY.toInt())
                endLoupe()
            }
            Mode.SHAPE -> { shapeDrag = 0; invalidate() }
            Mode.GUIDE -> { guideDrag = -1; invalidate() }
            Mode.VEDIT -> vectorUp()
            Mode.TF -> tfUp()
            Mode.PATH -> {
                val p = toDoc(e.getX(idx), e.getY(idx))
                pathEndX = p[0]; pathEndY = p[1]
                applyPathTool()
            }
            else -> {}
        }
    }

    private fun startGesture(e: MotionEvent, skip: Int = -1) {
        val ids = (0 until e.pointerCount).filter { it != skip }.take(2)
        if (ids.size < 2) { mode = Mode.GESTURE_END; return }
        gStart0[0] = unflipX(e.getX(ids[0])); gStart0[1] = e.getY(ids[0])
        gStart1[0] = unflipX(e.getX(ids[1])); gStart1[1] = e.getY(ids[1])
        gStartMatrix.set(baseMatrix)
        mode = Mode.GESTURE
    }

    private fun moveGesture(e: MotionEvent) {
        val ax = unflipX(e.getX(0)); val ay = e.getY(0)
        val bx = unflipX(e.getX(1)); val by = e.getY(1)
        val v0x = gStart1[0] - gStart0[0]; val v0y = gStart1[1] - gStart0[1]
        val v1x = bx - ax; val v1y = by - ay
        val d0 = hypot(v0x, v0y); val d1 = hypot(v1x, v1y)
        if (d0 < 1f) return
        var scale = d1 / d0
        val startScale = currentScale(gStartMatrix)
        val target = (startScale * scale).coerceIn(0.03f, 40f)
        scale = target / startScale
        var angle = Math.toDegrees((atan2(v1y, v1x) - atan2(v0y, v0x)).toDouble()).toFloat()
        // 전체 회전이 0도 근처면 0도로 붙임
        val v = FloatArray(9); gStartMatrix.getValues(v)
        val startRot = Math.toDegrees(atan2(v[Matrix.MSKEW_Y], v[Matrix.MSCALE_X]).toDouble()).toFloat()
        var total = startRot + angle
        total = ((total + 540f) % 360f) - 180f
        if (abs(total) < 4f) angle -= total
        val m = Matrix(gStartMatrix)
        val mx0 = (gStart0[0] + gStart1[0]) / 2f; val my0 = (gStart0[1] + gStart1[1]) / 2f
        val mx1 = (ax + bx) / 2f; val my1 = (ay + by) / 2f
        m.postTranslate(-mx0, -my0)
        m.postScale(scale, scale)
        m.postRotate(angle)
        m.postTranslate(mx1, my1)
        baseMatrix.set(m)
        updateMatrix()
    }

    // =====================================================================
    // 획 처리
    // =====================================================================

    private fun beginStroke(x: Float, y: Float, pressure: Float, erase: Boolean) {
        val st = if (erase) StrokeStyle(
            BrushType.PEN, if (eraserSoft) STAMP_SOFT else STAMP_NONE, eraserSize, eraserOpacity,
            Color.BLACK, true, pressureSize, false, symmetry != Symmetry.NONE,
        ) else StrokeStyle(
            brushType, -1, brushSize, brushOpacity, color, false,
            pressureSize, pressureOpacity, symmetry != Symmetry.NONE && !brushType.smudge,
        )
        curStroke = st
        strokeSeed = kotlin.random.Random.nextInt()
        dab.rnd = kotlin.random.Random(strokeSeed)
        smudging = !erase && brushType.smudge && !doc.current.isVector
        if (smudging) {
            smudgeBefore = doc.current.bitmap.copy(Bitmap.Config.ARGB_8888, false)
            smudgePrevX = x; smudgePrevY = y
        }
        strokeIsEraser = erase
        stroking = true
        strokeDirty.setEmpty()
        val p = pressure.coerceIn(0.05f, 1f)
        sx = x; sy = y; sp = p
        lx = x; ly = y; lp = p
        rawX = x; rawY = y; rawP = p
        leftover = 0f
        recPts.clear(); recPts.add(x, y, p)
        assistDir = null; assistX0 = x; assistY0 = y
        holdRefX = x; holdRefY = y
        putDab(x, y, p)
        flushDirty()
    }

    private fun strokeTo(x0: Float, y0: Float, pressure: Float) {
        var x = x0; var y = y0
        if (guideAssist && guide != GuideType.NONE && !strokeIsEraser) {
            val q = assistProject(x, y) ?: return
            x = q[0]; y = q[1]
        }
        rawX = x; rawY = y
        val p = pressure.coerceIn(0.05f, 1f)
        rawP = p
        val s = stabilization.coerceIn(0f, 1f)
        val k = 1f / (1f + s * s * 40f)
        sx += (x - sx) * k
        sy += (y - sy) * k
        sp += (p - sp) * max(k, 0.35f)
        segmentTo(sx, sy, sp)
    }

    private fun spacingFor(st: StrokeStyle, p: Float): Float {
        val type = st.type
        val sp = if (st.stampOverride == STAMP_SOFT) 0.12f else type.spacing
        return max(0.4f, diameterFor(st, p) * sp)
    }

    private fun diameterFor(st: StrokeStyle, p: Float): Float {
        if (!st.usePressureSize) return st.size
        val minR = st.type.minRatio
        return st.size * (minR + (1f - minR) * p)
    }

    private fun segmentTo(x: Float, y: Float, p: Float) {
        val st = curStroke ?: return
        val dx = x - lx; val dy = y - ly
        val dist = hypot(dx, dy)
        if (dist < 0.01f) { lp = p; return }
        recPts.add(x, y, p)
        strokeDir = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
        var pos = spacingFor(st, lp) - leftover
        var lastDabPos = -leftover
        while (pos <= dist) {
            val f = pos / dist
            val pp = lp + (p - lp) * f
            putDab(lx + dx * f, ly + dy * f, pp)
            lastDabPos = pos
            pos += spacingFor(st, pp)
        }
        leftover = dist - lastDabPos
        lx = x; ly = y; lp = p
    }

    private var strokeDir = 0f
    private var strokeSeed = 0

    // ---------- 손가락(문지르기) ----------
    private var smudging = false
    private var smudgeBefore: Bitmap? = null
    private var smudgePrevX = 0f
    private var smudgePrevY = 0f
    private val smudgePaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** 이전 위치의 그림을 부드러운 원 모양으로 떠서 지금 위치에 얹는다 */
    private fun smudgeDab(x: Float, y: Float, d: Float, strength: Float) {
        val l = doc.current
        val r = max(2, (d / 2f).toInt())
        val size = r * 2
        val patch = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val pc = Canvas(patch)
        val sx0 = (smudgePrevX - r).toInt(); val sy0 = (smudgePrevY - r).toInt()
        pc.drawBitmap(l.bitmap, Rect(sx0, sy0, sx0 + size, sy0 + size), Rect(0, 0, size, size), null)
        pc.drawBitmap(Stamps.soft, null, RectF(0f, 0f, size.toFloat(), size.toFloat()), dstInPaint)
        smudgePaint.alpha = (strength.coerceIn(0f, 1f) * 255).toInt()
        val dx0 = (x - r).toInt(); val dy0 = (y - r).toInt()
        Canvas(l.bitmap).drawBitmap(patch, dx0.toFloat(), dy0.toFloat(), smudgePaint)
        patch.recycle()
        smudgePrevX = x; smudgePrevY = y
        val rr = r + 2f
        strokeDirty.union(x - rr, y - rr, x + rr, y + rr)
        frameDirty.union(x - rr, y - rr, x + rr, y + rr)
    }

    private fun commitSmudge() {
        val l = doc.current
        val before = smudgeBefore
        smudgeBefore = null
        smudging = false
        stroking = false
        curStroke = null
        frameDirty.setEmpty()
        val r = Rect(); strokeDirty.roundOut(r)
        if (before != null && r.intersect(0, 0, doc.width, doc.height) && !r.isEmpty) {
            val b = Bitmap.createBitmap(before, r.left, r.top, r.width(), r.height())
            val a = Bitmap.createBitmap(l.bitmap, r.left, r.top, r.width(), r.height())
            history.push(PixelEdit(l, Rect(r), b, a))
            recomposite(RectF(r))
            listener?.onHistoryChanged(); listener?.onModified()
        }
        before?.recycle()
    }

    private fun putDab(x: Float, y: Float, p: Float) {
        val st = curStroke ?: return
        val d = diameterFor(st, p) * dabScale
        if (smudging) { smudgeDab(x, y, d, st.type.flow * (0.3f + 0.7f * p) * st.opacity); return }
        val baseAlpha = if (st.stampOverride >= 0 && st.erase) 1f else st.type.flow
        val usePO = st.usePressureOpacity || (st.stampOverride < 0 && st.type.pressureOpacity)
        val a = if (usePO) baseAlpha * (0.15f + 0.85f * p) else baseAlpha
        val r = d / 2f * (if (st.stampOverride >= 0) 1f else st.type.reach) + 2f
        if (st.symmetric) {
            for (pt in symmetryPoints(x, y)) {
                dab.dab(strokeCanvas, st.type, st.stampOverride, pt[0], pt[1], d, st.color, a, strokeDir)
                strokeDirty.union(pt[0] - r, pt[1] - r, pt[0] + r, pt[1] + r)
                frameDirty.union(pt[0] - r, pt[1] - r, pt[0] + r, pt[1] + r)
            }
        } else {
            dab.dab(strokeCanvas, st.type, st.stampOverride, x, y, d, st.color, a, strokeDir)
            strokeDirty.union(x - r, y - r, x + r, y + r)
            frameDirty.union(x - r, y - r, x + r, y + r)
        }
    }

    private fun symmetryPoints(x: Float, y: Float): List<FloatArray> {
        val cx = doc.width / 2f; val cy = doc.height / 2f
        return when (symmetry) {
            Symmetry.NONE -> listOf(floatArrayOf(x, y))
            Symmetry.MIRROR_X -> listOf(floatArrayOf(x, y), floatArrayOf(2 * cx - x, y))
            Symmetry.MIRROR_Y -> listOf(floatArrayOf(x, y), floatArrayOf(x, 2 * cy - y))
            Symmetry.QUAD -> listOf(
                floatArrayOf(x, y), floatArrayOf(2 * cx - x, y),
                floatArrayOf(x, 2 * cy - y), floatArrayOf(2 * cx - x, 2 * cy - y),
            )
            Symmetry.RADIAL -> {
                val n = radialCount.coerceIn(2, 24)
                val out = ArrayList<FloatArray>(n)
                val dx = x - cx; val dy = y - cy
                for (k in 0 until n) {
                    val a = Math.PI * 2 * k / n
                    val c = cos(a).toFloat(); val s = sin(a).toFloat()
                    out.add(floatArrayOf(cx + dx * c - dy * s, cy + dx * s + dy * c))
                }
                out
            }
        }
    }

    /** 이번 입력 이벤트에서 새로 칠해진 부분만 다시 합성 */
    private fun flushDirty() {
        if (frameDirty.isEmpty) return
        val r = RectF(frameDirty)
        frameDirty.setEmpty()
        if (r.intersect(0f, 0f, doc.width.toFloat(), doc.height.toFloat())) recomposite(r)
    }

    private fun endStroke() {
        if (!stroking) return
        // 손떨림 보정으로 뒤처진 끝부분을 실제 펜 끝까지 이어 그림
        if (stabilization > 0f) segmentTo(rawX, rawY, rawP)
        uiHandler.removeCallbacks(shapeHold)
        if ((taperStart > 0f || taperEnd > 0f) && !smudging && !strokeIsEraser && doc.current.vector == null) replayTapered()
        commitStroke()
    }

    /** 벡터 레이어용으로 기록한 획의 점들 (x, y, 필압) */
    private class FloatList {
        var a = FloatArray(768); var n = 0
        fun clear() { n = 0 }
        fun add(x: Float, y: Float, p: Float) {
            if (n + 3 > a.size) a = a.copyOf(a.size * 2)
            a[n++] = x; a[n++] = y; a[n++] = p
        }
        fun toArray(): FloatArray = a.copyOf(n)
    }
    private val recPts = FloatList()

    private fun commitStroke() {
        if (smudging) { commitSmudge(); return }
        val layer = doc.current
        val vec = layer.vector
        if (vec != null) { commitVectorStroke(layer, vec); return }
        val r = Rect()
        strokeDirty.roundOut(r)
        val ok = r.intersect(0, 0, doc.width, doc.height)
        if (ok && !r.isEmpty) {
            val before = Bitmap.createBitmap(layer.bitmap, r.left, r.top, r.width(), r.height())
            val c = Canvas(layer.bitmap)
            c.save()
            c.clipRect(r)
            selection?.let { c.clipPath(it) }
            c.drawBitmap(strokeBmp, 0f, 0f, strokePaintFor(layer))
            c.restore()
            val after = Bitmap.createBitmap(layer.bitmap, r.left, r.top, r.width(), r.height())
            history.push(PixelEdit(layer, Rect(r), before, after))
            strokeCanvas.save(); strokeCanvas.clipRect(r)
            strokeCanvas.drawColor(0, PorterDuff.Mode.CLEAR)
            strokeCanvas.restore()
        }
        stroking = false
        curStroke = null
        frameDirty.setEmpty()
        val rf = RectF(r)
        if (ok) recomposite(rf) else invalidate()
        listener?.onHistoryChanged()
        listener?.onModified()
    }

    private fun cancelStroke() {
        if (!stroking) return
        if (smudging) {
            smudgeBefore?.let { Canvas(doc.current.bitmap).drawBitmap(it, 0f, 0f, srcPaint); it.recycle() }
            smudgeBefore = null; smudging = false
            stroking = false; curStroke = null
            recompositeAll()
            return
        }
        val r = Rect(); strokeDirty.roundOut(r)
        strokeCanvas.drawColor(0, PorterDuff.Mode.CLEAR)
        stroking = false
        curStroke = null
        frameDirty.setEmpty()
        recomposite(RectF(r))
    }

    // =====================================================================
    // 스포이드 / 채우기 / 올가미 / 도형
    // =====================================================================

    /** 화면에 붙어 있지 않을 때도(테스트) 바로 도는 메인 스레드 핸들러 */
    private val uiHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var holdPickX = 0f
    private var holdPickY = 0f
    /** 가만히 누르고 있으면: 방금 시작한 점을 취소하고 그 자리 색을 고름 */
    private val holdPick = Runnable {
        if (mode == Mode.DRAW && !tapMoved && stroking) {
            uiHandler.removeCallbacks(shapeHold)
            cancelStroke()
            startLoupe()
            pickAt(holdPickX, holdPickY)
            updateLoupe(holdPickX, holdPickY)
            holdPicking = true
            mode = Mode.PICK
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            listener?.onMessage("색을 골랐어요 (길게 누르기 스포이드)")
        }
    }

    // ---------- 브러시 크기 미리보기 원 ----------
    private var previewSize = 0f
    private var previewUntil = 0L
    private val previewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val hideRunnable = Runnable { invalidate() }

    /** 크기를 바꾸는 동안 화면 가운데에 실제 굵기 원을 잠깐 보여 줌 (문서 픽셀 기준) */
    fun showSizePreview(size: Float) {
        previewSize = size
        previewUntil = SystemClock.uptimeMillis() + 900
        invalidate()
        uiHandler.removeCallbacks(hideRunnable); uiHandler.postDelayed(hideRunnable, 950)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (previewSize > 0f && SystemClock.uptimeMillis() < previewUntil) {
            val r = max(1.5f, previewSize * currentScale() / 2f)
            val cx = width / 2f; val cy = height / 2f
            previewPaint.strokeWidth = 3f; previewPaint.color = 0x99000000.toInt()
            canvas.drawCircle(cx, cy, r, previewPaint)
            previewPaint.strokeWidth = 1.5f; previewPaint.color = 0xFFFFFFFF.toInt()
            canvas.drawCircle(cx, cy, r, previewPaint)
        }
        drawLoupe(canvas)
    }

    private fun pickAt(x: Float, y: Float) {
        val c = compositePixel(x.toInt(), y.toInt()) or 0xFF000000.toInt()
        color = c
        listener?.onColorPicked(c)
    }

    /** 미리 그린 마스크(strokeBmp)를 현재 레이어에 확정 */
    private fun commitMask(bounds: RectF, erase: Boolean, opacity: Float) {
        curStroke = StrokeStyle(BrushType.PEN, -1, 1f, opacity, color, erase, false, false, false)
        stroking = true
        strokeDirty.set(bounds)
        strokeDirty.inset(-2f, -2f)
        commitStroke()
    }

    private fun applyPathTool() {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = this@CanvasView.color }
        when (tool) {
            Tool.SELECT -> {
                val path = if (selectShape == SelectShape.RECT) shapePath(true) else Path(lassoPath).apply { close() }
                val b = RectF(); path.computeBounds(b, true)
                setSelection(if (b.width() < 3 || b.height() < 3) null else path)
            }
            Tool.LASSO_FILL, Tool.LASSO_ERASE -> {
                lassoPath.close()
                val b = RectF(); lassoPath.computeBounds(b, true)
                if (b.width() > 1 && b.height() > 1) {
                    fill.color = if (tool == Tool.LASSO_ERASE) Color.BLACK else color
                    strokeCanvas.drawPath(lassoPath, fill)
                    commitMask(b, tool == Tool.LASSO_ERASE, if (tool == Tool.LASSO_ERASE) 1f else brushOpacity)
                }
            }
            Tool.SHAPE -> {
                // 도형 도구로 그린 도형도 손잡이로 고칠 수 있게 편집 상태로
                val l = min(pathStartX, pathEndX); val t = min(pathStartY, pathEndY)
                val r = max(pathStartX, pathEndX); val b = max(pathStartY, pathEndY)
                val sh: QShape? = when (shapeType) {
                    ShapeType.LINE -> if (hypot(pathEndX - pathStartX, pathEndY - pathStartY) < 2f) null else QShape(QKind.LINE).apply {
                        pts.add(android.graphics.PointF(pathStartX, pathStartY)); pts.add(android.graphics.PointF(pathEndX, pathEndY))
                    }
                    ShapeType.RECT -> if (r - l < 2f || b - t < 2f) null else QShape(QKind.QUAD).apply {
                        pts.add(android.graphics.PointF(l, t)); pts.add(android.graphics.PointF(r, t))
                        pts.add(android.graphics.PointF(r, b)); pts.add(android.graphics.PointF(l, b))
                    }
                    ShapeType.ELLIPSE -> if (r - l < 2f || b - t < 2f) null else QShape(QKind.ELLIPSE).apply {
                        cx = (l + r) / 2f; cy = (t + b) / 2f; rx = (r - l) / 2f; ry = (b - t) / 2f
                    }
                }
                if (sh != null) {
                    sh.pressure = 1f
                    sh.fill = shapeFill && sh.closed && !doc.current.isVector
                    strokeSeed = kotlin.random.Random.nextInt()
                    startShapeEdit(sh, StrokeStyle(brushType, -1, brushSize, brushOpacity, color, false, false, false, false))
                }
            }
            else -> {}
        }
        lassoPath.reset()
        invalidate()
    }

    private fun shapePath(forceRect: Boolean = false): Path {
        val p = Path()
        val l = min(pathStartX, pathEndX); val t = min(pathStartY, pathEndY)
        val r = max(pathStartX, pathEndX); val b = max(pathStartY, pathEndY)
        if (forceRect) { p.addRect(l, t, r, b, Path.Direction.CW); return p }
        when (shapeType) {
            ShapeType.LINE -> { p.moveTo(pathStartX, pathStartY); p.lineTo(pathEndX, pathEndY) }
            ShapeType.RECT -> p.addRect(l, t, r, b, Path.Direction.CW)
            ShapeType.ELLIPSE -> p.addOval(l, t, r, b, Path.Direction.CW)
        }
        return p
    }

    /** 채우기·자동 선택이 같이 쓰는 영역 찾기. 결과: 마스크와 범위 (없으면 null) */
    private class FloodResult(val mask: BooleanArray, val minX: Int, val minY: Int, val maxX: Int, val maxY: Int)

    private fun floodMask(px: Int, py: Int, tolerance: Int, gap: Int): FloodResult? {
        val w = doc.width; val h = doc.height
        if (px < 0 || py < 0 || px >= w || py >= h) return null
        val src: Bitmap = if (fillReferenceAll) flatten(false) else doc.current.bitmap
        val pix = IntArray(w * h)
        src.getPixels(pix, 0, w, 0, 0, w, h)
        if (src !== doc.current.bitmap) src.recycle()
        val target = pix[py * w + px]
        val tol = (tolerance * 255 / 100)
        val tr = (target shr 16) and 0xFF; val tg = (target shr 8) and 0xFF; val tb = target and 0xFF; val ta = target ushr 24
        // 지나갈 수 있는 픽셀 (비슷한 색)
        val pass = BooleanArray(w * h)
        for (i in 0 until w * h) {
            val c = pix[i]
            val da = abs((c ushr 24) - ta)
            val dr = abs(((c shr 16) and 0xFF) - tr)
            val dg = abs(((c shr 8) and 0xFF) - tg)
            val db = abs((c and 0xFF) - tb)
            pass[i] = max(max(da, dr), max(dg, db)) <= tol
        }
        val g = gap.coerceIn(0, 40)
        var walls: BooleanArray? = null
        var region = pass
        if (g > 0) {
            // 틈 메우기: 선을 g 만큼 두껍게 해서 작은 틈을 막고 채운 다음, 다시 g 만큼 넓힘
            val wall = BooleanArray(w * h) { !pass[it] }
            val thick = dilate(wall, w, h, g)
            if (!thick[py * w + px]) {
                walls = wall
                region = BooleanArray(w * h) { !thick[it] }
            }
        }
        val mask = BooleanArray(w * h)
        val stack = IntArray(w * h / 4 + 1024)
        var sp = 0
        fun push(v: Int) { if (sp < stack.size) stack[sp++] = v }
        push(py * w + px)
        var minX = px; var maxX = px; var minY = py; var maxY = py
        while (sp > 0) {
            val idx = stack[--sp]
            val y = idx / w
            var x = idx % w
            if (mask[idx] || !region[idx]) continue
            while (x > 0 && !mask[y * w + x - 1] && region[y * w + x - 1]) x--
            var spanUp = false; var spanDown = false
            while (x < w && !mask[y * w + x] && region[y * w + x]) {
                mask[y * w + x] = true
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
                if (y > 0) {
                    val up = (y - 1) * w + x
                    val ok = !mask[up] && region[up]
                    if (ok && !spanUp) { push(up); spanUp = true } else if (!ok) spanUp = false
                }
                if (y < h - 1) {
                    val dn = (y + 1) * w + x
                    val ok = !mask[dn] && region[dn]
                    if (ok && !spanDown) { push(dn); spanDown = true } else if (!ok) spanDown = false
                }
                x++
            }
        }
        if (walls != null) {
            // 줄였던 만큼 다시 넓히되 선 위로는 넘지 않음
            val grown = dilate(mask, w, h, g + 1)
            minX = max(0, minX - g - 1); minY = max(0, minY - g - 1)
            maxX = min(w - 1, maxX + g + 1); maxY = min(h - 1, maxY + g + 1)
            for (y in minY..maxY) for (x in minX..maxX) {
                val i = y * w + x
                mask[i] = grown[i] && !walls[i]
            }
        }
        return FloodResult(mask, minX, minY, maxX, maxY)
    }

    /** 정사각형 범위(반지름 r)로 참인 곳을 넓힘 — 가로·세로 두 번에 나눠 빠르게 */
    private fun dilate(src: BooleanArray, w: Int, h: Int, r: Int): BooleanArray {
        val tmp = BooleanArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            var cnt = 0
            for (x in 0 until min(r, w)) if (src[row + x]) cnt++
            for (x in 0 until w) {
                val add = x + r; if (add < w && src[row + add]) cnt++
                val rem = x - r - 1; if (rem >= 0 && src[row + rem]) cnt--
                tmp[row + x] = cnt > 0
            }
        }
        val out = BooleanArray(w * h)
        for (x in 0 until w) {
            var cnt = 0
            for (y in 0 until min(r, h)) if (tmp[y * w + x]) cnt++
            for (y in 0 until h) {
                val add = y + r; if (add < h && tmp[add * w + x]) cnt++
                val rem = y - r - 1; if (rem >= 0 && tmp[rem * w + x]) cnt--
                out[y * w + x] = cnt > 0
            }
        }
        return out
    }

    private fun floodFill(px: Int, py: Int) {
        val fr = floodMask(px, py, fillTolerance, fillGapClose) ?: return
        val w = doc.width; val h = doc.height
        val mask = fr.mask
        // 선과 채움 사이 틈이 안 생기도록 1픽셀 넓힘
        val minX = max(0, fr.minX - 1); val minY = max(0, fr.minY - 1)
        val maxX = min(w - 1, fr.maxX + 1); val maxY = min(h - 1, fr.maxY + 1)
        val bw = maxX - minX + 1; val bh = maxY - minY + 1
        val out = IntArray(bw * bh)
        val c = color or 0xFF000000.toInt()
        for (y in minY..maxY) for (x in minX..maxX) {
            val i = y * w + x
            var m = mask[i]
            if (!m) {
                m = (x > 0 && mask[i - 1]) || (x < w - 1 && mask[i + 1]) ||
                    (y > 0 && mask[i - w]) || (y < h - 1 && mask[i + w])
            }
            if (m) out[(y - minY) * bw + (x - minX)] = c
        }
        strokeBmp.setPixels(out, 0, bw, minX, minY, bw, bh)
        commitMask(RectF(minX.toFloat(), minY.toFloat(), (maxX + 1).toFloat(), (maxY + 1).toFloat()), false, brushOpacity)
    }

    /** 자동 선택(마술봉): 누른 곳과 비슷한 색으로 이어진 영역을 선택 */
    fun magicWand(px: Int, py: Int) {
        val fr = floodMask(px, py, wandTolerance, 0) ?: return
        val w = doc.width
        val path = Path()
        // 같은 가로 구간이 이어지는 줄은 하나의 사각형으로 합침
        val open = HashMap<Long, IntArray>()   // (x0,x1) → [x0, y0, x1, y1]
        var count = 0
        for (y in fr.minY..fr.maxY + 1) {
            val seen = HashSet<Long>()
            if (y <= fr.maxY) {
                var x = fr.minX
                while (x <= fr.maxX) {
                    if (!fr.mask[y * w + x]) { x++; continue }
                    val x0 = x
                    while (x <= fr.maxX && fr.mask[y * w + x]) x++
                    val key = (x0.toLong() shl 32) or x.toLong()
                    val o = open[key]
                    if (o != null && o[3] == y) o[3] = y + 1 else open[key] = intArrayOf(x0, y, x, y + 1)
                    seen.add(key)
                }
            }
            val it = open.entries.iterator()
            while (it.hasNext()) {
                val en = it.next()
                if (en.key !in seen) {
                    val r = en.value
                    path.addRect(r[0].toFloat(), r[1].toFloat(), r[2].toFloat(), r[3].toFloat(), Path.Direction.CW)
                    count++
                    it.remove()
                }
            }
        }
        if (count == 0) return
        val clip = android.graphics.Region(fr.minX - 1, fr.minY - 1, fr.maxX + 2, fr.maxY + 2)
        val region = android.graphics.Region()
        region.setPath(path, clip)
        val outline = region.boundaryPath
        setSelection(outline)
        listener?.onMessage("자동 선택: 비슷한 색으로 이어진 곳을 골랐어요")
    }

    // =====================================================================
    // 실행 취소 / 레이어 작업
    // =====================================================================

    fun undo() {
        if (shapeEdit != null) { cancelShapeEdit(); return }
        if (stroking) return
        if (transforming) { cancelTransform(); return }
        val e = history.popUndo() ?: return
        applyEdit(e, true)
        afterEdit()
    }

    fun redo() {
        if (shapeEdit != null) finishShapeEdit()
        if (stroking || transforming) return
        val e = history.popRedo() ?: return
        applyEdit(e, false)
        afterEdit()
    }

    private fun afterEdit() {
        doc.ensureCurrent()
        recompositeAll()
        listener?.onLayersChanged()
        listener?.onHistoryChanged()
        listener?.onModified()
    }

    private fun applyEdit(e: Edit, undo: Boolean) {
        when (e) {
            is PixelEdit -> {
                val c = Canvas(e.layer.bitmap)
                c.drawBitmap(if (undo) e.before else e.after, e.rect.left.toFloat(), e.rect.top.toFloat(), srcPaint)
            }
            is AddLayerEdit -> if (undo) removeLayerRaw(e.layer) else insertLayerRaw(e.index, e.layer)
            is RemoveLayerEdit -> if (undo) insertLayerRaw(e.index, e.layer) else removeLayerRaw(e.layer)
            is MoveLayerEdit -> if (undo) moveRaw(e.to, e.from) else moveRaw(e.from, e.to)
            is PropsEdit -> e.layer.apply(if (undo) e.before else e.after)
            is BgEdit -> doc.bgColor = if (undo) e.before else e.after
            is AdjEdit -> e.layer.adjust = (if (undo) e.before else e.after)?.copy()
            is TextSpecEdit -> e.layer.text = if (undo) e.before else e.after
            is StructureEdit -> applyStructure(if (undo) e.before else e.after)
            is VectorEdit -> {
                val list = if (undo) e.before else e.after
                e.layer.vector = list?.toMutableList()
                if (list != null) VectorRenderer.renderAll(e.layer.bitmap, list)
                vSel.clear()
                listener?.onVectorSelection(0)
            }
            is CompoundEdit -> {
                val list = if (undo) e.edits.asReversed() else e.edits
                for (x in list) applyEdit(x, undo)
            }
        }
    }

    private fun insertLayerRaw(index: Int, l: Layer) {
        doc.layers.add(index.coerceIn(0, doc.layers.size), l)
        doc.current = l
    }

    private fun removeLayerRaw(l: Layer) {
        val i = doc.layers.indexOf(l)
        doc.layers.remove(l)
        if (doc.current === l && doc.layers.isNotEmpty()) doc.current = doc.layers[(i - 1).coerceIn(0, doc.layers.size - 1)]
    }

    private fun moveRaw(from: Int, to: Int) {
        if (from !in doc.layers.indices || to !in doc.layers.indices) return
        val l = doc.layers.removeAt(from)
        doc.layers.add(to, l)
    }

    private fun pushAndRefresh(e: Edit) {
        history.push(e)
        afterEdit()
    }

    fun addLayer() {
        settleShape()
        val l = Layer.blank(doc.width, doc.height, doc.nextLayerName())
        l.parent = doc.current.let { if (it.isFolder) null else it.parent }
        val idx = doc.currentIndex + 1
        insertLayerRaw(idx, l)
        pushAndRefresh(AddLayerEdit(l, idx))
    }

    fun duplicateLayer() {
        settleShape()
        val src = doc.current
        if (src.isFolder) {
            val before = snapshot()
            val kids = childrenOf(src)
            val nf = Layer(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), src.name + " 복사")
            nf.isFolder = true; nf.apply(src.props().copy(name = src.name + " 복사"))
            val copies = kids.map { k ->
                Layer(k.bitmap.copy(Bitmap.Config.ARGB_8888, true), k.name).also {
                    it.apply(k.props()); it.adjust = k.adjust?.copy(); it.vector = k.vector?.toMutableList(); it.text = k.text; it.parent = nf
                }
            }
            val at = doc.layers.indexOf(src) + 1
            doc.layers.addAll(at, copies + nf)
            commitStructure(before, nf)
            return
        }
        val l = Layer(src.bitmap.copy(Bitmap.Config.ARGB_8888, true), src.name + " 복사")
        l.apply(src.props().copy(name = src.name + " 복사"))
        l.adjust = src.adjust?.copy()
        l.vector = src.vector?.toMutableList()
        l.text = src.text
        l.parent = src.parent
        val idx = doc.currentIndex + 1
        insertLayerRaw(idx, l)
        pushAndRefresh(AddLayerEdit(l, idx))
    }

    fun deleteLayer() {
        settleShape()
        if (doc.layers.size <= 1) { clearLayer(); return }
        val l = doc.current
        if (l.isFolder) {
            val before = snapshot()
            val gone = block(l).toSet()
            if (gone.size >= doc.layers.size) { listener?.onMessage("레이어가 하나는 남아야 해요"); return }
            val idx = doc.layers.indexOf(l)
            doc.layers.removeAll(gone)
            commitStructure(before, doc.layers[(idx - gone.size).coerceIn(0, doc.layers.size - 1)])
            return
        }
        val idx = doc.currentIndex
        removeLayerRaw(l)
        pushAndRefresh(RemoveLayerEdit(l, idx))
    }

    fun moveLayer(up: Boolean) {
        settleShape()
        val cur = doc.current
        if (cur.isFolder || cur.parent != null || doc.layers.any { it.isFolder }) { moveBlock(up); return }
        val from = doc.currentIndex
        val to = if (up) from + 1 else from - 1
        if (to !in doc.layers.indices) return
        moveRaw(from, to)
        pushAndRefresh(MoveLayerEdit(from, to))
    }

    /** 폴더가 있을 때의 순서 바꾸기: 폴더는 통째로, 폴더 안 레이어는 폴더 안에서만 움직임 */
    private fun moveBlock(up: Boolean) {
        val cur = doc.current
        val before = snapshot()
        val list = doc.layers
        if (cur.parent != null) {
            val i = list.indexOf(cur)
            val j = if (up) i + 1 else i - 1
            val other = list.getOrNull(j) ?: return
            if (other.parent !== cur.parent) return
            list[i] = other; list[j] = cur
            commitStructure(before, cur); return
        }
        val mine = block(cur)
        val lo = list.indexOf(mine.first()); val hi = list.indexOf(mine.last())
        val neighbor = if (up) list.getOrNull(hi + 1) else list.getOrNull(lo - 1) ?: return
        neighbor ?: return
        val nb = block(neighbor.parent ?: neighbor)
        val all = ArrayList(list)
        all.removeAll((mine + nb).toSet())
        val insertAt = if (up) all.size.coerceAtMost(lo) else (list.indexOf(nb.first())).coerceAtMost(all.size)
        val seq = if (up) nb + mine else mine + nb
        all.addAll(insertAt.coerceIn(0, all.size), seq)
        list.clear(); list.addAll(all)
        commitStructure(before, cur)
    }

    fun mergeDown() {
        settleShape()
        val idx = doc.currentIndex
        if (idx <= 0) return
        if (doc.current.parent !== doc.layers[idx - 1].parent && !doc.layers[idx - 1].isFolder) {
            listener?.onMessage("폴더 안과 밖의 레이어는 합칠 수 없어요"); return
        }
        val top = doc.current
        val below = doc.layers[idx - 1]
        if (below.isAdjust || below.isVector || below.isText || below.isFolder || top.isFolder) {
            if (below.isText || below.isFolder || top.isFolder) {
                listener?.onMessage(if (below.isText) "아래 레이어가 텍스트 레이어라 합칠 수 없어요 (먼저 래스터화하세요)" else "폴더는 '폴더 합치기'를 쓰세요")
                return
            }
            listener?.onMessage("아래 레이어가 ${if (below.isAdjust) "조정" else "벡터"} 레이어라 합칠 수 없어요" +
                if (below.isVector) " (먼저 래스터화하세요)" else "")
            return
        }
        val full = Rect(0, 0, doc.width, doc.height)
        val before = below.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        val c = Canvas(below.bitmap)
        val topAdj = top.adjust
        if (topAdj != null) {
            // 조정 레이어를 아래로 병합 = 아래 레이어에 보정을 실제로 적용
            if (top.visible) Adjust.applyToBitmap(below.bitmap, topAdj.op(), top.opacity)
        } else if (top.visible) c.drawBitmap(top.bitmap, 0f, 0f, paintFor(Paint(), top))
        val after = below.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        removeLayerRaw(top)
        doc.current = below
        pushAndRefresh(CompoundEdit(listOf(PixelEdit(below, full, before, after), RemoveLayerEdit(top, idx))))
    }

    fun clearLayer() {
        settleShape()
        val l = doc.current
        if (l.isAdjust) return
        val vec = l.vector
        if (vec != null) {
            val before = vec.toList()
            l.vector = mutableListOf()
            l.bitmap.eraseColor(0)
            pushAndRefresh(VectorEdit(l, before, emptyList()))
            return
        }
        val full = Rect(0, 0, doc.width, doc.height)
        val before = l.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        l.bitmap.eraseColor(0)
        val after = l.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        pushAndRefresh(PixelEdit(l, full, before, after))
    }

    /** 레이어 좌우 뒤집기 (그림 자체를 뒤집음) */
    fun flipLayerContent(horizontal: Boolean) {
        settleShape()
        val l = doc.current
        if (l.isAdjust) return
        val vec = l.vector
        if (vec != null) {
            val before = vec.toList()
            val after = if (horizontal) before.map { it.mirroredX(doc.width / 2f) }
            else before.map { s -> s.scaled(1f, 0f, 0f).let { m ->
                val p = m.pts.copyOf(); for (i in 0 until m.count) p[i * 3 + 1] = doc.height - p[i * 3 + 1]
                VStroke(p, m.color, m.size, m.opacity, m.type, m.usePressure, m.seed) } }
            l.vector = after.toMutableList()
            VectorRenderer.renderAll(l.bitmap, after)
            pushAndRefresh(VectorEdit(l, before, after))
            return
        }
        val full = Rect(0, 0, doc.width, doc.height)
        val before = l.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        val m = Matrix()
        if (horizontal) m.setScale(-1f, 1f, doc.width / 2f, doc.height / 2f)
        else m.setScale(1f, -1f, doc.width / 2f, doc.height / 2f)
        l.bitmap.eraseColor(0)
        Canvas(l.bitmap).drawBitmap(before, m, Paint(Paint.FILTER_BITMAP_FLAG))
        val after = l.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        pushAndRefresh(PixelEdit(l, full, before, after))
    }

    fun selectLayer(l: Layer) {
        settleShape()
        doc.current = l
        vSel.clear(); listener?.onVectorSelection(0)
        if (doc.anim.enabled) recompositeAll()
        listener?.onLayersChanged()
    }

    /** 슬라이더를 움직이는 중: 기록 없이 바로 반영 */
    fun previewProps(l: Layer, p: LayerProps) {
        settleShape()
        l.apply(p)
        recompositeAll()
    }

    fun commitProps(l: Layer, before: LayerProps, after: LayerProps) {
        settleShape()
        l.apply(after)
        if (before != after) pushAndRefresh(PropsEdit(l, before, after)) else recompositeAll()
    }

    fun setBackground(c: Int) {
        settleShape()
        val before = doc.bgColor
        doc.bgColor = c
        pushAndRefresh(BgEdit(before, c))
    }

    fun layerThumb(l: Layer, maxSide: Int): Bitmap {
        val s = maxSide.toFloat() / max(doc.width, doc.height)
        val w = max(1, (doc.width * s).toInt()); val h = max(1, (doc.height * s).toInt())
        return Bitmap.createScaledBitmap(l.bitmap, w, h, true)
    }

    // =====================================================================
    // 벡터 레이어
    // =====================================================================

    fun addVectorLayer() {
        settleShape()
        val l = Layer.blank(doc.width, doc.height, "벡터 " + doc.nextLayerName().removePrefix("레이어 "))
        l.vector = mutableListOf()
        l.parent = doc.current.let { if (it.isFolder) null else it.parent }
        val idx = doc.currentIndex + 1
        insertLayerRaw(idx, l)
        pushAndRefresh(AddLayerEdit(l, idx))
    }

    /** 벡터 레이어를 일반(래스터) 레이어로 바꿈 */
    fun rasterizeCurrent() {
        settleShape()
        val l = doc.current
        val spec = l.text
        if (spec != null) {
            l.text = null
            pushAndRefresh(TextSpecEdit(l, spec, null))
            return
        }
        val vec = l.vector ?: return
        l.vector = null
        pushAndRefresh(VectorEdit(l, vec.toList(), null))
    }

    private fun commitVectorStroke(layer: Layer, vec: MutableList<VStroke>) {
        val st = curStroke
        strokeCanvas.drawColor(0, PorterDuff.Mode.CLEAR)
        stroking = false
        curStroke = null
        frameDirty.setEmpty()
        val dirty = RectF(strokeDirty)
        if (st == null || recPts.n < 3) { recomposite(dirty); return }
        val before = vec.toList()
        val pts = recPts.toArray()
        val after: List<VStroke>
        if (st.erase) {
            // 벡터 지우개: 닿은 선을 통째로 지움
            val rad = st.size / 2f
            after = before.filter { s ->
                var hit = false
                var i = 0
                while (i < pts.size && !hit) {
                    if (s.distanceTo(pts[i], pts[i + 1]) <= rad + s.size / 2f) hit = true
                    i += 3
                }
                !hit
            }
            if (after.size == before.size) { recomposite(dirty); return }
            layer.vector = after.toMutableList()
            VectorRenderer.renderAll(layer.bitmap, after)
        } else {
            val added = ArrayList<VStroke>()
            if (st.symmetric) {
                val nT = symmetryPoints(0f, 0f).size
                for (k in 0 until nT) {
                    val q = FloatArray(pts.size)
                    for (i in 0 until pts.size / 3) {
                        val sp2 = symmetryPoints(pts[i * 3], pts[i * 3 + 1])[k]
                        q[i * 3] = sp2[0]; q[i * 3 + 1] = sp2[1]; q[i * 3 + 2] = pts[i * 3 + 2]
                    }
                    added.add(VStroke(q, st.color, st.size, st.opacity, st.type, st.usePressureSize, strokeSeed))
                }
            } else added.add(VStroke(pts, st.color, st.size, st.opacity, st.type, st.usePressureSize, strokeSeed))
            after = before + added
            layer.vector = after.toMutableList()
            val c = Canvas(layer.bitmap)
            for (v in added) VectorRenderer.renderStroke(c, v, doc.width, doc.height)
        }
        history.push(VectorEdit(layer, before, after))
        recompositeAll()
        listener?.onHistoryChanged()
        listener?.onModified()
    }

    private val vSel = LinkedHashSet<Int>()
    private var vDragBase: List<VStroke>? = null
    private var vDragX = 0f
    private var vDragY = 0f
    private var vMoved = false
    val vectorSelectionCount get() = vSel.size

    private fun vectorDown(x: Float, y: Float) {
        val l = doc.current
        val vec = l.vector
        if (vec == null) {
            listener?.onMessage("벡터 편집은 벡터 레이어에서 써요 (레이어 창 → + 벡터)")
            mode = Mode.GESTURE_END
            return
        }
        val th = 14f / currentScale()
        var hit = -1
        var best = Float.MAX_VALUE
        for (i in vec.indices.reversed()) {
            val d = vec[i].distanceTo(x, y) - vec[i].size / 2f
            if (d < th && d < best) { best = d; hit = i }
        }
        val inSelBox = vSel.any { vec.getOrNull(it)?.bounds()?.contains(x, y) == true }
        if (hit >= 0 && hit !in vSel && !inSelBox) { vSel.clear(); vSel.add(hit) }
        if (hit >= 0 || inSelBox) {
            vDragBase = vec.toList(); vDragX = x; vDragY = y; vMoved = false
        } else {
            vSel.clear(); vDragBase = null
        }
        listener?.onVectorSelection(vSel.size)
        invalidate()
    }

    private fun selectionBounds(list: List<VStroke>): RectF {
        val r = RectF()
        for (i in vSel) list.getOrNull(i)?.let { r.union(it.bounds()) }
        return r
    }

    private fun vectorDrag(x: Float, y: Float) {
        val base = vDragBase ?: return
        val l = doc.current
        if (l.vector == null) return
        val dx = x - vDragX; val dy = y - vDragY
        if (!vMoved && hypot(dx, dy) < 3f / currentScale()) return
        vMoved = true
        val old = selectionBounds(l.vector!!)
        val nl = base.mapIndexed { i, s -> if (i in vSel) s.translated(dx, dy) else s }
        l.vector = nl.toMutableList()
        VectorRenderer.renderAll(l.bitmap, nl)
        old.union(selectionBounds(nl))
        old.inset(-4f, -4f)
        recomposite(old)
    }

    private fun vectorUp() {
        val base = vDragBase
        val l = doc.current
        val vec = l.vector
        if (base != null && vMoved && vec != null) {
            history.push(VectorEdit(l, base, vec.toList()))
            listener?.onHistoryChanged()
            listener?.onModified()
        }
        vDragBase = null
        invalidate()
    }

    /** 선택한 선들을 바꿈 (null을 돌려주면 삭제) */
    private fun vectorApply(transform: (VStroke) -> VStroke?) {
        val l = doc.current
        val vec = l.vector ?: return
        if (vSel.isEmpty()) return
        val before = vec.toList()
        val after = before.mapIndexedNotNull { i, s -> if (i in vSel) transform(s) else s }
        l.vector = after.toMutableList()
        VectorRenderer.renderAll(l.bitmap, after)
        history.push(VectorEdit(l, before, after))
        afterEdit()
    }

    fun vectorDeleteSelected() {
        vectorApply { null }
        vSel.clear(); listener?.onVectorSelection(0)
    }

    fun vectorRecolor(c: Int) = vectorApply { it.withColor(c) }
    fun vectorResize(size: Float) = vectorApply { it.withSize(size) }

    fun vectorScale(f: Float) {
        val vec = doc.current.vector ?: return
        val b = selectionBounds(vec)
        vectorApply { it.scaled(f, b.centerX(), b.centerY()) }
    }

    fun vectorSelectAll() {
        val vec = doc.current.vector ?: return
        vSel.clear(); vSel.addAll(vec.indices)
        listener?.onVectorSelection(vSel.size); invalidate()
    }

    fun vectorClearSelection() {
        vSel.clear(); listener?.onVectorSelection(0); invalidate()
    }

    private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF3399FF.toInt() }

    private fun drawVectorSelection(canvas: Canvas, sc: Float) {
        val vec = doc.current.vector ?: return
        if (vSel.isEmpty()) return
        selPaint.strokeWidth = 2f / sc
        selPaint.pathEffect = DashPathEffect(floatArrayOf(6f / sc, 4f / sc), 0f)
        for (i in vSel) vec.getOrNull(i)?.let { canvas.drawRect(it.bounds(), selPaint) }
        selPaint.pathEffect = null
        selPaint.strokeWidth = 1.5f / sc
        canvas.drawRect(selectionBounds(vec).apply { inset(-6f / sc, -6f / sc) }, selPaint)
    }

    // =====================================================================
    // 조정 레이어 / 필터
    // =====================================================================

    fun addAdjustmentLayer(adj: Adjustment): Layer {
        settleShape()
        val b = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        b.eraseColor(0)
        val l = Layer(b, adj.type.label)
        l.adjust = adj
        l.parent = doc.current.let { if (it.isFolder) null else it.parent }
        val idx = doc.currentIndex + 1
        insertLayerRaw(idx, l)
        pushAndRefresh(AddLayerEdit(l, idx))
        return l
    }

    /** 조정값을 바꾸는 중 (기록 없이 바로 보이기) */
    fun previewAdjustment(l: Layer, adj: Adjustment) {
        settleShape()
        l.adjust = adj
        recompositeAll()
    }

    fun commitAdjustment(l: Layer, before: Adjustment?, after: Adjustment) {
        settleShape()
        l.adjust = after
        if (before != after) pushAndRefresh(AdjEdit(l, before?.copy(), after.copy())) else recompositeAll()
    }

    /** 필터 미리보기 시작. 그릴 수 있는 레이어가 아니면 null */
    fun beginFilterPreview(): Layer? {
        settleShape()
        val l = doc.current
        if (!l.isPaintable) {
            listener?.onMessage(when {
                l.isAdjust -> "조정 레이어에는 필터를 쓸 수 없어요"
                l.isFolder -> "폴더에는 필터를 쓸 수 없어요. 안의 레이어를 고르세요"
                else -> "벡터·텍스트 레이어는 먼저 래스터화해야 필터를 쓸 수 있어요"
            })
            return null
        }
        previewLayer = l
        previewBitmap = l.bitmap.copy(Bitmap.Config.ARGB_8888, true)
        return l
    }

    fun showFilterPreview(px: IntArray) {
        val b = previewBitmap ?: return
        if (px.size != b.width * b.height) return
        b.setPixels(px, 0, b.width, 0, 0, b.width, b.height)
        recompositeAll()
    }

    fun endFilterPreview(apply: Boolean) {
        val l = previewLayer
        val pb = previewBitmap
        previewLayer = null
        previewBitmap = null
        if (apply && l != null && pb != null) {
            val full = Rect(0, 0, doc.width, doc.height)
            val before = l.bitmap.copy(Bitmap.Config.ARGB_8888, false)
            Canvas(l.bitmap).drawBitmap(pb, 0f, 0f, srcPaint)
            val after = l.bitmap.copy(Bitmap.Config.ARGB_8888, false)
            pushAndRefresh(PixelEdit(l, full, before, after))
        } else recompositeAll()
    }

    // =====================================================================
    // 애니메이션
    // =====================================================================

    fun setAnimation(enabled: Boolean) {
        settleShape()
        if (playing) stopPlayback()
        doc.anim.enabled = enabled
        recompositeAll()
        listener?.onModified()
    }

    var playing = false
        private set
    private var playFrames: List<Bitmap> = emptyList()
    private var playIdx = 0
    private val playHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val playDst = RectF()
    private val playPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val playTick = object : Runnable {
        override fun run() {
            if (!playing) return
            playIdx++
            if (playIdx >= playFrames.size) {
                if (doc.anim.loop) playIdx = 0 else { stopPlayback(); return }
            }
            invalidate()
            playHandler.postDelayed(this, 1000L / doc.anim.fps.coerceIn(1, 60))
        }
    }

    fun startPlayback() {
        settleShape()
        val frames = doc.frames()
        if (frames.isEmpty()) return
        if (stroking) return
        val s = (currentScale() * 1.2f).coerceIn(0.05f, 1f)
        playFrames = frames.map { renderFrame(it, s) }
        playIdx = 0
        playing = true
        listener?.onPlaybackChanged(true)
        invalidate()
        playHandler.postDelayed(playTick, 1000L / doc.anim.fps.coerceIn(1, 60))
    }

    fun stopPlayback() {
        if (!playing) return
        playing = false
        playHandler.removeCallbacks(playTick)
        for (b in playFrames) b.recycle()
        playFrames = emptyList()
        listener?.onPlaybackChanged(false)
        invalidate()
    }

    // =====================================================================
    // 선택 영역
    // =====================================================================

    var selectShape = SelectShape.RECT
    /** 선택 영역 (캔버스 좌표). 있으면 그리기·채우기가 이 안에만 됨 */
    var selection: Path? = null
        private set
    val hasSelection get() = selection != null

    fun setSelection(p: Path?) {
        selection = p
        listener?.onSelectionChanged(p != null)
        invalidate()
    }

    fun selectAll() = setSelection(Path().apply { addRect(0f, 0f, doc.width.toFloat(), doc.height.toFloat(), Path.Direction.CW) })

    fun invertSelection() {
        val full = Path().apply { addRect(0f, 0f, doc.width.toFloat(), doc.height.toFloat(), Path.Direction.CW) }
        val cur = selection
        if (cur == null) { setSelection(full); return }
        full.op(cur, Path.Op.DIFFERENCE)
        setSelection(full)
    }

    private fun selectionRect(): Rect? {
        val sel = selection ?: return null
        val b = RectF(); sel.computeBounds(b, true)
        val r = Rect(); b.roundOut(r)
        return if (r.intersect(0, 0, doc.width, doc.height)) r else null
    }

    private val antsPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private fun drawSelection(canvas: Canvas, sc: Float) {
        val sel = selection ?: return
        antsPaint.strokeWidth = 1.5f / sc
        antsPaint.pathEffect = null
        antsPaint.color = 0xFFFFFFFF.toInt()
        canvas.drawPath(sel, antsPaint)
        antsPaint.color = 0xFF000000.toInt()
        antsPaint.pathEffect = DashPathEffect(floatArrayOf(6f / sc, 6f / sc), 0f)
        canvas.drawPath(sel, antsPaint)
        antsPaint.pathEffect = null
    }

    private fun requirePaintable(action: String): Layer? {
        val l = doc.current
        if (!l.isPaintable) {
            listener?.onMessage("$action: 일반 레이어를 고르세요 (조정·벡터·텍스트·폴더는 안 돼요)")
            return null
        }
        return l
    }

    /** 선택 영역 안을 지움 */
    fun clearInSelection() {
        settleShape()
        val l = requirePaintable("지우기") ?: return
        val sel = selection ?: return
        val r = selectionRect() ?: return
        val before = Bitmap.createBitmap(l.bitmap, r.left, r.top, r.width(), r.height())
        val c = Canvas(l.bitmap); c.save(); c.clipPath(sel); c.drawColor(0, PorterDuff.Mode.CLEAR); c.restore()
        val after = Bitmap.createBitmap(l.bitmap, r.left, r.top, r.width(), r.height())
        pushAndRefresh(PixelEdit(l, Rect(r), before, after))
    }

    /** 선택 영역을 현재 색으로 채움 */
    fun fillSelection() {
        settleShape()
        requirePaintable("채우기") ?: return
        val sel = selection ?: return
        val b = RectF(); sel.computeBounds(b, true)
        strokeCanvas.drawPath(sel, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = this@CanvasView.color })
        commitMask(b, false, brushOpacity)
    }

    /** 선택 영역(없으면 레이어 전체)을 새 레이어로 복사. cut이면 원래 자리는 지움 */
    fun copySelectionToNewLayer(cut: Boolean) {
        settleShape()
        val src = requirePaintable(if (cut) "잘라내기" else "복사") ?: return
        val sel = selection
        val nl = Layer.blank(doc.width, doc.height, src.name + if (cut) " (잘라냄)" else " (복사)")
        val c = Canvas(nl.bitmap)
        if (sel != null) c.clipPath(sel)
        c.drawBitmap(src.bitmap, 0f, 0f, null)
        nl.parent = src.parent
        val edits = ArrayList<Edit>()
        if (cut) {
            val full = Rect(0, 0, doc.width, doc.height)
            val before = src.bitmap.copy(Bitmap.Config.ARGB_8888, false)
            val cc = Canvas(src.bitmap); cc.save(); if (sel != null) cc.clipPath(sel); cc.drawColor(0, PorterDuff.Mode.CLEAR); cc.restore()
            edits.add(PixelEdit(src, full, before, src.bitmap.copy(Bitmap.Config.ARGB_8888, false)))
        }
        val idx = doc.currentIndex + 1
        insertLayerRaw(idx, nl)
        edits.add(AddLayerEdit(nl, idx))
        pushAndRefresh(if (edits.size == 1) edits[0] else CompoundEdit(edits))
    }

    // =====================================================================
    // 변형 (이동·크기·회전·뒤집기)
    // =====================================================================

    var transforming = false
        private set
    private var tfLayer: Layer? = null
    private var tfBefore: Bitmap? = null
    private var tfFloat: Bitmap? = null
    private val tfMatrix = Matrix()
    private val tfInit = Matrix()
    private val tfStart = Matrix()
    private var tfText: TextSpec? = null
    private var tfHandle = 0
    private var tfStartX = 0f
    private var tfStartY = 0f

    /** 레이어에서 투명하지 않은 부분의 범위 */
    private fun contentBounds(b: Bitmap): Rect? {
        val w = b.width; val h = b.height
        val row = IntArray(w)
        var l = w; var t = h; var r = -1; var bt = -1
        for (y in 0 until h) {
            b.getPixels(row, 0, w, 0, y, w, 1)
            var any = false
            for (x in 0 until w) if ((row[x] ushr 24) != 0) { any = true; if (x < l) l = x; if (x > r) r = x }
            if (any) { if (y < t) t = y; bt = y }
        }
        return if (r < 0) null else Rect(l, t, r + 1, bt + 1)
    }

    /** 선택 영역(없으면 레이어의 그림 전체)을 떼어내서 변형 시작 */
    fun beginTransform(): Boolean {
        settleShape()
        if (transforming || stroking) return false
        val l = doc.current
        if (l.isAdjust || l.isFolder) { listener?.onMessage("이 레이어는 변형할 수 없어요"); return false }
        if (l.isVector) { listener?.onMessage("벡터 레이어는 벡터 편집 도구로 선을 옮기거나 크기를 바꿔요"); return false }
        val spec = l.text
        if (spec != null && selection == null) {
            val (bmp, m) = TextRender.floating(spec)
            tfFloat = bmp; tfMatrix.set(m); tfText = spec
            tfBefore = l.bitmap.copy(Bitmap.Config.ARGB_8888, false)
            l.bitmap.eraseColor(0)
        } else {
            if (spec != null) { listener?.onMessage("텍스트 레이어는 선택 영역 없이 통째로 변형해요"); return false }
            val sel = selection
            val r = (if (sel != null) selectionRect() else contentBounds(l.bitmap))
            if (r == null || r.isEmpty) { listener?.onMessage(if (sel != null) "선택 영역이 캔버스 밖이에요" else "레이어가 비어 있어요"); return false }
            val f = Bitmap.createBitmap(r.width(), r.height(), Bitmap.Config.ARGB_8888)
            val c = Canvas(f)
            c.translate(-r.left.toFloat(), -r.top.toFloat())
            if (sel != null) c.clipPath(sel)
            c.drawBitmap(l.bitmap, 0f, 0f, null)
            tfBefore = l.bitmap.copy(Bitmap.Config.ARGB_8888, false)
            val lc = Canvas(l.bitmap); lc.save()
            if (sel != null) lc.clipPath(sel) else lc.clipRect(r)
            lc.drawColor(0, PorterDuff.Mode.CLEAR); lc.restore()
            tfFloat = f
            tfMatrix.setTranslate(r.left.toFloat(), r.top.toFloat())
            tfText = null
        }
        tfInit.set(tfMatrix)
        tfLayer = l
        transforming = true
        recompositeAll()
        listener?.onTransformChanged(true)
        return true
    }

    private fun tfCorners(m: Matrix): FloatArray {
        val f = tfFloat ?: return FloatArray(8)
        val w = f.width.toFloat(); val h = f.height.toFloat()
        val p = floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h)
        m.mapPoints(p)
        return p
    }

    /** 화면 좌표 → 손잡이 번호. 1~4 모서리, 5~8 변 가운데, 9 회전, 10 안쪽(이동), 0 없음 */
    private fun tfHitTest(sxp: Float, syp: Float): Int {
        val f = tfFloat ?: return 0
        val w = f.width.toFloat(); val h = f.height.toFloat()
        val local = floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h, w / 2, 0f, w, h / 2, w / 2, h, 0f, h / 2)
        val m = Matrix(tfMatrix); m.postConcat(viewMatrix)
        m.mapPoints(local)
        val rad = context.resources.displayMetrics.density * 26f
        val rot = rotHandleScreen()
        if (hypot(sxp - rot[0], syp - rot[1]) < rad) return 9
        for (i in 0 until 8) if (hypot(sxp - local[i * 2], syp - local[i * 2 + 1]) < rad) return i + 1
        val inv = Matrix(); if (!m.invert(inv)) return 0
        val q = floatArrayOf(sxp, syp); inv.mapPoints(q)
        return if (q[0] in 0f..w && q[1] in 0f..h) 10 else 0
    }

    private fun rotHandleScreen(): FloatArray {
        val f = tfFloat ?: return floatArrayOf(-1e6f, -1e6f)
        val w = f.width.toFloat(); val h = f.height.toFloat()
        val m = Matrix(tfMatrix); m.postConcat(viewMatrix)
        val p = floatArrayOf(w / 2, 0f, w / 2, h / 2)
        m.mapPoints(p)
        val dx = p[0] - p[2]; val dy = p[1] - p[3]
        val len = max(1f, hypot(dx, dy))
        val off = context.resources.displayMetrics.density * 40f
        return floatArrayOf(p[0] + dx / len * off, p[1] + dy / len * off)
    }

    private fun tfDown(hit: Int, x: Float, y: Float) {
        tfHandle = hit
        tfStart.set(tfMatrix)
        tfStartX = x; tfStartY = y
    }

    private fun tfDrag(x: Float, y: Float) {
        val f = tfFloat ?: return
        val w = f.width.toFloat(); val h = f.height.toFloat()
        val oldB = tfBounds()
        val m = Matrix(tfStart)
        when (tfHandle) {
            10 -> m.postTranslate(x - tfStartX, y - tfStartY)
            9 -> {
                val c = floatArrayOf(w / 2, h / 2); tfStart.mapPoints(c)
                val a0 = atan2(tfStartY - c[1], tfStartX - c[0]); val a1 = atan2(y - c[1], x - c[0])
                var deg = Math.toDegrees((a1 - a0).toDouble()).toFloat()
                // 현재 기울기 기준으로 15도 단위 근처면 맞춤
                val v = FloatArray(9); tfStart.getValues(v)
                val cur = Math.toDegrees(atan2(v[Matrix.MSKEW_Y], v[Matrix.MSCALE_X]).toDouble()).toFloat()
                val total = cur + deg
                val snap = Math.round(total / 15f) * 15f
                if (abs(total - snap) < 3f) deg += snap - total
                m.postRotate(deg, c[0], c[1])
            }
            in 1..8 -> {
                val inv = Matrix(); tfStart.invert(inv)
                val cur = floatArrayOf(x, y); inv.mapPoints(cur)
                val hx = floatArrayOf(0f, w, w, 0f, w / 2, w, w / 2, 0f)[tfHandle - 1]
                val hy = floatArrayOf(0f, 0f, h, h, 0f, h / 2, h, h / 2)[tfHandle - 1]
                val ax = if (tfHandle in 5..8) (if (tfHandle == 6) 0f else if (tfHandle == 8) w else w / 2) else w - hx
                val ay = if (tfHandle in 5..8) (if (tfHandle == 7) 0f else if (tfHandle == 5) h else h / 2) else h - hy
                if (tfHandle <= 4) {
                    val d0 = hypot(hx - ax, hy - ay); val d1 = hypot(cur[0] - ax, cur[1] - ay)
                    val sc = (d1 / max(1e-3f, d0)).coerceIn(0.02f, 50f)
                    m.preScale(sc, sc, ax, ay)
                } else if (tfHandle == 5 || tfHandle == 7) {
                    val sy = (cur[1] - ay) / (if (abs(hy - ay) < 1e-3f) 1f else hy - ay)
                    m.preScale(1f, if (abs(sy) < 0.02f) 0.02f else sy, ax, ay)
                } else {
                    val sx = (cur[0] - ax) / (if (abs(hx - ax) < 1e-3f) 1f else hx - ax)
                    m.preScale(if (abs(sx) < 0.02f) 0.02f else sx, 1f, ax, ay)
                }
            }
        }
        tfMatrix.set(m)
        oldB.union(tfBounds())
        oldB.inset(-4f, -4f)
        if (oldB.intersect(0f, 0f, doc.width.toFloat(), doc.height.toFloat())) recomposite(oldB) else invalidate()
    }

    private fun tfUp() { tfHandle = 0; invalidate() }

    private fun tfBounds(): RectF {
        val f = tfFloat ?: return RectF()
        val r = RectF(0f, 0f, f.width.toFloat(), f.height.toFloat())
        tfMatrix.mapRect(r)
        return r
    }

    /** 버튼용: 좌우/상하 뒤집기, 90도 회전, 처음 상태로 */
    fun tfFlip(horizontal: Boolean) {
        val f = tfFloat ?: return
        if (horizontal) tfMatrix.preScale(-1f, 1f, f.width / 2f, f.height / 2f) else tfMatrix.preScale(1f, -1f, f.width / 2f, f.height / 2f)
        recompositeAll()
    }

    fun tfRotate90() {
        val f = tfFloat ?: return
        tfMatrix.preRotate(90f, f.width / 2f, f.height / 2f)
        recompositeAll()
    }

    fun tfReset() { tfMatrix.set(tfInit); recompositeAll() }

    /** 테스트·키보드용: 변형 행렬에 이동·배율을 직접 적용 */
    fun tfApplyDirect(dx: Float, dy: Float, scale: Float = 1f) {
        val b = tfBounds()
        tfMatrix.postScale(scale, scale, b.centerX(), b.centerY())
        tfMatrix.postTranslate(dx, dy)
        recompositeAll()
    }

    fun applyTransform() {
        if (!transforming) return
        val l = tfLayer ?: return
        val f = tfFloat ?: return
        val before = tfBefore ?: return
        val spec = tfText
        val edits = ArrayList<Edit>()
        if (spec != null) {
            val ns = spec.withMatrix(TextRender.specMatrixFromFloating(spec, tfMatrix))
            TextRender.renderInto(l.bitmap, ns)
            l.text = ns
            edits.add(PixelEdit(l, Rect(0, 0, doc.width, doc.height), before, l.bitmap.copy(Bitmap.Config.ARGB_8888, false)))
            edits.add(TextSpecEdit(l, spec, ns))
        } else {
            Canvas(l.bitmap).drawBitmap(f, tfMatrix, tfPaint)
            edits.add(PixelEdit(l, Rect(0, 0, doc.width, doc.height), before, l.bitmap.copy(Bitmap.Config.ARGB_8888, false)))
        }
        // 선택 영역도 같이 옮김
        selection?.let { sel ->
            val inv = Matrix(); tfInit.invert(inv)
            val mm = Matrix(inv); mm.postConcat(tfMatrix)
            val np = Path(sel); np.transform(mm); selection = np
        }
        endTransform()
        pushAndRefresh(if (edits.size == 1) edits[0] else CompoundEdit(edits))
    }

    fun cancelTransform() {
        if (!transforming) return
        val l = tfLayer
        val before = tfBefore
        if (l != null && before != null) Canvas(l.bitmap).drawBitmap(before, 0f, 0f, srcPaint)
        endTransform()
        recompositeAll()
    }

    private fun endTransform() {
        transforming = false
        tfFloat?.recycle(); tfFloat = null
        tfBefore = null
        tfLayer = null
        tfText = null
        listener?.onTransformChanged(false)
    }

    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun drawTransformHandles(canvas: Canvas, sc: Float) {
        val c = tfCorners(tfMatrix)
        val d = context.resources.displayMetrics.density
        handlePaint.style = Paint.Style.STROKE
        handlePaint.strokeWidth = 2f / sc
        handlePaint.color = 0xFF3399FF.toInt()
        val path = Path().apply { moveTo(c[0], c[1]); lineTo(c[2], c[3]); lineTo(c[4], c[5]); lineTo(c[6], c[7]); close() }
        canvas.drawPath(path, handlePaint)
        val mids = floatArrayOf((c[0] + c[2]) / 2, (c[1] + c[3]) / 2, (c[2] + c[4]) / 2, (c[3] + c[5]) / 2,
            (c[4] + c[6]) / 2, (c[5] + c[7]) / 2, (c[6] + c[0]) / 2, (c[7] + c[1]) / 2)
        val rr = 9f * d / sc
        handlePaint.style = Paint.Style.FILL
        for (i in 0 until 4) {
            handlePaint.color = 0xFFFFFFFF.toInt(); canvas.drawCircle(c[i * 2], c[i * 2 + 1], rr, handlePaint)
            handlePaint.color = 0xFF3399FF.toInt(); canvas.drawCircle(c[i * 2], c[i * 2 + 1], rr * 0.6f, handlePaint)
            handlePaint.color = 0xFFFFFFFF.toInt(); canvas.drawRect(mids[i * 2] - rr * 0.6f, mids[i * 2 + 1] - rr * 0.6f, mids[i * 2] + rr * 0.6f, mids[i * 2 + 1] + rr * 0.6f, handlePaint)
        }
        // 회전 손잡이 (화면 좌표를 캔버스 좌표로)
        val rs = rotHandleScreen()
        val p = floatArrayOf(rs[0], rs[1]); inverse.mapPoints(p)
        handlePaint.color = 0xFF2ECC71.toInt()
        canvas.drawCircle(p[0], p[1], rr, handlePaint)
        handlePaint.style = Paint.Style.STROKE
        canvas.drawLine(mids[0], mids[1], p[0], p[1], handlePaint)
    }

    // =====================================================================
    // 텍스트 / 사진 불러오기
    // =====================================================================

    fun addTextLayer(spec: TextSpec, x: Float, y: Float): Layer {
        settleShape()
        val m = Matrix(); m.setTranslate(x, y)
        val sp = spec.withMatrix(m)
        val l = Layer.blank(doc.width, doc.height, "텍스트: " + spec.text.lineSequence().first().take(12))
        l.text = sp
        TextRender.renderInto(l.bitmap, sp)
        addLayerObject(l)
        return l
    }

    fun editText(l: Layer, newSpec: TextSpec) {
        settleShape()
        val old = l.text ?: return
        val ns = TextSpec(newSpec.text, newSpec.size, newSpec.color, newSpec.font, newSpec.bold, newSpec.vertical,
            newSpec.outline, newSpec.outlineColor, old.matrix)
        val before = l.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        TextRender.renderInto(l.bitmap, ns)
        l.text = ns
        l.name = "텍스트: " + ns.text.lineSequence().first().take(12)
        pushAndRefresh(CompoundEdit(listOf(
            PixelEdit(l, Rect(0, 0, doc.width, doc.height), before, l.bitmap.copy(Bitmap.Config.ARGB_8888, false)),
            TextSpecEdit(l, old, ns),
        )))
    }

    /** 사진을 새 레이어로 넣고(캔버스에 맞춤) 바로 변형 상태로 */
    fun importImageLayer(img: Bitmap, name: String): Layer {
        settleShape()
        val l = Layer.blank(doc.width, doc.height, name)
        val s = min(1f, min(doc.width * 0.9f / img.width, doc.height * 0.9f / img.height))
        val w = img.width * s; val h = img.height * s
        val dst = RectF((doc.width - w) / 2f, (doc.height - h) / 2f, (doc.width + w) / 2f, (doc.height + h) / 2f)
        Canvas(l.bitmap).drawBitmap(img, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
        addLayerObject(l)
        val sel = selection
        selection = null
        beginTransform()
        selection = sel
        return l
    }

    private fun addLayerObject(l: Layer) {
        val cur = doc.current
        l.parent = if (cur.isFolder) null else cur.parent
        val idx = doc.currentIndex + 1
        insertLayerRaw(idx, l)
        pushAndRefresh(AddLayerEdit(l, idx))
    }

    // =====================================================================
    // 레이어 폴더
    // =====================================================================

    private fun snapshot(): List<Pair<Layer, Layer?>> = doc.layers.map { it to it.parent }

    private fun applyStructure(list: List<Pair<Layer, Layer?>>) {
        doc.layers.clear()
        for ((l, p) in list) { l.parent = p; doc.layers.add(l) }
        if (doc.current !in doc.layers) doc.current = doc.layers.lastOrNull() ?: doc.current
    }

    private fun commitStructure(before: List<Pair<Layer, Layer?>>, select: Layer? = null) {
        if (select != null) doc.current = select
        pushAndRefresh(StructureEdit(before, snapshot()))
    }

    fun childrenOf(f: Layer): List<Layer> = doc.layers.filter { it.parent === f }

    /** 폴더 하나와 그 안의 레이어들 (목록 순서, 아래→위) */
    private fun block(l: Layer): List<Layer> = if (l.isFolder) childrenOf(l) + l else listOf(l)

    fun addFolder() {
        settleShape()
        val before = snapshot()
        val cur = doc.current
        val f = Layer(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), "폴더 " + doc.nextLayerName().removePrefix("레이어 "))
        f.isFolder = true
        if (cur.isFolder || cur.parent != null) {
            // 폴더 안에는 폴더를 만들지 않음: 지금 폴더 바로 위에 새 폴더
            val top = cur.parent ?: cur
            doc.layers.add(doc.layers.indexOf(top) + 1, f)
        } else {
            // 지금 레이어를 새 폴더에 넣음
            doc.layers.add(doc.layers.indexOf(cur) + 1, f)
            cur.parent = f
        }
        commitStructure(before, f)
    }

    fun moveIntoFolder() {
        settleShape()
        val cur = doc.current
        if (cur.isFolder || cur.parent != null) { listener?.onMessage("이미 폴더 안에 있거나 폴더예요"); return }
        val i = doc.layers.indexOf(cur)
        val above = doc.layers.getOrNull(i + 1)
        val below = doc.layers.getOrNull(i - 1)
        val before = snapshot()
        when {
            above != null && above.isFolder -> cur.parent = above
            below != null && (below.isFolder || below.parent != null) -> {
                val f = below.parent ?: below
                doc.layers.remove(cur)
                doc.layers.add(doc.layers.indexOf(f), cur)
                cur.parent = f
            }
            else -> { listener?.onMessage("폴더 바로 위나 아래에 있는 레이어만 넣을 수 있어요"); return }
        }
        commitStructure(before, cur)
    }

    fun moveOutOfFolder() {
        settleShape()
        val cur = doc.current
        val f = cur.parent ?: run { listener?.onMessage("폴더 안의 레이어가 아니에요"); return }
        val before = snapshot()
        doc.layers.remove(cur)
        doc.layers.add(doc.layers.indexOf(f) + 1, cur)
        cur.parent = null
        commitStructure(before, cur)
    }

    fun toggleFolderCollapsed(f: Layer) {
        settleShape()
        f.collapsed = !f.collapsed
        listener?.onLayersChanged()
    }

    /** 폴더 안 레이어들을 하나로 합쳐 일반 레이어로 */
    fun mergeFolder() {
        settleShape()
        val f = doc.current.let { if (it.isFolder) it else it.parent } ?: run { listener?.onMessage("폴더를 고르세요"); return }
        val before = snapshot()
        val kids = childrenOf(f)
        val out = Layer.blank(doc.width, doc.height, f.name)
        val c = Canvas(out.bitmap)
        val ta = Bitmap.createBitmap(doc.width, doc.height, Bitmap.Config.ARGB_8888)
        val tb = Bitmap.createBitmap(doc.width, doc.height, Bitmap.Config.ARGB_8888)
        val ts = Bitmap.createBitmap(doc.width, doc.height, Bitmap.Config.ARGB_8888)
        composeItems(c, out.bitmap, kids, 0, 0, ta, tb, ts, 0)
        ta.recycle(); tb.recycle(); ts.recycle()
        out.opacity = f.opacity; out.blend = f.blend; out.visible = f.visible
        val idx = doc.layers.indexOf(f)
        doc.layers.removeAll(kids.toSet() + f)
        doc.layers.add((idx - kids.size).coerceIn(0, doc.layers.size), out)
        commitStructure(before, out)
    }

    // =====================================================================
    // 빠른 도형 · 도형 편집 (그리고 멈추면 반듯한 도형 → 손잡이로 조절)
    // =====================================================================

    /** 획을 그리다 펜을 멈추면 도형으로 바꿀지 */
    var quickShape = true
    /** 멈춘 뒤 도형으로 바뀌기까지 (ms) */
    var quickShapeDelay = 550L
    /** 지금 손잡이로 고치는 중인 도형 */
    var shapeEdit: QShape? = null
        private set
    private var shapeStyle: StrokeStyle? = null
    private var shapeBase: QShape? = null
    private var shapeDrag = 0
    private var shapeHandle = -1
    private var shapeAnchorX = 0f
    private var shapeAnchorY = 0f
    private var shapePivotX = 0f
    private var shapePivotY = 0f
    private var holdRefX = 0f
    private var holdRefY = 0f

    private val shapeHold = Runnable { tryQuickShape() }

    private fun armShapeHold() {
        if (!quickShape || !tapMoved || smudging || !stroking) return
        val moveTol = 4f * resources.displayMetrics.density / currentScale()
        if (hypot(rawX - holdRefX, rawY - holdRefY) > moveTol) {
            holdRefX = rawX; holdRefY = rawY
            uiHandler.removeCallbacks(shapeHold)
            uiHandler.postDelayed(shapeHold, quickShapeDelay)
        }
    }

    /** 지금까지 그린 획을 도형으로 알아보고, 되면 도형 편집으로 바꿈 */
    private fun tryQuickShape(): Boolean {
        if (mode != Mode.DRAW || !stroking || smudging) return false
        val st = curStroke ?: return false
        val pts = recPts.toArray()
        val withRaw = pts.copyOf(pts.size + 3)
        withRaw[pts.size] = rawX; withRaw[pts.size + 1] = rawY; withRaw[pts.size + 2] = rawP
        val sh = QuickShapeRecognizer.recognize(withRaw) ?: return false
        if (doc.current.isVector) sh.fill = false
        startShapeEdit(sh, st)
        shapeDrag = DRAG_HOLD
        shapeBase = sh.copy()
        shapeAnchorX = rawX; shapeAnchorY = rawY
        setHoldPivot(sh)
        mode = Mode.SHAPE
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        return true
    }

    /** 테스트·외부용: 지금 그리는 획을 바로 도형으로 */
    fun quickShapeNow(): Boolean = tryQuickShape()

    private fun setHoldPivot(sh: QShape) {
        if (sh.closed) { val c = sh.center(); shapePivotX = c.x; shapePivotY = c.y }
        else { shapePivotX = sh.pts.first().x; shapePivotY = sh.pts.first().y }
    }

    private fun startShapeEdit(sh: QShape, st: StrokeStyle) {
        shapeEdit = sh
        shapeStyle = st
        shapeDrag = 0
        renderShape()
        listener?.onShapeEditChanged(true)
    }

    /** 도형을 지금 브러시로 strokeBmp 에 그려 미리 보여 줌 (확정 전) */
    private fun renderShape() {
        val sh = shapeEdit ?: return
        val st = shapeStyle ?: return
        val old = RectF(strokeDirty)
        if (!old.isEmpty) {
            val r = Rect(); old.roundOut(r); r.inset(-2, -2)
            strokeCanvas.save(); strokeCanvas.clipRect(r)
            strokeCanvas.drawColor(0, PorterDuff.Mode.CLEAR)
            strokeCanvas.restore()
        }
        curStroke = st
        stroking = true
        strokeIsEraser = st.erase
        strokeDirty.setEmpty()
        recPts.clear()
        dab.rnd = kotlin.random.Random(strokeSeed)
        val path = sh.path()
        if (sh.fill && sh.closed) {
            val fp = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = if (st.erase) Color.BLACK else st.color or 0xFF000000.toInt() }
            if (st.symmetric) {
                for (k in symmetryPoints(0f, 0f).indices) {
                    val m = symmetryMatrix(k)
                    val pp = Path(path); pp.transform(m)
                    strokeCanvas.drawPath(pp, fp)
                    val b = RectF(); pp.computeBounds(b, true); b.inset(-2f, -2f); strokeDirty.union(b)
                }
            } else {
                strokeCanvas.drawPath(path, fp)
                val b = RectF(); path.computeBounds(b, true); b.inset(-2f, -2f); strokeDirty.set(b)
            }
            // 벡터 기록용 외곽선 (채움은 래스터에서만)
        } else {
            val pm = PathMeasure(path, sh.closed)
            val pos = FloatArray(2); val tan = FloatArray(2)
            val p = sh.pressure
            do {
                val len = pm.length
                if (len <= 0f) continue
                var d = 0f
                var lastRec = -1e9f
                while (d <= len) {
                    pm.getPosTan(d, pos, tan)
                    strokeDir = Math.toDegrees(atan2(tan[1], tan[0]).toDouble()).toFloat()
                    putDab(pos[0], pos[1], p)
                    if (d - lastRec >= 3f) { recPts.add(pos[0], pos[1], p); lastRec = d }
                    d += max(0.5f, spacingFor(st, p))
                }
                pm.getPosTan(len, pos, null)
                if (!sh.closed) putDab(pos[0], pos[1], p)
                recPts.add(pos[0], pos[1], p)
            } while (pm.nextContour())
        }
        frameDirty.setEmpty()
        val dirty = RectF(strokeDirty); dirty.union(old)
        if (dirty.intersect(0f, 0f, doc.width.toFloat(), doc.height.toFloat())) recomposite(dirty) else invalidate()
        invalidate()
    }

    /** 대칭 자 k 번째 복사본의 변환 (채운 도형용) */
    private fun symmetryMatrix(k: Int): Matrix {
        val cx = doc.width / 2f; val cy = doc.height / 2f
        val m = Matrix()
        when (symmetry) {
            Symmetry.NONE -> {}
            Symmetry.MIRROR_X -> if (k == 1) m.setScale(-1f, 1f, cx, cy)
            Symmetry.MIRROR_Y -> if (k == 1) m.setScale(1f, -1f, cx, cy)
            Symmetry.QUAD -> when (k) { 1 -> m.setScale(-1f, 1f, cx, cy); 2 -> m.setScale(1f, -1f, cx, cy); 3 -> m.setScale(-1f, -1f, cx, cy) }
            Symmetry.RADIAL -> m.setRotate(360f * k / radialCount.coerceIn(2, 24), cx, cy)
        }
        return m
    }

    private fun restyleShape() {
        val st = shapeStyle ?: return
        if (shapeEdit == null) return
        shapeStyle = if (st.erase) StrokeStyle(st.type, st.stampOverride, eraserSize, eraserOpacity, Color.BLACK, true, st.usePressureSize, false, st.symmetric)
        else StrokeStyle(if (brushType.smudge) st.type else brushType, -1, brushSize, brushOpacity, color, false, st.usePressureSize, st.usePressureOpacity, st.symmetric)
        renderShape()
    }

    /** 레이어·문서를 바꾸는 작업 전에 고치던 도형을 먼저 확정 */
    private fun settleShape() { if (shapeEdit != null) finishShapeEdit() }

    /** 도형 확정 → 레이어에 그려짐 (되돌리기 가능) */
    fun finishShapeEdit() {
        if (shapeEdit == null) return
        uiHandler.removeCallbacks(shapeHold)
        renderShape()
        shapeEdit = null; shapeStyle = null; shapeBase = null; shapeDrag = 0
        if (mode == Mode.SHAPE) mode = Mode.GESTURE_END
        if (stroking) commitStroke()
        listener?.onShapeEditChanged(false)
        invalidate()
    }

    /** 도형 버리기 */
    fun cancelShapeEdit() {
        if (shapeEdit == null) return
        shapeEdit = null; shapeStyle = null; shapeBase = null; shapeDrag = 0
        if (mode == Mode.SHAPE) mode = Mode.GESTURE_END
        cancelStroke()
        listener?.onShapeEditChanged(false)
        invalidate()
    }

    fun shapeLabel(): String = shapeEdit?.label() ?: ""
    fun shapeCanFill(): Boolean = shapeEdit?.closed == true && !doc.current.isVector
    fun shapeFilled(): Boolean = shapeEdit?.fill == true

    fun shapePerfect() {
        val sh = shapeEdit ?: return
        sh.perfect(); renderShape(); listener?.onShapeEditChanged(true)
    }

    fun shapeToggleFill() {
        val sh = shapeEdit ?: return
        if (!shapeCanFill()) return
        sh.fill = !sh.fill; renderShape(); listener?.onShapeEditChanged(true)
    }

    fun shapeConvert(kind: QKind, sides: Int = 5, circle: Boolean = false) {
        val sh = shapeEdit ?: return
        val n = sh.convert(kind, sides)
        if (circle || (kind == sh.kind && kind == QKind.ELLIPSE && circle)) n.perfect()
        if (doc.current.isVector) n.fill = false
        shapeEdit = n
        renderShape(); listener?.onShapeEditChanged(true)
    }

    private fun shapePerfectDuringHold() {
        val sh = shapeEdit ?: return
        sh.perfect()
        shapeBase = sh.copy()
        shapeAnchorX = rawX; shapeAnchorY = rawY
        setHoldPivot(sh)
        renderShape()
        listener?.onShapeEditChanged(true)
        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun beginShapeDrag(hit: Int, x: Float, y: Float) {
        val sh = shapeEdit ?: return
        shapeBase = sh.copy()
        shapeAnchorX = x; shapeAnchorY = y
        when {
            hit >= 0 -> { shapeDrag = DRAG_HANDLE; shapeHandle = hit }
            hit == SH_ROTATE -> { shapeDrag = DRAG_ROTATE; val c = sh.center(); shapePivotX = c.x; shapePivotY = c.y }
            else -> shapeDrag = DRAG_MOVE
        }
    }

    private fun dragShape(x: Float, y: Float) {
        val base = shapeBase ?: return
        rawX = x; rawY = y
        when (shapeDrag) {
            DRAG_HANDLE -> shapeEdit?.moveHandle(shapeHandle, x, y)
            DRAG_MOVE -> shapeEdit = base.copy().apply { translate(x - shapeAnchorX, y - shapeAnchorY) }
            DRAG_ROTATE -> {
                val a0 = atan2(shapeAnchorY - shapePivotY, shapeAnchorX - shapePivotX)
                val a1 = atan2(y - shapePivotY, x - shapePivotX)
                var rot = a1 - a0
                // 15도 근처면 붙임
                val step = Math.toRadians(15.0).toFloat()
                val snapped = Math.round(rot / step) * step
                if (abs(rot - snapped) < Math.toRadians(3.0)) rot = snapped
                shapeEdit = base.copy().apply { scaleRotate(shapePivotX, shapePivotY, 1f, rot) }
            }
            DRAG_HOLD -> {
                // 펜을 떼지 않고 움직이면: 닫힌 도형은 크기·회전, 선은 끝점이 펜을 따라감
                val d0 = hypot(shapeAnchorX - shapePivotX, shapeAnchorY - shapePivotY)
                val d1 = hypot(x - shapePivotX, y - shapePivotY)
                if (d0 < 4f) return
                val sc = (d1 / d0).coerceIn(0.05f, 20f)
                val rot = atan2(y - shapePivotY, x - shapePivotX) - atan2(shapeAnchorY - shapePivotY, shapeAnchorX - shapePivotX)
                val keepRot = !(base.kind == QKind.ELLIPSE && base.isCircle)
                shapeEdit = base.copy().apply { scaleRotate(shapePivotX, shapePivotY, sc, if (keepRot) rot else 0f) }
            }
            else -> return
        }
        renderShape()
    }

    /** 화면 좌표로 손잡이 찾기: 손잡이 번호 / 회전 / 몸통 / 없음 */
    private fun shapeHitTest(sx: Float, sy: Float): Int {
        val sh = shapeEdit ?: return SH_NONE
        val dens = resources.displayMetrics.density
        val hr = 26f * dens
        val pts = FloatArray(2)
        val hs = sh.handles()
        var best = SH_NONE; var bestD = hr
        for ((i, h) in hs.withIndex()) {
            pts[0] = h.x; pts[1] = h.y; viewMatrix.mapPoints(pts)
            val d = hypot(pts[0] - sx, pts[1] - sy)
            if (d < bestD) { bestD = d; best = i }
        }
        if (best != SH_NONE) return best
        rotateHandle(sh)?.let { rh ->
            pts[0] = rh.x; pts[1] = rh.y; viewMatrix.mapPoints(pts)
            if (hypot(pts[0] - sx, pts[1] - sy) < hr) return SH_ROTATE
        }
        val p = toDoc(sx, sy); val dx = p[0]; val dy = p[1]
        val tol = 22f * dens / currentScale()
        if (sh.closed) {
            val b = RectF(); sh.path().computeBounds(b, true)
            b.inset(-tol, -tol)
            if (b.contains(dx, dy)) return SH_BODY
        } else {
            val pm = PathMeasure(sh.path(), false)
            val pos = FloatArray(2)
            var d = 0f
            val step = max(2f, tol / 2f)
            while (d <= pm.length) {
                pm.getPosTan(d, pos, null)
                if (hypot(pos[0] - dx, pos[1] - dy) < tol) return SH_BODY
                d += step
            }
        }
        return SH_NONE
    }

    private fun rotateHandle(sh: QShape): android.graphics.PointF? {
        if (!sh.closed || sh.isCircle) return null
        val b = RectF(); sh.path().computeBounds(b, true)
        val off = 40f * resources.displayMetrics.density / currentScale()
        return android.graphics.PointF(b.centerX(), b.top - off)
    }

    private val qsPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun drawShapeHandles(canvas: Canvas, sc: Float, sh: QShape) {
        val dens = resources.displayMetrics.density
        overlayPaint.color = 0xFF0A84FF.toInt()
        overlayPaint.strokeWidth = 1.5f * dens / sc
        overlayPaint.pathEffect = DashPathEffect(floatArrayOf(6f * dens / sc, 4f * dens / sc), 0f)
        canvas.drawPath(sh.path(), overlayPaint)
        overlayPaint.pathEffect = null
        val r = 7f * dens / sc
        rotateHandle(sh)?.let { rh ->
            val b = RectF(); sh.path().computeBounds(b, true)
            overlayPaint.strokeWidth = 1.5f * dens / sc
            canvas.drawLine(b.centerX(), b.top, rh.x, rh.y, overlayPaint)
            qsPaint.style = Paint.Style.FILL; qsPaint.color = 0xFF0A84FF.toInt()
            canvas.drawCircle(rh.x, rh.y, r, qsPaint)
            qsPaint.style = Paint.Style.STROKE; qsPaint.color = 0xFFFFFFFF.toInt(); qsPaint.strokeWidth = 1.5f * dens / sc
            canvas.drawArc(RectF(rh.x - r * 0.55f, rh.y - r * 0.55f, rh.x + r * 0.55f, rh.y + r * 0.55f), -60f, 280f, false, qsPaint)
        }
        if (shapeDrag == DRAG_HOLD) return
        for (h in sh.handles()) {
            qsPaint.style = Paint.Style.FILL; qsPaint.color = 0xFFFFFFFF.toInt()
            canvas.drawCircle(h.x, h.y, r, qsPaint)
            qsPaint.style = Paint.Style.STROKE; qsPaint.color = 0xFF0A84FF.toInt(); qsPaint.strokeWidth = 2f * dens / sc
            canvas.drawCircle(h.x, h.y, r, qsPaint)
        }
    }

    // =====================================================================
    // 선 끝 가늘게 (테이퍼)
    // =====================================================================

    /** 획 시작·끝을 가늘게 (0 = 끔, 1 = 가장 길게) */
    var taperStart = 0f
    var taperEnd = 0f
    private var dabScale = 1f

    /** 손을 뗀 뒤 기록한 점으로 획을 다시 그리며 시작·끝을 가늘게 */
    private fun replayTapered() {
        val st = curStroke ?: return
        val pts = recPts.toArray()
        val n = pts.size / 3
        if (n < 3) return
        val cum = FloatArray(n)
        for (i in 1 until n) cum[i] = cum[i - 1] + hypot(pts[i * 3] - pts[i * 3 - 3], pts[i * 3 + 1] - pts[i * 3 - 2])
        val total = cum[n - 1]
        if (total < 6f) return
        val base = max(st.size * 4f, 60f)
        val ls = min(total * 0.45f, taperStart * base * 2f)
        val le = min(total * 0.45f, taperEnd * base * 2f)
        if (ls < 1f && le < 1f) return
        fun ease(t: Float): Float { val c = t.coerceIn(0f, 1f); return c * (2f - c) }
        fun taper(pos: Float): Float {
            var m = 1f
            if (ls >= 1f && pos < ls) m = min(m, ease(pos / ls))
            if (le >= 1f && total - pos < le) m = min(m, ease((total - pos) / le))
            return max(0.06f, m)
        }
        val old = RectF(strokeDirty)
        val r = Rect(); old.roundOut(r); r.inset(-2, -2)
        strokeCanvas.save(); strokeCanvas.clipRect(r)
        strokeCanvas.drawColor(0, PorterDuff.Mode.CLEAR)
        strokeCanvas.restore()
        strokeDirty.setEmpty()
        dab.rnd = kotlin.random.Random(strokeSeed)
        var px = pts[0]; var py = pts[1]; var pp = pts[2]
        var left = 0f
        dabScale = taper(0f)
        putDab(px, py, pp)
        for (i in 1 until n) {
            val x = pts[i * 3]; val y = pts[i * 3 + 1]; val p = pts[i * 3 + 2]
            val dx = x - px; val dy = y - py
            val dist = hypot(dx, dy)
            if (dist < 0.01f) continue
            strokeDir = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
            var pos = spacingFor(st, pp) * max(0.25f, dabScale) - left
            var last = -left
            while (pos <= dist) {
                val f = pos / dist
                val q = pp + (p - pp) * f
                dabScale = taper(cum[i - 1] + pos)
                putDab(px + dx * f, py + dy * f, q)
                last = pos
                pos += spacingFor(st, q) * max(0.25f, dabScale)
            }
            left = dist - last
            px = x; py = y; pp = p
        }
        dabScale = 1f
        strokeDirty.union(old)
        frameDirty.setEmpty()
    }

    // =====================================================================
    // 안내선 (격자·등각·투시) + 그리기 보조
    // =====================================================================

    var guide = GuideType.NONE
        set(v) { field = v; ensureGuidePoints(); invalidate() }
    /** 격자 간격 (문서 픽셀) */
    var guideSize = 120f
    /** 선을 안내선 방향에 맞춰 곧게 */
    var guideAssist = false
    /** 소실점을 끌어서 옮기는 중 */
    var guideEditing = false
        set(v) { field = v; invalidate(); listener?.onGuideEditChanged(v) }
    val vp1 = android.graphics.PointF(Float.NaN, Float.NaN)
    val vp2 = android.graphics.PointF(Float.NaN, Float.NaN)
    val vpOne = android.graphics.PointF(Float.NaN, Float.NaN)
    private var guideDrag = -1

    private fun ensureGuidePoints() {
        if (!ready) return
        val w = doc.width.toFloat(); val h = doc.height.toFloat()
        if (vpOne.x.isNaN()) vpOne.set(w * 0.5f, h * 0.42f)
        if (vp1.x.isNaN()) { vp1.set(w * 0.08f, h * 0.42f); vp2.set(w * 0.92f, h * 0.42f) }
    }

    private fun guidePoints(): List<android.graphics.PointF> = when (guide) {
        GuideType.PERSP1 -> listOf(vpOne)
        GuideType.PERSP2 -> listOf(vp1, vp2)
        else -> emptyList()
    }

    private fun guideHitTest(sx: Float, sy: Float): Int {
        val pts = FloatArray(2)
        val hr = 30f * resources.displayMetrics.density
        for ((i, p) in guidePoints().withIndex()) {
            pts[0] = p.x; pts[1] = p.y; viewMatrix.mapPoints(pts)
            if (hypot(pts[0] - sx, pts[1] - sy) < hr) return i
        }
        return -1
    }

    private fun moveGuidePoint(x: Float, y: Float) {
        val pts = guidePoints()
        if (guideDrag !in pts.indices) return
        pts[guideDrag].set(x, y)
        // 2점 투시는 두 소실점이 같은 지평선 위에 있게
        if (guide == GuideType.PERSP2) pts[1 - guideDrag].y = y
        invalidate()
    }

    /** 이 점에서 그을 수 있는 방향들 (단위 벡터) */
    private fun assistDirections(x: Float, y: Float): List<FloatArray> {
        fun ang(deg: Double) = floatArrayOf(cos(Math.toRadians(deg)).toFloat(), sin(Math.toRadians(deg)).toFloat())
        fun toward(p: android.graphics.PointF): FloatArray? {
            val dx = p.x - x; val dy = p.y - y; val l = hypot(dx, dy)
            return if (l < 1f) null else floatArrayOf(dx / l, dy / l)
        }
        return when (guide) {
            GuideType.GRID -> listOf(ang(0.0), ang(90.0))
            GuideType.ISO -> listOf(ang(30.0), ang(150.0), ang(90.0))
            GuideType.PERSP1 -> listOfNotNull(toward(vpOne), ang(0.0), ang(90.0))
            GuideType.PERSP2 -> listOfNotNull(toward(vp1), toward(vp2), ang(90.0))
            GuideType.NONE -> emptyList()
        }
    }

    private var assistDir: FloatArray? = null
    private var assistX0 = 0f
    private var assistY0 = 0f

    /** 그리기 보조: 처음 움직인 방향과 가장 가까운 안내선 방향으로 곧게. 방향이 정해지기 전엔 null */
    private fun assistProject(x: Float, y: Float): FloatArray? {
        var d = assistDir
        if (d == null) {
            val dx = x - assistX0; val dy = y - assistY0
            val l = hypot(dx, dy)
            if (l < 10f * resources.displayMetrics.density / currentScale()) return null
            var best: FloatArray? = null; var bestDot = -1f
            for (c in assistDirections(assistX0, assistY0)) {
                val dot = abs(dx / l * c[0] + dy / l * c[1])
                if (dot > bestDot) { bestDot = dot; best = c }
            }
            d = best ?: return floatArrayOf(x, y)
            assistDir = d
        }
        val t = (x - assistX0) * d[0] + (y - assistY0) * d[1]
        return floatArrayOf(assistX0 + t * d[0], assistY0 + t * d[1])
    }

    private val guideLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private fun drawGuides(canvas: Canvas, sc: Float) {
        if (guide == GuideType.NONE || !ready) return
        ensureGuidePoints()
        val dens = resources.displayMetrics.density
        val w = doc.width.toFloat(); val h = doc.height.toFloat()
        guideLinePaint.strokeWidth = 1f * dens / sc
        guideLinePaint.color = 0x6633AAFF
        canvas.save()
        canvas.clipRect(0f, 0f, w, h)
        fun family(deg: Double, spacing: Float) {
            val dx = cos(Math.toRadians(deg)).toFloat(); val dy = sin(Math.toRadians(deg)).toFloat()
            val nx = -dy; val ny = dx
            val corners = listOf(0f to 0f, w to 0f, 0f to h, w to h).map { it.first * nx + it.second * ny }
            val lo = floor(corners.min() / spacing).toInt(); val hi = (corners.max() / spacing).toInt() + 1
            val len = w + h
            for (k in lo..hi) {
                val ox = nx * k * spacing; val oy = ny * k * spacing
                canvas.drawLine(ox - dx * len, oy - dy * len, ox + dx * len, oy + dy * len, guideLinePaint)
            }
        }
        val s = guideSize.coerceIn(8f, 2000f)
        when (guide) {
            GuideType.GRID -> { family(0.0, s); family(90.0, s) }
            GuideType.ISO -> { family(30.0, s); family(150.0, s); family(90.0, s * 0.866f * 2f / 1.732f) }
            GuideType.PERSP1, GuideType.PERSP2 -> {
                val pts = guidePoints()
                val len = (w + h) * 3f
                guideLinePaint.color = 0x9933AAFF.toInt()
                val hy = pts[0].y
                canvas.drawLine(-len, hy, len, hy, guideLinePaint)
                guideLinePaint.color = 0x5533AAFF
                for (p in pts) {
                    val n = 48
                    for (k in 0 until n) {
                        val a = Math.PI * 2 * k / n
                        canvas.drawLine(p.x, p.y, p.x + cos(a).toFloat() * len, p.y + sin(a).toFloat() * len, guideLinePaint)
                    }
                }
                if (guide == GuideType.PERSP1) family(90.0, s)
            }
            GuideType.NONE -> {}
        }
        canvas.restore()
        val r = (if (guideEditing) 11f else 6f) * dens / sc
        for (p in guidePoints()) {
            qsPaint.style = Paint.Style.FILL; qsPaint.color = if (guideEditing) 0xFF0A84FF.toInt() else 0x990A84FF.toInt()
            canvas.drawCircle(p.x, p.y, r, qsPaint)
            qsPaint.style = Paint.Style.STROKE; qsPaint.color = 0xFFFFFFFF.toInt(); qsPaint.strokeWidth = 2f * dens / sc
            canvas.drawCircle(p.x, p.y, r, qsPaint)
        }
    }

    // =====================================================================
    // 스포이드 돋보기 링 / 두 손가락 길게 = 빠른 되돌리기
    // =====================================================================

    private var holdPicking = false
    private var loupeOn = false
    private var loupeOld = 0
    private val loupePts = FloatArray(2)
    private val loupePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    val loupeVisible get() = loupeOn

    private fun startLoupe() { loupeOld = color; loupeOn = true }

    private fun updateLoupe(x: Float, y: Float) {
        if (!loupeOn) return
        loupePts[0] = x; loupePts[1] = y; viewMatrix.mapPoints(loupePts)
        invalidate()
    }

    private fun endLoupe() {
        holdPicking = false
        if (!loupeOn) return
        loupeOn = false; invalidate()
    }

    private fun drawLoupe(canvas: Canvas) {
        if (!loupeOn) return
        val dens = resources.displayMetrics.density
        val ring = 16f * dens
        val rad = 38f * dens
        val cx = loupePts[0]
        val cy = (loupePts[1] - 80f * dens).let { if (it < rad + ring) loupePts[1] + 80f * dens else it }
        val oval = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
        loupePaint.strokeWidth = ring
        loupePaint.color = color or 0xFF000000.toInt()
        canvas.drawArc(oval, 180f, 180f, false, loupePaint)
        loupePaint.color = loupeOld or 0xFF000000.toInt()
        canvas.drawArc(oval, 0f, 180f, false, loupePaint)
        loupePaint.strokeWidth = 1.5f * dens
        loupePaint.color = 0xCCFFFFFF.toInt()
        canvas.drawCircle(cx, cy, rad + ring / 2f, loupePaint)
        canvas.drawCircle(cx, cy, rad - ring / 2f, loupePaint)
        loupePaint.color = 0x66000000
        canvas.drawCircle(cx, cy, rad + ring / 2f + 1.5f * dens, loupePaint)
    }

    private var undoHoldDelay = 220L
    private var undoHoldFired = false
    private val undoHold = object : Runnable {
        override fun run() {
            if (mode != Mode.GESTURE || tapMoved) return
            if (!history.canUndo && shapeEdit == null) return
            undoHoldFired = true
            undo()
            performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            undoHoldDelay = max(70L, (undoHoldDelay * 0.85f).toLong())
            uiHandler.postDelayed(this, undoHoldDelay)
        }
    }


    // =====================================================================
    // 책상 배경 빛 + 유리에 비칠 그림 (Backdrop)
    // =====================================================================

    private val deskPaint = Paint()
    private var deskTint = 0
    private var deskW = 0
    private var deskH = 0

    /** 어두운 책상 + 지금 색으로 은은하게 번지는 빛 */
    private fun drawDesk(c: Canvas) {
        c.drawColor(C_BG)
        if (width == 0) return
        if (deskTint != Tint.base || deskW != width || deskH != height) {
            deskTint = Tint.base; deskW = width; deskH = height
            deskPaint.shader = android.graphics.RadialGradient(width * 0.7f, height * 0.18f, max(width, height) * 0.7f,
                Tint.withAlpha(0.22f), 0, android.graphics.Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), deskPaint)
    }

    private var capturing = false
    private var backdropPending = false
    private var lastBackdrop = 0L
    private var bdA: Bitmap? = null
    private var bdB: Bitmap? = null
    private val backdropRunnable = Runnable { backdropPending = false; captureBackdrop() }

    private fun scheduleBackdrop() {
        if (backdropPending || width == 0 || !Backdrop.enabled) return
        backdropPending = true
        val gap = if (stroking) 90L else 40L
        val wait = max(0L, lastBackdrop + gap - SystemClock.uptimeMillis())
        uiHandler.postDelayed(backdropRunnable, wait)
    }

    /** 지금 화면을 1/8 크기로 찍어 흐리게 → 유리 판들이 자기 자리 부분을 비춤 */
    fun captureBackdrop() {
        if (width == 0 || height == 0) return
        val s = Backdrop.SCALE
        val bw = max(1, width / s); val bh = max(1, height / s)
        var b = if (Backdrop.bitmap === bdA) bdB else bdA
        if (b == null || b.width != bw || b.height != bh) {
            b?.recycle()
            b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            if (Backdrop.bitmap === bdA) bdB = b else bdA = b
        }
        val c = Canvas(b!!)
        c.drawColor(0, PorterDuff.Mode.CLEAR)
        c.scale(1f / s, 1f / s)
        capturing = true
        try { onDraw(c) } catch (_: Throwable) {} finally { capturing = false }
        Backdrop.blur(b, 3)
        val loc = IntArray(2); getLocationOnScreen(loc)
        Backdrop.publish(b, loc[0], loc[1])
        lastBackdrop = SystemClock.uptimeMillis()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        uiHandler.removeCallbacks(backdropRunnable)
        backdropPending = false
        if (Backdrop.bitmap === bdA || Backdrop.bitmap === bdB) Backdrop.clear()
        bdA?.recycle(); bdB?.recycle(); bdA = null; bdB = null
    }

    private companion object {
        const val SH_NONE = -1
        const val SH_ROTATE = -2
        const val SH_BODY = -3
        const val DRAG_HANDLE = 1
        const val DRAG_MOVE = 2
        const val DRAG_ROTATE = 3
        const val DRAG_HOLD = 4
    }

    @Suppress("unused")
    private fun dist(ax: Float, ay: Float, bx: Float, by: Float) = sqrt((ax - bx) * (ax - bx) + (ay - by) * (ay - by))
}
