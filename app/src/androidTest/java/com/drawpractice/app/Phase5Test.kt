package com.drawpractice.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** 5차: 빠른 도형·도형 편집, 자동 선택, 틈 메우기, 선 끝 가늘게, 안내선, 제스처 */
@RunWith(AndroidJUnit4::class)
class Phase5Test {

    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var cv: CanvasView
    private var time = 0L
    private var downTime = 0L
    private val messages = mutableListOf<String>()
    private var shapeActive = false
    private var uiToggles = 0

    private fun ui(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    private fun idle() = InstrumentationRegistry.getInstrumentation().waitForIdleSync()

    private fun setup() {
        ui {
            cv = CanvasView(ctx)
            val d = Doc(400, 300); d.ensureCurrent()
            cv.setDocument(d)
            cv.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            cv.layout(0, 0, 1000, 800)
            cv.stabilization = 0f; cv.brushType = BrushType.PEN; cv.brushSize = 8f; cv.color = Color.BLACK
            cv.pressureSize = false
            cv.holdToPick = false
            cv.tool = Tool.BRUSH
            cv.listener = object : CanvasView.Listener {
                override fun onHistoryChanged() {}
                override fun onLayersChanged() {}
                override fun onColorPicked(color: Int) {}
                override fun onModified() {}
                override fun onMessage(text: String) { messages.add(text) }
                override fun onShapeEditChanged(active: Boolean) { shapeActive = active }
                override fun onToggleUi() { uiToggles++ }
            }
        }
    }

    private fun ev(action: Int, x: Float, y: Float): MotionEvent {
        time += 8
        val v = cv.docToView(x, y)
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = v[0]; this.y = v[1]; pressure = 1f; size = 0.1f })
        return MotionEvent.obtain(downTime, time, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
    }

