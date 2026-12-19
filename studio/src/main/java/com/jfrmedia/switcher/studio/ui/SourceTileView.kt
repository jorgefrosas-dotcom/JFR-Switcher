package com.jfrmedia.switcher.studio.ui

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.jfrmedia.switcher.studio.R
import com.jfrmedia.switcher.studio.canvas.AspectFrameLayout
import com.jfrmedia.switcher.studio.rtc.CameraSession
import com.jfrmedia.switcher.studio.rtc.RtcCore
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/**
 * Tarjeta de una cámara en la parrilla de fuentes: preview en vivo,
 * número, nombre, estado y marca de capa (A/B).
 */
class SourceTileView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : AspectFrameLayout(context, attrs) {

    private val video: SurfaceViewRenderer
    private val txtNumber: TextView
    private val txtBadge: TextView
    private val txtName: TextView
    private val txtStatus: TextView
    private val txtHint: TextView
    private val txtBateria: TextView

    /** @JS-BATERIA-GRANDE: marco naranja que parpadea cuando la batería de la cámara está baja. */
    private var vistaAlerta: View? = null
    /** Marco verde de la cámara que está en programa (activa). */
    private var vistaMarcoActivo: View? = null
    private var animAlerta: android.animation.ObjectAnimator? = null
    private var bateriaBaja = false

    private var fijadoLocal = false
    private var rendererReady = false
    private var currentTrack: VideoTrack? = null
    private var slotIndex = 0

