package com.drawpractice.app

import android.app.Activity
import android.app.AlertDialog
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** 브러시 고르기 창과 브러시 편집기 */
object BrushUi {

    private val stampNames = listOf(
        STAMP_NONE to "둥근 펜", STAMP_SOFT to "부드러운 원", STAMP_PENCIL to "연필 결", STAMP_CHARCOAL to "목탄 결",
        STAMP_CRAYON to "크레용 결", STAMP_BRISTLE to "붓털", STAMP_WET to "수채 번짐", STAMP_SQUARE to "네모",
        STAMP_STAR to "별", STAMP_HEART to "하트", STAMP_SPARKLE to "반짝이", STAMP_GRASS to "풀잎",
    )

    fun picker(act: Activity, current: BrushType, color: Int, onPick: (BrushType) -> Unit) {
        Brushes.load(act)
        val root = act.vbox(10)
        val tabs = act.hbox()
        val list = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val tabButtons = HashMap<String, android.widget.Button>()
        var dialog: AlertDialog? = null
        val previewColor = if ((color and 0xFFFFFF) > 0xE0E0E0) 0xFF333333.toInt() else color or 0xFF000000.toInt()

        fun showCategory(cat: String) {
            for ((k, b) in tabButtons) b.setActive(k == cat)
            list.removeAllViews()
            val items = BrushType.values().filter { (if (it.custom) "내 브러시" else it.category) == cat }
            if (items.isEmpty()) {
                list.addView(act.label("아직 직접 만든 브러시가 없어요.\n브러시를 고른 뒤 '편집'에서 '내 브러시로 저장'을 누르면 여기에 생겨요.", 13f, 0xFF999999.toInt()))
            }
            for (b in items) {
                val row = act.hbox()
                row.setPadding(act.dp(6), act.dp(4), act.dp(6), act.dp(4))
                row.background = roundBg(if (b.id == current.id) 0xFF2F4F86.toInt() else 0xFF2A2B30.toInt(), act.dp(8).toFloat())
                val iv = ImageView(act)
                iv.setImageBitmap(StrokeReplay.preview(b, act.dp(200), act.dp(46), previewColor))
                row.addView(iv, LinearLayout.LayoutParams(act.dp(200), act.dp(46)))
                row.addView(TextView(act).apply {
                    text = b.label; textSize = 15f; setTextColor(C_TEXT); setPadding(act.dp(12), 0, 0, 0)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.setOnClickListener { onPick(b); dialog?.dismiss() }
                row.setOnLongClickListener {
                    dialog?.dismiss()
                    editor(act, b, color) { onPick(it) }
                    true
                }
                val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                lp.bottomMargin = act.dp(5)
                list.addView(row, lp)
            }
        }

        for (cat in BrushType.categories) {
            val b = act.toolButton(cat) { showCategory(cat) }
            tabButtons[cat] = b
            tabs.addView(b)
        }
        val ts = HorizontalScrollView(act); ts.isHorizontalScrollBarEnabled = false; ts.addView(tabs)
        root.addView(ts)
        root.addView(act.label("눌러서 고르고, 길게 누르면 편집해요.", 11f, 0xFF999999.toInt()))
        val sv = ScrollView(act); sv.addView(list)
        root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, act.dp(440)))
        showCategory(if (current.custom) "내 브러시" else current.category)

        dialog = AlertDialog.Builder(act).setTitle("브러시 (${BrushType.values().size}종)").setView(root)
            .setPositiveButton("닫기", null)
            .setNeutralButton("지금 브러시 편집") { _, _ -> editor(act, current, color) { onPick(it) } }
            .show()
    }

