package com.drawpractice.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import kotlin.math.sqrt

class DrawActivity : Activity(), CanvasView.Listener {

    companion object {
        const val EXTRA_ID = "id"
        private const val REQ_IMAGES = 11
        private const val REQ_IMPORT = 12
    }

    private lateinit var prefs: Prefs
    private lateinit var meta: ArtMeta
    private lateinit var root: FrameLayout
    private lateinit var cv: CanvasView
    private lateinit var topBar: LinearLayout
    private lateinit var leftBar: LinearLayout
    private lateinit var bottomBar: HorizontalScrollView
    private lateinit var layersPanel: LayersPanel
    private var refPanel: ReferencePanel? = null
    private lateinit var animBar: AnimBar
    private lateinit var vectorBar: LinearLayout
    private lateinit var vectorCount: android.widget.TextView
    private var shortcutMap: Map<String, String> = emptyMap()
    private lateinit var sizeSlider: VerticalSlider
    private lateinit var opacitySlider: VerticalSlider
    private lateinit var colorSwatch: View
    private lateinit var undoBtn: Button
    private lateinit var redoBtn: Button
    private lateinit var flipBtn: Button
    private val toolButtons = HashMap<Tool, Button>()
    private var loading: ProgressBar? = null

    private var loaded = false
    private var modified = false
    private var saving = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val id = intent.getStringExtra(EXTRA_ID)
        val m = if (id != null) ProjectStore.load(this, id) else null
        if (m == null) { finish(); return }
        meta = m

        root = FrameLayout(this)
        root.setBackgroundColor(0xFF3A3A3E.toInt())
        cv = CanvasView(this)
        cv.listener = this
        cv.fitInsets.set(dp(70), dp(56), dp(8), dp(60))
        root.addView(cv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        buildTopBar()
        buildLeftBar()
        buildBottomBar()
        buildVectorBar()
        buildSelectionBars()
        animBar = AnimBar(this, cv) { animBar.refresh(); layersPanel.refresh() }
        animBar.visibility = View.GONE
        val alp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        alp.bottomMargin = dp(56)
        root.addView(animBar, alp)
        shortcutMap = Shortcuts.load(this)
        layersPanel = LayersPanel(this, cv)
        layersPanel.visibility = View.GONE
        val lpp = FrameLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END)
        lpp.topMargin = dp(52); lpp.bottomMargin = dp(56)
        root.addView(layersPanel, lpp)

