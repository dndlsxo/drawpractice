package com.drawpractice.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class ArtMeta(
    val id: String,
    var name: String,
    var width: Int,
    var height: Int,
    var folder: String = "",
    var order: Long = 0,
    var trashed: Boolean = false,
    var trashedAt: Long = 0,
    var modified: Long = System.currentTimeMillis(),
    var bgColor: Int = -1,
    var layersJson: JSONArray = JSONArray(),
    var currentIndex: Int = 0,
    var layerCounter: Int = 1,
    var animJson: JSONObject? = null,
    var timelapse: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("width", width); put("height", height)
        put("folder", folder); put("order", order); put("trashed", trashed); put("trashedAt", trashedAt)
        put("modified", modified); put("bgColor", bgColor); put("layers", layersJson)
        put("current", currentIndex); put("layerCounter", layerCounter)
        if (animJson != null) put("anim", animJson)
        put("timelapse", timelapse)
    }

    companion object {
        fun fromJson(o: JSONObject) = ArtMeta(
            id = o.getString("id"),
            name = o.optString("name", "그림"),
            width = o.getInt("width"),
            height = o.getInt("height"),
            folder = o.optString("folder", ""),
            order = o.optLong("order", 0),
            trashed = o.optBoolean("trashed", false),
            trashedAt = o.optLong("trashedAt", 0),
            modified = o.optLong("modified", 0),
            bgColor = o.optInt("bgColor", -1),
            layersJson = o.optJSONArray("layers") ?: JSONArray(),
            currentIndex = o.optInt("current", 0),
            layerCounter = o.optInt("layerCounter", 1),
            animJson = o.optJSONObject("anim"),
            timelapse = o.optBoolean("timelapse", true),
        )
    }
}

object ProjectStore {
    private const val TRASH_DAYS = 30L

    private fun root(ctx: Context) = File(ctx.filesDir, "artworks").apply { mkdirs() }
    fun dir(ctx: Context, id: String) = File(root(ctx), id)
    fun thumbFile(ctx: Context, id: String) = File(dir(ctx, id), "thumb.png")

    fun list(ctx: Context): MutableList<ArtMeta> {
        val out = mutableListOf<ArtMeta>()
        val now = System.currentTimeMillis()
        root(ctx).listFiles()?.forEach { d ->
            val f = File(d, "meta.json")
            if (!f.exists()) return@forEach
            try {
                val m = ArtMeta.fromJson(JSONObject(f.readText()))
                // 휴지통에서 30일 지난 그림은 완전히 삭제
                if (m.trashed && now - m.trashedAt > TRASH_DAYS * 24 * 3600 * 1000) {
                    d.deleteRecursively()
                } else out.add(m)
            } catch (_: Exception) {
            }
        }
        out.sortByDescending { it.order }
        return out
    }

    fun load(ctx: Context, id: String): ArtMeta? = try {
        ArtMeta.fromJson(JSONObject(File(dir(ctx, id), "meta.json").readText()))
    } catch (_: Exception) { null }

    fun writeMeta(ctx: Context, m: ArtMeta) {
        val d = dir(ctx, m.id); d.mkdirs()
        val tmp = File(d, "meta.json.tmp")
        tmp.writeText(m.toJson().toString())
        tmp.renameTo(File(d, "meta.json"))
    }

    fun nextName(ctx: Context): String {
        val all = list(ctx)
        var n = all.size + 1
        val names = all.map { it.name }.toSet()
        while (names.contains(String.format("D%02d", n))) n++
        return String.format("D%02d", n)
    }

    fun create(ctx: Context, name: String, w: Int, h: Int, bg: Int, folder: String): ArtMeta {
        val maxOrder = list(ctx).maxOfOrNull { it.order } ?: 0L
        val m = ArtMeta(UUID.randomUUID().toString(), name, w, h, folder = folder, order = maxOrder + 1, bgColor = bg)
        writeMeta(ctx, m)
        return m
    }

