package com.drawpractice.app

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

/** 오른쪽에 펼쳐지는 레이어 창 */
@SuppressLint("ViewConstructor")
class LayersPanel(context: Context, private val cv: CanvasView) : LinearLayout(context) {

    private val list = LinearLayout(context).apply { orientation = VERTICAL }
    private val opacityLabel = context.label("불투명도", 12f)
    private val opacity = SeekBar(context).apply { max = 100 }
    private val blendBtn = context.toolButton("표준") { pickBlend() }
    private val alphaLock = CheckBox(context).apply { text = "알파 잠금"; setTextColor(C_TEXT); textSize = 12f }
    private val clipping = CheckBox(context).apply { text = "클리핑"; setTextColor(C_TEXT); textSize = 12f }
    private var refreshing = false
    private var dragBefore: LayerProps? = null
    private val checker: Bitmap by lazy { makeChecker() }
    private val specialBtn = context.toolButton("조정 편집") { special() }
    private val textRasterBtn = context.toolButton("래스터화") { confirmRasterize("텍스트 레이어") }

    private val blendValue = context.label("", 14f, 0xFF64D2FF.toInt())
    private lateinit var moreBtn: android.widget.ImageButton

    init {
        orientation = VERTICAL
        glass(26)
        setPadding(context.dp(12), context.dp(12), context.dp(12), context.dp(12))
        isClickable = true

        // 머리: 제목 + 폴더 + 추가
        val head = context.hbox()
        head.setPadding(context.dp(6), 0, 0, context.dp(6))
        head.addView(context.label("레이어", 17f).apply { typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        head.addView(smallIcon(R.drawable.ic_folder, "새 폴더") { cv.addFolder() })
        head.addView(smallIcon(R.drawable.ic_plus, "레이어 추가", C_ACTIVE) { cv.addLayer() })
        addView(head)

        val scroll = ScrollView(context)
        scroll.isVerticalScrollBarEnabled = false
        scroll.addView(list)
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        addView(View(context).apply { setBackgroundColor(C_DIVIDER) }, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(1)).apply { setMargins(0, context.dp(6), 0, context.dp(6)) })

        // 선택한 레이어 설정
        val blendRow = context.hbox()
        blendRow.setPadding(context.dp(6), 0, context.dp(6), 0)
        blendRow.background = ripple(null, roundBg(0xFFFFFFFF.toInt(), context.dp(12).toFloat()))
        blendRow.contentDescription = "합성 모드"
        blendRow.addView(context.label("합성 모드", 14f), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        blendRow.addView(blendValue)
        blendRow.setOnClickListener { pickBlend() }
        addView(blendRow, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(40)))
        opacityLabel.setTextColor(C_TEXT)
        opacityLabel.textSize = 14f
        opacityLabel.setPadding(context.dp(6), context.dp(4), 0, 0)
        addView(opacityLabel)
        addView(opacity)
        val r2 = context.hbox()
        alphaLock.textSize = 13f; clipping.textSize = 13f
        r2.addView(alphaLock); r2.addView(clipping)
        addView(r2)

        opacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                opacityLabel.text = "불투명도 $p%"
                if (!fromUser || refreshing) return
                val l = cv.doc.current
                cv.previewProps(l, l.props().copy(opacity = p / 100f))
            }
            override fun onStartTrackingTouch(s: SeekBar?) { dragBefore = cv.doc.current.props() }
            override fun onStopTrackingTouch(s: SeekBar?) {
                val l = cv.doc.current
                val before = dragBefore ?: return
                cv.commitProps(l, before, l.props())
                dragBefore = null
            }
        })
        alphaLock.setOnCheckedChangeListener { _, b ->
            if (refreshing) return@setOnCheckedChangeListener
            val l = cv.doc.current
            cv.commitProps(l, l.props(), l.props().copy(alphaLock = b))
        }
        clipping.setOnCheckedChangeListener { _, b ->
            if (refreshing) return@setOnCheckedChangeListener
            val l = cv.doc.current
            cv.commitProps(l, l.props(), l.props().copy(clipping = b))
        }

        // 레이어 작업: 자주 쓰는 것은 아이콘, 나머지는 '더 보기'
        val ops = context.hbox()
        ops.setPadding(0, context.dp(4), 0, 0)
        fun op(res: Int, desc: String, tint: Int = C_TEXT, f: () -> Unit) {
            ops.addView(smallIcon(res, desc, 0, tint) { f() }, LayoutParams(0, context.dp(40), 1f))
        }
        op(R.drawable.ic_dup, "복제") { cv.duplicateLayer() }
        op(R.drawable.ic_up, "위로") { cv.moveLayer(true) }
        op(R.drawable.ic_down, "아래로") { cv.moveLayer(false) }
        op(R.drawable.ic_merge, "아래로 병합") { cv.mergeDown() }
        moreBtn = smallIcon(R.drawable.ic_more, "레이어 더 보기") { moreMenu() }
        ops.addView(moreBtn, LayoutParams(0, context.dp(40), 1f))
        op(R.drawable.ic_trash, "삭제", C_DANGER) { confirmDelete() }
        addView(ops)

        val special = context.hbox()
        special.addView(specialBtn); special.addView(textRasterBtn)
        addView(special)
        textRasterBtn.visibility = View.GONE
    }

    /** 작은 둥근 아이콘 버튼 (bg=0 이면 바탕 없음) */
    private fun smallIcon(res: Int, desc: String, bg: Int = C_FILL, tint: Int = C_TEXT, f: () -> Unit): android.widget.ImageButton =
        context.iconButton(res, desc, 40) { f() }.apply {
            setImageDrawable(context.iconDrawable(res, tint))
            if (bg != 0) background = ripple(ovalBg(bg), null)
            (layoutParams as LayoutParams).setMargins(context.dp(3), 0, context.dp(3), 0)
        }

    private fun moreMenu() {
        val act = context as? android.app.Activity
        val I = GlassMenu::Item
        GlassMenu.show(moreBtn, listOf(
            I(R.drawable.ic_edit, "이름 바꾸기", false, false) { rename() },
            I(R.drawable.ic_eraser_all, "비우기", false, false) { cv.clearLayer() },
            I(R.drawable.ic_mirror_layer, "좌우 뒤집기", false, false) { cv.flipLayerContent(true) },
            I(R.drawable.ic_vec, "+ 벡터 레이어", false, false) { cv.addVectorLayer() },
            I(R.drawable.ic_adjust, "+ 조정 레이어", false, false) { act?.let { FilterUi.newAdjustmentLayer(it, cv) } },
            I(R.drawable.ic_folder, "+ 폴더", false, false) { cv.addFolder() },
            I(R.drawable.ic_folder_in, "폴더에 넣기", false, false) { cv.moveIntoFolder() },
            I(R.drawable.ic_folder_out, "폴더에서 빼기", false, false) { cv.moveOutOfFolder() },
            I(R.drawable.ic_merge, "폴더 합치기", false, false) { cv.mergeFolder() },
        ), title = cv.doc.current.name, gravity = Gravity.START)
    }

    fun refresh() {
        if (visibility != View.VISIBLE) return
        refreshing = true
        list.removeAllViews()
        val doc = cv.doc
        // 위쪽 레이어가 목록 위에 오도록 역순
        for (i in doc.layers.indices.reversed()) {
            val l = doc.layers[i]
            if (l.parent?.collapsed == true) continue
            list.addView(row(l, l === doc.current))
        }
        val cur = doc.current
        opacity.progress = (cur.opacity * 100).toInt()
        opacityLabel.text = "불투명도 ${(cur.opacity * 100).toInt()}%"
        blendBtn.text = Blends.label(cur.blend)
        blendValue.text = Blends.label(cur.blend) + "  ›"
        alphaLock.isChecked = cur.alphaLock
        clipping.isChecked = cur.clipping
        specialBtn.visibility = if (cur.isAdjust || cur.isVector || cur.isText) View.VISIBLE else View.GONE
        specialBtn.text = when { cur.isAdjust -> "조정 편집"; cur.isText -> "텍스트 편집"; else -> "래스터화" }
        textRasterBtn.visibility = if (cur.isText) View.VISIBLE else View.GONE
        refreshing = false
    }

    /** 레이어 하나의 썸네일만 다시 그림 (획을 그은 뒤) */
    fun refreshCurrentThumb() {
        if (visibility != View.VISIBLE) return
        refresh()
    }

    private fun row(l: Layer, selected: Boolean): View {
        val r = context.hbox()
        r.setPadding(context.dp(8), context.dp(6), context.dp(6), context.dp(6))
        r.background = if (selected) ripple(roundBg(C_ACTIVE, context.dp(16).toFloat()), null)
            else ripple(null, roundBg(0xFFFFFFFF.toInt(), context.dp(16).toFloat()))
        val lp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = context.dp(2)
        r.layoutParams = lp
        val sub = if (selected) 0xFFD6E8FF.toInt() else C_TEXT2

        if (l.parent != null) r.addView(View(context), LayoutParams(context.dp(16), 1))
        if (l.clipping) r.addView(ImageView(context).apply { setImageDrawable(context.iconDrawable(R.drawable.ic_clip, 0xFF64D2FF.toInt())) },
            LayoutParams(context.dp(20), context.dp(20)).apply { rightMargin = context.dp(4) })

        if (l.isFolder) {
            val chev = ImageView(context).apply {
                setImageDrawable(context.iconDrawable(if (l.collapsed) R.drawable.ic_chev_r else R.drawable.ic_chev_d, sub))
                contentDescription = if (l.collapsed) "폴더 펼치기" else "폴더 접기"
                setOnClickListener { cv.toggleFolderCollapsed(l) }
                scaleType = ImageView.ScaleType.CENTER
            }
            r.addView(chev, LayoutParams(context.dp(28), context.dp(40)))
            r.addView(ImageView(context).apply { setImageDrawable(context.iconDrawable(R.drawable.ic_folder, C_FOLDER)); scaleType = ImageView.ScaleType.CENTER },
                LayoutParams(context.dp(32), context.dp(40)))
        } else if (l.isAdjust) {
            r.addView(ImageView(context).apply {
                setImageDrawable(context.iconDrawable(R.drawable.ic_adjust)); scaleType = ImageView.ScaleType.CENTER
                background = roundBg(C_FILL, context.dp(8).toFloat())
            }, LayoutParams(context.dp(52), context.dp(40)))
        } else {
            val iv = ImageView(context)
            iv.scaleType = ImageView.ScaleType.CENTER_CROP
            iv.setImageBitmap(withChecker(cv.layerThumb(l, context.dp(56))))
            iv.background = roundBg(0xFFFFFFFF.toInt(), context.dp(8).toFloat())
            iv.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            iv.clipToOutline = true
            r.addView(iv, LayoutParams(context.dp(52), context.dp(40)))
        }

        val texts = context.vbox(10)
        texts.addView(TextView(context).apply {
            text = l.name; setTextColor(C_TEXT); textSize = 14f; maxLines = 1
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        })
        texts.addView(TextView(context).apply {
            val kind = when {
                l.isFolder -> "폴더 · ${cv.childrenOf(l).size}개 · "
                l.isAdjust -> "조정: ${l.adjust?.type?.label} · "
                l.isVector -> "벡터 · "
                l.isText -> "텍스트 · "
                else -> ""
            }
            text = kind + "${Blends.label(l.blend)} · ${(l.opacity * 100).toInt()}%" + (if (l.alphaLock) " · 잠금" else "") + (if (l.clipping) " · 클리핑" else "")
            setTextColor(sub); textSize = 12f; maxLines = 1
        })
        r.addView(texts, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val eye = ImageView(context)
        eye.setImageDrawable(context.iconDrawable(if (l.visible) R.drawable.ic_eye else R.drawable.ic_eye_off, if (l.visible) (if (selected) C_TEXT else C_TEXT2) else C_DISABLED))
        eye.scaleType = ImageView.ScaleType.CENTER
        eye.contentDescription = if (l.visible) "숨기기" else "보이기"
        eye.setOnClickListener {
            cv.commitProps(l, l.props(), l.props().copy(visible = !l.visible))
        }
        r.addView(eye, LayoutParams(context.dp(40), context.dp(44)))

        r.setOnClickListener { cv.selectLayer(l) }
        if (l.isAdjust) r.setOnLongClickListener {
            (context as? android.app.Activity)?.let { FilterUi.editAdjustmentLayer(it, cv, l) }; true
        }
        return r
    }

    private fun withChecker(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint()
        p.shader = BitmapShader(checker, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        c.drawRect(0f, 0f, out.width.toFloat(), out.height.toFloat(), p)
        c.drawBitmap(src, 0f, 0f, null)
        return out
    }

    private fun makeChecker(): Bitmap {
        val s = 8
        val b = Bitmap.createBitmap(s * 2, s * 2, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(0xFFFFFFFF.toInt())
        val p = Paint().apply { color = 0xFFDDDDDD.toInt() }
        c.drawRect(0f, 0f, s.toFloat(), s.toFloat(), p)
        c.drawRect(s.toFloat(), s.toFloat(), (2 * s).toFloat(), (2 * s).toFloat(), p)
        return b
    }

    private fun special() {
        val l = cv.doc.current
        when {
            l.isAdjust -> (context as? android.app.Activity)?.let { FilterUi.editAdjustmentLayer(it, cv, l) }
            l.isText -> (context as? android.app.Activity)?.let { a -> TextUi.dialog(a, l.text, cv.color) { cv.editText(l, it) } }
            l.isVector -> confirmRasterize("벡터 레이어")
        }
    }

    private fun confirmRasterize(kind: String) {
        AlertDialog.Builder(context)
            .setMessage("$kind 를 일반 레이어로 바꿀까요? 바꾸면 붓으로 그릴 수 있지만, 다시 글자·선 단위로 고칠 수는 없어요. (실행 취소 가능)")
            .setPositiveButton("래스터화") { _, _ -> cv.rasterizeCurrent() }
            .setNegativeButton("취소", null).show()
    }

    private fun pickBlend() {
        val l = cv.doc.current
        val labels = Blends.list.map { it.second }.toTypedArray()
        AlertDialog.Builder(context)
            .setTitle("합성 모드")
            .setSingleChoiceItems(labels, Blends.indexOf(l.blend)) { d, which ->
                cv.commitProps(l, l.props(), l.props().copy(blend = Blends.list[which].first))
                d.dismiss()
            }
            .show()
    }

    private fun rename() {
        val l = cv.doc.current
        ColorDialog.askText(context, "레이어 이름", l.name) { name ->
            cv.commitProps(l, l.props(), l.props().copy(name = name))
        }
    }

    private fun confirmDelete() {
        AlertDialog.Builder(context)
            .setMessage("'${cv.doc.current.name}' 레이어를 삭제할까요? (실행 취소로 되돌릴 수 있어요)")
            .setPositiveButton("삭제") { _, _ -> cv.deleteLayer() }
            .setNegativeButton("취소", null)
            .show()
    }
}
