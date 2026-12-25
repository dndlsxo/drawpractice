package com.drawpractice.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 갤러리: 그림 목록, 폴더, 순서 바꾸기, 휴지통 */
class MainActivity : Activity() {

    private val FILTER_ALL = "\u0000all"
    private val FILTER_TRASH = "\u0000trash"

    private lateinit var grid: GridView
    private lateinit var chips: LinearLayout
    private lateinit var emptyText: TextView
    private var filter = FILTER_ALL
    private var items: List<ArtMeta> = emptyList()
    private val thumbCache = HashMap<String, Bitmap?>()
    private lateinit var desk: DeskDrawable
    private lateinit var newBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        Tint.set(Prefs(this).int("color", 0xFF000000.toInt()))
        desk = DeskDrawable()
        root.background = desk

        // 머리: 손글씨 '끄적' + 큰 제목 '갤러리' / 오른쪽: 새 폴더 + 새 그림
        val header = hbox()
        header.gravity = Gravity.BOTTOM
        header.setPadding(dp(32), dp(24), dp(28), dp(12))
        val titles = vbox(0)
        titles.addView(label(APP_NAME, 30f, 0xFFFFFFFF.toInt()).apply { typeface = logoTypeface(); includeFontPadding = false })
        titles.addView(label("갤러리", 34f).apply { typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD); setPadding(0, dp(2), 0, 0) })
        header.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val pill = glassBox()
        pill.addView(iconButton(R.drawable.ic_folder, "새 폴더") { newFolder() })
        header.addView(pill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(10); bottomMargin = dp(4) })
        newBtn = primaryButton("새 그림", R.drawable.ic_plus) { newCanvasDialog() }
        newBtn.contentDescription = "새 그림"
        header.addView(newBtn, (newBtn.layoutParams as LinearLayout.LayoutParams).apply { bottomMargin = dp(4) })
        root.addView(header)

        chips = hbox()
        chips.setPadding(dp(28), dp(4), dp(28), dp(10))
        val chipScroll = HorizontalScrollView(this)
        chipScroll.isHorizontalScrollBarEnabled = false
        chipScroll.addView(chips)
        root.addView(chipScroll)

        emptyText = label("", 15f, C_TEXT2)
        emptyText.gravity = Gravity.CENTER
        emptyText.setPadding(dp(20), dp(40), dp(20), dp(10))
        root.addView(emptyText)

        grid = GridView(this)
        grid.numColumns = GridView.AUTO_FIT
        grid.columnWidth = dp(240)
        grid.horizontalSpacing = dp(24)
        grid.verticalSpacing = dp(24)
        grid.stretchMode = GridView.STRETCH_COLUMN_WIDTH
        grid.selector = android.graphics.drawable.ColorDrawable(0)
        grid.setPadding(dp(32), dp(8), dp(32), dp(32))
        grid.clipToPadding = false
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, pos, _ ->
            val m = items[pos]
            if (m.trashed) trashMenu(m) else open(m)
        }
        grid.setOnItemLongClickListener { _, _, pos, _ ->
            val m = items[pos]
            if (m.trashed) trashMenu(m) else artMenu(m, pos)
            true
        }
        root.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val s = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(s.left, s.top, s.right, s.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        // 그림 화면에서 고른 색으로 바탕 빛·버튼이 물듦
        Tint.set(Prefs(this).int("color", 0xFF000000.toInt()))
        desk.invalidateSelf()
        newBtn.setActive(true)
        newBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(iconDrawable(R.drawable.ic_plus, Tint.onAccent), null, null, null)
        thumbCache.clear()
        reload()
    }

    private fun reload() {
        val all = ProjectStore.list(this)
        items = when (filter) {
            FILTER_ALL -> all.filter { !it.trashed }
            FILTER_TRASH -> all.filter { it.trashed }.sortedByDescending { it.trashedAt }
            else -> all.filter { !it.trashed && it.folder == filter }
        }
        buildChips()
        emptyText.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        emptyText.text = when (filter) {
            FILTER_TRASH -> "휴지통이 비어 있어요\n지운 그림은 30일 동안 여기 남아요"
            else -> "아직 그림이 없어요\n오른쪽 위 '새 그림'으로 시작하세요"
        }
        adapter.notifyDataSetChanged()
    }

    private fun buildChips() {
        chips.removeAllViews()
        fun chip(text: String, key: String, icon: Int = 0, onLong: (() -> Unit)? = null) {
            val on = filter == key
            val b = toolButton(text) { filter = key; reload() }
            b.background = ripple(roundBg(if (on) C_TEXT else C_FILL, dp(18).toFloat()), null)
            b.setTextColor(if (on) C_BG else 0xFFEBEBF5.toInt())
            if (on) b.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            if (icon != 0) {
                b.setCompoundDrawablesRelativeWithIntrinsicBounds(iconDrawable(icon, if (on) C_BG else 0xFFEBEBF5.toInt()).apply { setBounds(0, 0, dp(18), dp(18)) }, null, null, null)
                b.compoundDrawablePadding = dp(6)
            }
            (b.layoutParams as LinearLayout.LayoutParams).setMargins(0, 0, dp(8), 0)
            if (onLong != null) b.setOnLongClickListener { onLong(); true }
            chips.addView(b)
        }
        val all = ProjectStore.list(this).filter { !it.trashed }
        chip("전체 ${all.size}", FILTER_ALL)
        for (f in ProjectStore.folders(this)) chip(f, f, R.drawable.ic_folder) { folderMenu(f) }
        chip("휴지통", FILTER_TRASH, R.drawable.ic_trash)
    }

    private fun newFolder() {
        ColorDialog.askText(this, "새 폴더 이름", "폴더") { name ->
            val list = ProjectStore.folders(this)
            if (!list.contains(name)) { list.add(name); ProjectStore.saveFolders(this, list) }
            reload()
        }
    }

    private fun folderMenu(f: String) {
        AlertDialog.Builder(this).setTitle(f).setItems(arrayOf("이름 바꾸기", "폴더 삭제 (그림은 남음)")) { _, w ->
            val list = ProjectStore.folders(this)
            when (w) {
                0 -> ColorDialog.askText(this, "폴더 이름", f) { name ->
                    val i = list.indexOf(f)
                    if (i >= 0 && !list.contains(name)) {
                        list[i] = name
                        ProjectStore.saveFolders(this, list)
                        for (m in ProjectStore.list(this)) if (m.folder == f) { m.folder = name; ProjectStore.writeMeta(this, m) }
                        if (filter == f) filter = name
                        reload()
                    }
                }
                1 -> {
                    list.remove(f); ProjectStore.saveFolders(this, list)
                    for (m in ProjectStore.list(this)) if (m.folder == f) { m.folder = ""; ProjectStore.writeMeta(this, m) }
                    if (filter == f) filter = FILTER_ALL
                    reload()
                }
            }
        }.show()
    }

    private fun open(m: ArtMeta) {
        startActivity(Intent(this, DrawActivity::class.java).putExtra(DrawActivity.EXTRA_ID, m.id))
    }

    private fun artMenu(m: ArtMeta, pos: Int) {
        val opts = arrayOf("열기", "이름 바꾸기", "폴더로 옮기기", "앞으로 옮기기", "뒤로 옮기기", "복제", "PNG로 내보내기", "휴지통으로")
        AlertDialog.Builder(this).setTitle(m.name).setItems(opts) { _, w ->
            when (w) {
                0 -> open(m)
                1 -> ColorDialog.askText(this, "그림 이름", m.name) { m.name = it; ProjectStore.writeMeta(this, m); reload() }
                2 -> moveToFolder(m)
                3 -> swapOrder(pos, pos - 1)
                4 -> swapOrder(pos, pos + 1)
                5 -> { ProjectStore.duplicate(this, m); reload() }
                6 -> exportThumbFull(m)
                7 -> { m.trashed = true; m.trashedAt = System.currentTimeMillis(); ProjectStore.writeMeta(this, m); reload() }
            }
        }.show()
    }

    private fun trashMenu(m: ArtMeta) {
        AlertDialog.Builder(this).setTitle(m.name).setItems(arrayOf("되살리기", "완전히 삭제", "휴지통 비우기")) { _, w ->
            when (w) {
                0 -> { m.trashed = false; ProjectStore.writeMeta(this, m); reload() }
                1 -> confirm("'${m.name}'을(를) 완전히 삭제할까요? 되돌릴 수 없어요.") { ProjectStore.deleteForever(this, m); reload() }
                2 -> confirm("휴지통의 그림 ${items.size}개를 모두 삭제할까요?") {
                    for (x in items) ProjectStore.deleteForever(this, x)
                    reload()
                }
            }
        }.show()
    }

    private fun confirm(msg: String, ok: () -> Unit) {
        AlertDialog.Builder(this).setMessage(msg).setPositiveButton("삭제") { _, _ -> ok() }.setNegativeButton("취소", null).show()
    }

    private fun moveToFolder(m: ArtMeta) {
        val folders = ProjectStore.folders(this)
        val labels = (listOf("(폴더 없음)") + folders).toTypedArray()
        AlertDialog.Builder(this).setTitle("폴더로 옮기기").setItems(labels) { _, w ->
            m.folder = if (w == 0) "" else folders[w - 1]
            ProjectStore.writeMeta(this, m)
            reload()
        }.show()
    }

    /** 보이는 목록 안에서 두 그림의 순서를 바꿈 */
    private fun swapOrder(a: Int, b: Int) {
        if (a !in items.indices || b !in items.indices) return
        val x = items[a]; val y = items[b]
        val t = x.order; x.order = y.order; y.order = t
        if (x.order == y.order) x.order += if (b < a) 1 else -1
        ProjectStore.writeMeta(this, x); ProjectStore.writeMeta(this, y)
        reload()
    }

    private fun exportThumbFull(m: ArtMeta) {
        Toast.makeText(this, "내보내는 중…", Toast.LENGTH_SHORT).show()
        Thread {
            val ok = try {
                val doc = ProjectStore.loadDoc(this, m)
                val cv = CanvasView(this)
                cv.setDocument(doc)
                val bmp = cv.flatten(true)
                ProjectStore.exportPng(this, bmp, m.name) != null
            } catch (e: Throwable) { false }
            runOnUiThread {
                Toast.makeText(this, if (ok) "사진 앱의 Pictures/$APP_NAME 폴더에 저장했어요" else "내보내기에 실패했어요", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    private fun newCanvasDialog() {
        val box = vbox(20)
        box.addView(label("이름"))
        val name = EditText(this)
        name.setText(ProjectStore.nextName(this))
        box.addView(name)
        box.addView(label("크기").apply { setPadding(0, dp(12), 0, 0) })
        val presets = listOf(
            Triple("정사각형 2000 × 2000 (연습 추천)", 2000, 2000),
            Triple("가로 1920 × 1080", 1920, 1080),
            Triple("세로 1080 × 1920", 1080, 1920),
            Triple("세로 1600 × 2400 (캐릭터 전신)", 1600, 2400),
            Triple("A4 2480 × 3508 (무거움)", 2480, 3508),
            Triple("직접 입력", 0, 0),
        )
        val group = RadioGroup(this)
        presets.forEachIndexed { i, p ->
            val rb = RadioButton(this); rb.text = p.first; rb.id = 4000 + i; rb.setTextColor(C_TEXT)
            group.addView(rb)
        }
        group.check(4000)
        box.addView(group)
        val custom = hbox()
        val wE = EditText(this).apply { hint = "가로"; inputType = InputType.TYPE_CLASS_NUMBER; setText("1500") }
        val hE = EditText(this).apply { hint = "세로"; inputType = InputType.TYPE_CLASS_NUMBER; setText("1500") }
        custom.addView(wE, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        custom.addView(label(" × "))
        custom.addView(hE, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        custom.visibility = View.GONE
        box.addView(custom)
        group.setOnCheckedChangeListener { _, id -> custom.visibility = if (id == 4000 + presets.size - 1) View.VISIBLE else View.GONE }

        val scroll = android.widget.ScrollView(this); scroll.addView(box)
        AlertDialog.Builder(this).setTitle("새 그림").setView(scroll)
            .setPositiveButton("만들기") { _, _ ->
                val p = presets[group.checkedRadioButtonId - 4000]
                var w = p.second; var h = p.third
                if (w == 0) {
                    w = wE.text.toString().toIntOrNull() ?: 1500
                    h = hE.text.toString().toIntOrNull() ?: 1500
                }
                w = w.coerceIn(64, 4096); h = h.coerceIn(64, 4096)
                val n = name.text.toString().trim().ifEmpty { ProjectStore.nextName(this) }
                val folder = if (filter != FILTER_ALL && filter != FILTER_TRASH) filter else ""
                val m = ProjectStore.create(this, n, w, h, 0xFFFFFFFF.toInt(), folder)
                open(m)
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private val dateFmt = SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA)

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val m = items[position]
            val cell = (convertView as? LinearLayout) ?: run {
                val c = LinearLayout(this@MainActivity)
                c.orientation = LinearLayout.VERTICAL
                val iv = ImageView(this@MainActivity)
                iv.scaleType = ImageView.ScaleType.FIT_CENTER
                iv.background = roundBg(0xFF1D1B29.toInt(), dp(18).toFloat(), dp(1), Tint.withAlpha(0.55f))
                iv.elevation = dp(8).toFloat()
                iv.outlineSpotShadowColor = Tint.accent
                iv.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                iv.clipToOutline = true
                c.addView(iv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(180)))
                c.addView(label("", 15f).apply {
                    setPadding(dp(2), dp(10), 0, 0); maxLines = 1
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                })
                c.addView(label("", 12f, C_TEXT2).apply { setPadding(dp(2), dp(2), 0, 0); maxLines = 1 })
                c
            }
            val iv = cell.getChildAt(0) as ImageView
            val name = cell.getChildAt(1) as TextView
            val info = cell.getChildAt(2) as TextView
            val thumb = thumbCache.getOrPut(m.id) {
                val f = ProjectStore.thumbFile(this@MainActivity, m.id)
                if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
            }
            if (thumb != null) iv.setImageBitmap(thumb) else iv.setImageDrawable(null)
            name.text = m.name
            val folder = if (m.folder.isNotEmpty() && filter == FILTER_ALL) " · ${m.folder}" else ""
            info.text = "${m.width}×${m.height} · ${dateFmt.format(Date(m.modified))}$folder"
            return cell
        }
    }

    @Suppress("unused")
    private fun unusedButton(): Button? = null
}
