package com.drawpractice.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** 디자인 F: 색 유리(물들임·뒤 그림 흐림), 엄지 바퀴, 색 고리 */
@RunWith(AndroidJUnit4::class)
class Phase6Test {

    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun ui(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    @Test fun tintFollowsColorButStaysReadable() {
        ui {
            Tint.set(0xFFFF0000.toInt())
            val hsl = FloatArray(3); Tint.rgbToHsl(Tint.base, hsl)
            assertTrue("빨강 계열: ${hsl[0]}", hsl[0] < 15f || hsl[0] > 345f)
            assertTrue("너무 어둡거나 밝지 않게: ${hsl[2]}", hsl[2] in 0.45f..0.7f)
            val red = Tint.base
            // 검정(무채색)이면 은은한 라벤더 회색
            Tint.set(0xFF111111.toInt())
            assertNotEquals(red, Tint.base)
            Tint.rgbToHsl(Tint.base, hsl)
            assertTrue("무채색 바탕 유리: 채도 ${hsl[1]}", hsl[1] < 0.4f)
            // 밝은 노랑이면 강조색 위 글자는 어둡게
            Tint.set(0xFFFFEE00.toInt())
            assertTrue(Tint.luminance(Tint.onAccent) < 0.1f)
            Tint.set(0xFF2040FF.toInt())
            assertEquals(0xFFFFFFFF.toInt(), Tint.onAccent)
            assertEquals(Tint.accent, C_ACTIVE)
        }
    }

    @Test fun backdropBlurSmoothsEdges() {
        val b = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.drawColor(Color.WHITE)
        c.drawRect(20f, 0f, 40f, 20f, android.graphics.Paint().apply { color = Color.BLACK })
        Backdrop.blur(b, 3)
        val mid = Color.red(b.getPixel(20, 10))
        assertTrue("경계가 흐려짐: $mid", mid in 40..215)
        assertTrue("먼 곳은 그대로", Color.red(b.getPixel(2, 10)) > 240 && Color.red(b.getPixel(38, 10)) < 15)
    }

    @Test fun glassShowsBlurredDrawingBehindIt() {
        lateinit var cv: CanvasView
        val panel = View(ctx)
        ui {
            val root = FrameLayout(ctx)
            cv = CanvasView(ctx)
            val d = Doc(400, 300); d.ensureCurrent()
            cv.setDocument(d)
            root.addView(cv, FrameLayout.LayoutParams(1000, 800))
            root.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 1000, 800)
            Canvas(cv.doc.current.bitmap).drawColor(Color.RED)
            cv.recompositeAll()
            Tint.set(Color.BLACK)
            cv.captureBackdrop()
        }
        val bd = Backdrop.bitmap
        assertNotNull("뒤 그림을 찍어 둠", bd)
        assertEquals(1000 / Backdrop.SCALE, bd!!.width)
        // 가운데(종이 위)는 빨강, 화면 가장자리(책상)는 어두움
        val center = bd.getPixel(bd.width / 2, bd.height / 2)
        assertTrue("종이 색이 비침: ${Integer.toHexString(center)}", Color.red(center) > 150 && Color.green(center) < 90)
        // 유리 판을 그려 보면 뒤 빨강이 흐리게 섞여 보임 (붙어 있지 않은 판은 진한 판만)
        val out = Bitmap.createBitmap(100, 60, Bitmap.Config.ARGB_8888)
        ui {
            val g = GlassDrawable(20f)
            g.setBounds(0, 0, 100, 60)
            g.draw(Canvas(out))
        }
        val p = out.getPixel(50, 30)
        assertTrue("판은 반투명 이상으로 칠해짐", Color.alpha(p) > 150)
        ui { Backdrop.clear() }
    }

