package com.vrcinema.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/** Draws the round menu button icons as bitmaps (uploaded to GL textures by the renderer). */
object IconFactory {
    const val BACK = 0
    const val PLAY = 1
    const val PAUSE = 2
    const val FWD = 3

    fun create(kind: Int): Bitmap {
        val size = 256
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)

        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD9101018.toInt() }
        c.drawCircle(128f, 128f, 124f, bg)

        val fg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }

        when (kind) {
            PLAY -> c.drawPath(triangle(104f, 70f, 104f, 186f, 194f, 128f), fg)
            PAUSE -> {
                c.drawRoundRect(RectF(88f, 72f, 120f, 184f), 8f, 8f, fg)
                c.drawRoundRect(RectF(136f, 72f, 168f, 184f), 8f, 8f, fg)
            }
            FWD -> {
                c.drawPath(triangle(58f, 64f, 58f, 160f, 122f, 112f), fg)
                c.drawPath(triangle(122f, 64f, 122f, 160f, 186f, 112f), fg)
                drawSeconds(c)
            }
            BACK -> {
                c.drawPath(triangle(198f, 64f, 198f, 160f, 134f, 112f), fg)
                c.drawPath(triangle(134f, 64f, 134f, 160f, 70f, 112f), fg)
                drawSeconds(c)
            }
        }
        return bmp
    }

    private fun drawSeconds(c: Canvas) {
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 52f
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
        c.drawText("$SEEK_SECONDS", 128f, 222f, text)
    }

    private fun triangle(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float): Path =
        Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
            lineTo(x3, y3)
            close()
        }
}
