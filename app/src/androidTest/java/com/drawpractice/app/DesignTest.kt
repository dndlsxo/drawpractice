package com.drawpractice.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 새 디자인(C1): 아이콘이 모두 읽히는지, 갤러리·그림 화면이 열리고 주요 버튼이 있는지 */
@RunWith(AndroidJUnit4::class)
class DesignTest {

    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun allIconsInflateAndDraw() {
        val fields = R.drawable::class.java.fields.filter { it.name.startsWith("ic_") }
        assertTrue("아이콘이 너무 적음: ${fields.size}", fields.size >= 50)
        for (f in fields) {
            val d = ctx.getDrawable(f.getInt(null))
            assertNotNull(f.name, d)
            val b = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
            d!!.setBounds(0, 0, 48, 48)
            d.draw(Canvas(b))
            var any = false
            for (y in 0 until 48) for (x in 0 until 48) if ((b.getPixel(x, y) ushr 24) > 40) { any = true; break }
            assertTrue("${f.name} 이(가) 아무것도 그리지 않음", any)
            b.recycle()
        }
    }

    private fun descs(root: View, vararg names: String): Map<String, Int> =
        names.associateWith { n ->
            val out = ArrayList<View>()
            root.findViewsWithText(out, n, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            out.count { it.contentDescription?.toString() == n }
        }

    @Test
    fun galleryOpensWithNewDesign() {
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            sc.onActivity { a ->
                val found = descs(a.window.decorView, "새 그림", "새 폴더")
                assertEquals(1, found["새 그림"])
                assertEquals(1, found["새 폴더"])
            }
        }
    }

    @Test
    fun drawScreenHasDockAndPopupsWork() {
        val m = ProjectStore.create(ctx, "디자인 테스트", 800, 600, 0xFFFFFFFF.toInt(), "")
        val intent = Intent(ctx, DrawActivity::class.java).putExtra(DrawActivity.EXTRA_ID, m.id)
        ActivityScenario.launch<DrawActivity>(intent).use { sc ->
            Thread.sleep(2500) // 그림 불러오기
            sc.onActivity { a ->
                val root = a.window.decorView
                val found = descs(root, "갤러리로", "되돌리기", "다시 하기", "손떨림 보정", "좌우 반전", "더 보기",
                    "브러시", "지우개", "선택", "도구", "색", "레이어")
                for ((k, v) in found) assertEquals("버튼 '$k'", 1, v)

                fun click(name: String) {
                    val out = ArrayList<View>()
                    root.findViewsWithText(out, name, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                    out.first { it.contentDescription?.toString() == name }.performClick()
                }
                // 도구 격자, 더 보기 메뉴가 예외 없이 열림
                click("도구")
                click("더 보기")
                // 레이어 창 열기
                click("레이어")
            }
            Thread.sleep(500)
            sc.onActivity { a ->
                val out = ArrayList<View>()
                a.window.decorView.findViewsWithText(out, "레이어 추가", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                assertTrue("레이어 창이 열려야 함", out.any { it.isShown })
                // 지우개 고르기 → 도크 표시가 바뀜
                val er = ArrayList<View>()
                a.window.decorView.findViewsWithText(er, "지우개", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                er.first().performClick()
            }
        }
        ProjectStore.deleteForever(ctx, m)
    }
}
