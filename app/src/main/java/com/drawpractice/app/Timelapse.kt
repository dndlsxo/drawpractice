package com.drawpractice.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

/** 타임랩스: 그림이 바뀔 때마다 작은 화면을 JPEG로 저장해 두었다가 MP4로 만든다 */
object Timelapse {
    private val exec = Executors.newSingleThreadExecutor()
    private val counters = ConcurrentHashMap<String, AtomicInteger>()

    fun dir(ctx: Context, id: String) = File(ProjectStore.dir(ctx, id), "timelapse").apply { mkdirs() }

    private fun files(ctx: Context, id: String): List<File> =
        dir(ctx, id).listFiles { f -> f.name.endsWith(".jpg") }?.sortedBy { it.name } ?: emptyList()

    fun count(ctx: Context, id: String): Int = files(ctx, id).size

    /** bmp는 이 함수가 맡아서 저장 후 재활용한다 */
    fun capture(ctx: Context, id: String, bmp: Bitmap) {
        val app = ctx.applicationContext
        exec.execute {
            try {
                val c = counters.getOrPut(id) {
                    val last = files(app, id).lastOrNull()?.nameWithoutExtension?.toIntOrNull() ?: 0
                    AtomicInteger(last)
                }
                val n = c.incrementAndGet()
                FileOutputStream(File(dir(app, id), String.format("%06d.jpg", n))).use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            } catch (_: Exception) {
            } finally {
                bmp.recycle()
            }
        }
    }

    /** 저장 대기 중인 프레임이 다 쓰일 때까지 기다림 (테스트·내보내기 전) */
    fun flush() {
        val done = java.util.concurrent.CountDownLatch(1)
        exec.execute { done.countDown() }
        done.await(10, java.util.concurrent.TimeUnit.SECONDS)
    }

    fun clear(ctx: Context, id: String) {
        flush()
        dir(ctx, id).listFiles()?.forEach { it.delete() }
        counters.remove(id)
    }

    /**
     * MP4로 만들기. 1분(30fps × 60초)을 넘으면 고르게 건너뛰고, 마지막 장면은 2초 보여 준다.
     * 프레임이 없으면 null.
     */
    fun export(ctx: Context, id: String, name: String, fps: Int = 30): Uri? {
        flush()
        val list = files(ctx, id)
        if (list.isEmpty()) return null
        val maxFrames = fps * 60
        val picked = if (list.size <= maxFrames) list else List(maxFrames) { list[(it.toLong() * list.size / maxFrames).toInt()] }
        val first = BitmapFactory.decodeFile(picked[0].absolutePath) ?: return null
        val w = first.width; val h = first.height
        first.recycle()
        val hold = fps * 2
        val total = picked.size + hold
        val uri = AnimExport.insert(ctx, "${name}_timelapse_${System.currentTimeMillis() / 1000}.mp4", "video/mp4", true) ?: return null
        var cur: Bitmap? = null
        var curIdx = -1
        val blank = Bitmap.createBitmap(max(2, w), max(2, h), Bitmap.Config.ARGB_8888)
        ctx.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
            Mp4Writer.writeFrames(pfd.fileDescriptor, w, h, total, fps) { i ->
                val k = i.coerceAtMost(picked.size - 1)
                if (k != curIdx) {
                    cur?.recycle()
                    val b = BitmapFactory.decodeFile(picked[k].absolutePath)
                    // 크기가 다른 프레임(캔버스 크기 변경 등)은 맞춰 줌
                    cur = if (b != null && (b.width != w || b.height != h)) Bitmap.createScaledBitmap(b, w, h, true).also { b.recycle() } else b
                    curIdx = k
                }
                cur ?: blank
            }
        }
        cur?.recycle(); blank.recycle()
        AnimExport.publish(ctx, uri)
        return uri
    }
}
