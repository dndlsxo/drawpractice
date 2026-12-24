package com.drawpractice.app

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout

/**
 * 필압 설정 창: 세기 슬라이더 + 필압 곡선 그래프 + 시험 그리기 칸
 * (세기는 CanvasView.shapePressure 곡선의 휘는 정도)
 */
object PressureUi {

    fun show(act: Context, cv: CanvasView, onDone: () -> Unit) {
        val box = act.vbox(20)
        val before = cv.pressureStrength
        box.addView(act.label("필압 세기가 클수록 살짝 눌렀을 때 선이 더 가늘어져요. 0이면 예전처럼 누른 만큼 그대로예요.", 13f, C_TEXT2))
        val curve = CurveView(act, cv)
        val pad = TestPad(act, cv)
        val sb = act.seekRow(box, "필압 세기", 100, (cv.pressureStrength * 100).toInt(), { "$it" }) {
            cv.pressureStrength = it / 100f
            curve.invalidate(); pad.redraw()
        }
        sb.contentDescription = "필압 세기"
        val presets = act.hbox()
        fun preset(name: String, v: Int) = presets.addView(act.toolButton(name) { sb.progress = v })
        preset("약하게 20", 20); preset("보통 50", 50); preset("강하게 80", 80)
        box.addView(presets)

        val row = act.hbox()
        row.addView(curve, LinearLayout.LayoutParams(act.dp(160), act.dp(160)).apply { rightMargin = act.dp(12) })
        row.addView(pad, LinearLayout.LayoutParams(0, act.dp(160), 1f))
        box.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = act.dp(12) })
        box.addView(act.label("왼쪽: 누르는 힘(가로) → 실제로 쓰이는 필압(세로). 오른쪽 칸에 S펜으로 그어 보세요.", 12f, C_TEXT2).apply { setPadding(0, act.dp(6), 0, 0) })
        val padRow = act.hbox()
        padRow.addView(act.toolButton("시험 칸 지우기") { pad.clear() })
        padRow.addView(pad.readout)
        box.addView(padRow)

        AlertDialog.Builder(act).setTitle("필압 설정").setView(android.widget.ScrollView(act).apply { addView(box) })
            .setPositiveButton("적용") { _, _ -> onDone() }
            .setNegativeButton("취소") { _, _ -> cv.pressureStrength = before }
            .setOnCancelListener { cv.pressureStrength = before }
            .show()
    }

    /** 필압 곡선 그래프 */
    private class CurveView(ctx: Context, val cv: CanvasView) : View(ctx) {
        private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C_DIVIDER; strokeWidth = 1f }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C_ACTIVE; style = Paint.Style.STROKE; strokeWidth = ctx.dp(2.5f).toFloat() }
        private val diag = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C_TEXT2; style = Paint.Style.STROKE; strokeWidth = 1.5f; pathEffect = android.graphics.DashPathEffect(floatArrayOf(6f, 6f), 0f) }
        private val bg = Paint().apply { color = C_ROW }
        private val path = Path()
        init { contentDescription = "필압 곡선" }
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            c.drawRect(0f, 0f, w, h, bg)
            for (i in 1..3) { c.drawLine(w * i / 4, 0f, w * i / 4, h, grid); c.drawLine(0f, h * i / 4, w, h * i / 4, grid) }
            c.drawLine(0f, h, w, 0f, diag)
            path.reset()
            for (i in 0..40) {
                val x = i / 40f
                val y = cv.shapePressure(x)
                if (i == 0) path.moveTo(0f, h - y * h) else path.lineTo(x * w, h - y * h)
            }
            c.drawPath(path, line)
        }
    }

    /** 시험 그리기 칸: 지금 브러시의 굵기 범위와 필압 곡선으로 선을 그려 보여 줌 */
    @SuppressLint("ViewConstructor")
    private class TestPad(ctx: Context, val cv: CanvasView) : View(ctx) {
        val readout = ctx.label("", 13f, C_TEXT2).apply { setPadding(ctx.dp(10), 0, 0, 0) }
        private val strokes = mutableListOf<FloatArray>() // x, y, rawPressure 반복
        private var cur = ArrayList<Float>()
        private val bg = Paint().apply { color = 0xFFFFFFFF.toInt() }
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1C1C1E.toInt(); strokeCap = Paint.Cap.ROUND }
        init { contentDescription = "필압 시험 칸" }

        fun clear() { strokes.clear(); cur.clear(); invalidate() }
        fun redraw() = invalidate()

        private fun strokeW(raw: Float): Float {
            val maxW = context.dp(18).toFloat()
            val minR = cv.brushType.minRatio
            val p = cv.shapePressure(raw)
            return maxW * (minR + (1f - minR) * p)
        }

        private fun drawPts(c: Canvas, a: FloatArray, n: Int) {
            var i = 3
            while (i + 2 < n) {
                ink.strokeWidth = strokeW(a[i + 2])
                c.drawLine(a[i - 3], a[i - 2], a[i], a[i + 1], ink)
                i += 3
            }
        }

        override fun onDraw(c: Canvas) {
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bg)
            for (s in strokes) drawPts(c, s, s.size)
            if (cur.size >= 6) drawPts(c, cur.toFloatArray(), cur.size)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            parent?.requestDisallowInterceptTouchEvent(true)
            val pen = e.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS
            fun add(x: Float, y: Float, p: Float) { cur.add(x); cur.add(y); cur.add(if (pen) p else 1f) }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { cur = ArrayList(); add(e.x, e.y, e.pressure) }
                MotionEvent.ACTION_MOVE -> {
                    for (h in 0 until e.historySize) add(e.getHistoricalX(h), e.getHistoricalY(h), e.getHistoricalPressure(h))
                    add(e.x, e.y, e.pressure)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { strokes.add(cur.toFloatArray()); cur = ArrayList() }
            }
            if (pen) {
                val raw = e.pressure.coerceIn(0f, 1f)
                readout.text = "누른 힘 ${(raw * 100).toInt()}% → 쓰이는 필압 ${(cv.shapePressure(raw) * 100).toInt()}%"
            } else readout.text = "손가락은 필압이 없어요 (S펜으로 그어 보세요)"
            invalidate()
            return true
        }
    }
}
