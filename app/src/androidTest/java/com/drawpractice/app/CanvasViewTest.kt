package com.drawpractice.app

import android.content.Context
import android.graphics.Color
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * 그림 엔진 기능 검증. 실제 S펜/손가락 MotionEvent를 CanvasView에 넣고 픽셀을 확인한다.
 * 문서 400×300, 화면 1000×800.
 */
@RunWith(AndroidJUnit4::class)
class CanvasViewTest {

    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var cv: CanvasView
    private var downTime = 0L
    private var time = 0L

    private class P(val id: Int, val x: Float, val y: Float, val pressure: Float = 1f, val tool: Int = MotionEvent.TOOL_TYPE_STYLUS)

    private fun ui(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private fun setup(w: Int = 400, h: Int = 300) {
        ui {
            cv = CanvasView(ctx)
            val d = Doc(w, h)
            d.ensureCurrent()
            cv.setDocument(d)
            cv.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            cv.layout(0, 0, 1000, 800)
            cv.stabilization = 0f
            cv.stylusOnly = true
            cv.pressureSize = true
            cv.brushType = BrushType.PEN
            cv.brushSize = 8f
            cv.brushOpacity = 1f
            cv.color = Color.BLACK
            cv.tool = Tool.BRUSH
        }
    }

    // ---------------- 이벤트 만들기 ----------------

    /** 캔버스 좌표로 받은 포인터를 화면 좌표로 바꿔 MotionEvent 생성 */
    private fun ev(action: Int, ptrs: List<P>, actionIndex: Int = 0, buttons: Int = 0, docCoords: Boolean = true): MotionEvent {
        time += 8
        val props = Array(ptrs.size) { i ->
            MotionEvent.PointerProperties().apply { id = ptrs[i].id; toolType = ptrs[i].tool }
        }
        val coords = Array(ptrs.size) { i ->
            val v = if (docCoords) cv.docToView(ptrs[i].x, ptrs[i].y) else floatArrayOf(ptrs[i].x, ptrs[i].y)
            MotionEvent.PointerCoords().apply { x = v[0]; y = v[1]; pressure = ptrs[i].pressure; size = 0.1f }
        }
        val a = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP)
            action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) else action
        val src = if (ptrs.any { it.tool == MotionEvent.TOOL_TYPE_STYLUS || it.tool == MotionEvent.TOOL_TYPE_ERASER })
            InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
        return MotionEvent.obtain(downTime, time, a, ptrs.size, props, coords, 0, buttons, 1f, 1f, 0, 0, src, 0)
    }

    private fun send(e: MotionEvent) { ui { cv.onTouchEvent(e) }; e.recycle() }

    /** 펜으로 (x0,y0)→(x1,y1) 직선 획 */
    private fun penStroke(
        x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 20, pressure: Float = 1f,
        tool: Int = MotionEvent.TOOL_TYPE_STYLUS, buttons: Int = 0,
    ) {
        downTime = time
        send(ev(MotionEvent.ACTION_DOWN, listOf(P(0, x0, y0, pressure, tool)), buttons = buttons))
        for (i in 1..steps) {
            val f = i / steps.toFloat()
            send(ev(MotionEvent.ACTION_MOVE, listOf(P(0, x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, pressure, tool)), buttons = buttons))
        }
        send(ev(MotionEvent.ACTION_UP, listOf(P(0, x1, y1, pressure, tool)), buttons = buttons))
    }

    private fun penPath(points: List<Pair<Float, Float>>) {
        downTime = time
        send(ev(MotionEvent.ACTION_DOWN, listOf(P(0, points[0].first, points[0].second))))
        for (p in points.drop(1)) {
            // 꼭짓점 사이를 잘게 나눠서 이동
            send(ev(MotionEvent.ACTION_MOVE, listOf(P(0, p.first, p.second))))
        }
        val last = points.last()
        send(ev(MotionEvent.ACTION_UP, listOf(P(0, last.first, last.second))))
    }

    private fun tap(x: Float, y: Float) = penStroke(x, y, x, y, steps = 1)

    private fun alphaAt(x: Int, y: Int, layer: Layer = cv.doc.current) = Color.alpha(layer.bitmap.getPixel(x, y))
    private fun layerPixel(x: Int, y: Int, layer: Layer = cv.doc.current) = layer.bitmap.getPixel(x, y)

    private fun close(a: Int, b: Int, tol: Int = 12) =
        abs(Color.red(a) - Color.red(b)) <= tol && abs(Color.green(a) - Color.green(b)) <= tol && abs(Color.blue(a) - Color.blue(b)) <= tol

    private fun hex(c: Int) = String.format("#%08X", c)

    // =====================================================================
    // 기본 그리기
    // =====================================================================

    @Test fun penStrokePaintsCurrentLayer() {
        setup()
        penStroke(50f, 150f, 350f, 150f)
        assertTrue("획 가운데가 칠해져야 함", alphaAt(200, 150) > 200)
        assertTrue("획 위쪽 멀리는 비어 있어야 함", alphaAt(200, 100) == 0)
        assertTrue("실행 취소 가능", cv.history.canUndo)
        assertTrue("합성 결과도 검게", close(cv.compositePixel(200, 150), Color.BLACK, 40))
    }

    @Test fun undoRedo() {
        setup()
        penStroke(50f, 150f, 350f, 150f)
        ui { cv.undo() }
        assertEquals(0, alphaAt(200, 150))
        assertTrue(close(cv.compositePixel(200, 150), Color.WHITE))
        ui { cv.redo() }
        assertTrue(alphaAt(200, 150) > 200)
    }

    @Test fun pressureChangesThickness() {
        setup()
        ui { cv.brushSize = 30f }
        penStroke(50f, 80f, 350f, 80f, pressure = 0.1f)
        penStroke(50f, 200f, 350f, 200f, pressure = 1f)
        fun thickness(cy: Int): Int = (cy - 25..cy + 25).count { alphaAt(200, it) > 100 }
        val thin = thickness(80); val thick = thickness(200)
        assertTrue("약한 필압($thin) < 강한 필압($thick)", thin < thick && thick >= 24)
    }

    @Test fun opacityApplies() {
        setup()
        ui { cv.brushOpacity = 0.5f }
        penStroke(50f, 150f, 350f, 150f)
        val a = alphaAt(200, 150)
        assertTrue("불투명도 50% → 알파 약 128, 실제 $a (겹쳐도 진해지지 않아야 함)", a in 110..145)
    }

    @Test fun stabilizerReachesPenEnd() {
        setup()
        ui { cv.stabilization = 1f }
        penStroke(50f, 150f, 350f, 150f, steps = 15)
        assertTrue("보정이 강해도 펜을 뗀 끝점까지 이어져야 함", alphaAt(346, 150) > 200)
    }

    @Test fun brushTypesAllPaint() {
        setup()
        val y = 150f
        for (t in BrushType.builtins.filter { !it.smudge }) {
            ui { cv.clearLayer(); cv.brushType = t; cv.brushSize = 16f }
            penStroke(50f, y, 350f, y, steps = 30)
            var a = 0
            for (xx in 150..250) for (yy in (y.toInt() - 30)..(y.toInt() + 30)) a = maxOf(a, alphaAt(xx, yy.coerceIn(0, 299)))
            assertTrue("${t.label} 브러시가 칠해져야 함 (알파 $a)", a > 10)
        }
    }

    // =====================================================================
    // 지우개
    // =====================================================================

    @Test fun eraserTool() {
        setup()
        penStroke(50f, 150f, 350f, 150f)
        ui { cv.tool = Tool.ERASER; cv.eraserSize = 30f; cv.eraserOpacity = 1f }
        penStroke(200f, 100f, 200f, 200f)
        assertEquals(0, alphaAt(200, 150))
        assertTrue("지우지 않은 곳은 남음", alphaAt(100, 150) > 200)
    }

    @Test fun penSideButtonErases() {
        setup()
        penStroke(50f, 150f, 350f, 150f)
        ui { cv.eraserSize = 30f }
        penStroke(200f, 100f, 200f, 200f, buttons = MotionEvent.BUTTON_STYLUS_PRIMARY)
        assertEquals("S펜 옆 버튼 = 지우개", 0, alphaAt(200, 150))
    }

    @Test fun eraserTipErases() {
        setup()
        penStroke(50f, 150f, 350f, 150f)
        ui { cv.eraserSize = 30f }
        penStroke(200f, 100f, 200f, 200f, tool = MotionEvent.TOOL_TYPE_ERASER)
        assertEquals(0, alphaAt(200, 150))
    }

    // =====================================================================
    // 손가락 / 제스처
    // =====================================================================

    @Test fun fingerPansInsteadOfDrawingWhenStylusOnly() {
        setup()
        val before = cv.docToView(0f, 0f)
        downTime = time
        send(ev(MotionEvent.ACTION_DOWN, listOf(P(0, 500f, 400f, tool = MotionEvent.TOOL_TYPE_FINGER)), docCoords = false))
        for (i in 1..10) send(ev(MotionEvent.ACTION_MOVE, listOf(P(0, 500f + i * 10f, 400f, tool = MotionEvent.TOOL_TYPE_FINGER)), docCoords = false))
        send(ev(MotionEvent.ACTION_UP, listOf(P(0, 600f, 400f, tool = MotionEvent.TOOL_TYPE_FINGER)), docCoords = false))
        val after = cv.docToView(0f, 0f)
        assertTrue("화면이 100px 이동해야 함: ${before[0]} → ${after[0]}", abs(after[0] - before[0] - 100f) < 1f)
        assertTrue("아무것도 그려지지 않아야 함", !cv.history.canUndo)
    }

    @Test fun fingerDrawsWhenStylusOnlyOff() {
        setup()
        ui { cv.stylusOnly = false }
        penStroke(50f, 150f, 350f, 150f, tool = MotionEvent.TOOL_TYPE_FINGER)
        assertTrue(alphaAt(200, 150) > 200)
    }

    @Test fun palmIgnoredWhilePenDraws() {
        setup()
        downTime = time
        val pen = { x: Float -> P(0, x, 150f) }
        val palm = P(1, 300f, 280f, tool = MotionEvent.TOOL_TYPE_FINGER)
        send(ev(MotionEvent.ACTION_DOWN, listOf(pen(50f))))
        send(ev(MotionEvent.ACTION_MOVE, listOf(pen(100f))))
        send(ev(MotionEvent.ACTION_POINTER_DOWN, listOf(pen(100f), palm), actionIndex = 1))
        for (x in 110..350 step 10) send(ev(MotionEvent.ACTION_MOVE, listOf(pen(x.toFloat()), palm)))
        send(ev(MotionEvent.ACTION_POINTER_UP, listOf(pen(350f), palm), actionIndex = 1))
        send(ev(MotionEvent.ACTION_UP, listOf(pen(350f))))
        assertTrue("손바닥이 닿아도 획이 이어져야 함", alphaAt(300, 150) > 200)
        assertEquals("손바닥 자리는 칠해지지 않음", 0, alphaAt(300, 280))
    }

    private fun fingerTap(n: Int) {
        downTime = time
        val ptrs = (0 until n).map { P(it, 400f + it * 80f, 400f, tool = MotionEvent.TOOL_TYPE_FINGER) }
        send(ev(MotionEvent.ACTION_DOWN, ptrs.take(1), docCoords = false))
        for (k in 1 until n) send(ev(MotionEvent.ACTION_POINTER_DOWN, ptrs.take(k + 1), actionIndex = k, docCoords = false))
        for (k in n - 1 downTo 1) send(ev(MotionEvent.ACTION_POINTER_UP, ptrs.take(k + 1), actionIndex = k, docCoords = false))
        send(ev(MotionEvent.ACTION_UP, ptrs.take(1), docCoords = false))
    }

    @Test fun twoFingerTapUndoThreeFingerRedo() {
        setup()
        penStroke(50f, 150f, 350f, 150f)
        fingerTap(2)
        assertEquals("두 손가락 톡 = 실행 취소", 0, alphaAt(200, 150))
        fingerTap(3)
        assertTrue("세 손가락 톡 = 다시 실행", alphaAt(200, 150) > 200)
    }

    @Test fun pinchZooms() {
        setup()
        val a0 = cv.docToView(100f, 150f); val b0 = cv.docToView(300f, 150f)
        val d0 = abs(b0[0] - a0[0])
        downTime = time
        fun f(id: Int, x: Float) = P(id, x, 400f, tool = MotionEvent.TOOL_TYPE_FINGER)
        send(ev(MotionEvent.ACTION_DOWN, listOf(f(0, 400f)), docCoords = false))
        send(ev(MotionEvent.ACTION_POINTER_DOWN, listOf(f(0, 400f), f(1, 600f)), actionIndex = 1, docCoords = false))
        for (i in 1..10) send(ev(MotionEvent.ACTION_MOVE, listOf(f(0, 400f - i * 10f), f(1, 600f + i * 10f)), docCoords = false))
        send(ev(MotionEvent.ACTION_POINTER_UP, listOf(f(0, 300f), f(1, 700f)), actionIndex = 1, docCoords = false))
        send(ev(MotionEvent.ACTION_UP, listOf(f(0, 300f)), docCoords = false))
        val a1 = cv.docToView(100f, 150f); val b1 = cv.docToView(300f, 150f)
        val d1 = abs(b1[0] - a1[0])
        assertTrue("손가락 간격 200→400 이면 2배 확대: $d0 → $d1", abs(d1 / d0 - 2f) < 0.05f)
        assertTrue("핀치는 실행 취소로 처리되면 안 됨", !cv.history.canUndo)
    }

    @Test fun drawingWorksWhenViewFlipped() {
        setup()
        ui { cv.flipped = true }
        penStroke(50f, 100f, 150f, 100f)
        assertTrue("반전 보기에서도 펜 위치에 정확히 그려져야 함", alphaAt(100, 100) > 200)
        assertEquals(0, alphaAt(300, 100))
    }

    // =====================================================================
    // 채우기 / 올가미 / 도형 / 스포이드
    // =====================================================================

    @Test fun shapeRectThenBucketFill() {
        setup()
        ui { cv.tool = Tool.SHAPE; cv.shapeType = ShapeType.RECT; cv.shapeFill = false; cv.brushSize = 4f }
        penStroke(100f, 100f, 300f, 250f)
        assertNotNull("도형은 손잡이로 고칠 수 있는 상태", cv.shapeEdit)
        ui { cv.finishShapeEdit() }
        assertTrue("사각형 위쪽 테두리", alphaAt(200, 100) > 150)
        assertEquals("사각형 안은 아직 빔", 0, alphaAt(200, 175))
        ui { cv.tool = Tool.FILL; cv.color = Color.RED }
        tap(200f, 175f)
        assertTrue("안쪽이 빨강으로 채워짐: ${hex(layerPixel(200, 175))}", close(layerPixel(200, 175), Color.RED) && alphaAt(200, 175) == 255)
        assertEquals("바깥은 그대로", 0, alphaAt(50, 50))
    }

    @Test fun fillOnSeparateLayerUsesLineArtBelow() {
        setup()
        ui { cv.tool = Tool.SHAPE; cv.shapeType = ShapeType.RECT; cv.shapeFill = false; cv.brushSize = 4f }
        penStroke(100f, 100f, 300f, 250f)
        val lineLayer = cv.doc.current
        ui { cv.addLayer(); cv.tool = Tool.FILL; cv.color = Color.RED }
        tap(200f, 175f)
        assertTrue("새 레이어에 사각형 안쪽만 채워짐", close(layerPixel(200, 175), Color.RED) && alphaAt(200, 175) == 255)
        assertEquals("사각형 바깥은 비어 있음", 0, alphaAt(50, 50))
        assertEquals("선화 레이어는 그대로", 0, alphaAt(200, 175, lineLayer))
    }

    @Test fun shapeEllipseFilledAndLine() {
        setup()
        ui { cv.tool = Tool.SHAPE; cv.shapeType = ShapeType.ELLIPSE; cv.shapeFill = true }
        penStroke(100f, 100f, 300f, 200f)
        ui { cv.finishShapeEdit() }
        assertTrue("채운 타원 가운데", alphaAt(200, 150) > 200)
        assertEquals("타원 밖 모서리", 0, alphaAt(105, 105))
        ui { cv.shapeType = ShapeType.LINE }
        penStroke(20f, 280f, 380f, 280f, steps = 3)
        ui { cv.finishShapeEdit() }
        assertTrue("직선", alphaAt(200, 280) > 150)
    }

    @Test fun lassoFillAndErase() {
        setup()
        ui { cv.tool = Tool.LASSO_FILL; cv.color = Color.BLUE }
        penPath(listOf(50f to 50f, 150f to 50f, 150f to 150f, 50f to 150f))
        assertTrue("올가미 안 채움", close(layerPixel(100, 100), Color.BLUE) && alphaAt(100, 100) == 255)
        assertEquals(0, alphaAt(200, 200))
        ui { cv.tool = Tool.LASSO_ERASE }
        penPath(listOf(80f to 80f, 120f to 80f, 120f to 120f, 80f to 120f))
        assertEquals("올가미 지움", 0, alphaAt(100, 100))
        assertTrue("올가미 밖은 남음", alphaAt(60, 60) == 255)
    }

    @Test fun eyedropperPicksColor() {
        setup()
        ui { cv.color = Color.GREEN; cv.brushSize = 20f }
        penStroke(50f, 150f, 350f, 150f)
        ui { cv.color = Color.BLACK; cv.tool = Tool.PICKER }
        tap(200f, 150f)
        assertTrue("스포이드로 초록을 집어야 함: ${hex(cv.color)}", close(cv.color, Color.GREEN))
    }

    // =====================================================================
    // 대칭 자
    // =====================================================================

    @Test fun mirrorSymmetry() {
        setup()
        ui { cv.symmetry = Symmetry.MIRROR_X }
        penStroke(50f, 100f, 50f, 200f)
        assertTrue("오른쪽 대칭 위치(350)에도 그려짐", alphaAt(350, 150) > 200)
    }

    @Test fun radialSymmetry() {
        setup()
        ui { cv.symmetry = Symmetry.RADIAL; cv.radialCount = 4; cv.brushSize = 10f }
        penStroke(195f, 50f, 205f, 50f, steps = 4)
        // 중심 (200,150) 기준 (200,50)을 90도 돌리면 (300,150)
        assertTrue("90도 회전 위치", alphaAt(300, 150) > 150)
        assertTrue("180도 회전 위치", alphaAt(200, 250) > 150)
    }

    // =====================================================================
    // 레이어
    // =====================================================================

    @Test fun layerAddDeleteUndo() {
        setup()
        ui { cv.addLayer() }
        assertEquals(2, cv.doc.layers.size)
        penStroke(50f, 150f, 350f, 150f)
        val top = cv.doc.current
        assertEquals("새 레이어에 그려짐", top, cv.doc.layers[1])
        assertEquals("아래 레이어는 비어 있음", 0, alphaAt(200, 150, cv.doc.layers[0]))
        ui { cv.deleteLayer() }
        assertEquals(1, cv.doc.layers.size)
        ui { cv.undo() }
        assertEquals("삭제 실행 취소", 2, cv.doc.layers.size)
        assertTrue(alphaAt(200, 150, cv.doc.layers[1]) > 200)
    }

    @Test fun alphaLockPaintsOnlyExistingPixels() {
        setup()
        penStroke(50f, 150f, 350f, 150f)
        val l = cv.doc.current
        ui { cv.commitProps(l, l.props(), l.props().copy(alphaLock = true)); cv.color = Color.RED }
        penStroke(200f, 50f, 200f, 250f)
        assertTrue("있던 선 위는 빨강", close(layerPixel(200, 150), Color.RED))
        assertEquals("빈 곳은 그대로 투명", 0, alphaAt(200, 60))
    }

    @Test fun clippingLayer() {
        setup()
        ui { cv.tool = Tool.LASSO_FILL; cv.color = Color.BLACK }
        penPath(listOf(100f to 100f, 300f to 100f, 300f to 200f, 100f to 200f))
        ui {
            cv.addLayer()
            val l = cv.doc.current
            cv.commitProps(l, l.props(), l.props().copy(clipping = true))
            cv.color = Color.RED
        }
        penPath(listOf(0f to 0f, 399f to 0f, 399f to 299f, 0f to 299f))
        assertTrue("아래 레이어 위에서는 빨강: ${hex(cv.compositePixel(200, 150))}", close(cv.compositePixel(200, 150), Color.RED))
        assertTrue("아래 레이어가 없는 곳은 배경(흰색): ${hex(cv.compositePixel(50, 50))}", close(cv.compositePixel(50, 50), Color.WHITE))
    }

    @Test fun multiplyBlendAndOpacity() {
        setup()
        ui { cv.tool = Tool.LASSO_FILL; cv.color = 0xFF808080.toInt() }
        penPath(listOf(0f to 0f, 399f to 0f, 399f to 299f, 0f to 299f))
        ui {
            cv.addLayer()
            val l = cv.doc.current
            cv.commitProps(l, l.props(), l.props().copy(blend = "MULTIPLY"))
            cv.color = Color.RED
        }
        penPath(listOf(0f to 0f, 399f to 0f, 399f to 299f, 0f to 299f))
        val c = cv.compositePixel(200, 150)
        assertTrue("회색×빨강 곱하기 ≈ #800000: ${hex(c)}", close(c, 0xFF800000.toInt(), 10))
        ui {
            val l = cv.doc.current
            cv.commitProps(l, l.props(), l.props().copy(blend = "NORMAL", opacity = 0.5f))
        }
        val c2 = cv.compositePixel(200, 150)
        assertTrue("빨강 50% over 회색 ≈ #C04040: ${hex(c2)}", close(c2, 0xFFC04040.toInt(), 10))
    }

    @Test fun hiddenLayerNotShown() {
        setup()
        penStroke(50f, 150f, 350f, 150f)
        val l = cv.doc.current
        ui { cv.commitProps(l, l.props(), l.props().copy(visible = false)) }
        assertTrue(close(cv.compositePixel(200, 150), Color.WHITE))
    }

    @Test fun mergeDownAndUndo() {
        setup()
        penStroke(50f, 100f, 350f, 100f)
        ui { cv.addLayer() }
        penStroke(50f, 200f, 350f, 200f)
        ui { cv.mergeDown() }
        assertEquals(1, cv.doc.layers.size)
        assertTrue(alphaAt(200, 100) > 200 && alphaAt(200, 200) > 200)
        ui { cv.undo() }
        assertEquals(2, cv.doc.layers.size)
        assertEquals("병합 취소 후 아래 레이어엔 위 선이 없음", 0, alphaAt(200, 200, cv.doc.layers[0]))
    }

    @Test fun moveLayerAndFlipContent() {
        setup()
        penStroke(50f, 150f, 100f, 150f)
        val first = cv.doc.current
        ui { cv.addLayer(); cv.moveLayer(false) }
        assertEquals("새 레이어가 아래로 내려감", cv.doc.current, cv.doc.layers[0])
        ui { cv.selectLayer(first); cv.flipLayerContent(true) }
        assertTrue("좌우 뒤집기 후 오른쪽에 선", alphaAt(325, 150, first) > 200)
        assertEquals(0, alphaAt(75, 150, first))
    }

    // =====================================================================
    // 배경 / 합성 / 저장
    // =====================================================================

    @Test fun backgroundColorAndTransparentExport() {
        setup()
        ui { cv.setBackground(Color.BLUE) }
        assertTrue(close(cv.compositePixel(10, 10), Color.BLUE))
        val withBg = cv.flatten(true)
        val noBg = cv.flatten(false)
        assertTrue(close(withBg.getPixel(10, 10), Color.BLUE))
        assertEquals("투명 배경 내보내기", 0, Color.alpha(noBg.getPixel(10, 10)))
        ui { cv.undo() }
        assertTrue("배경색 변경도 실행 취소됨", close(cv.compositePixel(10, 10), Color.WHITE))
    }

    @Test fun saveAndLoadRoundTrip() {
        setup()
        penStroke(50f, 150f, 350f, 150f)
        ui {
            cv.addLayer()
            val l = cv.doc.current
            cv.commitProps(l, l.props(), l.props().copy(name = "선화", opacity = 0.7f, blend = "MULTIPLY", clipping = true))
        }
        val meta = ProjectStore.create(ctx, "테스트", 400, 300, Color.WHITE, "")
        try {
            ProjectStore.saveDoc(ctx, meta, cv.doc, cv.thumbnail(200))
            val m2 = ProjectStore.load(ctx, meta.id)
            assertNotNull(m2)
            val d2 = ProjectStore.loadDoc(ctx, m2!!)
            assertEquals(2, d2.layers.size)
            assertTrue("픽셀 복원", Color.alpha(d2.layers[0].bitmap.getPixel(200, 150)) > 200)
            val l = d2.layers[1]
            assertEquals("선화", l.name)
            assertEquals(0.7f, l.opacity, 0.01f)
            assertEquals("MULTIPLY", l.blend)
            assertTrue(l.clipping)
            assertTrue("썸네일 저장", ProjectStore.thumbFile(ctx, meta.id).exists())
        } finally {
            ProjectStore.deleteForever(ctx, meta)
        }
    }

    @Test fun exportPngToGallery() {
        setup()
        penStroke(50f, 150f, 350f, 150f)
        val bmp = cv.flatten(true)
        val uri = ProjectStore.exportPng(ctx, bmp, "selftest")
        assertNotNull("사진 앱(MediaStore)에 저장되어야 함", uri)
        ctx.contentResolver.delete(uri!!, null, null)
    }

    @Test fun galleryFoldersTrashAndNames() {
        val a = ProjectStore.create(ctx, ProjectStore.nextName(ctx), 100, 100, Color.WHITE, "")
        val b = ProjectStore.create(ctx, ProjectStore.nextName(ctx), 100, 100, Color.WHITE, "")
        try {
            assertTrue("이름 자동 번호 D01 형식", Regex("D\\d{2,}").matches(a.name))
            assertTrue("새 그림이 목록 맨 앞", ProjectStore.list(ctx).first().id == b.id)
            b.folder = "인체"; b.trashed = true; b.trashedAt = System.currentTimeMillis()
            ProjectStore.writeMeta(ctx, b)
            val loaded = ProjectStore.load(ctx, b.id)!!
            assertEquals("인체", loaded.folder)
            assertTrue(loaded.trashed)
            // 30일 지난 휴지통 그림은 목록을 불러올 때 지워짐
            b.trashedAt = System.currentTimeMillis() - 31L * 24 * 3600 * 1000
            ProjectStore.writeMeta(ctx, b)
            assertTrue(ProjectStore.list(ctx).none { it.id == b.id })
        } finally {
            ProjectStore.deleteForever(ctx, a); ProjectStore.deleteForever(ctx, b)
        }
    }

    @Test fun noSeamsBetweenTilesWhenZoomedOut() {
        // 2000×2000 문서를 화면에 맞춰 축소해서 그렸을 때 타일 경계(256px마다)에 줄이 생기지 않아야 함
        setup(2000, 2000)
        val out = android.graphics.Bitmap.createBitmap(1000, 800, android.graphics.Bitmap.Config.ARGB_8888)
        ui { cv.draw(android.graphics.Canvas(out)) }
        // 확인용으로 사진 폴더에 남김 (점검 스크립트가 가져감)
        ProjectStore.exportPng(ctx, out, "seamtest")
        val v0 = cv.docToView(256f, 1000f)
        val crop = android.graphics.Bitmap.createBitmap(out, v0[0].toInt() - 10, v0[1].toInt() - 10, 20, 20)
        ProjectStore.exportPng(ctx, android.graphics.Bitmap.createScaledBitmap(crop, 400, 400, false), "seamcrop")
        for (k in 1..7) {
            val v = cv.docToView(k * 256f, 1000f)
            for (dx in -2..2) {
                val c = out.getPixel(v[0].toInt() + dx, v[1].toInt())
                assertTrue("타일 경계 x=${k * 256}에서 줄이 보임: ${hex(c)}", close(c, Color.WHITE, 6))
            }
        }
    }

    @Test fun bigCanvasPerformance() {
        // 2000×2000 문서에서 긴 획 하나가 너무 느리지 않은지 (에뮬레이터 기준 넉넉하게)
        setup(2000, 2000)
        ui { cv.brushSize = 20f }
        val t0 = System.currentTimeMillis()
        penStroke(100f, 100f, 1900f, 1900f, steps = 120)
        val ms = System.currentTimeMillis() - t0
        assertTrue("획 그리기 $ms ms", ms < 8000)
        assertTrue(alphaAt(1000, 1000) > 200)
    }
}
