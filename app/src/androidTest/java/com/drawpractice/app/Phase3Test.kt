package com.drawpractice.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.media.MediaMetadataRetriever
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

/** 3차 기능: 브러시 확장, 선택·변형, 사진 불러오기, 텍스트, 폴더, 타임랩스 */
@RunWith(AndroidJUnit4::class)
class Phase3Test {

    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var cv: CanvasView
    private var time = 0L
    private var downTime = 0L
    private val messages = mutableListOf<String>()

    private fun ui(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private fun setup(w: Int = 400, h: Int = 300) {
        ui {
            cv = CanvasView(ctx)
            val d = Doc(w, h); d.ensureCurrent()
            cv.setDocument(d)
            cv.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            cv.layout(0, 0, 1000, 800)
            cv.stabilization = 0f; cv.brushType = BrushType.PEN; cv.brushSize = 8f; cv.color = Color.BLACK
            cv.tool = Tool.BRUSH
            cv.listener = object : CanvasView.Listener {
                override fun onHistoryChanged() {}
                override fun onLayersChanged() {}
                override fun onColorPicked(color: Int) {}
                override fun onModified() {}
                override fun onMessage(text: String) { messages.add(text) }
            }
        }
    }

    private fun ev(action: Int, x: Float, y: Float, screen: Boolean = false): MotionEvent {
        time += 8
        val v = if (screen) floatArrayOf(x, y) else cv.docToView(x, y)
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = v[0]; this.y = v[1]; pressure = 1f; size = 0.1f })
        return MotionEvent.obtain(downTime, time, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
    }

    private fun send(e: MotionEvent) { ui { cv.onTouchEvent(e) }; e.recycle() }

    private fun pen(x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 20) {
        downTime = time
        send(ev(MotionEvent.ACTION_DOWN, x0, y0))
        for (i in 1..steps) { val f = i / steps.toFloat(); send(ev(MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * f, y0 + (y1 - y0) * f)) }
        send(ev(MotionEvent.ACTION_UP, x1, y1))
    }

    private fun tap(x: Float, y: Float) = pen(x, y, x, y, 1)

    private fun rectFill(l: Float, t: Float, r: Float, b: Float, color: Int) {
        val prev = cv.tool
        ui { cv.tool = Tool.LASSO_FILL; cv.color = color }
        downTime = time
        send(ev(MotionEvent.ACTION_DOWN, l, t)); send(ev(MotionEvent.ACTION_MOVE, r, t))
        send(ev(MotionEvent.ACTION_MOVE, r, b)); send(ev(MotionEvent.ACTION_MOVE, l, b)); send(ev(MotionEvent.ACTION_UP, l, b))
        ui { cv.tool = prev; cv.color = Color.BLACK }
    }

    private fun close(a: Int, b: Int, tol: Int = 14) =
        abs(Color.red(a) - Color.red(b)) <= tol && abs(Color.green(a) - Color.green(b)) <= tol && abs(Color.blue(a) - Color.blue(b)) <= tol

    private fun hex(c: Int) = String.format("#%08X", c)
    private fun alpha(l: Layer, x: Int, y: Int) = Color.alpha(l.bitmap.getPixel(x, y))

    // =====================================================================
    // 브러시
    // =====================================================================

    @Test fun manyBrushesWithEditableCustoms() {
        assertTrue("기본 브러시가 30종 이상", BrushType.builtins.size >= 30)
        assertEquals("id가 겹치지 않음", BrushType.builtins.size, BrushType.builtins.map { it.id }.toSet().size)
        for (b in BrushType.builtins) {
            val bmp = StrokeReplay.preview(b, 200, 46, Color.BLACK)
            var dark = 0
            for (x in 0 until 200 step 2) for (y in 0 until 46 step 2) if (Color.red(bmp.getPixel(x, y)) < 200) dark++
            assertTrue("${b.label} 미리보기에 그림이 있어야 함", dark > 3)
        }
        val mine = BrushType.SPRAY.copy(id = "C_test", label = "테스트 스프레이", custom = true, count = 12)
        Brushes.putCustom(ctx, mine)
        assertEquals(12, Brushes.byId("C_test")?.count)
        assertTrue(BrushType.values().any { it.id == "C_test" })
        Brushes.deleteCustom(ctx, "C_test")
        assertNull(Brushes.byId("C_test"))
    }

    @Test fun vectorReplayIsDeterministic() {
        setup()
        ui { cv.addVectorLayer(); cv.brushType = BrushType.SPLATTER; cv.brushSize = 30f }
        pen(50f, 150f, 350f, 150f)
        val l = cv.doc.current
        val first = l.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        VectorRenderer.renderAll(l.bitmap, l.vector!!)
        assertTrue("흩뿌림 브러시도 다시 그리면 똑같아야 함", first.sameAs(l.bitmap))
    }