    /** 손가락 여러 개 (문서 좌표) */
    private fun fingers(action: Int, pts: List<FloatArray>): MotionEvent {
        time += 8
        val props = Array(pts.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(pts.size) { i ->
            val v = cv.docToView(pts[i][0], pts[i][1])
            MotionEvent.PointerCoords().apply { x = v[0]; y = v[1]; pressure = 1f; size = 0.2f }
        }
        return MotionEvent.obtain(downTime, time, action, pts.size, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    private fun send(e: MotionEvent) { ui { cv.onTouchEvent(e) }; e.recycle() }

    private fun stroke(pts: List<Pair<Float, Float>>, holdMs: Long = 0) {
        downTime = time
        send(ev(MotionEvent.ACTION_DOWN, pts[0].first, pts[0].second))
        for (i in 1 until pts.size) send(ev(MotionEvent.ACTION_MOVE, pts[i].first, pts[i].second))
        if (holdMs > 0) { Thread.sleep(holdMs); idle() }
        send(ev(MotionEvent.ACTION_UP, pts.last().first, pts.last().second))
    }

    private fun tap(x: Float, y: Float) {
        downTime = time
        send(ev(MotionEvent.ACTION_DOWN, x, y)); send(ev(MotionEvent.ACTION_UP, x, y))
    }

    private fun circlePts(cx: Float, cy: Float, r: Float, n: Int = 72, wobble: Float = 0f) =
        (0..n).map { i ->
            val a = i * 2 * Math.PI / n
            val rr = r + wobble * sin(a * 5).toFloat()
            Pair(cx + rr * cos(a).toFloat(), cy + rr * sin(a).toFloat())
        }

    private fun raw(pts: List<Pair<Float, Float>>) = FloatArray(pts.size * 3).also { a ->
        for ((i, p) in pts.withIndex()) { a[i * 3] = p.first; a[i * 3 + 1] = p.second; a[i * 3 + 2] = 1f }
    }

    private fun dense(vararg corners: Pair<Float, Float>, step: Float = 4f): List<Pair<Float, Float>> {
        val out = ArrayList<Pair<Float, Float>>()
        for (i in 0 until corners.size - 1) {
            val (ax, ay) = corners[i]; val (bx, by) = corners[i + 1]
            val n = (kotlin.math.hypot(bx - ax, by - ay) / step).toInt().coerceAtLeast(1)
            for (k in 0 until n) out.add(Pair(ax + (bx - ax) * k / n, ay + (by - ay) * k / n))
        }
        out.add(corners.last())
        return out
    }

    private fun alphaAt(x: Int, y: Int) = Color.alpha(cv.doc.current.bitmap.getPixel(x, y))

    // ---------------- 도형 알아보기 ----------------

    @Test fun recognizesBasicShapes() {
        val circle = QuickShapeRecognizer.recognize(raw(circlePts(200f, 150f, 80f, wobble = 3f)))
        assertNotNull(circle); assertEquals(QKind.ELLIPSE, circle!!.kind)
        assertTrue("원은 반듯하게: ${circle.rx}, ${circle.ry}", abs(circle.rx - circle.ry) < 1f)
        assertTrue(abs(circle.cx - 200f) < 4f && abs(circle.rx - 80f) < 6f)

        val ell = QuickShapeRecognizer.recognize(raw((0..72).map { i ->
            val a = i * 2 * Math.PI / 72; Pair(200f + 120f * cos(a).toFloat(), 150f + 50f * sin(a).toFloat()) }))
        assertEquals(QKind.ELLIPSE, ell!!.kind); assertEquals("타원", ell.label())

        val rect = QuickShapeRecognizer.recognize(raw(dense(100f to 80f, 300f to 82f, 298f to 220f, 102f to 218f, 101f to 84f)))
        assertNotNull(rect); assertEquals(QKind.QUAD, rect!!.kind)

        val tri = QuickShapeRecognizer.recognize(raw(dense(200f to 50f, 320f to 250f, 80f to 250f, 198f to 56f)))
        assertEquals(QKind.TRIANGLE, tri!!.kind)

        val line = QuickShapeRecognizer.recognize(raw(dense(50f to 50f, 150f to 53f, 300f to 49f)))
        assertEquals(QKind.LINE, line!!.kind)

        val arc = QuickShapeRecognizer.recognize(raw((0..40).map { i ->
            val a = Math.PI + i * Math.PI / 40; Pair(200f + 100f * cos(a).toFloat(), 200f + 100f * sin(a).toFloat()) }))
        assertEquals(QKind.ARC, arc!!.kind)

        val zig = QuickShapeRecognizer.recognize(raw(dense(50f to 200f, 120f to 60f, 190f to 200f, 260f to 60f)))
        assertEquals(QKind.POLYLINE, zig!!.kind)
    }

    @Test fun perfectAndConvert() {
        val q = QShape(QKind.QUAD).apply {
            pts.add(android.graphics.PointF(100f, 100f)); pts.add(android.graphics.PointF(205f, 96f))
            pts.add(android.graphics.PointF(208f, 199f)); pts.add(android.graphics.PointF(98f, 203f))
        }
        q.perfect()
        val side1 = kotlin.math.hypot(q.pts[1].x - q.pts[0].x, q.pts[1].y - q.pts[0].y)
        val side2 = kotlin.math.hypot(q.pts[2].x - q.pts[1].x, q.pts[2].y - q.pts[1].y)
        assertTrue("정사각형: $side1 / $side2", abs(side1 - side2) < 1f)
        val c = q.convert(QKind.ELLIPSE)
        assertEquals(QKind.ELLIPSE, c.kind)
        val hex = q.convert(QKind.POLYGON, 6)
        assertEquals(6, hex.pts.size); assertEquals("6각형", hex.label())
        val l = QShape(QKind.LINE).apply { pts.add(android.graphics.PointF(0f, 0f)); pts.add(android.graphics.PointF(100f, 8f)) }
        l.perfect()
        assertTrue("15도 단위로 수평: ${l.pts[1].y}", abs(l.pts[1].y) < 0.5f)
    }

    // ---------------- 빠른 도형 (그리고 멈추기) ----------------

    @Test fun drawAndHoldMakesEditableCircle() {
        setup()
        ui { cv.quickShape = true; cv.quickShapeDelay = 400 }
        stroke(circlePts(200f, 150f, 80f, wobble = 4f), holdMs = 900)
        assertTrue("도형 편집 중이어야 함", shapeActive)
        assertNotNull(cv.shapeEdit)
        assertEquals("원", cv.shapeLabel())
        // 확정 전에는 레이어에 그려지지 않음
        assertEquals(0, alphaAt(280, 150))
        ui { cv.finishShapeEdit() }
        assertFalse(shapeActive)
        assertNull(cv.shapeEdit)
        assertTrue("원 둘레에 그려짐", alphaAt(280, 150) > 200 && alphaAt(120, 150) > 200)
        assertTrue("반듯한 원이라 울퉁불퉁한 자리에는 없음", alphaAt(200, 150) == 0)
        assertTrue(cv.history.canUndo)
    }

    @Test fun quickStrokeWithoutPauseStaysFreehand() {
        setup()
        ui { cv.quickShape = true; cv.quickShapeDelay = 400 }
        stroke(circlePts(200f, 150f, 80f, wobble = 4f))
        assertNull(cv.shapeEdit)
        assertFalse(shapeActive)
        assertTrue(cv.history.canUndo)
    }

    @Test fun handleDragResizesShapeAndUndoCancels() {
        setup()
        ui { cv.tool = Tool.SHAPE; cv.shapeType = ShapeType.ELLIPSE }
        stroke(dense(100f to 100f, 200f to 180f, step = 10f))
        val sh = cv.shapeEdit
        assertNotNull("도형 도구도 편집 상태", sh)
        assertEquals(QKind.ELLIPSE, sh!!.kind)
        // 오른쪽 손잡이(200,140)를 260 으로
        stroke(dense(200f to 140f, 260f to 140f, step = 6f))
        assertTrue("가로 반지름 늘어남: ${cv.shapeEdit!!.rx}", abs(cv.shapeEdit!!.rx - 110f) < 6f)
        // 가운데를 끌면 이동
        stroke(dense(150f to 140f, 150f to 160f, step = 5f))
        assertTrue("이동: ${cv.shapeEdit!!.cy}", abs(cv.shapeEdit!!.cy - 160f) < 3f)
        // 되돌리기 = 도형 취소
        ui { cv.undo() }
        assertNull(cv.shapeEdit)
        assertEquals(0, alphaAt(260, 160))
        assertFalse(cv.history.canUndo)

        // 다시 그리고, 바깥에 펜을 대면 확정
        stroke(dense(100f to 100f, 200f to 180f, step = 10f))
        assertNotNull(cv.shapeEdit)
        ui { cv.tool = Tool.BRUSH }
        assertNull("도구를 바꾸면 확정", cv.shapeEdit)
        assertTrue(alphaAt(200, 140) > 200)
    }

    @Test fun shapeFollowsColorAndFill() {
        setup()
        ui { cv.tool = Tool.SHAPE; cv.shapeType = ShapeType.RECT }
        stroke(dense(100f to 100f, 200f to 200f, step = 10f))
        ui { cv.color = Color.RED; cv.shapeToggleFill() }
        assertTrue(cv.shapeFilled())
        ui { cv.finishShapeEdit() }
        val px = cv.doc.current.bitmap.getPixel(150, 150)
        assertTrue("빨갛게 채움: ${Integer.toHexString(px)}", Color.red(px) > 200 && Color.green(px) < 60 && Color.alpha(px) > 200)
    }

    // ---------------- 자동 선택 / 틈 메우기 ----------------

    @Test fun magicWandSelectsRegion() {
        setup()
        ui {
            Canvas(cv.doc.current.bitmap).drawRect(100f, 80f, 300f, 220f, Paint().apply { color = Color.BLUE })
            cv.recompositeAll()
            cv.tool = Tool.SELECT; cv.selectShape = SelectShape.WAND
        }
        tap(200f, 150f)
        assertTrue(cv.hasSelection)
        val b = RectF(); cv.selection!!.computeBounds(b, true)
        assertTrue("선택 범위 $b", abs(b.left - 100f) <= 1f && abs(b.top - 80f) <= 1f && abs(b.right - 300f) <= 1f && abs(b.bottom - 220f) <= 1f)
        // 바깥을 누르면 바깥(구멍 난) 영역
        tap(20f, 20f)
        cv.selection!!.computeBounds(b, true)
        assertTrue("바깥 전체 $b", b.left <= 1f && b.right >= 399f)
    }

    @Test fun gapCloseFillDoesNotLeak() {
        setup()
        ui {
            val c = Canvas(cv.doc.current.bitmap)
            c.drawRect(100f, 80f, 300f, 220f, Paint().apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 6f })
            // 위쪽 선에 4픽셀 틈
            c.save(); c.clipRect(196f, 70f, 200f, 90f); c.drawColor(0, PorterDuff.Mode.CLEAR); c.restore()
            cv.recompositeAll()
            cv.tool = Tool.FILL; cv.color = Color.RED; cv.fillGapClose = 0
        }
        tap(200f, 150f)
        assertTrue("틈 메우기 없으면 바깥까지 샘", alphaAt(20, 20) > 0)
        ui { cv.undo(); cv.fillGapClose = 6 }
        assertEquals(0, alphaAt(20, 20))
        tap(200f, 150f)
        assertTrue("안쪽은 채움", Color.red(cv.doc.current.bitmap.getPixel(200, 150)) > 200)
        assertTrue("안쪽 가장자리 가까이도 채움", alphaAt(106, 150) > 0)
        assertEquals("바깥은 그대로", 0, alphaAt(20, 20))
        assertEquals("바깥 아래쪽도 그대로", 0, alphaAt(200, 260))
    }

    // ---------------- 선 끝 가늘게 ----------------

    private fun thickness(x: Int): Int {
        var n = 0
        for (y in 100..200) if (alphaAt(x, y) > 60) n++
        return n
    }

    @Test fun taperMakesEndsThinner() {
        setup()
        ui { cv.brushSize = 24f; cv.taperStart = 1f; cv.taperEnd = 1f; cv.quickShape = false }
        stroke(dense(50f to 150f, 350f to 150f, step = 3f))
        val mid = thickness(200); val nearEnd = thickness(345); val nearStart = thickness(55)
        assertTrue("가운데 굵기 $mid", mid >= 20)
        assertTrue("끝은 가늘게 $nearEnd / $mid", nearEnd < mid / 2)
        assertTrue("시작도 가늘게 $nearStart / $mid", nearStart < mid / 2)
        // 끄면 끝도 굵음
        ui { cv.undo(); cv.taperStart = 0f; cv.taperEnd = 0f }
        stroke(dense(50f to 150f, 350f to 150f, step = 3f))
        assertTrue("테이퍼 끄면 끝도 굵게 ${thickness(330)}", thickness(330) >= 20)
    }

    // ---------------- 안내선 + 그리기 보조 ----------------

    @Test fun guideAssistStraightensStroke() {
        setup()
        ui { cv.quickShape = false; cv.guide = GuideType.GRID; cv.guideAssist = true }
        stroke(listOf(100f to 150f, 104f to 151f, 110f to 152f, 140f to 154f, 200f to 158f, 260f to 162f, 300f to 165f))
        assertTrue("가로로 곧게: 끝 y=150 에 있음", alphaAt(300, 150) > 200)
        assertEquals("원래 손 위치(y=165)에는 없음", 0, alphaAt(300, 166))

        // 2점 투시: 소실점 쪽으로
        ui { cv.undo(); cv.guide = GuideType.PERSP2; cv.vp1.set(0f, 100f); cv.vp2.set(400f, 100f) }
        stroke(listOf(200f to 200f, 190f to 196f, 170f to 189f, 120f to 172f, 80f to 160f))
        // (200,200) → (0,100) 방향 위의 점: x=100 이면 y=150
        assertTrue("소실점 방향으로 곧게", alphaAt(100, 150) > 200)
        ui { cv.guide = GuideType.NONE }
    }

    // ---------------- 제스처 ----------------

    @Test fun fourFingerTapTogglesUi() {
        setup()
        downTime = time
        val p = listOf(floatArrayOf(100f, 100f), floatArrayOf(150f, 100f), floatArrayOf(200f, 100f), floatArrayOf(250f, 100f))
        send(fingers(MotionEvent.ACTION_DOWN, p.subList(0, 1)))
        for (k in 1..3) send(fingers(MotionEvent.ACTION_POINTER_DOWN or (k shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), p.subList(0, k + 1)))
        for (k in 3 downTo 1) send(fingers(MotionEvent.ACTION_POINTER_UP or (k shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), p.subList(0, k + 1)))
        send(fingers(MotionEvent.ACTION_UP, p.subList(0, 1)))
        assertEquals(1, uiToggles)
    }

    @Test fun twoFingerHoldRapidUndo() {
        setup()
        ui { cv.quickShape = false }
        for (i in 0 until 3) stroke(dense(50f to 50f + i * 40, 300f to 50f + i * 40, step = 10f))
        assertTrue(cv.history.canUndo)
        downTime = time
        val p = listOf(floatArrayOf(150f, 250f), floatArrayOf(250f, 250f))
        send(fingers(MotionEvent.ACTION_DOWN, p.subList(0, 1)))
        send(fingers(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), p))
        Thread.sleep(1600); idle()
        assertFalse("세 획 모두 되돌림", cv.history.canUndo)
        send(fingers(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), p))
        send(fingers(MotionEvent.ACTION_UP, p.subList(0, 1)))
        assertTrue(cv.history.canRedo)
        assertEquals(0, alphaAt(200, 50))
    }

