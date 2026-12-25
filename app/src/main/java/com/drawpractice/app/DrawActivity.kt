package com.drawpractice.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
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
    private lateinit var topLeft: LinearLayout
    private lateinit var topRight: LinearLayout
    private lateinit var leftBar: LinearLayout
    private lateinit var dock: LinearLayout
    private lateinit var gridBtn: ImageButton
    private lateinit var moreBtn: ImageButton
    private lateinit var stabChip: TextView
    private lateinit var layersPanel: LayersPanel
    private var refPanel: ReferencePanel? = null
    private lateinit var animBar: AnimBar
    private lateinit var vectorBar: LinearLayout
    private lateinit var vectorCount: android.widget.TextView
    private var shortcutMap: Map<String, String> = emptyMap()
    private lateinit var sizeSlider: VerticalSlider
    private lateinit var opacitySlider: VerticalSlider
    private lateinit var colorDot: ColorDot
    private lateinit var undoBtn: ImageButton
    private lateinit var redoBtn: ImageButton
    private lateinit var flipBtn: ImageButton
    private val toolButtons = HashMap<Tool, ImageButton>()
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
        root.setBackgroundColor(C_BG)
        cv = CanvasView(this)
        cv.listener = this
        // 종이를 화면 가장자리까지: 유리 막대들 뒤로 그림이 비쳐 보이게
        cv.fitInsets.set(dp(16), dp(16), dp(16), dp(16))
        root.addView(cv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        buildTopBar()
        buildLeftBar()
        buildBottomBar()
        buildWheel()
        buildVectorBar()
        buildSelectionBars()
        animBar = AnimBar(this, cv) { animBar.refresh(); layersPanel.refresh() }
        animBar.visibility = View.GONE
        val alp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        alp.bottomMargin = dp(104); alp.leftMargin = dp(88); alp.rightMargin = dp(20)
        root.addView(animBar, alp)
        shortcutMap = Shortcuts.load(this)
        layersPanel = LayersPanel(this, cv)
        layersPanel.visibility = View.GONE
        val lpp = FrameLayout.LayoutParams(dp(330), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END)
        lpp.topMargin = dp(80); lpp.bottomMargin = dp(104); lpp.rightMargin = dp(16)
        root.addView(layersPanel, lpp)

        loading = ProgressBar(this)
        root.addView(loading, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))

        setContentView(root)
        applyInsets()
        hideSystemBars()
        loadToolSettings()
        Tint.onChange(tintListener)
        Tint.set(cv.color)
        setToolLayout(prefs.str("toolLayout", "wheel"), announce = false)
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

    /** 위 왼쪽: 갤러리·되돌리기·다시 / 위 오른쪽: 손떨림 보정·반전·더 보기 */
    private fun buildTopBar() {
        topLeft = glassBox()
        topLeft.addView(iconButton(R.drawable.ic_back, "갤러리로") { saveAndExit() })
        topLeft.addView(label(APP_NAME, 24f, 0xFFFFFFFF.toInt()).apply {
            typeface = logoTypeface(); includeFontPadding = false; setPadding(dp(2), 0, dp(8), 0)
        })
        nameLabel = label(meta.name, 13f, 0xFFFFFFFF.toInt()).apply { setPadding(0, 0, dp(14), 0); maxWidth = dp(260); setSingleLine() }
        topLeft.addView(nameLabel)
        undoBtn = iconButton(R.drawable.ic_undo, "되돌리기") { if (!repeatFired) cv.undo() }
        redoBtn = iconButton(R.drawable.ic_redo, "다시 하기") { if (!repeatFired) cv.redo() }
        holdRepeat(undoBtn) { cv.undo() }
        holdRepeat(redoBtn) { cv.redo() }
        root.addView(topLeft, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(16); topMargin = dp(16)
        })

        topRight = glassBox()
        stabChip = label("", 15f).apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(iconDrawable(R.drawable.ic_wave, C_ACTIVE), null, null, null)
            compoundDrawablePadding = dp(8)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(14), 0)
            background = ripple(null, roundBg(0xFFFFFFFF.toInt(), dp(22).toFloat()))
            contentDescription = "손떨림 보정"
            setOnClickListener { stabilizerDialog() }
        }
        topRight.addView(stabChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
        flipBtn = iconButton(R.drawable.ic_flip, "좌우 반전") {
            cv.flipped = !cv.flipped
            flipBtn.setActive(cv.flipped)
        }
        topRight.addView(flipBtn)
        moreBtn = iconButton(R.drawable.ic_more, "더 보기") { menu() }
        topRight.addView(moreBtn)
        root.addView(topRight, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            rightMargin = dp(16); topMargin = dp(16)
        })
    }

    private var repeatFired = false

    /** 버튼을 꾹 누르고 있으면 계속 반복 (되돌리기·다시 하기) */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun holdRepeat(v: View, action: () -> Unit) {
        val h = android.os.Handler(mainLooper)
        var delay = 300L
        val tick = object : Runnable {
            override fun run() {
                repeatFired = true
                action()
                v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                delay = maxOf(60L, (delay * 0.8f).toLong())
                h.postDelayed(this, delay)
            }
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { repeatFired = false; delay = 300L; h.postDelayed(tick, 450) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    h.removeCallbacks(tick)
                    if (repeatFired) v.post { repeatFired = false }
                }
            }
            false
        }
    }

    private fun updateStabChip() {
        if (this::stabChip.isInitialized) stabChip.text = "보정 ${(cv.stabilization * 100).toInt()}"
    }

    private fun stabilizerDialog() {
        val box = vbox(20)
        seekRow(box, "손떨림 보정", 100, (cv.stabilization * 100).toInt(), { "$it" }) { cv.stabilization = it / 100f; updateStabChip() }
        box.addView(label("숫자가 클수록 선이 매끄러워지지만 손을 늦게 따라와요. 연습에는 0~20이 좋아요.", 12f, C_TEXT2).apply { setPadding(0, dp(8), 0, 0) })
        AlertDialog.Builder(this).setTitle("손떨림 보정").setView(box)
            .setPositiveButton("닫기", null).setOnDismissListener { saveToolSettings() }.show()
    }

    /** 왼쪽 유리 막대: 크기·불투명도 슬라이더 */
    private fun buildLeftBar() {
        leftBar = glassBox(vertical = true, radius = 28, pad = 6)
        sizeSlider = VerticalSlider(this, "크기")
        sizeSlider.onChange = { v ->
            val size = sliderToSize(v)
            if (cv.tool == Tool.ERASER) cv.eraserSize = size else cv.brushSize = size
            sizeSlider.text = fmtSize(size)
            cv.showSizePreview(size)
        }
        sizeSlider.onValueTap = { sizeInput() }
        opacitySlider = VerticalSlider(this, "불투명")
        opacitySlider.onChange = { v ->
            val o = v.coerceIn(0.01f, 1f)
            if (cv.tool == Tool.ERASER) cv.eraserOpacity = o else cv.brushOpacity = o
            opacitySlider.text = "${(o * 100).toInt()}%"
        }
        opacitySlider.onValueTap = { opacityInput() }
        leftBar.addView(sizeSlider, LinearLayout.LayoutParams(dp(52), dp(190)))
        leftBar.addView(opacitySlider, LinearLayout.LayoutParams(dp(52), dp(170)).apply { topMargin = dp(4) })
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL)
        lp.leftMargin = dp(16)
        root.addView(leftBar, lp)
    }

    private val toolIcons = mapOf(
        Tool.BRUSH to R.drawable.ic_pen, Tool.ERASER to R.drawable.ic_erase, Tool.SELECT to R.drawable.ic_lasso,
        Tool.FILL to R.drawable.ic_fill, Tool.LASSO_FILL to R.drawable.ic_lassof, Tool.LASSO_ERASE to R.drawable.ic_lassoe,
        Tool.SHAPE to R.drawable.ic_shape, Tool.PICKER to R.drawable.ic_drop, Tool.VECTOR_EDIT to R.drawable.ic_vec,
        Tool.TEXT to R.drawable.ic_text,
    )
    private val toolNames = mapOf(
        Tool.BRUSH to "브러시", Tool.ERASER to "지우개", Tool.SELECT to "선택", Tool.FILL to "채우기",
        Tool.LASSO_FILL to "올가미 칠", Tool.LASSO_ERASE to "올가미 지움", Tool.SHAPE to "도형",
        Tool.PICKER to "스포이드", Tool.VECTOR_EDIT to "벡터 편집", Tool.TEXT to "텍스트",
    )
    private val gridTools = listOf(Tool.FILL, Tool.LASSO_FILL, Tool.LASSO_ERASE, Tool.SHAPE, Tool.PICKER, Tool.VECTOR_EDIT, Tool.TEXT)

    /** 아래 가운데 유리 도크: 브러시·지우개·선택·도구 전체 | 색·레이어 */
    private fun buildBottomBar() {
        dock = glassBox(radius = 36, pad = 6)
        dock.addView(undoBtn); dock.addView(redoBtn)
        dock.addView(vDivider(28))
        fun db(t: Tool) {
            val b = iconButton(toolIcons.getValue(t), toolNames.getValue(t), 56) {
                if (cv.tool == t) { if (t == Tool.BRUSH) openBrushPicker() else toolSettings(t) } else selectTool(t)
            }
            (b.layoutParams as LinearLayout.LayoutParams).setMargins(dp(2), 0, dp(2), 0)
            toolButtons[t] = b
            dock.addView(b)
        }
        db(Tool.BRUSH); db(Tool.ERASER); db(Tool.SELECT)
        gridBtn = iconButton(R.drawable.ic_grid, "도구", 56) { openToolGrid(it) }
        (gridBtn.layoutParams as LinearLayout.LayoutParams).setMargins(dp(2), 0, dp(2), 0)
        dock.addView(gridBtn)
        dock.addView(vDivider(28))
        val colorBtn = FrameLayout(this).apply {
            contentDescription = "색"
            background = ripple(null, ovalBg(0xFFFFFFFF.toInt()))
            setOnClickListener { openColor() }
        }
        colorDot = ColorDot(this)
        colorBtn.addView(colorDot, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER))
        dock.addView(colorBtn, LinearLayout.LayoutParams(dp(56), dp(56)).apply { setMargins(dp(2), 0, dp(2), 0) })
        val layersBtn = iconButton(R.drawable.ic_layers, "레이어", 56) { toggleLayers() }
        (layersBtn.layoutParams as LinearLayout.LayoutParams).setMargins(dp(2), 0, dp(2), 0)
        dock.addView(layersBtn)
        root.addView(dock, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(20)
        })
    }

    /** 도구 전체: 도크에 없는 도구와 기능 */
    private fun openToolGrid(anchor: View = gridBtn) {
        cv.finishShapeEdit()
        val tiles = mutableListOf<GlassGrid.Tile>()
        for (t in gridTools) tiles.add(GlassGrid.Tile(toolIcons.getValue(t), toolNames.getValue(t), cv.tool == t) {
            if (cv.tool == t) toolSettings(t) else selectTool(t)
        })
        tiles.add(GlassGrid.Tile(R.drawable.ic_sym, "대칭 자", cv.symmetry != Symmetry.NONE) { symmetryDialog() })
        tiles.add(GlassGrid.Tile(R.drawable.ic_guide, "안내선·투시", cv.guide != GuideType.NONE) { guideDialog() })
        tiles.add(GlassGrid.Tile(R.drawable.ic_move, "변형") { if (loaded) cv.beginTransform() })
        tiles.add(GlassGrid.Tile(R.drawable.ic_filter, "필터") { if (loaded) FilterUi.filterMenu(this, cv) })
        tiles.add(GlassGrid.Tile(R.drawable.ic_photo, "사진 넣기") { if (loaded) pickImport() })
        tiles.add(GlassGrid.Tile(R.drawable.ic_timer, "참고·타이머", refPanel != null) { toggleReference() })
        tiles.add(GlassGrid.Tile(R.drawable.ic_tune, "도구 설정") { toolSettings(cv.tool) })
        GlassGrid.show(anchor, "도구", tiles)
    }

    private val floatingScrolls = mutableListOf<HorizontalScrollView>()
    private lateinit var selBar: LinearLayout
    private lateinit var tfBar: LinearLayout

    private fun floatingBar(vararg items: Pair<String, () -> Unit>): LinearLayout {
        val bar = glassBox(radius = 26, pad = 6)
        for ((t, f) in items) {
            if (t.endsWith(":")) { bar.addView(label(t.dropLast(1), 14f, C_TEXT2).apply { setPadding(dp(10), 0, dp(6), 0) }); continue }
            bar.addView(toolButton(t) { f() })
        }
        bar.visibility = View.GONE
        val hs = HorizontalScrollView(this); hs.isHorizontalScrollBarEnabled = false; hs.addView(bar)
        hs.clipToPadding = false; hs.setPadding(dp(8), dp(4), dp(8), dp(4))
        floatingScrolls.add(hs)
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        lp.topMargin = dp(76)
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
            "좌우 뒤집기" to { cv.tfFlip(true) },
            "상하 뒤집기" to { cv.tfFlip(false) },
            "90° 돌리기" to { cv.tfRotate90() },
            "원래대로" to { cv.tfReset() },
            "✓ 적용" to { cv.applyTransform() },
            "✕ 취소" to { cv.cancelTransform() },
        )
        // 적용·취소 버튼 강조
        for (i in 0 until tfBar.childCount) (tfBar.getChildAt(i) as? Button)?.let { if (it.text == "✓ 적용") it.setActive(true) }

        // 도형 편집 막대 (빠른 도형·도형 도구)
        shapeBar = floatingBar(
            "도형:" to {},
            "종류 바꾸기" to { shapeKindMenu() },
            "반듯하게" to { cv.shapePerfect() },
            "채우기" to { cv.shapeToggleFill() },
            "✓ 완료" to { cv.finishShapeEdit() },
            "✕ 취소" to { cv.cancelShapeEdit() },
        )
        shapeLabel = shapeBar.getChildAt(0) as TextView
        for (i in 0 until shapeBar.childCount) (shapeBar.getChildAt(i) as? Button)?.let {
            when (it.text) { "✓ 완료" -> it.setActive(true); "종류 바꾸기" -> shapeKindBtn = it; "채우기" -> shapeFillBtn = it }
        }
        guideBar = floatingBar(
            "소실점(파란 점)을 끌어서 옮기세요:" to {},
            "✓ 완료" to { cv.guideEditing = false },
        )
        for (i in 0 until guideBar.childCount) (guideBar.getChildAt(i) as? Button)?.setActive(true)
    }

    private lateinit var shapeBar: LinearLayout
    private lateinit var shapeLabel: TextView
    private var shapeKindBtn: Button? = null
    private var shapeFillBtn: Button? = null
    private lateinit var guideBar: LinearLayout

    private fun shapeKindMenu() {
        val I = GlassMenu::Item
        val ic = R.drawable.ic_shape
        val cur = cv.shapeLabel()
        val items = listOf(
            I(ic, "직선", false, cur == "직선") { cv.shapeConvert(QKind.LINE) },
            I(ic, "호 (휘어진 선)", false, cur == "호") { cv.shapeConvert(QKind.ARC) },
            I(ic, "꺾은선", false, cur == "꺾은선") { cv.shapeConvert(QKind.POLYLINE) },
            I(ic, "원", false, cur == "원") { cv.shapeConvert(QKind.ELLIPSE, circle = true) },
            I(ic, "타원", false, cur == "타원") { cv.shapeConvert(QKind.ELLIPSE) },
            I(ic, "삼각형", false, cur == "삼각형") { cv.shapeConvert(QKind.TRIANGLE) },
            I(ic, "사각형", false, cur == "사각형") { cv.shapeConvert(QKind.QUAD) },
            I(ic, "오각형", false, cur == "5각형") { cv.shapeConvert(QKind.POLYGON, 5) },
            I(ic, "육각형", false, cur == "6각형") { cv.shapeConvert(QKind.POLYGON, 6) },
        )
        GlassMenu.show(shapeKindBtn ?: shapeBar, items, "도형 종류")
    }

    override fun onShapeEditChanged(active: Boolean) {
        if (!this::shapeBar.isInitialized) return
        shapeBar.visibility = if (active) View.VISIBLE else View.GONE
        if (active) {
            shapeLabel.text = cv.shapeLabel()
            shapeFillBtn?.visibility = if (cv.shapeCanFill()) View.VISIBLE else View.GONE
            shapeFillBtn?.setActive(cv.shapeFilled())
            if (!shapeTipShown) {
                shapeTipShown = true
                prefs.put("shapeTipShown", true)
                toast("손잡이를 끌어 모양을, 가운데를 끌어 위치를 바꿔요. 다른 곳에 그리면 확정돼요")
            }
        }
    }

    private var shapeTipShown = false

    override fun onGuideEditChanged(active: Boolean) {
        if (this::guideBar.isInitialized) guideBar.visibility = if (active) View.VISIBLE else View.GONE
    }

    // ---------- 엄지 바퀴 (디자인 F) ----------
    private lateinit var wheel: ToolWheel
    private lateinit var nameLabel: TextView
    private var toolLayout = "wheel"
    private var wheelCorner = ToolWheel.Corner.BOTTOM_RIGHT
    private var colorRing: ColorRing? = null
    private val recentColors = mutableListOf<Int>()

    private val slotDefs = listOf(
        ToolWheel.Slot("brush", R.drawable.ic_pen, "브러시"), ToolWheel.Slot("eraser", R.drawable.ic_erase, "지우개"),
        ToolWheel.Slot("select", R.drawable.ic_lasso, "선택"), ToolWheel.Slot("grid", R.drawable.ic_grid, "도구"),
        ToolWheel.Slot("layers", R.drawable.ic_layers, "레이어"), ToolWheel.Slot("picker", R.drawable.ic_drop, "스포이드"),
        ToolWheel.Slot("sym", R.drawable.ic_sym, "대칭 자"), ToolWheel.Slot("fill", R.drawable.ic_fill, "채우기"),
        ToolWheel.Slot("lassofill", R.drawable.ic_lassof, "올가미 칠"), ToolWheel.Slot("lassoerase", R.drawable.ic_lassoe, "올가미 지움"),
        ToolWheel.Slot("shape", R.drawable.ic_shape, "도형"), ToolWheel.Slot("text", R.drawable.ic_text, "텍스트"),
        ToolWheel.Slot("vector", R.drawable.ic_vec, "벡터 편집"), ToolWheel.Slot("transform", R.drawable.ic_move, "변형"),
        ToolWheel.Slot("filter", R.drawable.ic_filter, "필터"), ToolWheel.Slot("photo", R.drawable.ic_photo, "사진 넣기"),
        ToolWheel.Slot("ref", R.drawable.ic_timer, "참고·타이머"), ToolWheel.Slot("guide", R.drawable.ic_guide, "안내선·투시"),
    )
    private val slotTools = mapOf(
        "brush" to Tool.BRUSH, "eraser" to Tool.ERASER, "select" to Tool.SELECT, "picker" to Tool.PICKER, "fill" to Tool.FILL,
        "lassofill" to Tool.LASSO_FILL, "lassoerase" to Tool.LASSO_ERASE, "shape" to Tool.SHAPE, "text" to Tool.TEXT, "vector" to Tool.VECTOR_EDIT,
    )
    private val defaultSlots = listOf("brush", "eraser", "select", "grid", "layers", "picker", "sym", "fill")

    private val tintListener: () -> Unit = {
        cv.invalidate()
        if (this::wheel.isInitialized) refreshWheel()
        for ((k, b) in toolButtons) b.setActive(k == cv.tool)
        if (this::gridBtn.isInitialized) gridBtn.setActive(cv.tool in gridTools)
        if (this::flipBtn.isInitialized) flipBtn.setActive(cv.flipped)
        if (this::stabChip.isInitialized) stabChip.setCompoundDrawablesRelativeWithIntrinsicBounds(iconDrawable(R.drawable.ic_wave, C_ACTIVE), null, null, null)
        sizeSlider.invalidate(); opacitySlider.invalidate()
    }

    private fun loadSlots(): List<ToolWheel.Slot> {
        val ids = prefs.str("wheelSlots", "").split(',').filter { id -> slotDefs.any { it.id == id } }
        val use = if (ids.size == 8) ids else defaultSlots
        return use.map { id -> slotDefs.first { it.id == id } }
    }

    private fun buildWheel() {
        wheel = ToolWheel(this)
        wheel.setSlots(loadSlots())
        wheel.onSlot = { s, v -> slotAction(s.id, v) }
        wheel.onSlotLong = { i, v -> slotChooser(i, v) }
        wheel.onColor = { openColorRing() }
        wheel.onColorLong = { openColor() }
        wheel.onRecent = { i -> recentColors.getOrNull(i)?.let { setColorFromUser(it) } }
        wheel.onMoved = { c ->
            if (c == null) setToolLayout("bar")
            else { wheelCorner = c; prefs.put("wheelCorner", c.name); positionWheel() }
        }
        wheel.undoBtn.setOnClickListener { if (!repeatFired) cv.undo() }
        wheel.redoBtn.setOnClickListener { if (!repeatFired) cv.redo() }
        holdRepeat(wheel.undoBtn) { cv.undo() }
        holdRepeat(wheel.redoBtn) { cv.redo() }
        wheelCorner = try { ToolWheel.Corner.valueOf(prefs.str("wheelCorner", "BOTTOM_RIGHT")) } catch (e: Exception) { ToolWheel.Corner.BOTTOM_RIGHT }
        try {
            val arr = org.json.JSONArray(prefs.str("recentColors", "[]"))
            for (i in 0 until arr.length()) recentColors.add(arr.getInt(i))
        } catch (_: Exception) {}
        if (recentColors.isEmpty()) recentColors.addAll(listOf(0xFF2A2A30.toInt(), 0xFFC9D2DE.toInt(), 0xFFFFE3CF.toInt(), 0xFFF4B183.toInt(), 0xFF3B4A6B.toInt(), 0xFF7C5CFF.toInt()))
        wheel.setRecent(recentColors)
        root.addView(wheel, FrameLayout.LayoutParams(wheel.sizePx, wheel.sizePx))
        positionWheel()
    }

    private fun positionWheel() {
        val off = dp(168) - wheel.sizePx / 2
        val right = wheelCorner == ToolWheel.Corner.BOTTOM_RIGHT
        val lp = FrameLayout.LayoutParams(wheel.sizePx, wheel.sizePx, Gravity.BOTTOM or (if (right) Gravity.END else Gravity.START))
        lp.bottomMargin = off
        if (right) lp.rightMargin = off else lp.leftMargin = off
        wheel.layoutParams = lp
        wheel.corner = wheelCorner
        positionSideBars()
    }

    private fun setToolLayout(mode: String, announce: Boolean = true) {
        toolLayout = if (mode == "bar") "bar" else "wheel"
        prefs.put("toolLayout", toolLayout)
        if (!uiHidden) {
            wheel.visibility = if (toolLayout == "wheel") View.VISIBLE else View.GONE
            dock.visibility = if (toolLayout == "bar") View.VISIBLE else View.GONE
        }
        positionSideBars()
        if (announce) toast(if (toolLayout == "bar") "아래 막대로 바꿨어요 (더 보기 메뉴에서 바퀴로 돌아갈 수 있어요)" else "엄지 바퀴로 바꿨어요. 바퀴 판을 끌면 왼쪽·오른쪽으로 옮겨져요")
    }

    /** 바퀴 위치에 맞춰 슬라이더·레이어 창·애니메이션 막대가 겹치지 않게 */
    private fun positionSideBars() {
        if (!this::wheel.isInitialized || !this::layersPanel.isInitialized) return
        val isWheel = toolLayout == "wheel"
        val right = wheelCorner == ToolWheel.Corner.BOTTOM_RIGHT
        (leftBar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            if (isWheel && !right) { lp.gravity = Gravity.START or Gravity.TOP; lp.topMargin = dp(84) }
            else { lp.gravity = Gravity.START or Gravity.CENTER_VERTICAL; lp.topMargin = 0 }
            leftBar.layoutParams = lp
        }
        (layersPanel.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.bottomMargin = when { !isWheel -> dp(104); right -> dp(340); else -> dp(24) }
            layersPanel.layoutParams = lp
        }
        (animBar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.bottomMargin = if (isWheel) dp(24) else dp(104)
            lp.leftMargin = if (isWheel && !right) dp(350) else dp(88)
            lp.rightMargin = if (isWheel && right) dp(350) else dp(20)
            animBar.layoutParams = lp
        }
    }

    private fun toolTap(t: Tool) {
        if (cv.tool == t) { if (t == Tool.BRUSH) openBrushPicker() else toolSettings(t) } else selectTool(t)
    }

    private fun slotAction(id: String, v: View) {
        slotTools[id]?.let { toolTap(it); return }
        when (id) {
            "grid" -> openToolGrid(v)
            "layers" -> toggleLayers()
            "sym" -> symmetryDialog()
            "guide" -> guideDialog()
            "transform" -> if (loaded) cv.beginTransform()
            "filter" -> if (loaded) FilterUi.filterMenu(this, cv)
            "photo" -> if (loaded) pickImport()
            "ref" -> toggleReference()
        }
        refreshWheel()
    }

    /** 칸을 길게 누르면: 이 칸에 둘 도구 고르기 */
    private fun slotChooser(index: Int, anchor: View) {
        val cur = loadSlots().map { it.id }.toMutableList()
        val items = slotDefs.map { d ->
            GlassMenu.Item(d.icon, d.label, false, cur[index] == d.id) {
                val other = cur.indexOf(d.id)
                if (other >= 0) cur[other] = cur[index]
                cur[index] = d.id
                prefs.put("wheelSlots", cur.joinToString(","))
                wheel.setSlots(loadSlots())
                refreshWheel()
                toast("바퀴 칸을 '${d.label}'(으)로 바꿨어요")
            }
        }
        GlassMenu.show(anchor, items, "이 칸에 둘 도구")
    }

    private fun refreshWheel() {
        if (!this::wheel.isInitialized) return
        val ids = HashSet<String>()
        slotTools.entries.firstOrNull { it.value == cv.tool }?.let { ids.add(it.key) }
        val slotIds = loadSlots().map { it.id }
        if (ids.none { it in slotIds }) ids.add("grid")   // 바퀴에 없는 도구를 쓰는 중이면 '도구' 칸을 표시
        if (this::layersPanel.isInitialized && layersPanel.visibility == View.VISIBLE) ids.add("layers")
        if (cv.symmetry != Symmetry.NONE) ids.add("sym")
        if (cv.guide != GuideType.NONE) ids.add("guide")
        if (refPanel != null) ids.add("ref")
        wheel.setActive(ids)
        wheel.setColor(cv.color)
        val eraser = cv.tool == Tool.ERASER
        wheel.setLabel(if (eraser) "지우개 ${fmtSize(cv.eraserSize)}" else "${cv.brushType.label} ${fmtSize(cv.brushSize)}")
    }

    private fun pushRecent(c: Int) {
        val cc = c or 0xFF000000.toInt()
        recentColors.remove(cc); recentColors.add(0, cc)
        while (recentColors.size > 6) recentColors.removeAt(recentColors.size - 1)
        prefs.put("recentColors", org.json.JSONArray(recentColors).toString())
        if (this::wheel.isInitialized) wheel.setRecent(recentColors)
    }

    private fun setColorFromUser(c: Int) {
        cv.color = c
        if (cv.tool == Tool.PICKER || cv.tool == Tool.ERASER) selectTool(Tool.BRUSH)
        syncSliders()
        pushRecent(c)
        saveToolSettings()
    }

    private fun openColorRing() {
        if (colorRing != null) return
        cv.finishShapeEdit()
        val cx = wheel.left + wheel.width / 2f
        val cy = wheel.top + wheel.height / 2f
        val ring = ColorRing(this, cx, cy, cv.color, recentColors,
            onLive = { c -> cv.color = c; syncSliders() },
            onDone = { c -> colorRing = null; setColorFromUser(c) },
            onMore = { colorRing = null; openColor() })
        colorRing = ring
        root.addView(ring, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    // ---------- 화면 정리 (네 손가락 톡) ----------
    private var uiHidden = false
    private var showUiDot: View? = null

    override fun onToggleUi() = setUiHidden(!uiHidden)

    private fun setUiHidden(hide: Boolean) {
        uiHidden = hide
        val vis = if (hide) View.GONE else View.VISIBLE
        for (v in listOf<View>(topLeft, topRight, leftBar)) v.visibility = vis
        dock.visibility = if (!hide && toolLayout == "bar") View.VISIBLE else View.GONE
        wheel.visibility = if (!hide && toolLayout == "wheel") View.VISIBLE else View.GONE
        if (hide && layersPanel.visibility == View.VISIBLE) toggleLayers()
        if (hide) {
            val dot = iconButton(R.drawable.ic_hide, "도구 보이기", 40) { setUiHidden(false) }
            dot.alpha = 0.45f
            dot.background = ovalBg(0x66000000)
            root.addView(dot, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.START).apply { leftMargin = dp(12); topMargin = dp(12) })
            showUiDot = dot
            toast("네 손가락으로 한 번 더 톡 하면 도구가 다시 보여요")
        } else {
            showUiDot?.let { root.removeView(it) }; showUiDot = null
        }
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
        vectorBar = glassBox(radius = 26, pad = 6)
        vectorCount = label("선을 눌러 선택", 14f, C_TEXT2)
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
        lp.topMargin = dp(80)
        root.addView(vectorBar, lp)
    }

    fun artName(): String = meta.name

    private fun openBrushPicker() {
        BrushUi.picker(this, cv.brushType, cv.color) { setBrush(it) }
    }

    private var perBrushSize = true

    /** 브러시마다 크기·불투명도 기억 (id → "크기,불투명도") */
    private fun brushMem(): org.json.JSONObject = try { org.json.JSONObject(prefs.str("brushSizes", "{}")) } catch (e: Exception) { org.json.JSONObject() }

    private fun setBrush(b: BrushType) {
        if (perBrushSize && b.id != cv.brushType.id) {
            val m = brushMem()
            m.put(cv.brushType.id, "${cv.brushSize},${cv.brushOpacity}")
            m.optString(b.id, "").split(',').let { parts ->
                val sz = parts.getOrNull(0)?.toFloatOrNull(); val op = parts.getOrNull(1)?.toFloatOrNull()
                if (sz != null) cv.brushSize = sz
                if (op != null) cv.brushOpacity = op
            }
            prefs.put("brushSizes", m.toString())
        }
        cv.brushType = b
        syncSliders()
        if (cv.tool != Tool.BRUSH) selectTool(Tool.BRUSH)
        saveToolSettings()
        toast("브러시: ${b.label}")
    }

    private fun updateAnimUi() {
        val on = cv.doc.anim.enabled
        animBar.visibility = if (on) View.VISIBLE else View.GONE
        cv.fitInsets.bottom = dp(if (on) 230 else 16)
        positionSideBars()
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
        if (this::gridBtn.isInitialized) {
            val inGrid = t in gridTools
            gridBtn.setImageDrawable(iconDrawable(if (inGrid) toolIcons.getValue(t) else R.drawable.ic_grid))
            gridBtn.setActive(inGrid)
            gridBtn.tooltipText = if (inGrid) "도구 (${toolNames[t]})" else "도구"
        }
        if (this::vectorBar.isInitialized) vectorBar.visibility = if (t == Tool.VECTOR_EDIT) View.VISIBLE else View.GONE
        syncSliders()
        prefs.put("tool", t.name)
        refreshWheel()
    }

    private fun syncSliders() {
        val eraser = cv.tool == Tool.ERASER
        val size = if (eraser) cv.eraserSize else cv.brushSize
        val op = if (eraser) cv.eraserOpacity else cv.brushOpacity
        sizeSlider.value = sizeToSlider(size); sizeSlider.text = fmtSize(size)
        Tint.set(cv.color)
        refreshWheel()
        opacitySlider.value = op; opacitySlider.text = "${(op * 100).toInt()}%"
        colorDot.color = cv.color
        updateStabChip()
    }

    /** 크기 숫자로 입력 (px) */
    private fun sizeInput() {
        val eraser = cv.tool == Tool.ERASER
        val cur = if (eraser) cv.eraserSize else cv.brushSize
        fun apply(v: Float) {
            if (eraser) cv.eraserSize = v else cv.brushSize = v
            syncSliders(); cv.showSizePreview(v)
        }
        NumberInput.show(this, if (eraser) "지우개 크기" else "브러시 크기", "px", cur, 0.5f, 400f, 1,
            listOf(1f, 2f, 3f, 5f, 8f, 12f, 20f, 30f, 50f, 100f), favKey = if (eraser) "favEraserSizes" else "favBrushSizes",
            onLive = { apply(it) }) { apply(it); saveToolSettings() }
    }

    /** 불투명도 숫자로 입력 (%) */
    private fun opacityInput() {
        val eraser = cv.tool == Tool.ERASER
        val cur = (if (eraser) cv.eraserOpacity else cv.brushOpacity) * 100f
        fun apply(v: Float) {
            val o = (v / 100f).coerceIn(0.01f, 1f)
            if (eraser) cv.eraserOpacity = o else cv.brushOpacity = o
            syncSliders()
        }
        NumberInput.show(this, if (eraser) "지우개 진하기" else "브러시 불투명도", "%", cur, 1f, 100f, 0,
            listOf(10f, 25f, 50f, 75f, 100f), favKey = "favOpacities", onLive = { apply(it) }) { apply(it); saveToolSettings() }
    }

    private fun pressureDialog() {
        PressureUi.show(this, cv) { saveToolSettings(); toast("필압 세기 ${(cv.pressureStrength * 100).toInt()}") }
    }

    private fun openColor() {
        ColorDialog.show(this, cv.color) { c -> setColorFromUser(c) }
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
                val qrow = hbox()
                qrow.addView(toolButton("크기 ${fmtSize(cv.brushSize)}px 입력") { sizeInput() })
                qrow.addView(toolButton("불투명도 ${(cv.brushOpacity * 100).toInt()}% 입력") { opacityInput() })
                qrow.addView(toolButton("필압 설정 (세기 ${(cv.pressureStrength * 100).toInt()})") { pressureDialog() })
                box.addView(qrow)
                seekRow(box, "손떨림 보정", 100, (cv.stabilization * 100).toInt(), { "$it" }) { cv.stabilization = it / 100f; updateStabChip() }
                checkRow(box, "필압으로 굵기 조절", cv.pressureSize) { cv.pressureSize = it }
                checkRow(box, "필압으로 진하기 조절", cv.pressureOpacity) { cv.pressureOpacity = it }
                checkRow(box, "S펜으로만 그리기 (손가락은 화면 이동)", cv.stylusOnly) { cv.stylusOnly = it }
                checkRow(box, "펜을 가만히 누르고 있으면 스포이드", cv.holdToPick) { cv.holdToPick = it }
                checkRow(box, "선을 그리고 펜을 멈추면 반듯한 도형으로 (빠른 도형)", cv.quickShape) { cv.quickShape = it }
                seekRow(box, "빠른 도형: 멈추는 시간", 90, ((cv.quickShapeDelay - 300) / 10).toInt(), { "${(it * 10 + 300) / 1000f}초" }) { cv.quickShapeDelay = 300L + it * 10L }
                seekRow(box, "선 시작 가늘게", 100, (cv.taperStart * 100).toInt(), { if (it == 0) "끔" else "$it" }) { cv.taperStart = it / 100f }
                seekRow(box, "선 끝 가늘게", 100, (cv.taperEnd * 100).toInt(), { if (it == 0) "끔" else "$it" }) { cv.taperEnd = it / 100f }
                checkRow(box, "브러시마다 크기·불투명도 따로 기억", perBrushSize) { perBrushSize = it; prefs.put("perBrushSize", it) }
                box.addView(label("팁: 왼쪽 슬라이더 아래 숫자를 누르면 직접 입력할 수 있어요. 손떨림 보정은 0~20이 연습에 좋아요. S펜 옆 버튼을 누른 채 그리면 지우개가 돼요.", 12f, C_TEXT2))
            }
            Tool.ERASER -> {
                title = "지우개 설정"
                val qrow = hbox()
                qrow.addView(toolButton("크기 ${fmtSize(cv.eraserSize)}px 입력") { sizeInput() })
                qrow.addView(toolButton("진하기 ${(cv.eraserOpacity * 100).toInt()}% 입력") { opacityInput() })
                box.addView(qrow)
                checkRow(box, "부드러운 가장자리", cv.eraserSoft) { cv.eraserSoft = it }
                checkRow(box, "필압으로 굵기 조절", cv.pressureSize) { cv.pressureSize = it }
            }
            Tool.FILL -> {
                title = "채우기 설정"
                seekRow(box, "허용 범위", 100, cv.fillTolerance, { "$it" }) { cv.fillTolerance = it }
                checkRow(box, "모든 레이어를 보고 채우기 (선화 레이어가 따로 있을 때)", cv.fillReferenceAll) { cv.fillReferenceAll = it }
                seekRow(box, "틈 메우기", 20, cv.fillGapClose, { if (it == 0) "끔" else "${it}px" }) { cv.fillGapClose = it }
                box.addView(label("틈 메우기: 선이 살짝 끊겨 있어도 그 틈을 막고 안쪽만 칠해요. 칠이 새어 나가면 숫자를 올리세요.", 12f, C_TEXT2))
                box.addView(label("채움 진하기는 왼쪽 불투명 슬라이더를 따라요.", 12f, C_TEXT2))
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
                box.addView(label("테두리는 지금 브러시 종류와 크기로 그려져요. 그린 뒤 손잡이로 모양·위치·회전을 고치고, 위쪽 막대에서 종류를 바꾸거나 반듯하게 맞출 수 있어요.", 11f, C_TEXT2))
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
                seekRow(box, "자동 선택 허용 범위", 100, cv.wandTolerance, { "$it" }) { cv.wandTolerance = it }
                box.addView(label("자동 선택: 누른 곳과 비슷한 색으로 이어진 곳을 한 번에 골라요. '모든 레이어를 보고 채우기' 설정을 같이 따라요.", 12f, C_TEXT2))
                box.addView(label("선택 영역이 있으면 브러시·채우기가 그 안에만 칠해져요.\n위쪽에 뜨는 막대에서 변형(이동·크기·회전)·지우기·복사를 할 수 있어요. 빈 곳을 짧게 누르면 선택이 풀려요.", 12f, C_TEXT2))
            }
            Tool.TEXT -> {
                title = "텍스트"
                box.addView(label("캔버스에서 글자를 넣을 자리를 누르세요. 글자는 새 텍스트 레이어로 들어가고,\n위치·크기·회전은 도구 → 변형, 글자 수정은 레이어 창의 '텍스트 편집'으로 해요."))
            }
            Tool.VECTOR_EDIT -> {
                title = "벡터 편집"
                box.addView(label("벡터 레이어(레이어 창 → + 벡터)에 그린 선은 나중에 하나씩 고칠 수 있어요.\n\n" +
                    "• 선을 누르면 선택, 끌면 이동\n• 위쪽에 뜨는 막대에서 삭제·색/굵기 바꾸기·크기 조절\n" +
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
        box.addView(label("대칭 자는 브러시·지우개에 적용되고, 캔버스 가운데를 기준으로 해요.", 11f, C_TEXT2))
        AlertDialog.Builder(this).setTitle("대칭 자").setView(box).setPositiveButton("닫기", null).setOnDismissListener { refreshWheel() }.show()
    }

    private fun toggleLayers() {
        cv.finishShapeEdit()
        if (layersPanel.visibility == View.VISIBLE) layersPanel.visibility = View.GONE
        else { layersPanel.visibility = View.VISIBLE; layersPanel.refresh() }
        refreshWheel()
        // 위에 뜨는 막대가 레이어 창에 가리지 않게 왼쪽으로 비켜 줌
        val shift = if (layersPanel.visibility == View.VISIBLE) dp(350) else 0
        for (v in floatingScrolls + listOf<View>(vectorBar)) {
            if (v.parent !== root) continue
            val lp = v.layoutParams as FrameLayout.LayoutParams
            lp.rightMargin = shift; lp.leftMargin = if (shift > 0) dp(88) else 0
            v.layoutParams = lp
        }
    }

    private fun guideDialog() {
        val box = vbox(20)
        val group = android.widget.RadioGroup(this)
        GuideType.values().forEachIndexed { i, g ->
            val rb = android.widget.RadioButton(this)
            rb.text = g.label; rb.id = 7000 + i; rb.setTextColor(C_TEXT)
            group.addView(rb)
        }
        group.check(7000 + cv.guide.ordinal)
        group.setOnCheckedChangeListener { _, id -> cv.guide = GuideType.values()[id - 7000] }
        box.addView(group)
        seekRow(box, "격자 간격", 390, (cv.guideSize - 10).toInt().coerceIn(0, 390), { "${it + 10}px" }) { cv.guideSize = it + 10f; cv.invalidate() }
        checkRow(box, "그리기 보조: 선을 안내선 방향으로 곧게", cv.guideAssist) { cv.guideAssist = it }
        val row = hbox()
        row.addView(toolButton("소실점 옮기기") {
            if (cv.guide != GuideType.PERSP1 && cv.guide != GuideType.PERSP2) cv.guide = GuideType.PERSP2
            cv.guideEditing = true
            dlg?.dismiss()
        })
        box.addView(row)
        box.addView(label("그리기 보조를 켜면 선을 긋기 시작한 방향과 가장 가까운 안내선(가로·세로·소실점 쪽)으로 곧게 그려져요. 투시는 소실점이 캔버스 밖에 있어도 돼요 (화면을 줄이면 보여요).", 12f, C_TEXT2))
        val scroll = android.widget.ScrollView(this); scroll.addView(box)
        dlg = AlertDialog.Builder(this).setTitle("안내선·투시 자").setView(scroll)
            .setPositiveButton("닫기", null).setOnDismissListener { saveToolSettings(); dlg = null; refreshWheel() }.show()
    }

    private var dlg: AlertDialog? = null

    private fun toggleReference() {
        val p = refPanel
        if (p != null) {
            p.stop(); root.removeView(p); refPanel = null
            refreshWheel()
            return
        }
        val np = ReferencePanel(this, onPickImages = { pickImages() }, onClose = {
            refPanel?.let { root.removeView(it) }; refPanel = null
        })
        val lp = FrameLayout.LayoutParams(dp(340), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
        lp.topMargin = dp(60); lp.rightMargin = dp(12)
        root.addView(np, lp)
        refPanel = np
        refreshWheel()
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
        cv.finishShapeEdit()
        val I = GlassMenu::Item
        val items = listOf(
            I(R.drawable.ic_fit, "화면 맞춤", false, false) { cv.fitToView() },
            I(R.drawable.ic_hide, "도구 숨기기 (네 손가락 톡)", false, false) { setUiHidden(true) },
            I(R.drawable.ic_grid, if (toolLayout == "wheel") "도구 배치: 아래 막대로 바꾸기" else "도구 배치: 엄지 바퀴로 바꾸기", false, false) {
                setToolLayout(if (toolLayout == "wheel") "bar" else "wheel")
            },
            I(R.drawable.ic_save, "저장", false, false) { save { toast("저장했어요") } },
            I(R.drawable.ic_share, "내보내기", false, false) { exportDialog() },
            I(R.drawable.ic_edit, "그림 이름 바꾸기", false, false) { ColorDialog.askText(this, "그림 이름", meta.name) { meta.name = it; modified = true; nameLabel.text = it } },
            I(R.drawable.ic_adjust, "캔버스 배경색 바꾸기", false, false) { ColorDialog.show(this, cv.doc.bgColor, "캔버스 배경색") { cv.setBackground(it) } },
            I(R.drawable.ic_pen, "S펜으로만 그리기", false, cv.stylusOnly) { cv.stylusOnly = !cv.stylusOnly; saveToolSettings() },
            I(R.drawable.ic_wave, "필압 설정 (세기 ${(cv.pressureStrength * 100).toInt()})", false, false) { pressureDialog() },
            I(R.drawable.ic_drop, "펜을 길게 누르면 스포이드", false, cv.holdToPick) { cv.holdToPick = !cv.holdToPick; saveToolSettings() },
            I(R.drawable.ic_shape, "그리고 멈추면 도형 (빠른 도형)", false, cv.quickShape) {
                cv.quickShape = !cv.quickShape; saveToolSettings()
                toast(if (cv.quickShape) "선을 그리고 펜을 잠깐 멈추면 반듯한 도형이 돼요" else "빠른 도형을 껐어요")
            },
            I(R.drawable.ic_guide, "안내선·투시 자", false, cv.guide != GuideType.NONE) { guideDialog() },
            I(R.drawable.ic_undo, "볼륨 버튼: 아래=되돌리기, 위=다시", false, volumeKeys) {
                volumeKeys = !volumeKeys; prefs.put("volumeKeys", volumeKeys)
                toast(if (volumeKeys) "볼륨 버튼으로 되돌리기·다시 하기를 켰어요" else "볼륨 버튼을 원래대로 돌렸어요")
            },
            I(R.drawable.ic_rotate, "화면 확대·회전 초기화", false, false) { cv.flipped = false; flipBtn.setActive(false); cv.fitToView() },
            I(R.drawable.ic_film, if (cv.doc.anim.enabled) "애니메이션 모드 끄기" else "애니메이션 모드 켜기 (레이어 = 프레임)", false, cv.doc.anim.enabled) {
                cv.setAnimation(!cv.doc.anim.enabled)
                updateAnimUi()
                cv.fitToView()
                if (cv.doc.anim.enabled) toast("애니메이션 모드: 레이어 하나가 프레임 하나예요")
            },
            I(R.drawable.ic_timer, "타임랩스 기록 (${Timelapse.count(this, meta.id)}장)", false, meta.timelapse) {
                meta.timelapse = !meta.timelapse; modified = true
                toast(if (meta.timelapse) "타임랩스 기록을 켰어요" else "타임랩스 기록을 껐어요")
            },
            I(R.drawable.ic_film, "타임랩스 영상 만들기 (MP4)", false, false) {
                toast("타임랩스 영상을 만드는 중… (길면 1분 정도 걸려요)")
                Thread {
                    val ok = try { Timelapse.export(this, meta.id, meta.name) != null } catch (e: Throwable) { false }
                    runOnUiThread { toast(if (ok) "Movies/$APP_NAME 폴더에 저장했어요" else "기록된 장면이 없어요") }
                }.start()
            },
            I(R.drawable.ic_trash, "타임랩스 기록 지우기", true, false) {
                AlertDialog.Builder(this).setMessage("이 그림의 타임랩스 기록을 지울까요?")
                    .setPositiveButton("지우기") { _, _ -> Timelapse.clear(this, meta.id); toast("지웠어요") }
                    .setNegativeButton("취소", null).show()
            },
            I(R.drawable.ic_keyboard, "키보드 단축키 설정", false, false) { Shortcuts.settingsDialog(this) { shortcutMap = Shortcuts.load(this) } },
            I(R.drawable.ic_book, "제스처·단축키 안내", false, false) { helpDialog() },
        )
        GlassMenu.show(moreBtn, items)
    }

    private fun helpDialog() {
        val msg = """
            [손가락 제스처]
            • 두 손가락 벌리기/돌리기/끌기: 확대·회전·이동 (0도 근처에서 자동으로 바로 맞춰짐)
            • 두 손가락 톡: 실행 취소
            • 세 손가락 톡: 다시 실행
            • 두 손가락을 대고 가만히 있기: 계속 되돌리기 (점점 빨라짐)
            • 네 손가락 톡: 도구 숨기기/보이기 (그림만 크게 보기)
            • S펜만 그리기가 켜져 있으면 한 손가락은 화면 이동

            [엄지 바퀴]
            • 바퀴 칸을 누르면 그 도구, 선택된 칸을 한 번 더 누르면 설정
            • 칸을 길게 누르면 그 칸에 둘 도구를 바꿀 수 있어요
            • 바퀴 가운데 색 = 색 고리 (길게 누르면 자세한 색 창), 바퀴 밖 점 = 최근 색
            • 바퀴 판을 끌어서 왼쪽 아래 ↔ 오른쪽 아래로 옮기고, 아래 가운데에 놓으면 막대로 바뀌어요
            • 유리 막대들은 지금 고른 색으로 물들어요

            [S펜]
            • 옆 버튼을 누른 채 그리기: 지우개
            • 화면 위에 펜을 띄우면 브러시 크기 원이 보여요
            • 펜을 한 자리에 0.6초 가만히 누르고 있으면 그 자리 색을 골라요 (끌 수 있어요)
            • 필압 세기는 브러시 설정 또는 더 보기 → 필압 설정에서 시험 칸에 그어 보며 맞출 수 있어요

            [빠른 도형]
            • 선·원·사각형을 대충 그리고 펜을 떼지 말고 잠깐 멈추면 반듯한 도형이 돼요
            • 그대로 펜을 움직이면 크기·회전(선은 끝점) 조절, 다른 손가락을 화면에 대면 정원·정사각형처럼 반듯하게
            • 펜을 떼면 손잡이가 나와요: 손잡이 = 모양, 가운데 = 이동, 위쪽 파란 점 = 회전
            • 위쪽 막대에서 종류 바꾸기·반듯하게·채우기·완료·취소. 다른 곳에 그리면 자동으로 확정돼요
            • 도형 도구로 그린 직선·사각형·타원도 똑같이 고칠 수 있어요

            [더 많은 도구]
            • 스포이드는 링으로 위쪽 = 새 색, 아래쪽 = 원래 색을 보여 줘요 (길게 눌러 스포이드도 끌면서 고르기)
            • 선택 → 자동 선택: 누른 곳과 같은 색 영역을 한 번에 선택
            • 채우기 설정 → 틈 메우기: 선이 조금 끊겨 있어도 새지 않게 칠해요
            • 브러시 설정 → 선 시작/끝 가늘게: 손을 떼면 선 양 끝이 붓처럼 가늘어져요
            • 도구 → 안내선·투시: 격자, 등각, 1점·2점 투시 + 그리기 보조(곧은 선)

            [크기·불투명도]
            • 왼쪽 슬라이더를 끄는 동안 화면 가운데에 실제 굵기 원이 보여요
            • 슬라이더 아래 숫자를 누르면 숫자로 직접 입력, 자주 쓰는 값은 즐겨찾기에 저장
            • 브러시를 바꾸면 그 브러시에서 쓰던 크기·불투명도로 돌아가요

            [되돌리기]
            • 되돌리기·다시 버튼을 꾹 누르고 있으면 계속 되돌아가요 (점점 빨라짐)
            • 더 보기 메뉴에서 켜면 볼륨 아래 = 되돌리기, 볼륨 위 = 다시

            [도구]
            • 선택된 도구 버튼을 한 번 더 누르면 설정이 열려요 (브러시는 브러시 고르기 창)
            • 브러시 창에서 길게 누르면 편집, '내 브러시로 저장'으로 나만의 브러시를 만들 수 있어요

            [키보드 단축키 (블루투스 키보드)]
            • Ctrl+Z 실행 취소, Ctrl+Y 또는 Ctrl+Shift+Z 다시 실행, Ctrl+S 저장
            • B 브러시, E 지우개, G 채우기, I 스포이드, U 도형, V 벡터 편집
            • [ ] 크기, - = 불투명도, F 좌우 반전, 0 화면 맞춤, L 레이어 창
            • 애니메이션: 스페이스 재생, , . 이전/다음 프레임
            • 더 보기 메뉴 → '키보드 단축키 설정'에서 원하는 키로 바꿀 수 있어요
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
        cv.finishShapeEdit()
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
        cv.finishShapeEdit()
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
        Tint.removeListener(tintListener)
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
        cv.pressureStrength = prefs.float("pressureStrength", 0.5f)
        cv.holdToPick = prefs.bool("holdToPick", true)
        perBrushSize = prefs.bool("perBrushSize", true)
        volumeKeys = prefs.bool("volumeKeys", false)
        cv.stylusOnly = prefs.bool("stylusOnly", true)
        cv.color = prefs.int("color", 0xFF000000.toInt())
        Brushes.load(this)
        cv.brushType = Brushes.byId(prefs.str("brushType", "PEN")) ?: BrushType.PEN
        cv.fillTolerance = prefs.int("fillTolerance", 25)
        cv.fillReferenceAll = prefs.bool("fillRefAll2", true)
        cv.fillGapClose = prefs.int("fillGap", 0)
        cv.wandTolerance = prefs.int("wandTolerance", 25)
        cv.quickShape = prefs.bool("quickShape", true)
        cv.quickShapeDelay = prefs.int("quickShapeDelay", 550).toLong()
        cv.taperStart = prefs.float("taperStart", 0f)
        cv.taperEnd = prefs.float("taperEnd", 0f)
        cv.guideSize = prefs.float("guideSize", 120f)
        cv.guideAssist = prefs.bool("guideAssist", false)
        shapeTipShown = prefs.bool("shapeTipShown", false)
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
        prefs.put("pressureStrength", cv.pressureStrength)
        prefs.put("holdToPick", cv.holdToPick)
        prefs.put("stylusOnly", cv.stylusOnly)
        prefs.put("color", cv.color)
        prefs.put("brushType", cv.brushType.id)
        prefs.put("fillTolerance", cv.fillTolerance)
        prefs.put("fillRefAll2", cv.fillReferenceAll)
        prefs.put("fillGap", cv.fillGapClose)
        prefs.put("wandTolerance", cv.wandTolerance)
        prefs.put("quickShape", cv.quickShape)
        prefs.put("quickShapeDelay", cv.quickShapeDelay.toInt())
        prefs.put("taperStart", cv.taperStart)
        prefs.put("taperEnd", cv.taperEnd)
        prefs.put("guideSize", cv.guideSize)
        prefs.put("guideAssist", cv.guideAssist)
    }

    // =====================================================================
    // CanvasView.Listener
    // =====================================================================

    override fun onHistoryChanged() {
        undoBtn.setEnabledLook(cv.history.canUndo)
        redoBtn.setEnabledLook(cv.history.canRedo)
        if (this::wheel.isInitialized) {
            wheel.undoBtn.setEnabledLook(cv.history.canUndo)
            wheel.redoBtn.setEnabledLook(cv.history.canRedo)
        }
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
        // 스포이드로 고른 색은 손을 뗀 뒤 최근 색에 넣음
        root.removeCallbacks(pushPicked)
        root.postDelayed(pushPicked, 700)
    }

    private val pushPicked = Runnable { pushRecent(cv.color) }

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

    private var volumeKeys = false

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (volumeKeys && loaded && (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP)) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) cv.undo() else cv.redo()
            return true
        }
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
