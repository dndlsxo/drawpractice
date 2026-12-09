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
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

enum class Tool { BRUSH, ERASER, FILL, LASSO_FILL, LASSO_ERASE, SHAPE, PICKER }
enum class Symmetry(val label: String) { NONE("없음"), MIRROR_X("좌우 대칭"), MIRROR_Y("상하 대칭"), QUAD("4방향 대칭"), RADIAL("방사 대칭") }
enum class ShapeType(val label: String) { LINE("직선"), RECT("사각형"), ELLIPSE("타원") }

@SuppressLint("ViewConstructor")
class CanvasView(context: Context) : View(context) {

    interface Listener {
        fun onHistoryChanged()
        fun onLayersChanged()
        fun onColorPicked(color: Int)
        fun onModified()
    }

    var listener: Listener? = null
    lateinit var doc: Doc
        private set
    val history = History()

    // ---------- 도구 상태 ----------
    var tool = Tool.BRUSH
        set(v) { field = v; lassoPath.reset(); invalidate() }
    var brushType = BrushType.PEN
    var brushSize = 10f
    var brushOpacity = 1f
    var eraserSize = 40f
    var eraserOpacity = 1f
    var eraserSoft = false
    var color = Color.BLACK
    var stabilization = 0.25f
    var stylusOnly = true
    var pressureSize = true
    var pressureOpacity = false
    var symmetry = Symmetry.NONE
        set(v) { field = v; invalidate() }
    var radialCount = 6
    var shapeType = ShapeType.LINE
    var shapeFill = false
    var fillTolerance = 25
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
    private enum class Mode { NONE, DRAW, PAN, GESTURE, GESTURE_END, PATH, PICK }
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
        composeRegion(tileCanvases[i], tx * T - AP, ty * T - AP, tempA, tempB, tempS, true)
    }

    /**
     * (x0, y0)에서 시작하는 영역을 c에 합성한다. c는 영역의 왼쪽 위가 (0,0)인 캔버스.
     * 임시 비트맵들은 영역보다 크거나 같아야 한다.
     */
    private fun composeRegion(c: Canvas, x0: Int, y0: Int, ta: Bitmap, tb: Bitmap, ts: Bitmap, withBg: Boolean) {
        val fx = x0.toFloat(); val fy = y0.toFloat()
        c.save()
        c.translate(-fx, -fy)
        if (withBg) c.drawColor(doc.bgColor, PorterDuff.Mode.SRC) else c.drawColor(0, PorterDuff.Mode.CLEAR)
        val cA = Canvas(ta); val cB = Canvas(tb)
        val layers = doc.layers
        var li = 0
        while (li < layers.size) {
            val base = layers[li]
            var end = li + 1
            while (end < layers.size && layers[end].clipping) end++
            if (base.visible && base.opacity > 0f) {
                if (end == li + 1) {
                    renderLayer(c, base, paintFor(layerPaint, base), x0, y0, ts)
                } else {
                    ta.eraseColor(0)
                    cA.save(); cA.translate(-fx, -fy)
                    renderLayer(cA, base, null, x0, y0, ts)
                    for (j in li + 1 until end) {
                        val clip = layers[j]
                        if (!clip.visible || clip.opacity <= 0f) continue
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
        c.restore()
    }

    private fun paintFor(p: Paint, l: Layer): Paint {
        p.alpha = (l.opacity * 255f).toInt().coerceIn(0, 255)
        p.blendMode = Blends.mode(l.blend)
        return p
    }

    private fun renderLayer(c: Canvas, l: Layer, paint: Paint?, x0: Int, y0: Int, ts: Bitmap) {
        if (stroking && l === doc.current) {
            ts.eraseColor(0)
            val cs = Canvas(ts)
            cs.translate(-x0.toFloat(), -y0.toFloat())
            cs.drawBitmap(l.bitmap, 0f, 0f, null)
            cs.drawBitmap(strokeBmp, 0f, 0f, strokePaintFor(l))
            c.drawBitmap(ts, x0.toFloat(), y0.toFloat(), paint)
        } else {
            c.drawBitmap(l.bitmap, 0f, 0f, paint)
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
        composeRegion(Canvas(out), 0, 0, ta, tb, ts, withBg)
        ta.recycle(); tb.recycle(); ts.recycle()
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
        canvas.drawColor(0xFF3A3A3E.toInt())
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
        for (ty in y0..y1) for (tx in x0..x1) drawTile(canvas, ty * cols + tx, tilePaint)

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
            canvas.drawPath(if (tool == Tool.SHAPE) shapePath() else lassoPath, overlayPaint)
            overlayPaint.pathEffect = null
        }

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
                if (pen || !stylusOnly) {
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
                val drawingWithPen = (mode == Mode.DRAW || mode == Mode.PATH || mode == Mode.PICK) &&
                    drawPointerId >= 0 && e.findPointerIndex(drawPointerId) >= 0 &&
                    isPen(e, e.findPointerIndex(drawPointerId))
                if (drawingWithPen) {
                    // 펜으로 그리는 중 닿은 손바닥은 무시
                } else {
                    if (mode == Mode.DRAW) cancelStroke()
                    if (mode == Mode.PATH) { lassoPath.reset(); invalidate() }
                    if (cnt >= 2) startGesture(e)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tapMoved) {
                    for (i in 0 until min(e.pointerCount, 5)) {
                        if (hypot(e.getX(i) - tapDownX[i], e.getY(i) - tapDownY[i]) > touchSlop * 1.5f) tapMoved = true
                    }
                }
                when (mode) {
                    Mode.DRAW, Mode.PATH, Mode.PICK -> {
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
                if ((mode == Mode.DRAW || mode == Mode.PATH || mode == Mode.PICK) && pid == drawPointerId) {
                    finishPointerAction(e, e.actionIndex)
                    mode = Mode.GESTURE_END
                } else if (mode == Mode.GESTURE) {
                    if (e.pointerCount - 1 < 2) mode = Mode.GESTURE_END else startGesture(e, skip = e.actionIndex)
                }
            }
            MotionEvent.ACTION_UP -> {
                when (mode) {
                    Mode.DRAW, Mode.PATH, Mode.PICK -> finishPointerAction(e, 0)
                    else -> {}
                }
                val quick = SystemClock.uptimeMillis() - tapStartTime < 350
                if (quick && !tapMoved && mode != Mode.DRAW) {
                    if (tapMaxPointers == 2) undo()
                    else if (tapMaxPointers == 3) redo()
                }
                mode = Mode.NONE
                drawPointerId = -1
            }
            MotionEvent.ACTION_CANCEL -> {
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
        when {
            tool == Tool.BRUSH || tool == Tool.ERASER || eraserTip || sideButton -> {
                val erase = tool == Tool.ERASER || eraserTip || sideButton
                val pr = if (pen) e.getPressure(idx) else 1f
                beginStroke(x, y, pr, erase)
                mode = Mode.DRAW
            }
            tool == Tool.PICKER -> {
                pickAt(x, y); mode = Mode.PICK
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
                    strokeTo(p[0], p[1], if (pen) e.getHistoricalPressure(idx, h) else 1f)
                }
                val p = toDoc(e.getX(idx), e.getY(idx))
                strokeTo(p[0], p[1], if (pen) e.getPressure(idx) else 1f)
                flushDirty()
            }
            Mode.PICK -> if (tool == Tool.PICKER) {
                val p = toDoc(e.getX(idx), e.getY(idx)); pickAt(p[0], p[1])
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
                if (tool == Tool.FILL && !tapMoved) floodFill(pathStartX.toInt(), pathStartY.toInt())
            }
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
            pressureSize && brushType != BrushType.MARKER, pressureOpacity, symmetry != Symmetry.NONE,
        )
        curStroke = st
        strokeIsEraser = erase
        stroking = true
        strokeDirty.setEmpty()
        val p = pressure.coerceIn(0.05f, 1f)
        sx = x; sy = y; sp = p
        lx = x; ly = y; lp = p
        rawX = x; rawY = y; rawP = p
        leftover = 0f
        putDab(x, y, p)
        flushDirty()
    }

    private fun strokeTo(x: Float, y: Float, pressure: Float) {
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

    private fun putDab(x: Float, y: Float, p: Float) {
        val st = curStroke ?: return
        val d = diameterFor(st, p)
        val baseAlpha = if (st.stampOverride >= 0 && st.erase) 1f else st.type.flow
        val a = if (st.usePressureOpacity) baseAlpha * (0.15f + 0.85f * p) else baseAlpha
        val r = d / 2f + 2f
        if (st.symmetric) {
            for (pt in symmetryPoints(x, y)) {
                dab.dab(strokeCanvas, st.type, st.stampOverride, pt[0], pt[1], d, st.color, a)
                strokeDirty.union(pt[0] - r, pt[1] - r, pt[0] + r, pt[1] + r)
                frameDirty.union(pt[0] - r, pt[1] - r, pt[0] + r, pt[1] + r)
            }
        } else {
            dab.dab(strokeCanvas, st.type, st.stampOverride, x, y, d, st.color, a)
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
        commitStroke()
    }

    private fun commitStroke() {
        val layer = doc.current
        val r = Rect()
        strokeDirty.roundOut(r)
        val ok = r.intersect(0, 0, doc.width, doc.height)
        if (ok && !r.isEmpty) {
            val before = Bitmap.createBitmap(layer.bitmap, r.left, r.top, r.width(), r.height())
            val c = Canvas(layer.bitmap)
            c.save()
            c.clipRect(r)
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
                val path = shapePath()
                val b = RectF(); path.computeBounds(b, true)
                if (shapeFill && shapeType != ShapeType.LINE) {
                    strokeCanvas.drawPath(path, fill)
                    commitMask(b, false, brushOpacity)
                } else {
                    // 현재 브러시로 테두리를 따라 그림
                    curStroke = StrokeStyle(brushType, -1, brushSize, brushOpacity, color, false, false, false, false)
                    stroking = true
                    strokeDirty.setEmpty()
                    val pm = PathMeasure(path, false)
                    val pos = FloatArray(2)
                    do {
                        val len = pm.length
                        var d = 0f
                        val step = max(0.5f, brushSize * brushType.spacing)
                        while (d <= len) {
                            pm.getPosTan(d, pos, null)
                            putDab(pos[0], pos[1], 1f)
                            d += step
                        }
                    } while (pm.nextContour())
                    commitStroke()
                }
            }
            else -> {}
        }
        lassoPath.reset()
        invalidate()
    }

    private fun shapePath(): Path {
        val p = Path()
        val l = min(pathStartX, pathEndX); val t = min(pathStartY, pathEndY)
        val r = max(pathStartX, pathEndX); val b = max(pathStartY, pathEndY)
        when (shapeType) {
            ShapeType.LINE -> { p.moveTo(pathStartX, pathStartY); p.lineTo(pathEndX, pathEndY) }
            ShapeType.RECT -> p.addRect(l, t, r, b, Path.Direction.CW)
            ShapeType.ELLIPSE -> p.addOval(l, t, r, b, Path.Direction.CW)
        }
        return p
    }

    private fun floodFill(px: Int, py: Int) {
        val w = doc.width; val h = doc.height
        if (px < 0 || py < 0 || px >= w || py >= h) return
        val src: Bitmap = if (fillReferenceAll) flatten(false) else doc.current.bitmap
        val pix = IntArray(w * h)
        src.getPixels(pix, 0, w, 0, 0, w, h)
        if (src !== doc.current.bitmap) src.recycle()
        val target = pix[py * w + px]
        val tol = (fillTolerance * 255 / 100)
        val mask = BooleanArray(w * h)
        fun similar(c: Int): Boolean {
            val da = abs((c ushr 24) - (target ushr 24))
            val dr = abs(((c shr 16) and 0xFF) - ((target shr 16) and 0xFF))
            val dg = abs(((c shr 8) and 0xFF) - ((target shr 8) and 0xFF))
            val db = abs((c and 0xFF) - (target and 0xFF))
            return max(max(da, dr), max(dg, db)) <= tol
        }
        // 스캔라인 채우기
        val stack = IntArray(w * h / 4 + 1024)
        var sp = 0
        fun push(v: Int) { if (sp < stack.size) stack[sp++] = v }
        push(py * w + px)
        var minX = px; var maxX = px; var minY = py; var maxY = py
        while (sp > 0) {
            val idx = stack[--sp]
            val y = idx / w
            var x = idx % w
            if (mask[idx] || !similar(pix[idx])) continue
            while (x > 0 && !mask[y * w + x - 1] && similar(pix[y * w + x - 1])) x--
            var spanUp = false; var spanDown = false
            while (x < w && !mask[y * w + x] && similar(pix[y * w + x])) {
                mask[y * w + x] = true
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
                if (y > 0) {
                    val up = (y - 1) * w + x
                    val ok = !mask[up] && similar(pix[up])
                    if (ok && !spanUp) { push(up); spanUp = true } else if (!ok) spanUp = false
                }
                if (y < h - 1) {
                    val dn = (y + 1) * w + x
                    val ok = !mask[dn] && similar(pix[dn])
                    if (ok && !spanDown) { push(dn); spanDown = true } else if (!ok) spanDown = false
                }
                x++
            }
        }
        // 선과 채움 사이 틈이 안 생기도록 1픽셀 넓힘
        minX = max(0, minX - 1); minY = max(0, minY - 1)
        maxX = min(w - 1, maxX + 1); maxY = min(h - 1, maxY + 1)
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

    // =====================================================================
    // 실행 취소 / 레이어 작업
    // =====================================================================

    fun undo() {
        if (stroking) return
        val e = history.popUndo() ?: return
        applyEdit(e, true)
        afterEdit()
    }

    fun redo() {
        if (stroking) return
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
        val l = Layer.blank(doc.width, doc.height, doc.nextLayerName())
        val idx = doc.currentIndex + 1
        insertLayerRaw(idx, l)
        pushAndRefresh(AddLayerEdit(l, idx))
    }

    fun duplicateLayer() {
        val src = doc.current
        val l = Layer(src.bitmap.copy(Bitmap.Config.ARGB_8888, true), src.name + " 복사")
        l.apply(src.props().copy(name = src.name + " 복사"))
        val idx = doc.currentIndex + 1
        insertLayerRaw(idx, l)
        pushAndRefresh(AddLayerEdit(l, idx))
    }

    fun deleteLayer() {
        if (doc.layers.size <= 1) { clearLayer(); return }
        val l = doc.current
        val idx = doc.currentIndex
        removeLayerRaw(l)
        pushAndRefresh(RemoveLayerEdit(l, idx))
    }

    fun moveLayer(up: Boolean) {
        val from = doc.currentIndex
        val to = if (up) from + 1 else from - 1
        if (to !in doc.layers.indices) return
        moveRaw(from, to)
        pushAndRefresh(MoveLayerEdit(from, to))
    }

    fun mergeDown() {
        val idx = doc.currentIndex
        if (idx <= 0) return
        val top = doc.current
        val below = doc.layers[idx - 1]
        val full = Rect(0, 0, doc.width, doc.height)
        val before = below.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        val c = Canvas(below.bitmap)
        if (top.visible) c.drawBitmap(top.bitmap, 0f, 0f, paintFor(Paint(), top))
        val after = below.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        removeLayerRaw(top)
        doc.current = below
        pushAndRefresh(CompoundEdit(listOf(PixelEdit(below, full, before, after), RemoveLayerEdit(top, idx))))
    }

    fun clearLayer() {
        val l = doc.current
        val full = Rect(0, 0, doc.width, doc.height)
        val before = l.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        l.bitmap.eraseColor(0)
        val after = l.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        pushAndRefresh(PixelEdit(l, full, before, after))
    }

    /** 레이어 좌우 뒤집기 (그림 자체를 뒤집음) */
    fun flipLayerContent(horizontal: Boolean) {
        val l = doc.current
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
        doc.current = l
        listener?.onLayersChanged()
    }

    /** 슬라이더를 움직이는 중: 기록 없이 바로 반영 */
    fun previewProps(l: Layer, p: LayerProps) {
        l.apply(p)
        recompositeAll()
    }

    fun commitProps(l: Layer, before: LayerProps, after: LayerProps) {
        l.apply(after)
        if (before != after) pushAndRefresh(PropsEdit(l, before, after)) else recompositeAll()
    }

    fun setBackground(c: Int) {
        val before = doc.bgColor
        doc.bgColor = c
        pushAndRefresh(BgEdit(before, c))
    }

    fun layerThumb(l: Layer, maxSide: Int): Bitmap {
        val s = maxSide.toFloat() / max(doc.width, doc.height)
        val w = max(1, (doc.width * s).toInt()); val h = max(1, (doc.height * s).toInt())
        return Bitmap.createScaledBitmap(l.bitmap, w, h, true)
    }

    @Suppress("unused")
    private fun dist(ax: Float, ay: Float, bx: Float, by: Float) = sqrt((ax - bx) * (ax - bx) + (ay - by) * (ay - by))
}
