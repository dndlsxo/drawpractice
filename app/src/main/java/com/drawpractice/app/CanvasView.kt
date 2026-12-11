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

enum class Tool { BRUSH, ERASER, FILL, LASSO_FILL, LASSO_ERASE, SHAPE, PICKER, VECTOR_EDIT }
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
    private enum class Mode { NONE, DRAW, PAN, GESTURE, GESTURE_END, PATH, PICK, VEDIT }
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
        val cA = Canvas(ta); val cB = Canvas(tb)
        val layers = doc.layers
        var li = 0
        while (li < layers.size) {
            val base = layers[li]
            var end = li + 1
            while (end < layers.size && layers[end].clipping) end++
            if (base.visible && base.opacity > 0f) {
                val adj = adjustFor(base)
                if (adj != null) {
                    // 조정 레이어: 지금까지 합성된 아래 그림 전체에 보정 적용
                    Adjust.applyToBitmap(target, adj.op(), base.opacity)
                } else if (end == li + 1) {
                    renderLayer(c, base, paintFor(layerPaint, base), x0, y0, ts)
                } else {
                    ta.eraseColor(0)
                    cA.save(); cA.translate(-fx, -fy)
                    renderLayer(cA, base, null, x0, y0, ts)
                    for (j in li + 1 until end) {
                        val clip = layers[j]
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
        c.restore()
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
        if (cur.visible && !cur.isAdjust) renderLayer(c, cur, paintFor(layerPaint, cur), x0, y0, ts)
    }

    private fun drawOnion(c: Canvas, l: Layer, tint: Int, alpha: Float) {
        if (!l.visible || l.isAdjust) return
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

    private fun renderLayer(c: Canvas, l: Layer, paint: Paint?, x0: Int, y0: Int, ts: Bitmap) {
        if (stroking && l === doc.current) {
            ts.eraseColor(0)
            val cs = Canvas(ts)
            cs.translate(-x0.toFloat(), -y0.toFloat())
            cs.drawBitmap(bitmapOf(l), 0f, 0f, null)
            cs.drawBitmap(strokeBmp, 0f, 0f, strokePaintFor(l))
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
                val drawingWithPen = (mode == Mode.DRAW || mode == Mode.PATH || mode == Mode.PICK || mode == Mode.VEDIT) &&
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
                    Mode.DRAW, Mode.PATH, Mode.PICK, Mode.VEDIT -> {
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
                if ((mode == Mode.DRAW || mode == Mode.PATH || mode == Mode.PICK || mode == Mode.VEDIT) && pid == drawPointerId) {
                    finishPointerAction(e, e.actionIndex)
                    mode = Mode.GESTURE_END
                } else if (mode == Mode.GESTURE) {
                    if (e.pointerCount - 1 < 2) mode = Mode.GESTURE_END else startGesture(e, skip = e.actionIndex)
                }
            }
            MotionEvent.ACTION_UP -> {
                when (mode) {
                    Mode.DRAW, Mode.PATH, Mode.PICK, Mode.VEDIT -> finishPointerAction(e, 0)
                    else -> {}
                }
                val quick = SystemClock.uptimeMillis() - tapStartTime < 350
                if (quick && !tapMoved && mode != Mode.DRAW && mode != Mode.VEDIT && mode != Mode.PICK && mode != Mode.PATH) {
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
        val cur = doc.current
        if (playing) { mode = Mode.GESTURE_END; return }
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
            Mode.VEDIT -> {
                val p = toDoc(e.getX(idx), e.getY(idx)); vectorDrag(p[0], p[1])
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
            Mode.VEDIT -> vectorUp()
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
        val d = diameterFor(st, p)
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
                    recPts.clear()
                    val pm = PathMeasure(path, shapeType != ShapeType.LINE)
                    val pos = FloatArray(2)
                    do {
                        val len = pm.length
                        var d = 0f
                        val step = max(0.5f, brushSize * brushType.spacing)
                        var lastRec = -1e9f
                        while (d <= len) {
                            pm.getPosTan(d, pos, null)
                            putDab(pos[0], pos[1], 1f)
                            if (d - lastRec >= 3f) { recPts.add(pos[0], pos[1], 1f); lastRec = d }
                            d += step
                        }
                        pm.getPosTan(len, pos, null)
                        recPts.add(pos[0], pos[1], 1f)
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
            is AdjEdit -> e.layer.adjust = (if (undo) e.before else e.after)?.copy()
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
        val l = Layer.blank(doc.width, doc.height, doc.nextLayerName())
        val idx = doc.currentIndex + 1
        insertLayerRaw(idx, l)
        pushAndRefresh(AddLayerEdit(l, idx))
    }

    fun duplicateLayer() {
        val src = doc.current
        val l = Layer(src.bitmap.copy(Bitmap.Config.ARGB_8888, true), src.name + " 복사")
        l.apply(src.props().copy(name = src.name + " 복사"))
        l.adjust = src.adjust?.copy()
        l.vector = src.vector?.toMutableList()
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
        if (below.isAdjust || below.isVector) {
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
        doc.current = l
        vSel.clear(); listener?.onVectorSelection(0)
        if (doc.anim.enabled) recompositeAll()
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

    // =====================================================================
    // 벡터 레이어
    // =====================================================================

    fun addVectorLayer() {
        val l = Layer.blank(doc.width, doc.height, "벡터 " + doc.nextLayerName().removePrefix("레이어 "))
        l.vector = mutableListOf()
        val idx = doc.currentIndex + 1
        insertLayerRaw(idx, l)
        pushAndRefresh(AddLayerEdit(l, idx))
    }

    /** 벡터 레이어를 일반(래스터) 레이어로 바꿈 */
    fun rasterizeCurrent() {
        val l = doc.current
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
        val b = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        b.eraseColor(0)
        val l = Layer(b, adj.type.label)
        l.adjust = adj
        val idx = doc.currentIndex + 1
        insertLayerRaw(idx, l)
        pushAndRefresh(AddLayerEdit(l, idx))
        return l
    }

    /** 조정값을 바꾸는 중 (기록 없이 바로 보이기) */
    fun previewAdjustment(l: Layer, adj: Adjustment) {
        l.adjust = adj
        recompositeAll()
    }

    fun commitAdjustment(l: Layer, before: Adjustment?, after: Adjustment) {
        l.adjust = after
        if (before != after) pushAndRefresh(AdjEdit(l, before?.copy(), after.copy())) else recompositeAll()
    }

    /** 필터 미리보기 시작. 그릴 수 있는 레이어가 아니면 null */
    fun beginFilterPreview(): Layer? {
        val l = doc.current
        if (l.isAdjust || l.isVector) {
            listener?.onMessage(if (l.isAdjust) "조정 레이어에는 필터를 쓸 수 없어요" else "벡터 레이어는 먼저 래스터화해야 필터를 쓸 수 있어요")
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

    @Suppress("unused")
    private fun dist(ax: Float, ay: Float, bx: Float, by: Float) = sqrt((ax - bx) * (ax - bx) + (ay - by) * (ay - by))
}
