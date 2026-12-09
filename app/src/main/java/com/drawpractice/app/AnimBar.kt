package com.drawpractice.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** 애니메이션 모드일 때 아래쪽에 보이는 프레임 줄 */
@SuppressLint("ViewConstructor")
class AnimBar(private val act: Activity, private val cv: CanvasView, private val onChanged: () -> Unit) : LinearLayout(act) {

    private val strip = LinearLayout(act).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val playBtn = act.toolButton("▶ 재생") { togglePlay() }
    private val info = act.label("", 12f)

    init {
        orientation = VERTICAL
        setBackgroundColor(C_BAR)
        setPadding(act.dp(4), act.dp(2), act.dp(4), act.dp(2))
        val row = act.hbox()
        row.addView(playBtn)
        row.addView(act.toolButton("◀") { step(-1) })
        row.addView(act.toolButton("▶|") { step(1) })
        row.addView(act.toolButton("+ 프레임") { cv.addLayer(); onChanged() })
        row.addView(act.toolButton("복제") { cv.duplicateLayer(); onChanged() })
        row.addView(act.toolButton("삭제") { cv.deleteLayer(); onChanged() })
        row.addView(act.toolButton("⚙ 설정") { settings() })
        row.addView(act.toolButton("내보내기") { exportDialog() })
        row.addView(info)
        val rs = HorizontalScrollView(act); rs.isHorizontalScrollBarEnabled = false; rs.addView(row)
        addView(rs)
        val ss = HorizontalScrollView(act); ss.isHorizontalScrollBarEnabled = false; ss.addView(strip)
        addView(ss, LayoutParams(LayoutParams.MATCH_PARENT, act.dp(76)))
    }

    fun refresh() {
        strip.removeAllViews()
        val doc = cv.doc
        val frames = doc.frames()
        val s = act.dp(64).toFloat() / maxOf(doc.width, doc.height)
        val cur = frames.indexOf(doc.current)
        frames.forEachIndexed { i, f ->
            val cell = FrameLayout(act)
            val iv = ImageView(act)
            iv.setImageBitmap(cv.renderFrame(f, s))
            iv.scaleType = ImageView.ScaleType.FIT_CENTER
            cell.addView(iv, FrameLayout.LayoutParams(act.dp(64), act.dp(64), Gravity.CENTER))
            val num = TextView(act).apply { text = "${i + 1}"; textSize = 10f; setTextColor(0xFF000000.toInt()); setPadding(4, 0, 4, 0); setBackgroundColor(0xAAFFFFFF.toInt()) }
            cell.addView(num, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
            cell.background = roundBg(if (i == cur) C_ACTIVE else 0xFF2A2B30.toInt(), act.dp(6).toFloat())
            cell.setPadding(act.dp(3), act.dp(3), act.dp(3), act.dp(3))
            cell.setOnClickListener { if (!cv.playing) { cv.selectLayer(f); onChanged() } }
            val lp = LayoutParams(act.dp(70), act.dp(70)); lp.rightMargin = act.dp(4)
            strip.addView(cell, lp)
        }
        info.text = "  ${if (cur >= 0) cur + 1 else "-"} / ${frames.size} · ${doc.anim.fps}fps"
        playBtn.text = if (cv.playing) "⏸ 멈춤" else "▶ 재생"
    }

    fun onPlaybackChanged() { playBtn.text = if (cv.playing) "⏸ 멈춤" else "▶ 재생" }

    private fun togglePlay() {
        if (cv.playing) cv.stopPlayback() else cv.startPlayback()
        onPlaybackChanged()
    }

    private fun step(d: Int) {
        val frames = cv.doc.frames()
        if (frames.isEmpty()) return
        var i = frames.indexOf(cv.doc.current) + d
        if (i < 0) i = frames.size - 1
        if (i >= frames.size) i = 0
        cv.selectLayer(frames[i]); onChanged()
    }

    private fun settings() {
        val a = cv.doc.anim
        val box = act.vbox(20)
        act.seekRow(box, "초당 프레임 (FPS)", 29, a.fps - 1, { "${it + 1}" }) { a.fps = it + 1 }
        act.seekRow(box, "어니언 스킨: 앞 프레임", 3, a.onionBefore, { "$it" }) { a.onionBefore = it; cv.recompositeAll() }
        act.seekRow(box, "어니언 스킨: 뒤 프레임", 3, a.onionAfter, { "$it" }) { a.onionAfter = it; cv.recompositeAll() }
        act.seekRow(box, "어니언 스킨 진하기", 100, (a.onionOpacity * 100).toInt(), { "$it%" }) { a.onionOpacity = it / 100f; cv.recompositeAll() }
        act.checkRow(box, "맨 아래 레이어를 배경으로 (모든 프레임에 깔림)", a.bgLayer) { a.bgLayer = it; cv.recompositeAll() }
        act.checkRow(box, "반복 재생", a.loop) { a.loop = it }
        box.addView(act.label("빨간 잔상 = 앞 프레임, 초록 잔상 = 뒤 프레임", 11f, 0xFF999999.toInt()))
        AlertDialog.Builder(act).setTitle("애니메이션 설정").setView(box)
            .setPositiveButton("닫기", null)
            .setOnDismissListener { onChanged() }
            .show()
    }

    private fun exportDialog() {
        val sizes = listOf(1080, 720, 480, 4096)
        val sizeLabels = arrayOf("긴 변 1080px", "긴 변 720px", "긴 변 480px (GIF 추천)", "원본 크기")
        var sizeIdx = 1
        AlertDialog.Builder(act).setTitle("크기").setSingleChoiceItems(sizeLabels, sizeIdx) { d, w ->
            sizeIdx = w; d.dismiss()
            AlertDialog.Builder(act).setTitle("내보내기 형식")
                .setItems(arrayOf("MP4 동영상", "GIF 움짤", "PNG 프레임 묶음")) { _, f -> runExport(f, sizes[sizeIdx]) }
                .show()
        }.show()
    }

    private fun runExport(format: Int, maxSide: Int) {
        if (cv.playing) cv.stopPlayback()
        val doc = cv.doc
        val name = (act as? DrawActivity)?.artName() ?: "animation"
        Toast.makeText(act, "내보내는 중… (프레임이 많으면 오래 걸려요)", Toast.LENGTH_SHORT).show()
        val frames = AnimExport.frameBitmaps(cv, maxSide)
        val fps = doc.anim.fps
        val loop = doc.anim.loop
        Thread {
            val msg = try {
                when (format) {
                    0 -> {
                        // 너무 짧으면 재생기가 건너뛰므로 최소 2초가 되도록 반복
                        val rep = maxOf(1, (2 * fps + frames.size - 1) / maxOf(1, frames.size))
                        if (AnimExport.exportMp4(act, frames, fps, rep, name) != null) "동영상을 Movies/$APP_NAME 폴더에 저장했어요" else "저장 실패"
                    }
                    1 -> if (AnimExport.exportGif(act, frames, fps, loop, name) != null) "GIF를 Pictures/$APP_NAME 폴더에 저장했어요" else "저장 실패"
                    else -> "PNG ${AnimExport.exportPngFrames(act, frames, name)}장을 Pictures/$APP_NAME 폴더에 저장했어요"
                }
            } catch (e: Throwable) {
                "내보내기 실패: ${e.javaClass.simpleName}"
            } finally {
                frames.forEach { it.recycle() }
            }
            act.runOnUiThread { Toast.makeText(act, msg, Toast.LENGTH_LONG).show() }
        }.start()
    }
}
