package com.jfrmedia.switcher.studio.ui

import android.content.ClipData
import android.content.Context
import android.graphics.Bitmap
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.jfrmedia.switcher.studio.R
import com.jfrmedia.switcher.studio.canvas.AspectFrameLayout
import com.jfrmedia.switcher.studio.canvas.ImageItem
import kotlin.math.hypot

/**
 * Tarjeta de un overlay en la parrilla de fuentes: miniatura, nombre, marca de
 * seleccionado y botón para quitarlo. Tocar la tarjeta muestra u oculta el overlay
 * en el lienzo (switch rápido), igual que se hace con las cámaras.
 */
class OverlayTileView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : AspectFrameLayout(context, attrs) {

    private val thumb: ImageView
    private val name: TextView
    private val badge: TextView
    private val off: TextView
    private val delete: TextView

    /** @JS-OVERLAY-BIBLIOTECA: dato que viaja al arrastrar el chip (lo lee el monitor al soltar). */
    private var arrastre: Any? = null
    private var arrX = 0f
    private var arrY = 0f
    private var arrastrando = false

    init {
        aspect = 16f / 9f
        LayoutInflater.from(context).inflate(R.layout.view_overlay_tile, this, true)
        thumb = findViewById(R.id.overlayThumb)
        name = findViewById(R.id.overlayName)
        badge = findViewById(R.id.overlayBadge)
        off = findViewById(R.id.overlayOff)
        delete = findViewById(R.id.overlayDelete)
        setBackgroundResource(R.drawable.bg_tile)
        isClickable = true
        isFocusable = true
        // Arrastrar el chip hacia el monitor: al pasar el umbral se inicia el arrastre y se
        // suelta un overlay nuevo en la escena (también se puede repetir la misma imagen).
        setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    arrX = e.rawX
                    arrY = e.rawY
                    arrastrando = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!arrastrando && arrastre != null &&
                        hypot((e.rawX - arrX).toDouble(), (e.rawY - arrY).toDouble()) >
                        4f * resources.displayMetrics.density
                    ) {
                        arrastrando = true
                        iniciarArrastre()
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    arrastrando = false
                    false
                }
                else -> false
            }
        }
    }

    private fun iniciarArrastre() {
        val dato = arrastre ?: return
        val clip = ClipData.newPlainText("overlay", "jfr-overlay")
        startDragAndDrop(clip, View.DragShadowBuilder(this), dato, 0)
    }

    /** Ajusta la forma de la tarjeta: 16:9 en horizontal, 9:16 en vertical. */
    fun modoVertical(vertical: Boolean) {
        aspect = if (vertical) 9f / 16f else 16f / 9f
        requestLayout()
    }

    /** Forma exacta de la tarjeta (en Modo Gaming van planas para que quepan las tres franjas). */
    fun modoAspecto(valor: Float) {
        aspect = valor
        requestLayout()
    }

    /**
     * @JS-OVERLAY-BIBLIOTECA (14/12/2026): el chip ya no es "la imagen de esta escena", es una
     * entrada de la biblioteca. [enEscena] dice si la escena actual lo usa; [encendido] si está
     * visible. Tocar = encender/apagar (no borra); la X sí elimina.
     */
    fun bind(
        nombre: String,
        bitmap: Bitmap?,
        encendido: Boolean,
        seleccionado: Boolean,
        enEscena: Boolean = true,
        arrastre: Any? = null,
        onTap: () -> Unit,
        onDelete: () -> Unit
    ) {
        if (bitmap != null) thumb.setImageBitmap(bitmap)
        name.text = nombre
        off.visibility = if (enEscena && !encendido) View.VISIBLE else View.GONE
        thumb.alpha = if (enEscena && !encendido) 0.3f else 1f
        badge.visibility = if (seleccionado) View.VISIBLE else View.GONE
        this.arrastre = arrastre
        setBackgroundResource(
            if (seleccionado) R.drawable.bg_tile_a else R.drawable.bg_tile
        )
        setOnClickListener { onTap() }
        delete.setOnClickListener { onDelete() }
        // Visible en el lienzo = está en programa: se marca con el marco naranja.
        marcarEnPrograma(enEscena && encendido)
    }

    /** Marco naranja cuando este overlay está en programa. */
    fun marcarEnPrograma(activo: Boolean) {
        foreground = if (activo) {
            androidx.core.content.ContextCompat.getDrawable(context, R.drawable.bg_marco_programa)
        } else {
            null
        }
    }
}