    @Test fun wheelPlacesSlotsAndPassesTouchesOutsideRing() {
        lateinit var w: ToolWheel
        val tapped = ArrayList<String>()
        ui {
            w = ToolWheel(ctx)
            w.setSlots(listOf(
                ToolWheel.Slot("brush", R.drawable.ic_pen, "브러시"), ToolWheel.Slot("eraser", R.drawable.ic_erase, "지우개"),
                ToolWheel.Slot("select", R.drawable.ic_lasso, "선택"), ToolWheel.Slot("grid", R.drawable.ic_grid, "도구"),
                ToolWheel.Slot("layers", R.drawable.ic_layers, "레이어"), ToolWheel.Slot("picker", R.drawable.ic_drop, "스포이드"),
                ToolWheel.Slot("sym", R.drawable.ic_sym, "대칭 자"), ToolWheel.Slot("fill", R.drawable.ic_fill, "채우기")))
            w.setRecent(listOf(Color.RED, Color.BLUE, Color.GREEN))
            w.onSlot = { s, _ -> tapped.add(s.id) }
            w.setActive(setOf("brush"))
            w.setLabel("연필 8")
            w.measure(0, 0)
            w.layout(0, 0, w.measuredWidth, w.measuredHeight)
        }
        assertEquals(w.sizePx, w.measuredWidth)
        val brush = w.slotView("brush")!!
        val c = w.sizePx / 2f
        // 첫 칸은 맨 위 가운데
        assertTrue(abs((brush.left + brush.right) / 2f - c) < 2f)
        assertTrue((brush.top + brush.bottom) / 2f < c)
        // 실제 손가락 터치로 눌려야 함 (바퀴 판에 가려지지 않게)
        val bx = (brush.left + brush.right) / 2f; val by = (brush.top + brush.bottom) / 2f
        var pressed = false
        ui {
            val d = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, bx, by, 0)
            w.dispatchTouchEvent(d); d.recycle()
            pressed = brush.isPressed
            val c2 = MotionEvent.obtain(0, 60, MotionEvent.ACTION_CANCEL, bx, by, 0)
            w.dispatchTouchEvent(c2); c2.recycle()
        }
        assertTrue("손가락 터치가 바퀴 판이 아니라 칸에 닿음", pressed)
        ui { brush.performClick() }
        assertEquals(listOf("brush"), tapped)
        assertTrue("칸이 바퀴 판보다 위", brush.z > w.getChildAt(0).z)
        // 바퀴 원 밖(투명한 귀퉁이)은 받지 않음 → 아래 그림으로 넘어감
        val ev = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 4f, 4f, 0)
        var handled = true
        ui { handled = w.dispatchTouchEvent(ev) }
        ev.recycle()
        assertFalse(handled)
        // 최근 색 점이 3개
        val descs = ArrayList<View>()
        ui { w.findViewsWithText(descs, "최근 색", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION) }
        assertEquals(3, descs.size)
    }

    @Test fun colorRingPicksHueAndSaturation() {
        var live = 0; var done = 0
        lateinit var ring: ColorRing
        lateinit var host: FrameLayout
        ui {
            host = FrameLayout(ctx)
            ring = ColorRing(ctx, 600f, 450f, Color.BLACK, listOf(Color.RED), { live = it }, { done = it }, {})
            host.addView(ring, FrameLayout.LayoutParams(-1, -1))
            host.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, 1200, 900)
        }
        ui {
            val d = ctx.resources.displayMetrics.density
            val r = 180f * d
            val m = 206f * d
            val cx = 600f.coerceIn(m, maxOf(m, 1200 - m)); val cy = 450f.coerceIn(m, maxOf(m, 900 - m))
            fun send(act: Int, x: Float, y: Float) {
                val e = MotionEvent.obtain(0, 0, act, x, y, 0); e.source = InputDevice.SOURCE_TOUCHSCREEN
                ring.onTouchEvent(e); e.recycle()
            }
            // 고리의 오른쪽(빨강)을 잡고 아래쪽(90도)으로 끌기
            send(MotionEvent.ACTION_DOWN, cx + r, cy)
            send(MotionEvent.ACTION_MOVE, cx, cy + r)
            send(MotionEvent.ACTION_UP, cx, cy + r)
            val hsv = FloatArray(3); Color.colorToHSV(live, hsv)
            assertTrue("90도 = 연두~초록 쪽: ${hsv[0]}", hsv[0] in 70f..110f)
            assertTrue("무채색에서 고리를 돌리면 진하게: ${hsv[1]}", hsv[1] > 0.5f)
            // 사각형 왼쪽 위 = 흰색 쪽
            send(MotionEvent.ACTION_DOWN, cx - 85f * d, cy - 85f * d)
            send(MotionEvent.ACTION_UP, cx - 85f * d, cy - 85f * d)
            Color.colorToHSV(live, hsv)
            assertTrue("밝고 연하게: s=${hsv[1]} v=${hsv[2]}", hsv[1] < 0.15f && hsv[2] > 0.85f)
            // 바깥을 누르면 닫히며 확정
            send(MotionEvent.ACTION_DOWN, 5f, 5f)
            assertEquals(live, done)
            assertTrue(ring.parent == null)
        }
    }

    @Test fun drawScreenUsesWheelAndRingOpens() {
        val m = ProjectStore.create(ctx, "바퀴 테스트", 800, 600, 0xFFFFFFFF.toInt(), "")
        val intent = Intent(ctx, DrawActivity::class.java).putExtra(DrawActivity.EXTRA_ID, m.id)
        ActivityScenario.launch<DrawActivity>(intent).use { sc ->
            Thread.sleep(2500)
            sc.onActivity { a ->
                val root = a.window.decorView
                fun find(n: String): View? {
                    val out = ArrayList<View>()
                    root.findViewsWithText(out, n, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                    return out.firstOrNull { it.contentDescription?.toString() == n && it.isShown }
                }
                assertNotNull("바퀴", find("도구 바퀴 (끌어서 옮기기)"))
                for (n in listOf("브러시", "지우개", "선택", "도구", "레이어", "스포이드", "대칭 자", "채우기", "색", "되돌리기", "다시 하기"))
                    assertNotNull("바퀴의 '$n'", find(n))
                find("지우개")!!.performClick()
                find("색")!!.performClick()
            }
            Thread.sleep(500)
            sc.onActivity { a ->
                val out = ArrayList<View>()
                a.window.decorView.findViewsWithText(out, "색 고리", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                assertTrue("색 고리가 열림", out.any { it.isShown })
                val done = ArrayList<View>()
                a.window.decorView.findViewsWithText(done, "완료", View.FIND_VIEWS_WITH_TEXT)
                done.first { it.isShown }.performClick()
            }
            Thread.sleep(300)
            sc.onActivity { a ->
                val out = ArrayList<View>()
                a.window.decorView.findViewsWithText(out, "색 고리", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                assertTrue("색 고리가 닫힘", out.none { it.isShown })
            }
        }
        ProjectStore.deleteForever(ctx, m)
    }
}

