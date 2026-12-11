package com.drawpractice.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import java.io.FileDescriptor
import java.io.OutputStream
import kotlin.math.max

/** GIF89a 저장 (프레임마다 256색 팔레트, 무한 반복 가능) */
class GifWriter(private val out: OutputStream, private val w: Int, private val h: Int, private val delayCs: Int, loop: Boolean) {
    init {
        out.write("GIF89a".toByteArray())
        short(w); short(h)
        out.write(0x00) // 전역 팔레트 없음
        out.write(0); out.write(0)
        if (loop) {
            out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
            out.write("NETSCAPE2.0".toByteArray())
            out.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00))
        }
    }

    private fun short(v: Int) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) }

    fun addFrame(bmp: Bitmap) {
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val pal = medianCut(px, 256)
        val idx = mapToPalette(px, pal)
        // 그래픽 제어 확장 (지연 시간)
        out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x08))
        short(delayCs)
        out.write(0); out.write(0)
        // 이미지 설명자 + 지역 팔레트(256색)
        out.write(0x2C); short(0); short(0); short(w); short(h)
        out.write(0x87)
        for (i in 0 until 256) {
            val c = if (i < pal.size) pal[i] else 0
            out.write((c shr 16) and 0xFF); out.write((c shr 8) and 0xFF); out.write(c and 0xFF)
        }
        lzw(idx)
    }

    fun finish() { out.write(0x3B); out.flush() }

    // ---------- 색 줄이기 (median cut) ----------
    private fun medianCut(px: IntArray, n: Int): IntArray {
        val step = max(1, px.size / 40000)
        val samples = ArrayList<Int>(px.size / step + 1)
        var i = 0
        while (i < px.size) { samples.add(px[i] and 0xFFFFFF); i += step }
        val boxes = mutableListOf(samples)
        while (boxes.size < n) {
            var bi = -1; var bestRange = -1; var bestCh = 0
            for ((k, b) in boxes.withIndex()) {
                if (b.size < 2) continue
                for (ch in 0..2) {
                    val sh = 16 - ch * 8
                    var lo = 255; var hi = 0
                    for (c in b) { val v = (c shr sh) and 0xFF; if (v < lo) lo = v; if (v > hi) hi = v }
                    if (hi - lo > bestRange) { bestRange = hi - lo; bi = k; bestCh = ch }
                }
            }
            if (bi < 0 || bestRange <= 0) break
            val b = boxes.removeAt(bi)
            val sh = 16 - bestCh * 8
            b.sortBy { (it shr sh) and 0xFF }
            boxes.add(ArrayList(b.subList(0, b.size / 2)))
            boxes.add(ArrayList(b.subList(b.size / 2, b.size)))
        }
        return IntArray(boxes.size) { k ->
            val b = boxes[k]
            var r = 0L; var g = 0L; var bl = 0L
            for (c in b) { r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; bl += c and 0xFF }
            val s = max(1, b.size)
            ((r / s).toInt() shl 16) or ((g / s).toInt() shl 8) or (bl / s).toInt()
        }
    }

    private fun mapToPalette(px: IntArray, pal: IntArray): ByteArray {
        val cache = IntArray(32768) { -1 }
        val out = ByteArray(px.size)
        for (i in px.indices) {
            val c = px[i]
            val key = (((c shr 19) and 0x1F) shl 10) or (((c shr 11) and 0x1F) shl 5) or ((c shr 3) and 0x1F)
            var v = cache[key]
            if (v < 0) {
                val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
                var best = 0; var bd = Int.MAX_VALUE
                for (k in pal.indices) {
                    val p = pal[k]
                    val dr = r - ((p shr 16) and 0xFF); val dg = g - ((p shr 8) and 0xFF); val db = b - (p and 0xFF)
                    val d = dr * dr * 3 + dg * dg * 4 + db * db * 2
                    if (d < bd) { bd = d; best = k }
                }
                cache[key] = best; v = best
            }
            out[i] = v.toByte()
        }
        return out
    }

    // ---------- LZW 압축 (GIF 규격) ----------
    private fun lzw(idx: ByteArray) {
        out.write(8) // 최소 코드 크기
        val blocks = ByteArrayOutputStream()
        val clear = 256; val eof = 257
        var nBits = 9
        var maxcode = (1 shl nBits) - 1
        var freeEnt = clear + 2
        var clearFlag = false
        var cur = 0; var curBits = 0
        val table = HashMap<Int, Int>(8192)

        fun output(code: Int) {
            cur = cur or (code shl curBits)
            curBits += nBits
            while (curBits >= 8) { blocks.write(cur and 0xFF); cur = cur ushr 8; curBits -= 8 }
            if (freeEnt > maxcode || clearFlag) {
                if (clearFlag) {
                    nBits = 9; maxcode = (1 shl nBits) - 1; clearFlag = false
                } else {
                    nBits++
                    maxcode = if (nBits == 12) 4096 else (1 shl nBits) - 1
                }
            }
            if (code == eof) {
                while (curBits > 0) { blocks.write(cur and 0xFF); cur = cur ushr 8; curBits -= 8 }
            }
        }

        output(clear)
        var ent = idx[0].toInt() and 0xFF
        for (i in 1 until idx.size) {
            val c = idx[i].toInt() and 0xFF
            val key = (c shl 12) + ent
            val found = table[key]
            if (found != null) { ent = found; continue }
            output(ent)
            ent = c
            if (freeEnt < 4096) {
                table[key] = freeEnt++
            } else {
                table.clear()
                freeEnt = clear + 2
                clearFlag = true
                output(clear)
            }
        }
        output(ent)
        output(eof)
        val data = blocks.toByteArray()
        var p = 0
        while (p < data.size) {
            val n = minOf(255, data.size - p)
            out.write(n); out.write(data, p, n); p += n
        }
        out.write(0)
    }
}