    @Test fun eyedropperShowsLoupe() {
        setup()
        ui {
            Canvas(cv.doc.current.bitmap).drawColor(Color.GREEN); cv.recompositeAll()
            cv.tool = Tool.PICKER
        }
        downTime = time
        send(ev(MotionEvent.ACTION_DOWN, 200f, 150f))
        assertTrue(cv.loupeVisible)
        send(ev(MotionEvent.ACTION_MOVE, 210f, 150f))
        send(ev(MotionEvent.ACTION_UP, 210f, 150f))
        assertFalse(cv.loupeVisible)
        assertTrue(Color.green(cv.color) > 200 && Color.red(cv.color) < 50)
    }

    @Test fun drawsWithOverlaysWithoutCrash() {
        setup()
        ui { cv.guide = GuideType.PERSP2; cv.tool = Tool.SHAPE; cv.shapeType = ShapeType.RECT }
        stroke(dense(100f to 100f, 200f to 200f, step = 10f))
        val bmp = android.graphics.Bitmap.createBitmap(1000, 800, android.graphics.Bitmap.Config.ARGB_8888)
        ui { cv.draw(Canvas(bmp)); cv.guideEditing = true; cv.draw(Canvas(bmp)); cv.guideEditing = false
            for (g in GuideType.values()) { cv.guide = g; cv.draw(Canvas(bmp)) } }
        bmp.recycle()
        ui { cv.finishShapeEdit() }
    }
}
