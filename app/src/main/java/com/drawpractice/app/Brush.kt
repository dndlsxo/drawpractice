package com.drawpractice.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 브러시 종류.
 * flow = 도장(dab) 하나의 불투명도, spacing = 지름 대비 도장 간격,
 * minRatio = 필압이 0일 때의 최소 굵기 비율.
 */
enum class BrushType(
    val label: String,
    val flow: Float,
    val spacing: Float,
    val minRatio: Float,
    val stamp: Int,
) {
    PEN("펜", 1f, 0.06f, 0.12f, STAMP_NONE),
    PENCIL("연필", 0.55f, 0.12f, 0.35f, STAMP_PENCIL),
    MARKER("마커", 1f, 0.06f, 0.85f, STAMP_NONE),
    AIRBRUSH("에어브러시", 0.10f, 0.12f, 0.5f, STAMP_SOFT),
    SOFT("부드러운 펜", 0.5f, 0.10f, 0.2f, STAMP_SOFT),
}

const val STAMP_NONE = 0
const val STAMP_SOFT = 1
const val STAMP_PENCIL = 2

object Stamps {
    private const val S = 128

    /** 가장자리로 갈수록 흐려지는 원 (ALPHA_8 → 그릴 때 Paint 색이 쓰임) */
    val soft: Bitmap by lazy {
        val b = Bitmap.createBitmap(S, S, Bitmap.Config.ALPHA_8)
        val px = ByteArray(S * S)
        val c = (S - 1) / 2f
        for (y in 0 until S) for (x in 0 until S) {
            val d = sqrt(((x - c) * (x - c) + (y - c) * (y - c)).toDouble()).toFloat() / c
            val a = if (d >= 1f) 0f else {
                val t = 1f - d
                t * t * (3f - 2f * t)
            }
            px[y * S + x] = (a * 255f).toInt().toByte()
        }
        b.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(px))
        b
    }

    /** 오톨도톨한 연필 질감 원 4종 */
    val pencil: Array<Bitmap> by lazy {
        Array(4) { seed ->
            val n = 64
            val b = Bitmap.createBitmap(n, n, Bitmap.Config.ALPHA_8)
            val px = ByteArray(n * n)
            val c = (n - 1) / 2f
            val rnd = Random(seed * 7919 + 13)
            for (y in 0 until n) for (x in 0 until n) {
                val d = sqrt(((x - c) * (x - c) + (y - c) * (y - c)).toDouble()).toFloat() / c
                val a = if (d >= 1f) 0f else {
                    val edge = if (d > 0.8f) (1f - d) / 0.2f else 1f
                    edge * (0.25f + 0.75f * rnd.nextFloat())
                }
                px[y * n + x] = (a * 255f).toInt().toByte()
            }
            b.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(px))
            b
        }
    }
}

class DabPainter {
    private val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stamp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()
    private val rnd = Random(1)

    /** 도장 하나를 찍는다. diameter는 캔버스 픽셀 단위. */
    fun dab(c: Canvas, type: BrushType, stampOverride: Int, x: Float, y: Float, diameter: Float, color: Int, alpha: Float) {
        val a = (alpha.coerceIn(0f, 1f) * 255f).toInt()
        if (a <= 0) return
        val d = max(diameter, 0.7f)
        val r = d / 2f
        val st = if (stampOverride >= 0) stampOverride else type.stamp
        when (st) {
            STAMP_NONE -> {
                circle.color = color
                circle.alpha = a
                c.drawCircle(x, y, r, circle)
            }
            STAMP_SOFT -> {
                stamp.color = color
                stamp.alpha = a
                dst.set(x - r, y - r, x + r, y + r)
                c.drawBitmap(Stamps.soft, null, dst, stamp)
            }
            else -> {
                stamp.color = color
                stamp.alpha = a
                dst.set(x - r, y - r, x + r, y + r)
                c.drawBitmap(Stamps.pencil[rnd.nextInt(4)], null, dst, stamp)
            }
        }
    }
}
