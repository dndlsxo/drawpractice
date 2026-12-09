package com.drawpractice.app

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Color
import android.graphics.Rect

/** 레이어 블렌드 모드: 저장용 이름 ↔ 화면 표시 이름 ↔ 안드로이드 BlendMode */
object Blends {
    val list: List<Pair<String, String>> = listOf(
        "NORMAL" to "표준",
        "MULTIPLY" to "곱하기",
        "SCREEN" to "스크린",
        "OVERLAY" to "오버레이",
        "DARKEN" to "어둡게",
        "LIGHTEN" to "밝게",
        "COLOR_DODGE" to "닷지(발광)",
        "COLOR_BURN" to "번(색상)",
        "HARD_LIGHT" to "하드 라이트",
        "SOFT_LIGHT" to "소프트 라이트",
        "DIFFERENCE" to "차이",
        "EXCLUSION" to "제외",
        "PLUS" to "더하기(발광)",
        "HUE" to "색조",
        "SATURATION" to "채도",
        "COLOR" to "컬러",
        "LUMINOSITY" to "광도",
    )

    fun mode(name: String): BlendMode =
        if (name == "NORMAL") BlendMode.SRC_OVER
        else try { BlendMode.valueOf(name) } catch (e: Exception) { BlendMode.SRC_OVER }

    fun label(name: String): String = list.firstOrNull { it.first == name }?.second ?: "표준"
    fun indexOf(name: String): Int = list.indexOfFirst { it.first == name }.coerceAtLeast(0)
}

data class LayerProps(
    val name: String,
    val visible: Boolean,
    val opacity: Float,
    val blend: String,
    val alphaLock: Boolean,
    val clipping: Boolean,
)

class Layer(var bitmap: Bitmap, var name: String) {
    var visible = true
    var opacity = 1f
    var blend = "NORMAL"
    var alphaLock = false
    var clipping = false

    fun props() = LayerProps(name, visible, opacity, blend, alphaLock, clipping)
    fun apply(p: LayerProps) {
        name = p.name; visible = p.visible; opacity = p.opacity
        blend = p.blend; alphaLock = p.alphaLock; clipping = p.clipping
    }

    companion object {
        fun blank(w: Int, h: Int, name: String): Layer {
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            b.eraseColor(Color.TRANSPARENT)
            return Layer(b, name)
        }
    }
}

class Doc(val width: Int, val height: Int) {
    val layers = ArrayList<Layer>()
    lateinit var current: Layer
    var bgColor: Int = Color.WHITE
    var layerCounter = 1

    val currentIndex: Int get() = layers.indexOf(current).coerceAtLeast(0)

    fun ensureCurrent() {
        if (layers.isEmpty()) {
            val l = Layer.blank(width, height, "레이어 1")
            layers.add(l)
        }
        if (!this::current.isInitialized || current !in layers) {
            current = layers.last()
        }
    }

    fun nextLayerName(): String {
        layerCounter++
        return "레이어 $layerCounter"
    }
}

// ---------------- 실행 취소 기록 ----------------

sealed class Edit {
    open val bytes: Long get() = 64
}

class PixelEdit(val layer: Layer, val rect: Rect, val before: Bitmap, val after: Bitmap) : Edit() {
    override val bytes: Long get() = (before.allocationByteCount + after.allocationByteCount).toLong()
}

class AddLayerEdit(val layer: Layer, val index: Int) : Edit() {
    override val bytes: Long get() = layer.bitmap.allocationByteCount.toLong()
}

class RemoveLayerEdit(val layer: Layer, val index: Int) : Edit() {
    override val bytes: Long get() = layer.bitmap.allocationByteCount.toLong()
}

class MoveLayerEdit(val from: Int, val to: Int) : Edit()
class PropsEdit(val layer: Layer, val before: LayerProps, val after: LayerProps) : Edit()
class BgEdit(val before: Int, val after: Int) : Edit()
class CompoundEdit(val edits: List<Edit>) : Edit() {
    override val bytes: Long get() = edits.sumOf { it.bytes }
}

class History(
    private val maxBytes: Long = 320L * 1024 * 1024,
    private val maxSteps: Int = 80,
) {
    private val undoStack = ArrayDeque<Edit>()
    private val redoStack = ArrayDeque<Edit>()
    private var bytes = 0L

    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()

    fun push(e: Edit) {
        undoStack.addLast(e)
        bytes += e.bytes
        for (r in redoStack) bytes -= r.bytes
        redoStack.clear()
        while (undoStack.size > 1 && (bytes > maxBytes || undoStack.size > maxSteps)) {
            bytes -= undoStack.removeFirst().bytes
        }
    }

    fun popUndo(): Edit? = undoStack.removeLastOrNull()?.also { redoStack.addLast(it) }
    fun popRedo(): Edit? = redoStack.removeLastOrNull()?.also { undoStack.addLast(it) }

    fun clear() {
        undoStack.clear(); redoStack.clear(); bytes = 0
    }
}
