package com.drawpractice.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.pow

/** 4차 편의 기능: 필압 세기, 길게 눌러 스포이드, 크기 미리보기 */
@RunWith(AndroidJUnit4::class)
class Phase4Test {

    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var cv: CanvasView
    private var time = 0L
    private var downTime = 0L
    private val messages = mutableListOf<String>()
    private var picked = 0

    private fun ui(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private fun setup() {
        ui {
            cv = CanvasView(ctx)
            val d = Doc(400, 300); d.ensureCurrent()
            cv.setDocument(d)
            cv.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            cv.layout(0, 0, 1000, 800)
            cv.stabilization = 0f; cv.brushType = BrushType.PEN; cv.brushSize = 24f; cv.color = Color.BLACK
            cv.tool = Tool.BRUSH
            cv.listener = object : CanvasView.Listener {
                override fun onHistoryChanged() {}
                override fun onLayersChanged() {}
                override fun onColorPicked(color: Int) { picked = color }
                override fun onModified() {}
                override fun onMessage(text: String) { messages.add(text) }
            }
        }
    }

    private fun ev(action: Int, x: Float, y: Float, pressure: Float): MotionEvent {
        time += 8
        val v = cv.docToView(x, y)
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = v[0]; this.y = v[1]; this.pressure = pressure; size = 0.1f })
        return MotionEvent.obtain(downTime, time, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
    }

    private fun send(e: MotionEvent) { ui { cv.onTouchEvent(e) }; e.recycle() }

    private fun line(y: Float, pressure: Float) {
        downTime = time
        send(ev(MotionEvent.ACTION_DOWN, 60f, y, pressure))
        for (i in 1..20) send(ev(MotionEvent.ACTION_MOVE, 60f + 280f * i / 20f, y, pressure))
        send(ev(MotionEvent.ACTION_UP, 340f, y, pressure))
    }

    /** x=200 세로줄에서 잉크가 묻은 픽셀 수 = 선 굵기 */
    private fun thickness(y0: Int, y1: Int): Int {
        val b = cv.doc.current.bitmap
        var n = 0
        for (y in y0..y1) if (Color.alpha(b.getPixel(200, y)) > 100) n++
        return n
    }

    @Test fun pressureCurveFollowsStrength() {
        setup()
        ui { cv.pressureStrength = 0f }
        assertEquals(0.5f, cv.shapePressure(0.5f), 0.001f)
        ui { cv.pressureStrength = 0.5f }
        assertEquals(0.5.pow(1.8).toFloat(), cv.shapePressure(0.5f), 0.01f)
        // 세게 누르면 거의 그대로, 살짝 누를수록 더 많이 줄어듦
        assertEquals(1f, cv.shapePressure(1f), 0.001f)
        assertTrue(cv.shapePressure(0.3f) < 0.3f)
        ui { cv.pressureStrength = 1f }
        assertTrue(cv.shapePressure(0.3f) < 0.06f)
    }

    @Test fun strongerPressureMakesLightStrokesThinner() {
        setup()
        ui { cv.pressureStrength = 0f }
        line(80f, 0.35f)
        ui { cv.pressureStrength = 1f }
        line(200f, 0.35f)
        val weak = thickness(50, 110)
        val strong = thickness(170, 230)
        assertTrue("세기 0 굵기 $weak, 세기 1 굵기 $strong", weak > 0 && strong > 0 && strong < weak * 0.7f)
        // 끝까지 누르면 세기와 상관없이 같은 굵기
        ui { cv.clearLayer() }
        ui { cv.pressureStrength = 0f }; line(80f, 1f)
        ui { cv.pressureStrength = 1f }; line(200f, 1f)
        assertTrue(abs(thickness(50, 110) - thickness(170, 230)) <= 2)
    }

    @Test fun holdStillPicksColorWithoutPainting() {
        setup()
        ui {
            Canvas(cv.doc.current.bitmap).drawColor(Color.rgb(220, 30, 30))
            cv.recompositeAll()
            cv.holdToPick = true
        }
        downTime = time
        send(ev(MotionEvent.ACTION_DOWN, 200f, 150f, 1f))
        Thread.sleep(900)
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        send(ev(MotionEvent.ACTION_UP, 200f, 150f, 1f))
        val px = cv.doc.current.bitmap.getPixel(200, 150)
        assertTrue("빨간 바탕 그대로여야 함: ${Integer.toHexString(px)}", Color.red(px) > 180 && Color.green(px) < 80)
        assertTrue("고른 색 ${Integer.toHexString(cv.color)}", Color.red(cv.color) > 180 && Color.green(cv.color) < 80)
        assertEquals(cv.color, picked)
        assertTrue(messages.any { it.contains("스포이드") })

        // 끄면 그냥 점이 찍힘
        ui { cv.holdToPick = false; cv.color = Color.BLACK }
        downTime = time
        send(ev(MotionEvent.ACTION_DOWN, 100f, 100f, 1f))
        Thread.sleep(900)
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        send(ev(MotionEvent.ACTION_UP, 100f, 100f, 1f))
        val dot = cv.doc.current.bitmap.getPixel(100, 100)
        assertTrue("검은 점: ${Integer.toHexString(dot)}", Color.red(dot) < 60)
    }

    @Test fun quickStrokeIsNotEyedropper() {
        setup()
        line(150f, 1f)
        assertTrue(thickness(120, 180) > 0)
        assertTrue(messages.none { it.contains("스포이드") })
    }

    @Test fun sizePreviewDraws() {
        setup()
        val plain = Bitmap.createBitmap(1000, 800, Bitmap.Config.ARGB_8888)
        val withPreview = Bitmap.createBitmap(1000, 800, Bitmap.Config.ARGB_8888)
        ui { cv.draw(Canvas(plain)) }
        ui { cv.showSizePreview(60f); cv.draw(Canvas(withPreview)) }
        var diff = 0
        for (y in 0 until 800 step 2) for (x in 0 until 1000 step 2) if (plain.getPixel(x, y) != withPreview.getPixel(x, y)) diff++
        assertTrue("미리보기 원이 그려져야 함 (달라진 픽셀 $diff)", diff > 20)
        // 가운데 점 자체는 원 안쪽이라 그대로
        assertEquals(plain.getPixel(500, 400), withPreview.getPixel(500, 400))
    }
}