    /** 문서(레이어 PNG들 + 메타 + 썸네일) 저장. 백그라운드 스레드에서 호출. */
    fun saveDoc(ctx: Context, m: ArtMeta, doc: Doc, thumb: Bitmap?) {
        val d = dir(ctx, m.id); d.mkdirs()
        val token = System.currentTimeMillis().toString(36)
        val arr = JSONArray()
        val written = HashSet<String>()
        doc.layers.forEachIndexed { i, l ->
            val fname = "L${token}_$i.png"
            FileOutputStream(File(d, fname)).use { l.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            written.add(fname)
            val o = JSONObject().apply {
                put("file", fname); put("name", l.name); put("visible", l.visible)
                put("opacity", l.opacity.toDouble()); put("blend", l.blend)
                put("alphaLock", l.alphaLock); put("clipping", l.clipping)
            }
            l.adjust?.let { o.put("adjust", it.toJson()) }
            l.text?.let { o.put("text", it.toJson()) }
            if (l.isFolder) { o.put("folder", true); o.put("collapsed", l.collapsed) }
            l.parent?.let { o.put("parent", doc.layers.indexOf(it)) }
            l.vector?.let { list ->
                val vname = "V${token}_$i.json"
                File(d, vname).writeText(VStroke.listToJson(list).toString())
                written.add(vname)
                o.put("vectorFile", vname)
            }
            arr.put(o)
        }
        m.layersJson = arr
        m.width = doc.width; m.height = doc.height
        m.bgColor = doc.bgColor
        m.currentIndex = doc.currentIndex
        m.layerCounter = doc.layerCounter
        m.animJson = doc.anim.toJson()
        m.modified = System.currentTimeMillis()
        writeMeta(ctx, m)
        if (thumb != null) FileOutputStream(thumbFile(ctx, m.id)).use { thumb.compress(Bitmap.CompressFormat.PNG, 90, it) }
        // 예전 레이어 파일 정리
        d.listFiles()?.forEach { f ->
            val ours = (f.name.startsWith("L") && f.name.endsWith(".png")) || (f.name.startsWith("V") && f.name.endsWith(".json"))
            if (ours && f.name !in written) f.delete()
        }
    }

    fun loadDoc(ctx: Context, m: ArtMeta): Doc {
        val doc = Doc(m.width, m.height)
        doc.bgColor = m.bgColor
        doc.layerCounter = m.layerCounter
        doc.anim = AnimSettings.fromJson(m.animJson)
        val d = dir(ctx, m.id)
        val opts = BitmapFactory.Options().apply {
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
        }
        for (i in 0 until m.layersJson.length()) {
            val o = m.layersJson.getJSONObject(i)
            val f = File(d, o.getString("file"))
            val adj = o.optJSONObject("adjust")?.let { Adjustment.fromJson(it) }
            var bmp = if (f.exists()) BitmapFactory.decodeFile(f.absolutePath, opts) else null
            val isFolder = o.optBoolean("folder", false)
            if (adj != null || isFolder) {
                bmp = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            } else if (bmp == null || bmp.width != m.width || bmp.height != m.height) {
                bmp = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.ARGB_8888)
            }
            val l = Layer(bmp!!, o.optString("name", "레이어 ${i + 1}"))
            l.adjust = adj
            l.isFolder = isFolder
            l.collapsed = o.optBoolean("collapsed", false)
            o.optJSONObject("text")?.let { l.text = TextSpec.fromJson(it) }
            val vf = o.optString("vectorFile", "")
            if (vf.isNotEmpty()) {
                val list = try { VStroke.listFromJson(JSONArray(File(d, vf).readText())) } catch (e: Exception) { mutableListOf() }
                l.vector = list
                VectorRenderer.renderAll(l.bitmap, list)
            }
            l.visible = o.optBoolean("visible", true)
            l.opacity = o.optDouble("opacity", 1.0).toFloat()
            l.blend = o.optString("blend", "NORMAL")
            l.alphaLock = o.optBoolean("alphaLock", false)
            l.clipping = o.optBoolean("clipping", false)
            doc.layers.add(l)
        }
        // 폴더 연결 복원
        for (i in 0 until m.layersJson.length()) {
            val pi = m.layersJson.getJSONObject(i).optInt("parent", -1)
            if (pi >= 0 && pi < doc.layers.size && i < doc.layers.size && doc.layers[pi].isFolder) doc.layers[i].parent = doc.layers[pi]
        }
        if (doc.layers.isEmpty()) doc.layers.add(Layer.blank(m.width, m.height, "레이어 1"))
        doc.current = doc.layers[m.currentIndex.coerceIn(0, doc.layers.size - 1)]
        return doc
    }

    fun duplicate(ctx: Context, m: ArtMeta): ArtMeta {
        val copy = create(ctx, m.name + " 복사", m.width, m.height, m.bgColor, m.folder)
        val src = dir(ctx, m.id); val dst = dir(ctx, copy.id)
        src.listFiles()?.forEach { f -> if (f.name != "meta.json") f.copyTo(File(dst, f.name), true) }
        copy.layersJson = m.layersJson
        copy.currentIndex = m.currentIndex
        copy.layerCounter = m.layerCounter
        writeMeta(ctx, copy)
        return copy
    }

    fun deleteForever(ctx: Context, m: ArtMeta) {
        dir(ctx, m.id).deleteRecursively()
    }

    // ---------- 폴더 ----------
    fun folders(ctx: Context): MutableList<String> {
        val raw = Prefs(ctx).str("folders", "[]")
        return try {
            val a = JSONArray(raw); MutableList(a.length()) { a.getString(it) }
        } catch (_: Exception) { mutableListOf() }
    }

    fun saveFolders(ctx: Context, list: List<String>) {
        Prefs(ctx).put("folders", JSONArray(list).toString())
    }

    // ---------- 내보내기 ----------
    /** 사진 앱(갤러리)의 Pictures/끄적 폴더에 PNG로 저장 */
    fun exportPng(ctx: Context, bmp: Bitmap, name: String): Uri? {
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "${name}_${System.currentTimeMillis() / 1000}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + APP_NAME)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        resolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri
    }
}
