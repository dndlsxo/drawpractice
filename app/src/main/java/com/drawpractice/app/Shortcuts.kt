package com.drawpractice.app

import android.app.AlertDialog
import android.content.Context
import android.view.KeyEvent
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject

/** 키보드 단축키: 동작 ↔ 키 조합("Ctrl+Shift+Z" 형식) */
object Shortcuts {

    /** id → (표시 이름, 기본 키) */
    val actions: List<Triple<String, String, String>> = listOf(
        Triple("undo", "실행 취소", "Ctrl+Z"),
        Triple("redo", "다시 실행", "Ctrl+Y"),
        Triple("redo2", "다시 실행 (보조)", "Ctrl+Shift+Z"),
        Triple("save", "저장", "Ctrl+S"),
        Triple("brush", "브러시", "B"),
        Triple("eraser", "지우개", "E"),
        Triple("fill", "채우기", "G"),
        Triple("picker", "스포이드", "I"),
        Triple("shape", "도형", "U"),
        Triple("lasso", "올가미 칠", "O"),
        Triple("vector", "벡터 편집", "V"),
        Triple("sizeDown", "브러시 작게", "LEFT_BRACKET"),
        Triple("sizeUp", "브러시 크게", "RIGHT_BRACKET"),
        Triple("opacityDown", "불투명도 낮추기", "MINUS"),
        Triple("opacityUp", "불투명도 높이기", "EQUALS"),
        Triple("flip", "좌우 반전 보기", "F"),
        Triple("fit", "화면 맞춤", "0"),
        Triple("layers", "레이어 창", "L"),
        Triple("newLayer", "새 레이어", "Ctrl+Shift+N"),
        Triple("color", "색 선택", "C"),
        Triple("filter", "필터 메뉴", "Ctrl+F"),
        Triple("play", "애니메이션 재생/멈춤", "SPACE"),
        Triple("prevFrame", "이전 프레임", "COMMA"),
        Triple("nextFrame", "다음 프레임", "PERIOD"),
        Triple("select", "선택 도구", "M"),
        Triple("text", "텍스트 도구", "T"),
        Triple("transform", "변형 시작", "Ctrl+T"),
        Triple("applyTransform", "변형 적용", "ENTER"),
        Triple("cancel", "변형 취소 / 선택 해제", "ESCAPE"),
        Triple("selectAll", "전체 선택", "Ctrl+A"),
        Triple("deselect", "선택 해제", "Ctrl+D"),
        Triple("import", "사진 불러오기", "Ctrl+I"),
    )

    fun specOf(e: KeyEvent): String {
        val parts = mutableListOf<String>()
        if (e.isCtrlPressed) parts.add("Ctrl")
        if (e.isAltPressed) parts.add("Alt")
        if (e.isShiftPressed) parts.add("Shift")
        parts.add(KeyEvent.keyCodeToString(e.keyCode).removePrefix("KEYCODE_"))
        return parts.joinToString("+")
    }

    fun isModifierOnly(keyCode: Int) = keyCode in setOf(
        KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT,
        KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT, KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT,
    )

    /** id → 키 조합 */
    fun load(ctx: Context): MutableMap<String, String> {
        val m = LinkedHashMap<String, String>()
        for ((id, _, def) in actions) m[id] = def
        try {
            val o = JSONObject(Prefs(ctx).str("shortcuts", "{}"))
            for (k in o.keys()) if (m.containsKey(k)) m[k] = o.getString(k)
        } catch (_: Exception) {
        }
        return m
    }

    fun save(ctx: Context, m: Map<String, String>) {
        val o = JSONObject()
        for ((k, v) in m) o.put(k, v)
        Prefs(ctx).put("shortcuts", o.toString())
    }

    /** 키 조합 → 동작 id */
    fun lookup(m: Map<String, String>, spec: String): String? = m.entries.firstOrNull { it.value.equals(spec, true) }?.key

    fun settingsDialog(ctx: Context, onSaved: () -> Unit) {
        val map = load(ctx)
        val box = ctx.vbox(16)
        val rows = HashMap<String, TextView>()
        fun refresh() { for ((id, tv) in rows) tv.text = map[id] ?: "" }
        for ((id, label, _) in actions) {
            val r = ctx.hbox()
            r.setPadding(0, ctx.dp(4), 0, ctx.dp(4))
            r.addView(ctx.label(label, 14f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val keyTv = ctx.label("", 14f, 0xFFFFD54F.toInt())
            rows[id] = keyTv
            r.addView(keyTv)
            r.addView(ctx.toolButton("바꾸기") { capture(ctx, label) { spec ->
                // 같은 키를 쓰던 다른 동작은 비움
                for (k in map.keys.toList()) if (map[k].equals(spec, true)) map[k] = ""
                map[id] = spec
                save(ctx, map); refresh(); onSaved()
            } })
            box.addView(r)
        }
        refresh()
        val scroll = ScrollView(ctx); scroll.addView(box)
        AlertDialog.Builder(ctx).setTitle("키보드 단축키")
            .setView(scroll)
            .setPositiveButton("닫기", null)
            .setNeutralButton("기본값으로") { _, _ ->
                val d = LinkedHashMap<String, String>(); for ((id, _, def) in actions) d[id] = def
                save(ctx, d); onSaved()
            }
            .show()
    }

    private fun capture(ctx: Context, label: String, onKey: (String) -> Unit) {
        val tv = ctx.label("'$label'에 쓸 키를 누르세요\n(Ctrl·Shift·Alt 조합 가능)", 15f)
        tv.setPadding(ctx.dp(24), ctx.dp(20), ctx.dp(24), ctx.dp(20))
        val d = AlertDialog.Builder(ctx).setTitle("키 입력").setView(tv).setNegativeButton("취소", null).create()
        d.setOnKeyListener { dlg, keyCode, e ->
            if (e.action == KeyEvent.ACTION_DOWN && keyCode != KeyEvent.KEYCODE_BACK && !isModifierOnly(keyCode)) {
                onKey(specOf(e)); dlg.dismiss(); true
            } else false
        }
        d.show()
    }
}