    @Test fun smudgeDragsColorAndUndoes() {
        setup()
        rectFill(0f, 0f, 200f, 299f, Color.RED)
        val l = cv.doc.current
        ui { cv.brushType = BrushType.SMUDGE; cv.brushSize = 40f }
        pen(170f, 150f, 260f, 150f, 40)
        val p = l.bitmap.getPixel(225, 150)
        assertTrue("빨강이 오른쪽으로 끌려와야 함: ${hex(p)}", Color.alpha(p) > 40 && Color.red(p) > 150)
        ui { cv.undo() }
        assertEquals("실행 취소하면 원래대로", 0, alpha(l, 225, 150))
    }

    // =====================================================================
    // 선택·변형
    // =====================================================================

    private fun selectRect(l: Float, t: Float, r: Float, b: Float) {
        ui { cv.tool = Tool.SELECT; cv.selectShape = SelectShape.RECT }
        pen(l, t, r, b, 5)
        ui { cv.tool = Tool.BRUSH }
    }

    @Test fun selectionClipsPainting() {
        setup()
        selectRect(100f, 100f, 200f, 200f)
        assertTrue(cv.hasSelection)
        pen(20f, 150f, 380f, 150f)
        val l = cv.doc.current
        assertTrue("선택 안은 칠해짐", alpha(l, 150, 150) > 200)
        assertEquals("선택 밖은 안 칠해짐", 0, alpha(l, 50, 150))
        assertEquals(0, alpha(l, 300, 150))
        ui { cv.invertSelection() }
        pen(20f, 160f, 380f, 160f)
        assertTrue("반전 후 밖이 칠해짐", alpha(l, 50, 160) > 200)
        ui { cv.setSelection(null) }
        assertFalse(cv.hasSelection)
    }

    @Test fun selectionClearCopyCut() {
        setup()
        rectFill(0f, 0f, 399f, 299f, Color.BLUE)
        val l = cv.doc.current
        selectRect(100f, 100f, 200f, 200f)
        ui { cv.copySelectionToNewLayer(false) }
        assertEquals(2, cv.doc.layers.size)
        val copy = cv.doc.current
        assertTrue("복사한 레이어엔 선택 부분만", alpha(copy, 150, 150) == 255 && alpha(copy, 50, 50) == 0)
        ui { cv.selectLayer(l); cv.clearInSelection() }
        assertEquals("선택 부분 지움", 0, alpha(l, 150, 150))
        assertEquals(255, alpha(l, 50, 50))
        ui { cv.undo() }
        assertEquals(255, alpha(l, 150, 150))
        ui { cv.copySelectionToNewLayer(true) }
        assertEquals("잘라내면 원래 자리 비움", 0, alpha(l, 150, 150))
    }

    @Test fun transformMoveScaleAndUndo() {
        setup()
        rectFill(50f, 50f, 100f, 100f, Color.BLACK)
        val l = cv.doc.current
        var ok = false
        ui { ok = cv.beginTransform() }
        assertTrue(ok && cv.transforming)
        ui { cv.tfApplyDirect(200f, 100f) }
        assertTrue("변형 중 화면에 옮긴 모습", close(cv.compositePixel(275, 175), Color.BLACK))
        ui { cv.applyTransform() }
        assertFalse(cv.transforming)
        assertTrue("옮긴 자리", alpha(l, 275, 175) > 200)
        assertEquals("원래 자리 비움", 0, alpha(l, 75, 75))
        ui { cv.undo() }
        assertTrue("실행 취소", alpha(l, 75, 75) > 200 && alpha(l, 275, 175) == 0)
        // 2배 확대 (가운데 기준)
        ui { cv.beginTransform(); cv.tfApplyDirect(0f, 0f, 2f); cv.applyTransform() }
        assertTrue("확대되면 30,30까지 채워짐", alpha(l, 30, 30) > 200)
        // 취소는 원래대로
        ui { cv.beginTransform(); cv.tfApplyDirect(150f, 0f); cv.cancelTransform() }
        assertTrue(alpha(l, 30, 30) > 200)
        assertEquals(0, alpha(l, 200, 30))
    }

