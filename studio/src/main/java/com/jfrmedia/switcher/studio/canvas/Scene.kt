package com.jfrmedia.switcher.studio.canvas

import android.graphics.Bitmap
import android.graphics.RectF
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReferenceArray

/** Elemento del lienzo: cámara, imagen u (más adelante) texto. */
sealed class CanvasItem(val id: Long) {
    /** Rectángulo en coordenadas normalizadas 0..1 del lienzo. */
    val rect = RectF(0f, 0f, 1f, 1f)

    @Volatile var opacity: Float = 1f
    @Volatile var visible: Boolean = true
    @Volatile var radiusDp: Float = 0f

    /**
     * Modo de fusión para **textos e imágenes** (las cámaras siempre van normal):
     * 0 = normal, 1 = multiplicar, 2 = sumar, 3 = pantalla.
     */
    @Volatile var fusion: Int = 0

    /**
     * @JS-RECORTE (15/12/2026): zona visible de la fuente dentro del recuadro, en coordenadas
     * normalizadas de la fuente (0..1, origen arriba-izquierda). (0,0,1,1) = sin recorte.
     * Sirve para cámaras, overlays, textos y medios.
     */
    val crop = RectF(0f, 0f, 1f, 1f)

    val width: Float get() = rect.width()
    val height: Float get() = rect.height()
}

/** Cámara en el lienzo (slot 0..5, y 6 = cámara de la tablet). */
class CamItem(id: Long, var slot: Int) : CanvasItem(id) {
    var label: String = "Cámara ${slot + 1}"

    /**
     * Zoom óptico simulado: 1 = plano completo tal cual llega del celular.
     * Se aplica recortando el cuadro de la fuente (no deforma), con [panX]/[panY]
     * para mover el encuadre dentro de ese recorte.
     */
    var zoom: Float = 1f

    /** Desplazamiento del encuadre, -1..1 (0 = centrado). */
    var panX: Float = 0f
    var panY: Float = 0f

    /**
     * Si es `true`, el cuadro se **encaja completo** dentro del recuadro (se ven las cuatro orillas,
     * con franjas negras si sobra espacio) en vez de recortarse para llenarlo.
     *
     * Se usa en la cámara de mesa del Modo Pokémon TCG: el área de juego no se puede recortar
     * (Jorge, 23/11/2026).
     */
    @Volatile
    var encajar: Boolean = false

    // --- Ajustes de imagen por cámara (no afectan el encuadre) ---
    /** Brillo, -1..1 (0 = normal). */
    var luz: Float = 0f

    /** Contraste, -1..1 (0 = normal). */
    var contraste: Float = 0f

    /** Balance de blancos (verde ↔ magenta), -1..1. */
    var wb: Float = 0f


    /** Saturación de color, -1..1 (0 = normal). */
    var color: Float = 0f

    /** Viñeta: oscurece las orillas, 0..1. */
    var vineta: Float = 0f

    /** Posterización: reduce la cantidad de niveles de color, 0..1. */
    var poster: Float = 0f

    /**
     * Color (ARGB) del marco que se dibuja alrededor de la cámara; 0 = sin marco.
     * En el Modo Pokémon TCG marca las cámaras de los jugadores con el color del banner en uso,
     * para que no se confundan con la imagen de la mesa.
     */
    var marcoColor: Int = 0

    /** Grosor del marco en px de referencia (5 = el de siempre). */
    var marcoGrosor: Float = 5f

    fun resetImagen() {
        luz = 0f
        contraste = 0f
        wb = 0f
        color = 0f
        vineta = 0f
        poster = 0f
    }

    fun resetZoom() {
        zoom = 1f
        panX = 0f
        panY = 0f
    }
}

/**
 * Medio que se reproduce encima del programa: un video pregrabado o una imagen fija
 * (intro, cuenta regresiva, despedida, "volvemos pronto", publicidad).
 */
class MediaItem(
    id: Long,
    val uri: String,
    val video: Boolean,
    var label: String = if (video) "Video" else "Imagen"
) : CanvasItem(id) {
    /** Mientras está visible tapa al programa; al terminar (o al tocarlo) se quita. */
    var reproduciendo: Boolean = false
}

/** Imagen (logo, banner, mensaje). También es la base de [TextoItem]. */
open class ImageItem(
    id: Long,
    val bitmap: Bitmap,
    var label: String = "Imagen",
    /** URI original, para poder guardarla en una plantilla y volver a cargarla. */
    val uri: String? = null
) : CanvasItem(id)

/**
 * Texto encima del programa.
 *
 * Se dibuja igual que una imagen (el texto ya viene rasterizado en [bitmap]) y guarda de dónde
 * salió para poder volver a usarlo desde la biblioteca. La animación de entrada se calcula en el
 * compositor a partir de [animInicio].
 */
class TextoItem(
    id: Long,
    val texto: String,
    val fuente: String,
    val animacion: String,
    /** id del texto guardado en la biblioteca, si salió de ahí. */
    val guardadoId: String?,
    bitmap: Bitmap,
    /** Color y tamaño con que se dibujó: se guardan en la plantilla para poder rehacerlo. */
    val color: Int = android.graphics.Color.WHITE,
    val tamano: Float = 1f
) : ImageItem(id, bitmap, "Texto", null) {

    /** Momento (System.nanoTime) en que empezó a entrar. 0 = sin animación pendiente. */
    @Volatile var animInicio: Long = 0L

    /** Momento (System.nanoTime) en que empezó a salir. 0 = no está saliendo. */
    @Volatile var animSalida: Long = 0L

    @Volatile var animDuracionMs: Int = 800
}

