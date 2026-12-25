package com.drawpractice.app

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** 2차 기능: 필터, 조정 레이어, 벡터, 애니메이션, 단축키 */
@RunWith(AndroidJUnit4::class)
class Phase2Test {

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

    private fun ev(action: Int, x: Float, y: Float): MotionEvent {
        time += 8
        val v = cv.docToView(x, y)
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

    private fun fillLayer(color: Int) {
        ui { cv.tool = Tool.LASSO_FILL; cv.color = color }
        downTime = time
        send(ev(MotionEvent.ACTION_DOWN, 0f, 0f))
        send(ev(MotionEvent.ACTION_MOVE, 399f, 0f)); send(ev(MotionEvent.ACTION_MOVE, 399f, 299f)); send(ev(MotionEvent.ACTION_MOVE, 0f, 299f))
        send(ev(MotionEvent.ACTION_UP, 0f, 299f))
        ui { cv.tool = Tool.BRUSH; cv.color = Color.BLACK }
    }

    private fun close(a: Int, b: Int, tol: Int = 14) =
        abs(Color.red(a) - Color.red(b)) <= tol && abs(Color.green(a) - Color.green(b)) <= tol && abs(Color.blue(a) - Color.blue(b)) <= tol

    private fun hex(c: Int) = String.format("#%08X", c)
    private fun alpha(l: Layer, x: Int, y: Int) = Color.alpha(l.bitmap.getPixel(x, y))

    // =====================================================================
    // 보정 연산
    // =====================================================================

    @Test fun curveLut() {
        val id = Adjust.curveLut(listOf(0f to 0f, 255f to 255f))
        for (i in 0..255) assertEquals(i, id[i])
        val inv = Adjust.curveLut(listOf(0f to 255f, 255f to 0f))
        assertEquals(255, inv[0]); assertEquals(0, inv[255])
        val s = Adjust.curveLut(listOf(0f to 0f, 64f to 32f, 192f to 224f, 255f to 255f))
        for (i in 1..255) assertTrue("S자 커브는 단조 증가", s[i] >= s[i - 1])
        assertTrue(s[64] in 28..36 && s[192] in 220..228)
    }

    @Test fun levelsGradientReplaceHslBc() {
        val lv = Adjust.levelsLut(100, 200, 1f, 0, 255)
        assertEquals(0, lv[100]); assertEquals(255, lv[200]); assertTrue(lv[150] in 125..130)

        fun run(a: Adjustment, c: Int): Int { val px = intArrayOf(c); a.op().apply(px, 1); return px[0] }

        val gm = Adjustment.default(AdjType.GRADIENT_MAP)
        gm.params.put("stops", JSONArray().put(JSONArray().put(0.0).put(0xFF000000.toInt())).put(JSONArray().put(1.0).put(0xFFFF0000.toInt())))
        assertTrue("흰색 → 그라데이션 끝 빨강", close(run(gm, Color.WHITE), Color.RED))
        assertTrue("검정 → 시작 검정", close(run(gm, Color.BLACK), Color.BLACK))

        val rc = Adjustment.default(AdjType.REPLACE_COLOR)
        rc.params.put("from", Color.RED); rc.params.put("to", Color.BLUE); rc.params.put("tolerance", 20); rc.params.put("soft", 10)
        assertTrue("빨강 → 파랑: ${hex(run(rc, Color.RED))}", close(run(rc, Color.RED), Color.BLUE))
        assertTrue("초록은 그대로", close(run(rc, Color.GREEN), Color.GREEN))
        val darkRed = 0xFF800000.toInt()
        assertTrue("어두운 빨강 → 어두운 파랑 (명암 유지): ${hex(run(rc, darkRed))}", close(run(rc, darkRed), 0xFF000080.toInt(), 20) || Color.blue(run(rc, darkRed)) > Color.red(run(rc, darkRed)))

        val hsl = Adjustment.default(AdjType.HSL); hsl.params.put("hue", 120)
        assertTrue("빨강 + 색조 120° = 초록", close(run(hsl, Color.RED), Color.GREEN))
        val desat = Adjustment.default(AdjType.HSL); desat.params.put("sat", -100)
        val g = run(desat, Color.RED)
        assertTrue("채도 -100 = 회색", Color.red(g) == Color.green(g) && Color.green(g) == Color.blue(g))

        val bc = Adjustment.default(AdjType.BRIGHT_CONTRAST); bc.params.put("brightness", 50)
        assertTrue("밝기 +", Color.red(run(bc, 0xFF808080.toInt())) > 0x90)
        val semi = 0x80FF0000.toInt()
        assertEquals("알파는 유지", 0x80, Color.alpha(run(hsl, semi)))
    }

    @Test fun cloudsNoise() {
        val px = Adjust.clouds(128, 128, 32f, 5, 7, Color.BLACK, Color.WHITE)
        val vals = px.map { Color.red(it) }
        assertTrue("밝기 변화가 있어야 함", vals.maxOrNull()!! - vals.minOrNull()!! > 60)
        assertTrue("두 색 사이", px.all { Color.red(it) == Color.green(it) && Color.green(it) == Color.blue(it) })
    }

    // =====================================================================
    // 필터(파괴적) / 조정 레이어(비파괴)
    // =====================================================================

    @Test fun filterAppliesAndUndoes() {
        setup()
        fillLayer(Color.RED)
        val l = cv.doc.current
        var started: Layer? = null
        ui { started = cv.beginFilterPreview() }
        assertNotNull(started)
        val w = l.bitmap.width; val h = l.bitmap.height
        val px = IntArray(w * h); l.bitmap.getPixels(px, 0, w, 0, 0, w, h)
        val hsl = Adjustment.default(AdjType.HSL); hsl.params.put("hue", 240)
        hsl.op().apply(px, px.size)
        ui { cv.showFilterPreview(px) }
        assertTrue("미리보기는 화면에만: 레이어는 그대로 빨강", close(l.bitmap.getPixel(200, 150), Color.RED))
        assertTrue("화면 합성엔 파랑이 보임: ${hex(cv.compositePixel(200, 150))}", close(cv.compositePixel(200, 150), Color.BLUE))
        ui { cv.endFilterPreview(true) }
        assertTrue("적용 후 레이어가 파랑", close(l.bitmap.getPixel(200, 150), Color.BLUE))
        ui { cv.undo() }
        assertTrue("실행 취소로 빨강", close(l.bitmap.getPixel(200, 150), Color.RED))
    }

    @Test fun filterCancelRestores() {
        setup()
        fillLayer(Color.RED)
        ui { cv.beginFilterPreview() }
        val px = IntArray(400 * 300) { Color.GREEN }
        ui { cv.showFilterPreview(px); cv.endFilterPreview(false) }
        assertTrue(close(cv.compositePixel(200, 150), Color.RED))
        assertTrue(!cv.history.canUndo || cv.doc.current.bitmap.getPixel(200, 150) == Color.RED)
    }

    @Test fun adjustmentLayerNonDestructive() {
        setup()
        fillLayer(0xFF808080.toInt())
        val base = cv.doc.current
        val gm = Adjustment.default(AdjType.GRADIENT_MAP)
        gm.params.put("stops", JSONArray().put(JSONArray().put(0.0).put(0xFF000000.toInt())).put(JSONArray().put(1.0).put(0xFFFF0000.toInt())))
        var adjLayer: Layer? = null
        ui { adjLayer = cv.addAdjustmentLayer(gm) }
        val c = cv.compositePixel(200, 150)
        assertTrue("회색이 그라데이션 맵으로 어두운 빨강: ${hex(c)}", close(c, 0xFF800000.toInt(), 16))
        assertTrue("아래 레이어 픽셀은 그대로 회색", close(base.bitmap.getPixel(200, 150), 0xFF808080.toInt()))
        val al = adjLayer!!
        ui { cv.commitProps(al, al.props(), al.props().copy(opacity = 0.5f)) }
        val half = cv.compositePixel(200, 150)
        assertTrue("불투명도 50%: ${hex(half)}", Color.red(half) in 0x70..0x90 && Color.green(half) in 0x30..0x50)
        ui { cv.commitProps(al, al.props(), al.props().copy(visible = false)) }
        assertTrue("숨기면 원래 회색", close(cv.compositePixel(200, 150), 0xFF808080.toInt()))
        ui { cv.undo(); cv.undo() }
        // 조정값 바꾸기 + 실행 취소
        val before = al.adjust!!.copy()
        val after = before.copy(); after.params.put("stops", Adjust.gradientPresets[0].second)
        ui { cv.commitAdjustment(al, before, after) }
        assertTrue("흑백 맵으로 바뀜", close(cv.compositePixel(200, 150), 0xFF808080.toInt(), 6))
        ui { cv.undo() }
        assertTrue("조정값 실행 취소", close(cv.compositePixel(200, 150), 0xFF800000.toInt(), 16))
    }

    @Test fun adjustmentLayerBlocksDrawingAndMergesDown() {
        setup()
        fillLayer(0xFF808080.toInt())
        val base = cv.doc.current
        val hsl = Adjustment.default(AdjType.BRIGHT_CONTRAST); hsl.params.put("brightness", 100)
        ui { cv.addAdjustmentLayer(hsl) }
        messages.clear()
        pen(50f, 150f, 350f, 150f)
        assertTrue("조정 레이어에 그리면 안내 메시지", messages.any { it.contains("조정 레이어") })
        val shown = cv.compositePixel(200, 150)
        ui { cv.mergeDown() }
        assertEquals(1, cv.doc.layers.size)
        assertTrue("병합하면 보정이 실제 픽셀에 적용: ${hex(base.bitmap.getPixel(200, 150))}", close(base.bitmap.getPixel(200, 150), shown, 4))
    }

    @Test fun adjustmentAndVectorSaveLoad() {
        setup()
        fillLayer(0xFF808080.toInt())
        ui { cv.addVectorLayer() }
        pen(50f, 50f, 350f, 50f)
        ui { cv.addAdjustmentLayer(Adjustment.default(AdjType.HSL).also { it.params.put("sat", -50) }) }
        ui { cv.setAnimation(false) }
        val meta = ProjectStore.create(ctx, "p2", 400, 300, Color.WHITE, "")
        try {
            ProjectStore.saveDoc(ctx, meta, cv.doc, cv.thumbnail(100))
            val d2 = ProjectStore.loadDoc(ctx, ProjectStore.load(ctx, meta.id)!!)
            assertEquals(3, d2.layers.size)
            assertEquals(1, d2.layers[1].vector?.size)
            assertTrue("벡터 선 다시 그려짐", Color.alpha(d2.layers[1].bitmap.getPixel(200, 50)) > 200)
            assertEquals(AdjType.HSL, d2.layers[2].adjust?.type)
            assertEquals(-50, d2.layers[2].adjust?.params?.optInt("sat"))
        } finally { ProjectStore.deleteForever(ctx, meta) }
    }

    // =====================================================================
    // 벡터
    // =====================================================================

    @Test fun vectorStrokesEditable() {
        setup()
        ui { cv.addVectorLayer() }
        val l = cv.doc.current
        pen(50f, 100f, 150f, 100f)
        pen(250f, 200f, 350f, 200f)
        assertEquals(2, l.vector!!.size)
        assertTrue(alpha(l, 100, 100) > 200)

        // 첫 선을 눌러서 아래로 50 끌기
        ui { cv.tool = Tool.VECTOR_EDIT }
        pen(100f, 100f, 100f, 150f)
        assertEquals(1, cv.vectorSelectionCount)
        assertTrue("옮긴 위치에 선", alpha(l, 100, 150) > 200)
        assertEquals("원래 자리는 빔", 0, alpha(l, 100, 100))
        ui { cv.undo() }
        assertTrue("이동 실행 취소", alpha(l, 100, 100) > 200)

        // 선택 후 색 바꾸기, 삭제
        tap(300f, 200f)
        assertEquals(1, cv.vectorSelectionCount)
        ui { cv.vectorRecolor(Color.RED) }
        assertTrue("색 바뀜", close(l.bitmap.getPixel(300, 200), Color.RED))
        ui { cv.vectorDeleteSelected() }
        assertEquals(1, l.vector!!.size)
        assertEquals(0, alpha(l, 300, 200))
        ui { cv.undo() }
        assertEquals(2, l.vector!!.size)

        // 빈 곳 누르면 선택 해제
        tap(200f, 280f)
        assertEquals(0, cv.vectorSelectionCount)
    }

    @Test fun vectorEraserRemovesWholeStroke() {
        setup()
        ui { cv.addVectorLayer() }
        val l = cv.doc.current
        pen(50f, 100f, 350f, 100f)
        ui { cv.tool = Tool.ERASER; cv.eraserSize = 10f }
        pen(200f, 80f, 200f, 120f)
        assertEquals("선 한쪽만 지워도 선 전체가 지워짐", 0, l.vector!!.size)
        assertEquals(0, alpha(l, 60, 100))
    }

    @Test fun vectorShapeAndScaleAndRasterize() {
        setup()
        ui { cv.addVectorLayer(); cv.tool = Tool.SHAPE; cv.shapeType = ShapeType.RECT; cv.shapeFill = false; cv.brushSize = 4f }
        val l = cv.doc.current
        pen(100f, 100f, 300f, 200f)
        ui { cv.finishShapeEdit() }
        assertEquals("도형 테두리도 벡터 선", 1, l.vector!!.size)
        assertTrue(alpha(l, 200, 100) > 150)
        ui { cv.tool = Tool.VECTOR_EDIT }
        tap(200f, 100f)
        ui { cv.vectorScale(0.5f) }
        assertTrue("반으로 줄이면 위 테두리가 125 근처로", alpha(l, 200, 125) > 100 && alpha(l, 200, 100) == 0)
        ui { cv.rasterizeCurrent() }
        assertNull(l.vector)
        assertTrue("래스터화해도 그림은 그대로", alpha(l, 200, 125) > 100)
        ui { cv.undo() }
        assertNotNull(l.vector)
    }

    @Test fun vectorLayerRefusesFill() {
        setup()
        ui { cv.addVectorLayer(); cv.tool = Tool.FILL }
        messages.clear()
        tap(200f, 150f)
        assertEquals(0, alpha(cv.doc.current, 200, 150))
        assertTrue(messages.any { it.contains("벡터") })
    }

    // =====================================================================
    // 애니메이션
    // =====================================================================

    @Test fun animationShowsCurrentFrameWithOnionSkin() {
        setup()
        // 프레임 1: 왼쪽 점, 프레임 2: 가운데 점, 프레임 3: 오른쪽 점
        pen(80f, 150f, 81f, 150f)
        ui { cv.addLayer() }; pen(200f, 150f, 201f, 150f)
        ui { cv.addLayer() }; pen(320f, 150f, 321f, 150f)
        val frames = cv.doc.layers.toList()
        ui {
            cv.doc.anim.onionBefore = 1; cv.doc.anim.onionAfter = 0; cv.doc.anim.onionOpacity = 0.5f
            cv.setAnimation(true)
            cv.selectLayer(frames[1])
        }
        assertTrue("현재 프레임(2) 보임", close(cv.compositePixel(200, 150), Color.BLACK, 40))
        assertTrue("다음 프레임(3)은 안 보임", close(cv.compositePixel(320, 150), Color.WHITE))
        val onion = cv.compositePixel(80, 150)
        assertTrue("앞 프레임(1)은 붉은 잔상: ${hex(onion)}", Color.red(onion) > Color.green(onion) + 40 && !close(onion, Color.WHITE))
        ui { cv.doc.anim.bgLayer = true; cv.recompositeAll() }
        assertEquals("배경 레이어를 쓰면 프레임은 2개", 2, cv.doc.frames().size)
        assertTrue("배경(레이어1)은 항상 진하게 보임", close(cv.compositePixel(80, 150), Color.BLACK, 40))
        ui { cv.startPlayback() }
        assertTrue(cv.playing)
        Thread.sleep(400)
        ui { cv.stopPlayback() }
        assertTrue(!cv.playing)
        ui { cv.setAnimation(false) }
        assertTrue("애니메이션 끄면 모든 레이어 보임", close(cv.compositePixel(320, 150), Color.BLACK, 40))
    }

    @Test fun animationExportGifMp4Png() {
        setup(320, 240)
        pen(40f, 120f, 120f, 120f)
        ui { cv.addLayer() }; pen(120f, 120f, 200f, 120f)
        ui { cv.addLayer() }; pen(200f, 120f, 280f, 120f)
        ui { cv.setAnimation(true) }
        val frames = AnimExport.frameBitmaps(cv, 320)
        assertEquals(3, frames.size)

        val gif = AnimExport.exportGif(ctx, frames, 8, true, "p2test")
        assertNotNull(gif)
        val bytes = ctx.contentResolver.openInputStream(gif!!)!!.use { it.readBytes() }
        assertEquals("GIF89a", String(bytes, 0, 6))
        var gce = 0
        for (i in 0 until bytes.size - 1) if (bytes[i] == 0x21.toByte() && bytes[i + 1] == 0xF9.toByte()) gce++
        assertTrue("프레임 3개 (제어 블록 $gce)", gce >= 3)
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertNotNull("GIF가 정상적으로 열려야 함", decoded)
        assertEquals(320, decoded.width)
        val p = decoded.getPixel(80, 120)
        assertTrue("첫 프레임의 선이 보여야 함: ${hex(p)}", Color.red(p) < 90)
        ctx.contentResolver.delete(gif, null, null)

        val mp4 = AnimExport.exportMp4(ctx, frames, 8, 6, "p2test")
        assertNotNull(mp4)
        val mmr = MediaMetadataRetriever()
        ctx.contentResolver.openFileDescriptor(mp4!!, "r")!!.use { mmr.setDataSource(it.fileDescriptor) }
        val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
        val vw = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        mmr.release()
        assertTrue("동영상 길이 약 2초: $dur ms", dur in 1500..3000)
        assertEquals(320, vw)
        ctx.contentResolver.delete(mp4, null, null)

        assertEquals(3, AnimExport.exportPngFrames(ctx, frames, "p2test"))
    }

    // =====================================================================
    // 단축키
    // =====================================================================

    @Test fun shortcutsMapping() {
        val ctrlZ = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z, 0, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        assertEquals("Ctrl+Z", Shortcuts.specOf(ctrlZ))
        val m = Shortcuts.load(ctx).toMutableMap()
        assertEquals("undo", Shortcuts.lookup(m, "Ctrl+Z"))
        assertEquals("brush", Shortcuts.lookup(m, "B"))
        m["undo"] = "Ctrl+Alt+U"
        Shortcuts.save(ctx, m)
        val m2 = Shortcuts.load(ctx)
        assertEquals("undo", Shortcuts.lookup(m2, "Ctrl+Alt+U"))
        assertNull(Shortcuts.lookup(m2, "Ctrl+Z"))
        Prefs(ctx).put("shortcuts", "{}")
    }
}
