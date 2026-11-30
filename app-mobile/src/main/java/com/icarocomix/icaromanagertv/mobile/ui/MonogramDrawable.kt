package com.icarocomix.icaromanagertv.mobile.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable

/**
 * Icona di ripiego per un'app non installata sul telefono (da cui altrimenti prendo l'icona
 * vera): quadrato arrotondato nel colore del marchio con l'iniziale in bianco. Disegnata in
 * codice per non includere nell'app loghi di terzi.
 */
class MonogramDrawable(private val text: String, color: Int) : Drawable() {

    private val background = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val letters = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = 0xFFFFFFFF.toInt()
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        rect.set(b)
        // Stesso raggio relativo delle icone a "squircle" dei launcher: si affianca bene alle
        // icone vere delle altre app.
        val radius = b.width() * CORNER_RATIO
        canvas.drawRoundRect(rect, radius, radius, background)
        // Testo più piccolo per i monogrammi di due caratteri (es. "D+").
        letters.textSize = b.height() * if (text.length > 1) 0.42f else 0.56f
        val baseline = b.exactCenterY() - (letters.descent() + letters.ascent()) / 2
        canvas.drawText(text, b.exactCenterX(), baseline, letters)
    }

    override fun setAlpha(alpha: Int) {
        background.alpha = alpha
        letters.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        background.colorFilter = colorFilter
        letters.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        const val CORNER_RATIO = 0.22f
    }
}