    @Test fun transformWithSelectionAndHandleDrag() {
        setup()
        rectFill(0f, 0f, 399f, 299f, Color.BLACK)
        val l = cv.doc.current
        selectRect(100f, 100f, 150f, 150f)
        ui { cv.beginTransform() }
        // 가운데를 펜으로 끌어서 이동
        pen(125f, 125f, 325f, 125f, 10)
        ui { cv.applyTransform() }
        assertEquals("떼어낸 자리는 빔", 0, alpha(l, 125, 125))
        assertTrue("옮긴 자리", alpha(l, 325, 125) > 200)
        assertTrue("선택 영역도 따라감", cv.hasSelection)
        // 좌우 뒤집기 버튼
        ui { cv.setSelection(null) }
        val l2 = cv.doc.current
        ui { cv.clearLayer() }
        rectFill(10f, 10f, 60f, 60f, Color.BLACK)
        rectFill(60f, 10f, 110f, 60f, Color.RED)
        ui { cv.beginTransform(); cv.tfFlip(true); cv.applyTransform() }
        assertTrue("뒤집으면 빨강이 왼쪽: ${hex(l2.bitmap.getPixel(35, 35))}", close(l2.bitmap.getPixel(35, 35), Color.RED))
    }

    @Test fun importImageLayer() {
        setup()
        val img = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888); img.eraseColor(Color.GREEN)
        var l: Layer? = null
        ui { l = cv.importImageLayer(img, "사진") }
        assertTrue("불러오면 바로 변형 상태", cv.transforming)
        ui { cv.applyTransform() }
        assertEquals(2, cv.doc.layers.size)
        assertTrue("가운데에 사진", close(l!!.bitmap.getPixel(200, 150), Color.GREEN))
        assertEquals("사진 밖은 투명", 0, alpha(l!!, 10, 10))
    }

    // =====================================================================
    // 텍스트
    // =====================================================================

    private fun spec(text: String, color: Int = Color.BLACK) =
        TextSpec(text, 60f, color, 0, true, false, 0f, Color.WHITE, FloatArray(9) { if (it % 4 == 0) 1f else 0f })

    private fun darkIn(l: Layer, x0: Int, y0: Int, x1: Int, y1: Int): Int {
        var n = 0
        for (x in x0 until x1 step 2) for (y in y0 until y1 step 2) if (alpha(l, x, y) > 128) n++
        return n
    }

    @Test fun textLayerEditMoveAndSave() {
        setup()
        var l: Layer? = null
        ui { l = cv.addTextLayer(spec("가A"), 50f, 50f) }
        val t = l!!
        assertTrue(t.isText)
        assertTrue("글자가 그려짐", darkIn(t, 50, 50, 150, 120) > 20)
        ui { cv.editText(t, spec("가A", Color.RED)) }
        var red = 0
        for (x in 50 until 150) for (y in 50 until 120) if (Color.alpha(t.bitmap.getPixel(x, y)) > 200 && Color.red(t.bitmap.getPixel(x, y)) > 200) red++
        assertTrue("글자 색 바뀜", red > 20)
        ui { cv.undo() }
        assertEquals(Color.BLACK, t.text!!.color)
        // 텍스트는 그리기 금지
        messages.clear()
        pen(10f, 250f, 300f, 250f)
        assertTrue(messages.any { it.contains("텍스트") })
        // 통째로 옮기기 → 글자 위치 행렬이 바뀌고 선명하게 다시 그려짐
        ui { cv.beginTransform(); cv.tfApplyDirect(200f, 100f); cv.applyTransform() }
        assertTrue("행렬 이동: ${t.text!!.matrix[2]}", abs(t.text!!.matrix[2] - 250f) < 1f)
        assertTrue("옮긴 자리에 글자", darkIn(t, 250, 150, 350, 220) > 20)
        assertTrue("원래 자리는 빔", darkIn(t, 50, 50, 150, 120) == 0)
        // 저장·불러오기
        val meta = ProjectStore.create(ctx, "p3text", 400, 300, Color.WHITE, "")
        try {
            ProjectStore.saveDoc(ctx, meta, cv.doc, null)
            val d2 = ProjectStore.loadDoc(ctx, ProjectStore.load(ctx, meta.id)!!)
            assertEquals("가A", d2.layers[1].text?.text)
            assertTrue(abs(d2.layers[1].text!!.matrix[2] - 250f) < 1f)
        } finally { ProjectStore.deleteForever(ctx, meta) }
        ui { cv.rasterizeCurrent() }
        assertFalse(t.isText)
    }

    // =====================================================================
    // 폴더
    // =====================================================================

    @Test fun foldersGroupCompositeAndOps() {
        setup()
        rectFill(0f, 0f, 399f, 299f, 0xFF808080.toInt())       // 바닥 회색
        val base = cv.doc.current
        ui { cv.addLayer() }
        rectFill(0f, 0f, 399f, 299f, Color.RED)
        val child = cv.doc.current
        ui { cv.addFolder() }
        val f = cv.doc.current
        assertTrue(f.isFolder)
        assertEquals("지금 레이어가 폴더 안으로", f, child.parent)
        assertEquals(listOf(base, child, f), cv.doc.layers.toList())
        ui { cv.commitProps(f, f.props(), f.props().copy(blend = "MULTIPLY")) }
        assertTrue("폴더 곱하기: ${hex(cv.compositePixel(200, 150))}", close(cv.compositePixel(200, 150), 0xFF800000.toInt(), 12))
        ui { cv.commitProps(f, f.props(), f.props().copy(blend = "NORMAL", opacity = 0.5f)) }
        assertTrue("폴더 불투명도 50%: ${hex(cv.compositePixel(200, 150))}", close(cv.compositePixel(200, 150), 0xFFC04040.toInt(), 12))
        ui { cv.commitProps(f, f.props(), f.props().copy(visible = false)) }
        assertTrue("폴더 숨기면 안의 그림도 안 보임", close(cv.compositePixel(200, 150), 0xFF808080.toInt()))
        ui { cv.undo(); cv.undo(); cv.undo() }
        // 빼기 / 넣기
        ui { cv.selectLayer(child); cv.moveOutOfFolder() }
        assertNull(child.parent)
        ui { cv.moveIntoFolder() }
        assertEquals(f, child.parent)
        // 폴더 안에 하나 더 + 폴더 합치기
        ui { cv.addLayer() }
        assertEquals("폴더 안에서 추가하면 폴더 안", f, cv.doc.current.parent)
        rectFill(0f, 0f, 100f, 100f, Color.BLUE)
        ui { cv.selectLayer(f); cv.mergeFolder() }
        assertEquals(2, cv.doc.layers.size)
        val merged = cv.doc.current
        assertTrue(close(merged.bitmap.getPixel(50, 50), Color.BLUE) && close(merged.bitmap.getPixel(300, 200), Color.RED))
        ui { cv.undo() }
        assertEquals(4, cv.doc.layers.size)
        assertTrue(cv.doc.layers.last().isFolder)
        // 폴더 삭제는 안의 레이어까지
        ui { cv.selectLayer(cv.doc.layers.last()); cv.deleteLayer() }
        assertEquals(listOf(base), cv.doc.layers.toList())
        ui { cv.undo() }
        assertEquals(4, cv.doc.layers.size)
    }

    @Test fun folderMoveBlockAndSaveLoad() {
        setup()
        val bottom = cv.doc.current
        ui { cv.addLayer() }
        val kid = cv.doc.current
        ui { cv.addFolder() }
        val f = cv.doc.current
        ui { cv.selectLayer(bottom); cv.moveLayer(true) }
        assertEquals("아래 레이어를 올리면 폴더 묶음을 통째로 넘어감", listOf(kid, f, bottom), cv.doc.layers.toList())
        ui { cv.selectLayer(f); cv.moveLayer(true) }
        assertEquals(listOf(bottom, kid, f), cv.doc.layers.toList())
        val meta = ProjectStore.create(ctx, "p3folder", 400, 300, Color.WHITE, "")
        try {
            ProjectStore.saveDoc(ctx, meta, cv.doc, null)
            val d2 = ProjectStore.loadDoc(ctx, ProjectStore.load(ctx, meta.id)!!)
            assertTrue(d2.layers[2].isFolder)
            assertEquals(d2.layers[2], d2.layers[1].parent)
            assertNull(d2.layers[0].parent)
        } finally { ProjectStore.deleteForever(ctx, meta) }
    }

    // =====================================================================
    // 타임랩스
    // =====================================================================

    @Test fun timelapseRecordsAndExports() {
        setup()
        val meta = ProjectStore.create(ctx, "p3tl", 400, 300, Color.WHITE, "")
        try {
            for (i in 0 until 3) {
                pen(50f, 50f + i * 50, 350f, 50f + i * 50)
                var b: Bitmap? = null
                ui { b = cv.thumbnail(360) }
                Timelapse.capture(ctx, meta.id, b!!)
            }
            Timelapse.flush()
            assertEquals(3, Timelapse.count(ctx, meta.id))
            val uri = Timelapse.export(ctx, meta.id, "p3tl", 30)
            assertNotNull(uri)
            val mmr = MediaMetadataRetriever()
            ctx.contentResolver.openFileDescriptor(uri!!, "r")!!.use { mmr.setDataSource(it.fileDescriptor) }
            val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            mmr.release()
            assertTrue("3장 + 마지막 2초 ≈ 2.1초: $dur", dur in 1800..2600)
            ctx.contentResolver.delete(uri, null, null)
            Timelapse.clear(ctx, meta.id)
            assertEquals(0, Timelapse.count(ctx, meta.id))
        } finally { ProjectStore.deleteForever(ctx, meta) }
    }

    @Suppress("unused")
    private fun unused(p: Path) = p
}