    init {
        aspect = 16f / 9f
        LayoutInflater.from(context).inflate(R.layout.view_source_tile, this, true)
        video = findViewById(R.id.tileVideo)
        txtNumber = findViewById(R.id.tileNumber)
        txtBadge = findViewById(R.id.tileBadge)
        txtName = findViewById(R.id.tileName)
        txtStatus = findViewById(R.id.tileStatus)
        txtHint = findViewById(R.id.tileHint)
        txtBateria = findViewById(R.id.tileBattery)
        // Marco de la cámara activa (en programa): verde. Va como vista hija para que la alerta
        // de batería (naranja parpadeante, arriba) pueda quedar por encima.
        val marco = View(context).apply {
            background = androidx.core.content.ContextCompat.getDrawable(
                context, R.drawable.bg_marco_camara_activa
            )
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        addView(
            marco,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        vistaMarcoActivo = marco
        // Marco de alerta (mismo dibujo del marco de «en programa», pero parpadeando).
        val borde = View(context).apply {
            background = androidx.core.content.ContextCompat.getDrawable(
                context, R.drawable.bg_marco_programa
            )
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        addView(
            borde,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        vistaAlerta = borde
        setBackgroundResource(R.drawable.bg_tile)
        isClickable = true
        isFocusable = true
    }

    /** Ajusta la forma de la tarjeta: 16:9 en horizontal, 9:16 en vertical. */
    fun modoVertical(vertical: Boolean) {
        aspect = if (vertical) 9f / 16f else 16f / 9f
        requestLayout()
    }

    /** Forma exacta de la tarjeta (en Modo Studio vertical se aplana a 3:4 para bajar el alto). */
    fun modoAspecto(valor: Float) {
        aspect = valor
        requestLayout()
    }

    /**
     * Guarda la rotación que reporta el celular.
     *
     * La miniatura **no se gira a mano**: el `SurfaceViewRenderer` de WebRTC ya orienta el cuadro
     * (usa la rotación del `VideoFrame`) y ajusta la proporción. Girar o escalar la vista encima de
     * eso recortaba y ampliaba la imagen, que es lo que se veía mal.
     */
    fun fijarRotacion(grados: Int) {
        rotacionCuadro = ((grados % 360) + 360) % 360
        dejarVisorEnSuSitio()
    }

    private fun dejarVisorEnSuSitio() {
        if (width <= 0 || height <= 0) return
        // Sin giro ni escala propios: mandan el renderizador y el tamaño de la tarjeta.
        if (video.rotation != 0f) video.rotation = 0f
        if (video.scaleX != 1f) video.scaleX = 1f
        if (video.scaleY != 1f) video.scaleY = 1f
        val lp = video.layoutParams
        if (lp != null &&
            (lp.width != ViewGroup.LayoutParams.MATCH_PARENT ||
                lp.height != ViewGroup.LayoutParams.MATCH_PARENT)
        ) {
            video.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            video.requestLayout()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Al cambiar el tamaño de la tarjeta (otra fila, otro formato) se deja otra vez en su sitio.
        dejarVisorEnSuSitio()
    }

    /** Rotación real del cuadro que reporta el celular (0/90/180/270). */
    private var rotacionCuadro = 0

    /** Tarjetas chicas (las 6 cámaras en una fila): letras más pequeñas y sin sobras. */
    fun modoCompacto(chico: Boolean) {
        txtName.textSize = if (chico) 9f else 11f
        txtStatus.textSize = if (chico) 8f else 10f
        txtNumber.textSize = if (chico) 9f else 12f
        txtBadge.textSize = if (chico) 9f else 11f
        txtBateria.textSize = if (chico) 22f else 26f
    }

    /**
     * Tarjetas angostas (celular en vertical, 2 por fila): el nombre tiene que caber completo y el
     * estado pasa a ser un **punto de color** (verde conectada / gris desconectada), porque el
     * texto «Sin conectar» no entra (Jorge, 29/10).
     */
    fun modoMuyCompacto() {
        txtName.textSize = 8f
        txtStatus.textSize = 7f
        txtNumber.textSize = 9f
        txtBadge.textSize = 8f
        txtBateria.textSize = 20f
        txtName.maxLines = 1
        txtStatus.maxLines = 1
        estadoComoIcono = true
        pintarEstado()
    }

    /** El estado se dibuja como punto de color en vez de texto. */
    private var estadoComoIcono = false
    private var conectada = false

    /** Punto verde si está conectada, gris si no. */
    private fun pintarEstado() {
        if (!estadoComoIcono) return
        txtStatus.text = ""
        txtStatus.setBackgroundResource(
            if (conectada) R.drawable.bg_dot_green else R.drawable.bg_dot_gray
        )
        val lado = (10 * resources.displayMetrics.density).toInt()
        txtStatus.layoutParams = (txtStatus.layoutParams as? ViewGroup.LayoutParams)?.apply {
            width = lado
            height = lado
        }
        txtStatus.visibility = View.VISIBLE
    }

    /** Cambia el texto del estado y, si toca, el punto de color. */
    private fun estado(texto: String, conectadaAhora: Boolean) {
        conectada = conectadaAhora
        txtStatus.text = texto
        pintarEstado()
    }

    /** Nombre fijo de la tarjeta en Modo TCG (manda sobre el que reporta el celular). */
    private var nombreFijo: String? = null

    fun ponerNombre(t: String) {
        nombreFijo = t
        txtName.text = t
    }

    /** Botón pequeño en la esquina de la tarjeta (Modo TCG: la lente de la cámara 4). */
    fun botonEsquina(texto: String, chico: Boolean = false, accion: () -> Unit): TextView {
        val b = TextView(context).apply {
            text = texto
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (chico) 9f else 11f)
            setTextColor(0xFFECEEF2.toInt())
            if (chico) setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
            else setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xDD1A1C22.toInt())
                cornerRadius = dp(10f).toFloat()
                setStroke(dp(1f).toInt().coerceAtLeast(1), 0xFF4A4F5C.toInt())
            }
            setOnClickListener { accion() }
        }
        val p = android.widget.FrameLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        )
        p.gravity = android.view.Gravity.TOP or android.view.Gravity.END
        p.setMargins(0, dp(6f), dp(6f), 0)
        addView(b, p)
        return b
    }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()
    fun setup(index: Int, onClick: () -> Unit) {
        slotIndex = index
        txtNumber.text = (index + 1).toString()
        txtName.text = "Cámara ${index + 1}"
        estado("Sin conectar", false)
        ensureRenderer()
        setOnClickListener { onClick() }
    }

    private fun ensureRenderer() {
        if (rendererReady) return
        video.init(RtcCore.eglBase.eglBaseContext, null)
        video.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
        video.setEnableHardwareScaler(true)
        video.setMirror(false)
        rendererReady = true
    }

    /**
     * Muestra u oculta el video de la tarjeta.
     *
     * Se usa al desplazar el panel de fuentes: la capa del `SurfaceView` no se recorta con el
     * scroll y se dibujaba encima del monitor. Al ocultarla hay que **borrar el cuadro**, porque si
     * no la última imagen se queda pintada y parece que la cámara está congelada.
     */
    fun mostrarVideoSiSeVe(seVe: Boolean) {
        if (currentTrack == null) return
        if (seVe) {
            if (video.visibility != View.VISIBLE) video.visibility = View.VISIBLE
        } else {
            runCatching { video.clearImage() }
            if (video.visibility != View.INVISIBLE) video.visibility = View.INVISIBLE
        }
    }

    fun bind(session: CameraSession, track: VideoTrack) {
        ensureRenderer()
        // La pista puede llegar ya liberada si la sesión se cerró entre el aviso y este hilo
        // (pasa al reconectar la cámara). Antes tronaba con «MediaStreamTrack has been disposed».
        runCatching { currentTrack?.removeSink(video) }
        currentTrack = track
        runCatching { track.addSink(video) }
        video.visibility = View.VISIBLE
        txtHint.visibility = View.GONE
        txtName.text = session.name
        val w = if (session.anchoEnvio > 0) session.anchoEnvio else session.preset.width
        val h = if (session.altoEnvio > 0) session.altoEnvio else session.preset.height
        estado("En vivo · $w×$h", true)
        actualizarBateria(session.battery)
        refreshBorder()
    }

    /**
     * Fuente local (cámara de la propia tablet): no hay sesión remota, solo la pista.
     */
    fun bindLocal(track: VideoTrack, nombre: String) {
        fijadoLocal = true
        ensureRenderer()
        runCatching { currentTrack?.removeSink(video) }
        currentTrack = track
        runCatching { track.addSink(video) }
        video.visibility = View.VISIBLE
        txtHint.visibility = View.GONE
        txtName.text = nombre
        estado("En vivo · esta tablet", true)
        refreshBorder()
    }

    /** Estado de la fuente local sin sesión: encendida o apagada. */
    /** Suelta la cámara local fija (para poder limpiar la tarjeta otra vez). */
    fun soltarLocal() {
        fijadoLocal = false
        clearSession()
    }

    fun setEstadoLocal(encendida: Boolean, nombre: String = "Tablet") {
        if (!encendida) fijadoLocal = false
        txtName.text = nombre
        txtNumber.text = "T"
        txtBateria.visibility = View.GONE
        ponerAlertaBateria(false)
        if (!encendida) {
            runCatching { currentTrack?.removeSink(video) }
            currentTrack = null
            video.visibility = View.INVISIBLE
            txtHint.visibility = View.VISIBLE
            estado("Toca para encender", false)
            setBackgroundResource(R.drawable.bg_tile)
        } else {
            estado("En vivo · esta tablet", true)
        }
    }

    fun refreshInfo(session: CameraSession?, respaldoPedido: Boolean = false) {
        if (session == null) {
            estado("Sin conectar", false)
            txtBateria.visibility = View.GONE
            ponerAlertaBateria(false)
            return
        }
        txtName.text = nombreFijo ?: session.name
        actualizarBateria(session.battery)
        val conectadaAhora = session.state == com.jfrmedia.switcher.studio.rtc.CamState.STREAMING ||
            session.state == com.jfrmedia.switcher.studio.rtc.CamState.CONNECTED
        val texto = when (session.state) {
            com.jfrmedia.switcher.studio.rtc.CamState.STREAMING ->
                "${session.fps.coerceAtLeast(0)} fps"

            com.jfrmedia.switcher.studio.rtc.CamState.CONNECTING -> "Conectando…"
            com.jfrmedia.switcher.studio.rtc.CamState.CONNECTED -> "Emparejada"
            com.jfrmedia.switcher.studio.rtc.CamState.ERROR -> session.lastError.ifEmpty { "Error" }
            com.jfrmedia.switcher.studio.rtc.CamState.CLOSED -> "Desconectada"
        }
        // Respaldo local: el switcher está grabando y se ve si cada cámara confirmó el suyo.
        val respaldo = when {
            !conectadaAhora -> ""
            session.grabandoLocal -> " · REC local"
            respaldoPedido -> " · sin respaldo"
            else -> ""
        }
        estado(texto + respaldo, conectadaAhora)
    }

    /**
     * @JS-BATERIA-GRANDE (14/12/2026): batería visible y grande en la tarjeta (todos los modos).
     * Con 20 % o menos se pone en naranja y el marco de la tarjeta parpadea.
     */
    private fun actualizarBateria(nivel: Int) {
        if (nivel !in 1..100) {
            txtBateria.visibility = View.GONE
            ponerAlertaBateria(false)
            return
        }
        txtBateria.text = "$nivel%"
        txtBateria.setTextColor(
            androidx.core.content.ContextCompat.getColor(
                context,
                if (nivel <= 20) R.color.accent else R.color.text_primary
            )
        )
        txtBateria.visibility = View.VISIBLE
        ponerAlertaBateria(nivel <= 20)
    }

    private fun ponerAlertaBateria(activa: Boolean) {
        val vista = vistaAlerta ?: return
        bateriaBaja = activa
        if (!activa) {
            animAlerta?.cancel()
            animAlerta = null
            vista.alpha = 1f
            vista.visibility = View.GONE
            return
        }
        if (vista.visibility != View.VISIBLE || animAlerta == null) {
            vista.visibility = View.VISIBLE
            animAlerta?.cancel()
            animAlerta = android.animation.ObjectAnimator.ofFloat(vista, View.ALPHA, 0.2f, 1f).apply {
                duration = 550
                repeatCount = android.animation.ValueAnimator.INFINITE
                repeatMode = android.animation.ValueAnimator.REVERSE
                start()
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animAlerta?.cancel()
        animAlerta = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (bateriaBaja) ponerAlertaBateria(true)
    }

    fun clearSession() {
        // Si la tarjeta está mostrando una cámara local fija (Modo TCG: la de la tablet),
        // no se limpia: los refrescos de la parrilla la dejaban en negro al instante.
        if (fijadoLocal) return
        runCatching { currentTrack?.removeSink(video) }
        currentTrack = null
        video.visibility = View.INVISIBLE
        txtHint.visibility = View.VISIBLE
        txtName.text = nombreFijo ?: "Cámara ${slotIndex + 1}"
        estado("Sin conectar", false)
        txtBadge.visibility = View.GONE
        chipPantalla?.visibility = View.GONE
        txtBateria.visibility = View.GONE
        ponerAlertaBateria(false)
        setBackgroundResource(R.drawable.bg_tile)
    }

    fun setLayerMark(layer: Char?) {
        if (layer == null) {
            txtBadge.visibility = View.GONE
        } else {
            txtBadge.visibility = View.VISIBLE
            txtBadge.text = layer.toString()
        }
        refreshBorder()
    }

    /** Etiqueta que distingue una **pantalla de juego** de una cámara en la parrilla. */
    private var chipPantalla: TextView? = null

    /**
     * Marca la tarjeta con «PANTALLA» cuando el celular está compartiendo el juego.
     *
     * Importante en Modo Gaming: el mismo celular puede mandar su cámara y su pantalla a la vez, y
     * los dos nombres se parecen; sin esta marca no se sabe cuál es cuál (Jorge, 9/12/2026).
     */
    fun marcarPantalla(activa: Boolean) {
        if (!activa) {
            chipPantalla?.visibility = View.GONE
            return
        }
        val chip = chipPantalla ?: run {
            val nuevo = TextView(context).apply {
                text = "PANTALLA"
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 8f)
                setTextColor(0xFF0C0E11.toInt())
                setPadding(dp(5f), dp(1f), dp(5f), dp(1f))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0xFFF26B21.toInt())
                    cornerRadius = dp(8f).toFloat()
                }
            }
            val p = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            p.gravity = android.view.Gravity.TOP or android.view.Gravity.START
            p.setMargins(dp(6f), dp(6f), 0, 0)
            addView(nuevo, p)
            chipPantalla = nuevo
            nuevo
        }
        chip.visibility = View.VISIBLE
    }

    /**
     * Marco de la fuente que está **en programa** (activa): verde.
     * Se dibuja como `foreground`, así convive con el fondo de capa A/B y con la alerta de
     * batería baja (naranja parpadeante), que es un borde aparte (Jorge, 14/12/2026).
     */
    fun marcarEnPrograma(activo: Boolean) {
        vistaMarcoActivo?.visibility = if (activo) View.VISIBLE else View.GONE
    }

    private fun refreshBorder() {
        // El marcador de capa se colorea por capa: A naranja, B azul.
        if (txtBadge.visibility != View.VISIBLE) {
            setBackgroundResource(R.drawable.bg_tile)
            return
        }
        setBackgroundResource(
            if (txtBadge.text.toString() == "A") R.drawable.bg_tile_a else R.drawable.bg_tile_b
        )
    }

    fun release() {
        animAlerta?.cancel()
        animAlerta = null
        currentTrack?.removeSink(video)
        currentTrack = null
        runCatching { video.release() }
        rendererReady = false
    }
}