/**
 * Escena del programa: lista ordenada de atrás hacia adelante.
 * Máximo 2 cámaras simultáneas; imágenes sin límite razonable.
 *
 * [aspect] cambia entre horizontal (16:9) y vertical (9:16) según la plantilla.
 */
class Scene(aspectInicial: Float = 16f / 9f) {

    @Volatile
    var aspect: Float = aspectInicial

    val items = CopyOnWriteArrayList<CanvasItem>()

    @Volatile
    var selectedId: Long? = null

    @Volatile
    var revision: Long = 0
        private set

    fun touch() {
        revision++
    }

    fun cams(): List<CamItem> = items.filterIsInstance<CamItem>()

    fun camAt(slot: Int): CamItem? = items.filterIsInstance<CamItem>().firstOrNull { it.slot == slot }

    fun images(): List<ImageItem> = items.filterIsInstance<ImageItem>()

    /** Cuántas cámaras caben en la escena. En Modo Pokémon TCG se sube a 4 (mesa + 2 + ambiente). */
    var maxCams: Int = 2

    fun canAddCam(slot: Int): Boolean = camAt(slot) == null && cams().size < maxCams

    fun addCam(slot: Int): CamItem? {
        if (!canAddCam(slot)) return null
        val item = CamItem(nextId(), slot)
        item.rect.set(0f, 0f, 1f, 1f)
        items.add(item)
        selectedId = item.id
        touch()
        return item
    }

    fun addImage(
        bitmap: Bitmap,
        label: String,
        uri: String? = null,
        rect: RectF? = null
    ): ImageItem {
        val item = ImageItem(nextId(), bitmap, label, uri)
        if (rect != null) {
            item.rect.set(rect)
        } else {
            // Relación de aspecto real de la imagen: alto normalizado =
            // ancho * aspecto del lienzo / aspecto de la imagen.
            val aspectoImagen = bitmap.width.toFloat() / bitmap.height.toFloat()
            val ancho = if (aspectoImagen >= 3f) 0.72f else 0.42f
            val alto = (ancho * aspect / aspectoImagen).coerceAtMost(0.9f)
            val x = (1f - ancho) / 2f
            // Los gráficos anchos (lower thirds, banners) nacen abajo, que es donde se usan.
            val y = if (aspectoImagen >= 3f) 0.92f - alto else (1f - alto) / 2f
            item.rect.set(x, y, x + ancho, y + alto)
        }
        items.add(item)
        selectedId = item.id
        touch()
        return item
    }

    /** Rectángulo preajustado para la capa B (picture in picture). */
    fun placePip(item: CanvasItem, corner: Int, scale: Float = 0.34f) {
        val w = scale
        val h = w * aspect
        val margin = 0.035f
        item.rect.set(
            if (corner == 0 || corner == 2) margin else 1f - margin - w,
            if (corner == 0 || corner == 1) margin else 1f - margin - h,
            if (corner == 0 || corner == 2) margin + w else 1f - margin,
            if (corner == 0 || corner == 1) margin + h else 1f - margin
        )
        touch()
    }

    fun remove(item: CanvasItem) {
        items.remove(item)
        if (selectedId == item.id) selectedId = null
        touch()
    }

    fun bringToFront(item: CanvasItem) {
        if (items.remove(item)) {
            items.add(item)
            touch()
        }
    }

    fun sendToBack(item: CanvasItem) {
        if (items.remove(item)) {
            items.add(0, item)
            touch()
        }
    }

    fun selected(): CanvasItem? = items.firstOrNull { it.id == selectedId }

    private var idSeq = 1L
    /** Agrega cualquier elemento (cámara, imagen u medio de video). */
    fun agregar(item: CanvasItem) {
        items.add(item)
        touch()
    }

    fun nextId(): Long = idSeq++
}

/**
 * Puente entre la pista WebRTC y el render: guarda solo el último cuadro por cámara
 * (si se acumulan, la latencia crece) y avisa al hilo de dibujo.
 */
class FrameBridge(private val slot: Int, private val view: CompositorView) : VideoSink {

    private val pending = AtomicReferenceArray<VideoFrame>(1)

    override fun onFrame(frame: VideoFrame) {
        // Se retiene el cuadro y se suelta en el hilo GL después de subirlo a textura.
        frame.retain()
        val old = pending.getAndSet(0, frame)
        old?.release()
        view.requestRender()
    }

    /** Llamado en el hilo GL. Devuelve el cuadro pendiente o null (se suelta fuera). */
    fun take(): VideoFrame? = pending.getAndSet(0, null)

    fun attach(track: VideoTrack?) {
        // Se quita antes de volver a enganchar: si la misma pista se engancha dos veces (al
        // aplicar una composición, por ejemplo), WebRTC entregaría cada cuadro dos veces y el
        // monitor de programa se pondría al doble de trabajo.
        track?.removeSink(this)
        track?.addSink(this)
    }

    fun detach(track: VideoTrack?) {
        track?.removeSink(this)
        pending.getAndSet(0, null)?.release()
    }
}
