package com.jfrmedia.switcher.studio.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.jfrmedia.switcher.studio.canvas.CamItem
import com.jfrmedia.switcher.studio.canvas.ImageItem
import com.jfrmedia.switcher.studio.canvas.MediaItem
import com.jfrmedia.switcher.studio.canvas.Scene

/**
 * Miniatura **esquemática** de una escena: dibuja los recuadros de cada fuente (cámaras, imágenes,
 * textos y medios) dentro del chip, para reconocer la composición de un vistazo.
 *
 * Se usa solo cuando la escena todavía no se ha puesto al aire y no hay una captura real del
 * monitor (Jorge, 14/12/2026). La captura real la guarda `EscenaGaming.miniatura`.
 */
class VistaEscena(context: Context) : View(context) {

    private var escena: Scene? = null

    private val dm = resources.displayMetrics
    private val fondo = Paint().apply { color = Color.parseColor("#0C0E11") }
    private val caja = Paint().apply { style = Paint.Style.FILL }
    private val borde = Paint().apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#5A6678")
        strokeWidth = 1.5f * dm.density
    }
    private val texto = Paint().apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = 9f * dm.scaledDensity
        isAntiAlias = true
    }
    private val img = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    // @JS-HUECOS-COLOR: mismo orden que en el monitor: Cámara 1 azul, 2 rojo, 3 verde,
    // 4 amarillo, 5 morado, 6 cian y Tablet gris.
    private val colores = intArrayOf(
        0xFF2970F5.toInt(), 0xFFE63D38.toInt(), 0xFF29C25C.toInt(),
        0xFFF2C21F.toInt(), 0xFFA352EB.toInt(), 0xFF1FC2D1.toInt(), 0xFFB3B8C2.toInt()
    )
    private val r = RectF()

    fun setEscena(e: Scene) {
        escena = e
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fondo)
        val e = escena ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        for (item in e.items) {
            if (!item.visible || item.opacity <= 0.01f) continue
            r.set(item.rect.left * w, item.rect.top * h, item.rect.right * w, item.rect.bottom * h)
            when (item) {
                is CamItem -> {
                    caja.color = colores[((item.slot % colores.size) + colores.size) % colores.size]
                    canvas.drawRoundRect(r, 4f, 4f, caja)
                    canvas.drawRoundRect(r, 4f, 4f, borde)
                    if (r.width() > 40 * dm.density && r.height() > 18 * dm.density) {
                        canvas.drawText(
                            item.label.take(14),
                            r.centerX(),
                            r.centerY() + texto.textSize / 3f,
                            texto
                        )
                    }
                }
                is MediaItem -> {
                    caja.color = Color.parseColor("#2A3140")
                    canvas.drawRoundRect(r, 4f, 4f, caja)
                    canvas.drawRoundRect(r, 4f, 4f, borde)
                }
                is ImageItem -> {
                    img.alpha = (item.opacity * 255f).toInt().coerceIn(0, 255)
                    runCatching { canvas.drawBitmap(item.bitmap, null, r, img) }
                }
            }
        }
    }
}