        loading = ProgressBar(this)
        root.addView(loading, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))

        setContentView(root)
        applyInsets()
        hideSystemBars()
        loadToolSettings()
        registerBack()

        cv.inputLocked = true
        Thread {
            val doc = try { ProjectStore.loadDoc(this, meta) } catch (e: OutOfMemoryError) { null }
            runOnUiThread {
                loading?.let { root.removeView(it) }
                loading = null
                if (doc == null) {
                    Toast.makeText(this, "메모리가 부족해서 그림을 열지 못했어요", Toast.LENGTH_LONG).show()
                    finish()
                    return@runOnUiThread
                }
                cv.setDocument(doc)
                cv.inputLocked = false
                loaded = true
                updateAnimUi()
                onHistoryChanged()
                layersPanel.refresh()
            }
        }.start()
    }

    // =====================================================================
    // 화면 구성
    // =====================================================================

    private fun buildTopBar() {
        topBar = hbox()
        topBar.setBackgroundColor(C_BAR)
        topBar.setPadding(dp(4), 0, dp(4), 0)
        topBar.addView(toolButton("◀ 갤러리") { saveAndExit() })
        undoBtn = toolButton("↶ 취소") { cv.undo() }
        redoBtn = toolButton("↷ 다시") { cv.redo() }
        topBar.addView(undoBtn); topBar.addView(redoBtn)
        flipBtn = toolButton("⇋ 반전") {
            cv.flipped = !cv.flipped
            flipBtn.setActive(cv.flipped)
        }
        topBar.addView(flipBtn)
        topBar.addView(toolButton("⤢ 맞춤") { cv.fitToView() })
        topBar.addView(toolButton("참고·타이머") { toggleReference() })
        topBar.addView(toolButton("필터") { if (loaded) FilterUi.filterMenu(this, cv) })
        topBar.addView(toolButton("⤧ 변형") { if (loaded) cv.beginTransform() })
        topBar.addView(toolButton("사진") { if (loaded) pickImport() })
        topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        topBar.addView(toolButton("저장") { save { toast("저장했어요") } })
        topBar.addView(toolButton("내보내기") { exportDialog() })
        topBar.addView(toolButton("⋮") { menu() })
        val scroll = HorizontalScrollView(this)
        scroll.isHorizontalScrollBarEnabled = false
        scroll.isFillViewport = true
        scroll.addView(topBar)
        scroll.setBackgroundColor(C_BAR)
        root.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52), Gravity.TOP))
    }

    private fun buildLeftBar() {
        leftBar = vbox(0)
        leftBar.gravity = Gravity.CENTER_HORIZONTAL
        leftBar.background = roundBg(C_BAR, dp(10).toFloat())
        leftBar.setPadding(dp(4), dp(8), dp(4), dp(8))
        sizeSlider = VerticalSlider(this, "크기")
        sizeSlider.onChange = { v ->
            val size = sliderToSize(v)
            if (cv.tool == Tool.ERASER) cv.eraserSize = size else cv.brushSize = size
            sizeSlider.text = fmtSize(size)
        }
        opacitySlider = VerticalSlider(this, "불투명")
        opacitySlider.onChange = { v ->
            val o = v.coerceIn(0.01f, 1f)
            if (cv.tool == Tool.ERASER) cv.eraserOpacity = o else cv.brushOpacity = o
            opacitySlider.text = "${(o * 100).toInt()}%"
        }
        leftBar.addView(sizeSlider, LinearLayout.LayoutParams(dp(52), dp(230)))
        leftBar.addView(opacitySlider, LinearLayout.LayoutParams(dp(52), dp(170)).apply { topMargin = dp(8) })
        colorSwatch = View(this)
        colorSwatch.contentDescription = "현재 색"
        colorSwatch.setOnClickListener { openColor() }
        leftBar.addView(colorSwatch, LinearLayout.LayoutParams(dp(40), dp(40)).apply { topMargin = dp(10) })
        val picker = toolButton("스포이드") { selectTool(Tool.PICKER) }
        picker.textSize = 10f
        toolButtons[Tool.PICKER] = picker
        leftBar.addView(picker, LinearLayout.LayoutParams(dp(52), dp(36)).apply { topMargin = dp(6) })
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL)
        lp.leftMargin = dp(6)
        root.addView(leftBar, lp)
    }

    private fun buildBottomBar() {
        val row = hbox()
        row.setPadding(dp(4), 0, dp(4), 0)
        fun tb(t: Tool, label: String) {
            val b = toolButton(label) {
                if (cv.tool == t) { if (t == Tool.BRUSH) openBrushPicker() else toolSettings(t) } else selectTool(t)
            }
            toolButtons[t] = b
            row.addView(b)
        }
        tb(Tool.BRUSH, "✎ 브러시")
        tb(Tool.ERASER, "⌫ 지우개")
        tb(Tool.FILL, "▨ 채우기")
        tb(Tool.LASSO_FILL, "◌ 올가미 칠")
        tb(Tool.LASSO_ERASE, "◌ 올가미 지움")
        tb(Tool.SHAPE, "▭ 도형")
        tb(Tool.VECTOR_EDIT, "✒ 벡터 편집")
        tb(Tool.SELECT, "⬚ 선택")
        tb(Tool.TEXT, "T 텍스트")
        row.addView(toolButton("✳ 대칭 자") { symmetryDialog() })
        row.addView(toolButton("☰ 레이어") { toggleLayers() })
        row.addView(toolButton("⚙ 설정") { toolSettings(cv.tool) })
        bottomBar = HorizontalScrollView(this)
        bottomBar.isHorizontalScrollBarEnabled = false
        bottomBar.setBackgroundColor(C_BAR)
        bottomBar.addView(row)
        root.addView(bottomBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56), Gravity.BOTTOM))
    }

    private lateinit var selBar: LinearLayout
    private lateinit var tfBar: LinearLayout

    private fun floatingBar(vararg items: Pair<String, () -> Unit>): LinearLayout {
        val bar = hbox()
        bar.background = roundBg(C_BAR, dp(10).toFloat())
        bar.setPadding(dp(6), 0, dp(6), 0)
        for ((t, f) in items) bar.addView(toolButton(t) { f() })
        bar.visibility = View.GONE
        val hs = HorizontalScrollView(this); hs.isHorizontalScrollBarEnabled = false; hs.addView(bar)
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        lp.topMargin = dp(58)
        root.addView(hs, lp)
        return bar
    }

    private fun buildSelectionBars() {
        selBar = floatingBar(
            "선택:" to {},
            "변형" to { cv.beginTransform() },
            "지우기" to { cv.clearInSelection() },
            "채우기" to { cv.fillSelection() },
            "복사→새 레이어" to { cv.copySelectionToNewLayer(false) },
            "잘라내기→새 레이어" to { cv.copySelectionToNewLayer(true) },
            "반전" to { cv.invertSelection() },
            "해제" to { cv.setSelection(null) },
        )
        tfBar = floatingBar(
            "변형:" to {},
            "⇋ 좌우" to { cv.tfFlip(true) },
            "⇅ 상하" to { cv.tfFlip(false) },
            "↻ 90°" to { cv.tfRotate90() },
            "원래대로" to { cv.tfReset() },
            "✓ 적용" to { cv.applyTransform() },
            "✕ 취소" to { cv.cancelTransform() },
        )
        tfBar.setBackgroundColor(0xEE1D3B66.toInt())
    }

    @Suppress("DEPRECATION")
    private fun pickImport() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "image/*"
        startActivityForResult(i, REQ_IMPORT)
    }

    private fun importImage(uri: Uri) {
        toast("사진 불러오는 중…")
        val maxSide = maxOf(cv.doc.width, cv.doc.height)
        Thread {
            val bmp = try {
                val src = android.graphics.ImageDecoder.createSource(contentResolver, uri)
                android.graphics.ImageDecoder.decodeBitmap(src) { dec, info, _ ->
                    val m = maxOf(info.size.width, info.size.height)
                    if (m > maxSide) {
                        val r = maxSide.toFloat() / m
                        dec.setTargetSize((info.size.width * r).toInt().coerceAtLeast(1), (info.size.height * r).toInt().coerceAtLeast(1))
                    }
                    dec.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } catch (e: Throwable) { null }
            runOnUiThread {
                if (bmp == null) { toast("사진을 열지 못했어요"); return@runOnUiThread }
                cv.importImageLayer(bmp, "사진")
                bmp.recycle()
                toast("손잡이로 위치·크기를 맞추고 ✓ 적용을 누르세요. 따라 그리려면 레이어 불투명도를 낮추세요")
            }
        }.start()
    }

    private fun buildVectorBar() {
        vectorBar = hbox()
        vectorBar.background = roundBg(C_BAR, dp(10).toFloat())
        vectorBar.setPadding(dp(6), 0, dp(6), 0)
        vectorCount = label("선을 눌러 선택", 13f)
        vectorCount.setPadding(dp(6), 0, dp(6), 0)
        vectorBar.addView(vectorCount)
        vectorBar.addView(toolButton("삭제") { cv.vectorDeleteSelected() })
        vectorBar.addView(toolButton("현재 색 적용") { cv.vectorRecolor(cv.color) })
        vectorBar.addView(toolButton("현재 굵기 적용") { cv.vectorResize(cv.brushSize) })
        vectorBar.addView(toolButton("크게") { cv.vectorScale(1.1f) })
        vectorBar.addView(toolButton("작게") { cv.vectorScale(1f / 1.1f) })
        vectorBar.addView(toolButton("전체 선택") { cv.vectorSelectAll() })
        vectorBar.addView(toolButton("해제") { cv.vectorClearSelection() })
        vectorBar.visibility = View.GONE
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        lp.topMargin = dp(58)
        root.addView(vectorBar, lp)
    }

    fun artName(): String = meta.name

    private fun openBrushPicker() {
        BrushUi.picker(this, cv.brushType, cv.color) { setBrush(it) }
    }

    private fun setBrush(b: BrushType) {
        cv.brushType = b
        if (cv.tool != Tool.BRUSH) selectTool(Tool.BRUSH)
        saveToolSettings()
        toast("브러시: ${b.label}")
    }

    private fun updateAnimUi() {
        val on = cv.doc.anim.enabled
        animBar.visibility = if (on) View.VISIBLE else View.GONE
        cv.fitInsets.bottom = dp(if (on) 180 else 60)
        if (on) animBar.refresh()
    }

    private fun applyInsets() {
        root.setOnApplyWindowInsetsListener { v, insets ->
            val sys = if (Build.VERSION.SDK_INT >= 30)
                insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            else null
            @Suppress("DEPRECATION")
            val l = sys?.left ?: insets.systemWindowInsetLeft
            @Suppress("DEPRECATION")
            val t = sys?.top ?: insets.systemWindowInsetTop
            @Suppress("DEPRECATION")
            val r = sys?.right ?: insets.systemWindowInsetRight
            @Suppress("DEPRECATION")
            val b = sys?.bottom ?: insets.systemWindowInsetBottom
            v.setPadding(l, t, r, b)
            insets
        }
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    // =====================================================================
    // 도구
    // =====================================================================

    private fun sliderToSize(v: Float) = 0.5f + 399.5f * v * v
    private fun sizeToSlider(s: Float) = sqrt(((s - 0.5f) / 399.5f).coerceIn(0f, 1f))
    private fun fmtSize(s: Float) = if (s < 10) String.format("%.1f", s) else s.toInt().toString()

    private fun selectTool(t: Tool) {
        cv.tool = t
        for ((k, b) in toolButtons) b.setActive(k == t)
        if (this::vectorBar.isInitialized) vectorBar.visibility = if (t == Tool.VECTOR_EDIT) View.VISIBLE else View.GONE
        syncSliders()
        prefs.put("tool", t.name)
    }

    private fun syncSliders() {
        val eraser = cv.tool == Tool.ERASER
        val size = if (eraser) cv.eraserSize else cv.brushSize
        val op = if (eraser) cv.eraserOpacity else cv.brushOpacity
        sizeSlider.value = sizeToSlider(size); sizeSlider.text = fmtSize(size)
        opacitySlider.value = op; opacitySlider.text = "${(op * 100).toInt()}%"
        colorSwatch.background = roundBg(cv.color, dp(8).toFloat(), dp(2), 0xFFFFFFFF.toInt())
    }

    private fun openColor() {
        ColorDialog.show(this, cv.color) { c ->
            cv.color = c
            if (cv.tool == Tool.PICKER || cv.tool == Tool.ERASER) selectTool(Tool.BRUSH)
            syncSliders()
        }
    }

    private fun toolSettings(t: Tool) {
        val box = vbox(20)
        var title = ""
        when (t) {
            Tool.BRUSH, Tool.PICKER -> {
                title = "브러시 설정"
                box.addView(label("지금 브러시: ${cv.brushType.label}"))
                val brow = hbox()
                brow.addView(toolButton("브러시 고르기 (${BrushType.values().size}종)") { openBrushPicker() })
                brow.addView(toolButton("이 브러시 편집") { BrushUi.editor(this, cv.brushType, cv.color) { setBrush(it) } })
                box.addView(brow)
                seekRow(box, "손떨림 보정", 100, (cv.stabilization * 100).toInt(), { "$it" }) { cv.stabilization = it / 100f }
                checkRow(box, "필압으로 굵기 조절", cv.pressureSize) { cv.pressureSize = it }
                checkRow(box, "필압으로 진하기 조절", cv.pressureOpacity) { cv.pressureOpacity = it }
                checkRow(box, "S펜으로만 그리기 (손가락은 화면 이동)", cv.stylusOnly) { cv.stylusOnly = it }
                box.addView(label("팁: 손떨림 보정은 0~20이 연습에 좋아요. S펜 옆 버튼을 누른 채 그리면 지우개가 돼요.", 11f, 0xFF999999.toInt()))
            }
            Tool.ERASER -> {
                title = "지우개 설정"
                checkRow(box, "부드러운 가장자리", cv.eraserSoft) { cv.eraserSoft = it }
                checkRow(box, "필압으로 굵기 조절", cv.pressureSize) { cv.pressureSize = it }
            }
            Tool.FILL -> {
                title = "채우기 설정"
                seekRow(box, "허용 범위", 100, cv.fillTolerance, { "$it" }) { cv.fillTolerance = it }
                checkRow(box, "모든 레이어를 보고 채우기 (선화 레이어가 따로 있을 때)", cv.fillReferenceAll) { cv.fillReferenceAll = it }
                box.addView(label("채움 진하기는 왼쪽 불투명 슬라이더를 따라요.", 11f, 0xFF999999.toInt()))
            }
            Tool.SHAPE -> {
                title = "도형 설정"
                val group = android.widget.RadioGroup(this)
                ShapeType.values().forEachIndexed { i, st ->
                    val rb = android.widget.RadioButton(this)
                    rb.text = st.label; rb.id = 2000 + i; rb.setTextColor(C_TEXT)
                    group.addView(rb)
                }
                group.check(2000 + cv.shapeType.ordinal)
                group.setOnCheckedChangeListener { _, id -> cv.shapeType = ShapeType.values()[id - 2000] }
                box.addView(group)
                checkRow(box, "안을 채우기 (사각형·타원)", cv.shapeFill) { cv.shapeFill = it }
                box.addView(label("테두리는 지금 브러시 종류와 크기로 그려져요.", 11f, 0xFF999999.toInt()))
            }
            Tool.SELECT -> {
                title = "선택"
                val g = android.widget.RadioGroup(this)
                SelectShape.values().forEachIndexed { i, sh ->
                    val rb = android.widget.RadioButton(this); rb.text = sh.label; rb.id = 6000 + i; rb.setTextColor(C_TEXT); g.addView(rb)
                }
                g.check(6000 + cv.selectShape.ordinal)
                g.setOnCheckedChangeListener { _, id -> cv.selectShape = SelectShape.values()[id - 6000] }
                box.addView(g)
                box.addView(label("선택 영역이 있으면 브러시·채우기가 그 안에만 칠해져요.\n위쪽 막대에서 변형(이동·크기·회전)·지우기·복사를 할 수 있어요. 빈 곳을 짧게 누르면 선택이 풀려요.", 12f, 0xFF999999.toInt()))
            }
            Tool.TEXT -> {
                title = "텍스트"
                box.addView(label("캔버스에서 글자를 넣을 자리를 누르세요. 글자는 새 텍스트 레이어로 들어가고,\n위치·크기·회전은 '⤧ 변형', 글자 수정은 레이어 창의 '텍스트 편집'으로 해요."))
            }
            Tool.VECTOR_EDIT -> {
                title = "벡터 편집"
                box.addView(label("벡터 레이어(레이어 창 → + 벡터)에 그린 선은 나중에 하나씩 고칠 수 있어요.\n\n" +
                    "• 선을 누르면 선택, 끌면 이동\n• 위쪽 막대에서 삭제·색/굵기 바꾸기·크기 조절\n" +
                    "• 벡터 레이어에서 지우개는 닿은 선을 통째로 지워요\n• 레이어 창의 '래스터화'로 일반 레이어로 바꿀 수 있어요"))
            }
            Tool.LASSO_FILL, Tool.LASSO_ERASE -> {
                title = "올가미"
                box.addView(label("손가락이나 펜으로 둘레를 그리면, 그 안을 현재 색으로 칠하거나(올가미 칠) 지워요(올가미 지움).\n큰 면을 한 번에 칠할 때 좋아요."))
            }
        }
        val scroll = android.widget.ScrollView(this); scroll.addView(box)
        AlertDialog.Builder(this).setTitle(title).setView(scroll)
            .setPositiveButton("닫기", null)
            .setOnDismissListener { saveToolSettings() }
            .show()
    }

    private fun symmetryDialog() {
        val box = vbox(20)
        val group = android.widget.RadioGroup(this)
        Symmetry.values().forEachIndexed { i, s ->
            val rb = android.widget.RadioButton(this)
            rb.text = s.label; rb.id = 3000 + i; rb.setTextColor(C_TEXT)
            group.addView(rb)
        }
        group.check(3000 + cv.symmetry.ordinal)
        group.setOnCheckedChangeListener { _, id -> cv.symmetry = Symmetry.values()[id - 3000] }
        box.addView(group)
        seekRow(box, "방사 대칭 개수", 22, cv.radialCount - 2, { "${it + 2}" }) { cv.radialCount = it + 2; cv.invalidate() }
        box.addView(label("대칭 자는 브러시·지우개에 적용되고, 캔버스 가운데를 기준으로 해요.", 11f, 0xFF999999.toInt()))
        AlertDialog.Builder(this).setTitle("대칭 자").setView(box).setPositiveButton("닫기", null).show()
    }

    private fun toggleLayers() {
        if (layersPanel.visibility == View.VISIBLE) layersPanel.visibility = View.GONE
        else { layersPanel.visibility = View.VISIBLE; layersPanel.refresh() }
    }

    private fun toggleReference() {
        val p = refPanel
        if (p != null) {
            p.stop(); root.removeView(p); refPanel = null
            return
        }
        val np = ReferencePanel(this, onPickImages = { pickImages() }, onClose = {
            refPanel?.let { root.removeView(it) }; refPanel = null
        })
        val lp = FrameLayout.LayoutParams(dp(340), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
        lp.topMargin = dp(60); lp.rightMargin = dp(12)
        root.addView(np, lp)
        refPanel = np
    }

    @Suppress("DEPRECATION")
    private fun pickImages() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "image/*"
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        startActivityForResult(i, REQ_IMAGES)
    }

    @Deprecated("framework Activity API")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_IMPORT && resultCode == RESULT_OK) { data?.data?.let { importImage(it) }; return }
        if (requestCode != REQ_IMAGES || resultCode != RESULT_OK || data == null) return
        val uris = mutableListOf<Uri>()
        val clip = data.clipData
        if (clip != null) for (k in 0 until clip.itemCount) uris.add(clip.getItemAt(k).uri)
        else data.data?.let { uris.add(it) }
        if (uris.isNotEmpty()) refPanel?.setImages(uris)
    }

    private fun menu() {
        val items = arrayOf(
            "캔버스 배경색 바꾸기",
            (if (cv.stylusOnly) "✓ " else "") + "S펜으로만 그리기",
            "화면 확대·회전 초기화",
            "제스처·단축키 안내",
            "그림 이름 바꾸기",
            if (cv.doc.anim.enabled) "애니메이션 모드 끄기" else "애니메이션 모드 켜기 (레이어 = 프레임)",
            "키보드 단축키 설정",
            (if (meta.timelapse) "✓ " else "") + "타임랩스 기록 (${Timelapse.count(this, meta.id)}장)",
            "타임랩스 영상 만들기 (MP4)",
            "타임랩스 기록 지우기",
        )
        AlertDialog.Builder(this).setItems(items) { _, w ->
            when (w) {
                0 -> ColorDialog.show(this, cv.doc.bgColor, "캔버스 배경색") { cv.setBackground(it) }
                1 -> { cv.stylusOnly = !cv.stylusOnly; saveToolSettings() }
                2 -> { cv.flipped = false; flipBtn.setActive(false); cv.fitToView() }
                3 -> helpDialog()
                4 -> ColorDialog.askText(this, "그림 이름", meta.name) { meta.name = it; modified = true }
                5 -> {
                    cv.setAnimation(!cv.doc.anim.enabled)
                    updateAnimUi()
                    cv.fitToView()
                    if (cv.doc.anim.enabled) toast("애니메이션 모드: 레이어 하나가 프레임 하나예요")
                }
                6 -> Shortcuts.settingsDialog(this) { shortcutMap = Shortcuts.load(this) }
                7 -> {
                    meta.timelapse = !meta.timelapse; modified = true
                    toast(if (meta.timelapse) "타임랩스 기록을 켰어요" else "타임랩스 기록을 껐어요")
                }
                8 -> {
                    toast("타임랩스 영상을 만드는 중… (길면 1분 정도 걸려요)")
                    Thread {
                        val ok = try { Timelapse.export(this, meta.id, meta.name) != null } catch (e: Throwable) { false }
                        runOnUiThread { toast(if (ok) "Movies/$APP_NAME 폴더에 저장했어요" else "기록된 장면이 없어요") }
                    }.start()
                }
                9 -> AlertDialog.Builder(this).setMessage("이 그림의 타임랩스 기록을 지울까요?")
                    .setPositiveButton("지우기") { _, _ -> Timelapse.clear(this, meta.id); toast("지웠어요") }
                    .setNegativeButton("취소", null).show()
            }
        }.show()
    }

    private fun helpDialog() {
        val msg = """
            [손가락 제스처]
            • 두 손가락 벌리기/돌리기/끌기: 확대·회전·이동 (0도 근처에서 자동으로 바로 맞춰짐)
            • 두 손가락 톡: 실행 취소
            • 세 손가락 톡: 다시 실행
            • S펜만 그리기가 켜져 있으면 한 손가락은 화면 이동

            [S펜]
            • 옆 버튼을 누른 채 그리기: 지우개
            • 화면 위에 펜을 띄우면 브러시 크기 원이 보여요

            [도구]
            • 선택된 도구 버튼을 한 번 더 누르면 설정이 열려요 (브러시는 브러시 고르기 창)
            • 브러시 창에서 길게 누르면 편집, '내 브러시로 저장'으로 나만의 브러시를 만들 수 있어요

            [키보드 단축키 (블루투스 키보드)]
            • Ctrl+Z 실행 취소, Ctrl+Y 또는 Ctrl+Shift+Z 다시 실행, Ctrl+S 저장
            • B 브러시, E 지우개, G 채우기, I 스포이드, U 도형, V 벡터 편집
            • [ ] 크기, - = 불투명도, F 좌우 반전, 0 화면 맞춤, L 레이어 창
            • 애니메이션: 스페이스 재생, , . 이전/다음 프레임
            • ⋮ 메뉴 → '키보드 단축키 설정'에서 원하는 키로 바꿀 수 있어요
        """.trimIndent()
        AlertDialog.Builder(this).setTitle("사용법").setMessage(msg).setPositiveButton("확인", null).show()
    }

    private fun exportDialog() {
        val items = arrayOf("PNG로 갤러리에 저장 (배경 포함)", "PNG로 갤러리에 저장 (투명 배경)")
        AlertDialog.Builder(this).setTitle("내보내기").setItems(items) { _, w ->
            export(withBg = w == 0)
        }.show()
    }

    private fun export(withBg: Boolean) {
        if (!loaded) return
        cv.inputLocked = true
        toast("내보내는 중…")
        Thread {
            val ok = try {
                val bmp = cv.flatten(withBg)
                val uri = ProjectStore.exportPng(this, bmp, meta.name)
                bmp.recycle()
                uri != null
            } catch (e: Throwable) { false }
            runOnUiThread {
                cv.inputLocked = false
                toast(if (ok) "사진 앱의 Pictures/$APP_NAME 폴더에 저장했어요" else "내보내기에 실패했어요")
            }
        }.start()
    }

    // =====================================================================
    // 저장
    // =====================================================================

    private fun save(then: (() -> Unit)?) {
        if (!loaded) { then?.invoke(); return }
        if (saving) return
        saving = true
        cv.inputLocked = true
        val doc = cv.doc
        Thread {
            var err: Throwable? = null
            try {
                val thumb = cv.thumbnail(480)
                ProjectStore.saveDoc(this, meta, doc, thumb)
                thumb.recycle()
            } catch (e: Throwable) { err = e }
            val error = err
            runOnUiThread {
                saving = false
                cv.inputLocked = false
                if (error == null) modified = false
                else toast("저장에 실패했어요: ${error.javaClass.simpleName}")
                then?.invoke()
            }
        }.start()
    }

    private fun saveAndExit() {
        if (!loaded) { finish(); return }
        if (!modified) { finish(); return }
        toast("저장하는 중…")
        save { finish() }
    }

    private fun registerBack() {
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                saveAndExit()
            }
        }
    }

    @Deprecated("framework Activity API")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        saveAndExit()
    }

    override fun onPause() {
        super.onPause()
        if (!this::cv.isInitialized) return
        saveToolSettings()
        if (loaded && modified && !isFinishing) save(null)
    }

    override fun onDestroy() {
        refPanel?.stop()
        refPanel = null
        super.onDestroy()
    }

    private fun loadToolSettings() {
        cv.brushSize = prefs.float("brushSize", 8f)
        cv.brushOpacity = prefs.float("brushOpacity", 1f)
        cv.eraserSize = prefs.float("eraserSize", 40f)
        cv.eraserOpacity = prefs.float("eraserOpacity", 1f)
        cv.eraserSoft = prefs.bool("eraserSoft", false)
        cv.stabilization = prefs.float("stabilization", 0.15f)
        cv.pressureSize = prefs.bool("pressureSize", true)
        cv.pressureOpacity = prefs.bool("pressureOpacity", false)
        cv.stylusOnly = prefs.bool("stylusOnly", true)
        cv.color = prefs.int("color", 0xFF000000.toInt())
        Brushes.load(this)
        cv.brushType = Brushes.byId(prefs.str("brushType", "PEN")) ?: BrushType.PEN
        cv.fillTolerance = prefs.int("fillTolerance", 25)
        cv.fillReferenceAll = prefs.bool("fillRefAll2", true)
        val t = try { Tool.valueOf(prefs.str("tool", "BRUSH")) } catch (e: Exception) { Tool.BRUSH }
        selectTool(if (t == Tool.PICKER) Tool.BRUSH else t)
    }

    private fun saveToolSettings() {
        prefs.put("brushSize", cv.brushSize)
        prefs.put("brushOpacity", cv.brushOpacity)
        prefs.put("eraserSize", cv.eraserSize)
        prefs.put("eraserOpacity", cv.eraserOpacity)
        prefs.put("eraserSoft", cv.eraserSoft)
        prefs.put("stabilization", cv.stabilization)
        prefs.put("pressureSize", cv.pressureSize)
        prefs.put("pressureOpacity", cv.pressureOpacity)
        prefs.put("stylusOnly", cv.stylusOnly)
        prefs.put("color", cv.color)
        prefs.put("brushType", cv.brushType.id)
        prefs.put("fillTolerance", cv.fillTolerance)
        prefs.put("fillRefAll2", cv.fillReferenceAll)
    }

    // =====================================================================
    // CanvasView.Listener
    // =====================================================================

    override fun onHistoryChanged() {
        undoBtn.alpha = if (cv.history.canUndo) 1f else 0.4f
        redoBtn.alpha = if (cv.history.canRedo) 1f else 0.4f
    }

    override fun onLayersChanged() {
        layersPanel.refresh()
        if (cv.doc.anim.enabled) animBar.refresh()
    }

    override fun onMessage(text: String) = toast(text)

    override fun onVectorSelection(count: Int) {
        vectorCount.text = if (count == 0) "선을 눌러 선택" else "${count}개 선택"
    }

    override fun onSelectionChanged(has: Boolean) {
        selBar.visibility = if (has && !cv.transforming) View.VISIBLE else View.GONE
    }

    override fun onTransformChanged(active: Boolean) {
        tfBar.visibility = if (active) View.VISIBLE else View.GONE
        selBar.visibility = if (!active && cv.hasSelection) View.VISIBLE else View.GONE
        if (this::vectorBar.isInitialized && active) vectorBar.visibility = View.GONE
    }

    override fun onTextRequest(x: Float, y: Float) {
        TextUi.dialog(this, null, cv.color) { spec -> cv.addTextLayer(spec, x, y) }
    }

    override fun onPlaybackChanged(playing: Boolean) {
        if (cv.doc.anim.enabled) animBar.onPlaybackChanged()
    }

    override fun onColorPicked(color: Int) {
        syncSliders()
    }

    private var captureScheduled = false

    /** 타임랩스: 바뀐 뒤 잠깐 기다렸다가 한 장 저장 (연속 변경은 한 장으로) */
    private fun scheduleCapture() {
        if (!loaded || !meta.timelapse || captureScheduled) return
        captureScheduled = true
        root.postDelayed({
            captureScheduled = false
            if (!loaded || cv.transforming || cv.playing) return@postDelayed
            try { Timelapse.capture(this, meta.id, cv.thumbnail(720)) } catch (_: Throwable) {}
        }, 400)
    }

    override fun onModified() {
        modified = true
        scheduleCapture()
        layersPanel.refreshCurrentThumb()
        if (this::animBar.isInitialized && cv.doc.anim.enabled) animBar.refresh()
    }

    // =====================================================================
    // 키보드 단축키
    // =====================================================================

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!loaded || Shortcuts.isModifierOnly(keyCode)) return super.onKeyDown(keyCode, event)
        val action = Shortcuts.lookup(shortcutMap, Shortcuts.specOf(event)) ?: return super.onKeyDown(keyCode, event)
        runShortcut(action)
        return true
    }

    private fun runShortcut(action: String) {
        fun frameStep(d: Int) {
            val frames = cv.doc.frames()
            if (frames.isEmpty()) return
            val i = (frames.indexOf(cv.doc.current) + d + frames.size) % frames.size
            cv.selectLayer(frames[i])
        }
        when (action) {
            "undo" -> cv.undo()
            "redo", "redo2" -> cv.redo()
            "save" -> save { toast("저장했어요") }
            "brush" -> selectTool(Tool.BRUSH)
            "eraser" -> selectTool(Tool.ERASER)
            "fill" -> selectTool(Tool.FILL)
            "picker" -> selectTool(Tool.PICKER)
            "shape" -> selectTool(Tool.SHAPE)
            "lasso" -> selectTool(Tool.LASSO_FILL)
            "vector" -> selectTool(Tool.VECTOR_EDIT)
            "sizeDown", "sizeUp" -> {
                val f = if (action == "sizeDown") 0.85f else 1.18f
                if (cv.tool == Tool.ERASER) cv.eraserSize = (cv.eraserSize * f).coerceIn(0.5f, 400f)
                else cv.brushSize = (cv.brushSize * f).coerceIn(0.5f, 400f)
                syncSliders()
            }
            "opacityDown", "opacityUp" -> {
                val d = if (action == "opacityDown") -0.1f else 0.1f
                if (cv.tool == Tool.ERASER) cv.eraserOpacity = (cv.eraserOpacity + d).coerceIn(0.05f, 1f)
                else cv.brushOpacity = (cv.brushOpacity + d).coerceIn(0.05f, 1f)
                syncSliders()
            }
            "flip" -> { cv.flipped = !cv.flipped; flipBtn.setActive(cv.flipped) }
            "fit" -> cv.fitToView()
            "layers" -> toggleLayers()
            "newLayer" -> cv.addLayer()
            "color" -> openColor()
            "filter" -> FilterUi.filterMenu(this, cv)
            "play" -> if (cv.doc.anim.enabled) { if (cv.playing) cv.stopPlayback() else cv.startPlayback() }
            "prevFrame" -> if (cv.doc.anim.enabled) frameStep(-1)
            "nextFrame" -> if (cv.doc.anim.enabled) frameStep(1)
            "select" -> selectTool(Tool.SELECT)
            "text" -> selectTool(Tool.TEXT)
            "transform" -> cv.beginTransform()
            "applyTransform" -> if (cv.transforming) cv.applyTransform()
            "cancel" -> if (cv.transforming) cv.cancelTransform() else cv.setSelection(null)
            "selectAll" -> cv.selectAll()
            "deselect" -> cv.setSelection(null)
            "import" -> pickImport()
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
