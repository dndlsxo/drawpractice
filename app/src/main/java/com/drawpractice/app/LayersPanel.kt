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

    init {
        orientation = VERTICAL
        setBackgroundColor(C_BAR)
        setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
        isClickable = true

        addView(context.label("레이어", 16f).apply { setPadding(context.dp(4), 0, 0, context.dp(6)) })

        val scroll = ScrollView(context)
        scroll.addView(list)
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        // 선택한 레이어 설정
        val props = context.vbox(4)
        props.addView(opacityLabel)
        props.addView(opacity)
        val r1 = context.hbox()
        r1.addView(context.label("합성 ", 12f))
        r1.addView(blendBtn)
        props.addView(r1)
        val r2 = context.hbox()
        r2.addView(alphaLock); r2.addView(clipping)
        props.addView(r2)
        addView(props)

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

        // 레이어 작업 버튼
        val ops1 = context.hbox()
        ops1.addView(context.toolButton("+ 추가") { cv.addLayer() })
        ops1.addView(context.toolButton("복제") { cv.duplicateLayer() })
        ops1.addView(context.toolButton("삭제") { confirmDelete() })
        addView(ops1)
        val ops2 = context.hbox()
        ops2.addView(context.toolButton("▲") { cv.moveLayer(true) })
        ops2.addView(context.toolButton("▼") { cv.moveLayer(false) })
        ops2.addView(context.toolButton("아래로 병합") { cv.mergeDown() })
        addView(ops2)
        val ops3 = context.hbox()
        ops3.addView(context.toolButton("비우기") { cv.clearLayer() })
        ops3.addView(context.toolButton("좌우 뒤집기") { cv.flipLayerContent(true) })
        ops3.addView(context.toolButton("이름") { rename() })
        addView(ops3)
        val ops4 = context.hbox()
        ops4.addView(context.toolButton("+ 벡터") { cv.addVectorLayer() })
        ops4.addView(context.toolButton("+ 조정") { (context as? android.app.Activity)?.let { FilterUi.newAdjustmentLayer(it, cv) } })
        ops4.addView(specialBtn)
        addView(ops4)
        val ops5 = context.hbox()
        ops5.addView(context.toolButton("+ 폴더") { cv.addFolder() })
        ops5.addView(context.toolButton("폴더에 넣기") { cv.moveIntoFolder() })
        ops5.addView(context.toolButton("빼기") { cv.moveOutOfFolder() })
        ops5.addView(context.toolButton("폴더 합치기") { cv.mergeFolder() })
        val hs = android.widget.HorizontalScrollView(context); hs.isHorizontalScrollBarEnabled = false; hs.addView(ops5)
        addView(hs)
        textRasterBtn.visibility = View.GONE
        ops4.addView(textRasterBtn)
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
        r.setPadding(context.dp(4), context.dp(4), context.dp(4), context.dp(4))
        r.background = roundBg(if (selected) 0xFF2F4F86.toInt() else 0xFF2A2B30.toInt(), context.dp(6).toFloat())
        val lp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = context.dp(4)
        r.layoutParams = lp

        if (l.parent != null) r.addView(View(context), LayoutParams(context.dp(18), 1))
        if (l.clipping) r.addView(context.label("↳", 16f).apply { setPadding(0, 0, context.dp(4), 0) })

        if (l.isAdjust || l.isFolder) {
            val badge = TextView(context).apply {
                text = if (l.isFolder) (if (l.collapsed) "📁▸" else "📂▾") else "◐"
                textSize = if (l.isFolder) 18f else 26f; gravity = Gravity.CENTER; setTextColor(C_TEXT)
                if (l.isFolder) setOnClickListener { cv.toggleFolderCollapsed(l) }
                background = roundBg(0xFF444650.toInt(), context.dp(4).toFloat())
            }
            r.addView(badge, LayoutParams(context.dp(56), context.dp(56)))
        } else {
            val iv = ImageView(context)
            iv.scaleType = ImageView.ScaleType.FIT_CENTER
            iv.setImageBitmap(withChecker(cv.layerThumb(l, context.dp(56))))
            r.addView(iv, LayoutParams(context.dp(56), context.dp(56)))
        }

        val texts = context.vbox(6)
        texts.addView(TextView(context).apply {
            text = l.name; setTextColor(C_TEXT); textSize = 13f; maxLines = 1
        })
        texts.addView(TextView(context).apply {
            val kind = when {
                l.isFolder -> "폴더 · ${cv.childrenOf(l).size}개 · "
                l.isAdjust -> "조정: ${l.adjust?.type?.label} · "
                l.isVector -> "✒ 벡터 · "
                l.isText -> "T 텍스트 · "
                else -> ""
            }
            text = kind + "${Blends.label(l.blend)} · ${(l.opacity * 100).toInt()}%" + (if (l.alphaLock) " · 잠금" else "")
            setTextColor(0xFFAAAAAA.toInt()); textSize = 11f
        })
        r.addView(texts, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val eye = TextView(context)
        eye.text = if (l.visible) "👁" else "—"
        eye.textSize = 18f
        eye.gravity = Gravity.CENTER
        eye.setTextColor(C_TEXT)
        eye.setOnClickListener {
            cv.commitProps(l, l.props(), l.props().copy(visible = !l.visible))
        }
        r.addView(eye, LayoutParams(context.dp(40), context.dp(48)))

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