    fun editor(act: Activity, base: BrushType, color: Int, onSaved: (BrushType) -> Unit) {
        var b = base
        val previewColor = if ((color and 0xFFFFFF) > 0xE0E0E0) 0xFF333333.toInt() else color or 0xFF000000.toInt()
        val box = act.vbox(16)
        val preview = ImageView(act)
        fun refresh() { preview.setImageBitmap(StrokeReplay.preview(b, act.dp(380), act.dp(70), previewColor)) }
        box.addView(preview, LinearLayout.LayoutParams(act.dp(380), act.dp(70)))
        refresh()

        val nameRow = act.hbox()
        nameRow.addView(act.label("이름 "))
        val name = EditText(act).apply { setText(if (base.custom) base.label else base.label + " (내 설정)"); setTextColor(C_TEXT) }
        nameRow.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(nameRow)

        val shapeBtn = act.toolButton("모양: " + (stampNames.firstOrNull { it.first == b.stamp }?.second ?: "")) {}
        shapeBtn.setOnClickListener {
            AlertDialog.Builder(act).setTitle("브러시 끝 모양")
                .setItems(stampNames.map { it.second }.toTypedArray()) { _, w ->
                    b = b.copy(stamp = stampNames[w].first)
                    shapeBtn.text = "모양: " + stampNames[w].second
                    refresh()
                }.show()
        }
        box.addView(shapeBtn)

        fun pct(v: Float) = (v * 100).toInt()
        act.seekRow(box, "진하기", 100, pct(b.flow), { "$it%" }) { b = b.copy(flow = (it / 100f).coerceAtLeast(0.01f)); refresh() }
        act.seekRow(box, "간격", 150, pct(b.spacing), { "$it%" }) { b = b.copy(spacing = (it / 100f).coerceAtLeast(0.01f)); refresh() }
        act.seekRow(box, "필압 최소 굵기 (100% = 필압 영향 없음)", 100, pct(b.minRatio), { "$it%" }) { b = b.copy(minRatio = it / 100f); refresh() }
        act.checkRow(box, "필압으로 진하기도 바꾸기", b.pressureOpacity) { b = b.copy(pressureOpacity = it); refresh() }
        act.seekRow(box, "흩뿌림", 300, pct(b.scatter), { "$it%" }) { b = b.copy(scatter = it / 100f); refresh() }
        act.seekRow(box, "크기 흔들림", 100, pct(b.sizeJitter), { "$it%" }) { b = b.copy(sizeJitter = it / 100f); refresh() }
        act.seekRow(box, "각도 흔들림", 100, pct(b.angleJitter), { "$it%" }) { b = b.copy(angleJitter = it / 100f); refresh() }
        act.seekRow(box, "기본 각도", 180, b.angle.toInt().coerceIn(0, 180), { "$it°" }) { b = b.copy(angle = it.toFloat()); refresh() }
        act.seekRow(box, "납작함 (100% = 원)", 95, pct(b.aspect) - 5, { "${it + 5}%" }) { b = b.copy(aspect = (it + 5) / 100f); refresh() }
        act.checkRow(box, "그리는 방향으로 돌리기", b.followStroke) { b = b.copy(followStroke = it); refresh() }
        act.seekRow(box, "한 번에 찍는 개수", 15, b.count - 1, { "${it + 1}" }) { b = b.copy(count = it + 1); refresh() }
        act.seekRow(box, "도장 크기 배율", 95, pct(b.dotScale) - 5, { "${it + 5}%" }) { b = b.copy(dotScale = (it + 5) / 100f); refresh() }
        if (b.smudge) box.addView(act.label("손가락 브러시: 진하기가 높을수록 색이 멀리 끌려가요.", 11f, 0xFF999999.toInt()))

        val sv = ScrollView(act); sv.addView(box)
        val d = AlertDialog.Builder(act).setTitle("브러시 편집").setView(sv)
            .setPositiveButton(if (base.custom) "저장" else "내 브러시로 저장") { _, _ ->
                val label = name.text.toString().trim().ifEmpty { "내 브러시" }
                val id = if (base.custom) base.id else "C_" + System.currentTimeMillis().toString(36)
                val saved = b.copy(id = id, label = label, category = "내 브러시", custom = true)
                Brushes.putCustom(act, saved)
                Toast.makeText(act, "'$label' 저장했어요 (브러시 → 내 브러시)", Toast.LENGTH_SHORT).show()
                onSaved(saved)
            }
            .setNegativeButton("취소", null)
        if (base.custom) d.setNeutralButton("삭제") { _, _ ->
            Brushes.deleteCustom(act, base.id)
            Toast.makeText(act, "삭제했어요", Toast.LENGTH_SHORT).show()
            onSaved(BrushType.PEN)
        } else d.setNeutralButton("이번만 쓰기") { _, _ -> onSaved(b) }
        d.show()
    }

    @Suppress("unused")
    private fun unused(v: View) = v
}