/** H.264 MP4 저장 (MediaCodec) */
object Mp4Writer {
    fun write(fd: FileDescriptor, frames: List<Bitmap>, fps: Int, repeat: Int) {
        writeFrames(fd, frames[0].width, frames[0].height, frames.size * max(1, repeat), fps) { frames[it % frames.size] }
    }

    /** total장의 프레임을 provider(번호)로 하나씩 받아 저장 (메모리에 다 올리지 않음) */
    fun writeFrames(fd: FileDescriptor, width: Int, height: Int, total: Int, fps: Int, provider: (Int) -> Bitmap) {
        val w = width and 1.inv()
        val h = height and 1.inv()
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, max(2_000_000, w * h * 4))
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        var muxStarted = false
        val info = MediaCodec.BufferInfo()
        var inIdx = 0
        var eosSent = false
        var done = false
        val px = IntArray(w * h)
        try {
            while (!done) {
                if (!eosSent) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val pts = inIdx * 1_000_000L / fps
                        if (inIdx < total) {
                            val img = codec.getInputImage(i)
                            val bmp = provider(inIdx)
                            bmp.getPixels(px, 0, w, 0, 0, w, h)
                            if (img != null) fillYuv(img, px, w, h)
                            codec.queueInputBuffer(i, 0, w * h * 3 / 2, pts, 0)
                            inIdx++
                        } else {
                            codec.queueInputBuffer(i, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eosSent = true
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start(); muxStarted = true
                } else if (o >= 0) {
                    val buf = codec.getOutputBuffer(o)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                    if (info.size > 0 && muxStarted && buf != null) {
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        muxer.writeSampleData(track, buf, info)
                    }
                    codec.releaseOutputBuffer(o, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) done = true
                }
            }
        } finally {
            codec.stop(); codec.release()
            if (muxStarted) muxer.stop()
            muxer.release()
        }
    }

    private fun fillYuv(img: Image, px: IntArray, w: Int, h: Int) {
        val yP = img.planes[0]; val uP = img.planes[1]; val vP = img.planes[2]
        val yb = yP.buffer; val ub = uP.buffer; val vb = vP.buffer
        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = px[y * w + x]
                val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
                yb.put(y * yP.rowStride + x * yP.pixelStride, (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255).toByte())
                if ((y and 1) == 0 && (x and 1) == 0) {
                    val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    ub.put((y / 2) * uP.rowStride + (x / 2) * uP.pixelStride, u.toByte())
                    vb.put((y / 2) * vP.rowStride + (x / 2) * vP.pixelStride, v.toByte())
                }
            }
        }
    }
}

object AnimExport {

    fun insert(ctx: Context, name: String, mime: String, video: Boolean, sub: String = ""): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH,
                (if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/" + APP_NAME + sub)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val coll = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        return ctx.contentResolver.insert(coll, values)
    }

    fun publish(ctx: Context, uri: Uri) {
        val v = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        ctx.contentResolver.update(uri, v, null, null)
    }

    /** 프레임 이미지들을 같은 크기로 만든다 (MP4는 짝수 크기 필요) */
    fun frameBitmaps(cv: CanvasView, maxSide: Int): List<Bitmap> {
        val doc = cv.doc
        val s = minOf(1f, maxSide.toFloat() / max(doc.width, doc.height))
        return doc.frames().map { cv.renderFrame(it, s) }
    }

    fun exportGif(ctx: Context, frames: List<Bitmap>, fps: Int, loop: Boolean, name: String): Uri? {
        val uri = insert(ctx, "${name}_${System.currentTimeMillis() / 1000}.gif", "image/gif", false) ?: return null
        ctx.contentResolver.openOutputStream(uri)?.use { os ->
            val bos = java.io.BufferedOutputStream(os)
            val g = GifWriter(bos, frames[0].width, frames[0].height, max(2, 100 / fps.coerceAtLeast(1)), loop)
            for (f in frames) g.addFrame(f)
            g.finish()
            bos.flush()
        }
        publish(ctx, uri)
        return uri
    }

    fun exportMp4(ctx: Context, frames: List<Bitmap>, fps: Int, repeat: Int, name: String): Uri? {
        val uri = insert(ctx, "${name}_${System.currentTimeMillis() / 1000}.mp4", "video/mp4", true) ?: return null
        ctx.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd -> Mp4Writer.write(pfd.fileDescriptor, frames, fps, repeat) }
        publish(ctx, uri)
        return uri
    }

    fun exportPngFrames(ctx: Context, frames: List<Bitmap>, name: String): Int {
        val stamp = System.currentTimeMillis() / 1000
        var n = 0
        frames.forEachIndexed { i, b ->
            val uri = insert(ctx, String.format("%s_%03d.png", name, i + 1), "image/png", false, "/${name}_$stamp") ?: return@forEachIndexed
            ctx.contentResolver.openOutputStream(uri)?.use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            publish(ctx, uri); n++
        }
        return n
    }
}
