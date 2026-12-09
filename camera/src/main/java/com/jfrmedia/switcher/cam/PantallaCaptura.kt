package com.jfrmedia.switcher.cam

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.view.Surface
import com.jfrmedia.switcher.core.util.L
import org.webrtc.CapturerObserver
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/**
 * Capturador de la **pantalla del celular** para WebRTC.
 *
 * Es el equivalente a la cámara pero la imagen sale de un `VirtualDisplay`: Android copia lo que
 * se ve en la pantalla (el juego) en una superficie de textura, y de ahí WebRTC la toma como
 * cualquier otra fuente de video.
 *
 * Diferencias con la cámara que hay que respetar:
 *  - Necesita un [MediaProjection] que el usuario autorizó una vez (aviso de «Empezar a
 *    transmitir»), y **ese objeto no se puede volver a pedir** con el mismo permiso: se recibe
 *    ya creado y aquí solo se usa.
 *  - La imagen no trae giro: el tamaño se pide ya en la orientación real de la pantalla.
 *  - Para que Android no mate la app mientras el juego está al frente, tiene que haber un
 *    servicio en primer plano (se arranca fuera de esta clase, en [ProyeccionServicio]).
 */
class PantallaCaptura(
    private val app: Context,
    private val proyeccion: MediaProjection,
    private var ancho: Int,
    private var alto: Int,
    private var fps: Int
) : VideoCapturer {

    private var helper: SurfaceTextureHelper? = null
    private var observador: CapturerObserver? = null
    private var display: VirtualDisplay? = null
    private var superficie: Surface? = null

    @Volatile
    private var vivo = false

    /** Cuántos cuadros se miden al arrancar (diagnóstico de que la pantalla no salga negra). */
    private var diagnosticos = 0

    /** Cuadros recibidos desde que arrancó la captura (solo para el diagnóstico del brillo). */
    @Volatile
    private var cuadrosVistos = 0L

    private val hiloPrincipal = Handler(Looper.getMainLooper())

    /** Avisa cuando Android cancela la proyección (el usuario pulsó «Detener»). */
    var alCancelar: (() -> Unit)? = null

    override fun initialize(
        surfaceTextureHelper: SurfaceTextureHelper,
        applicationContext: Context,
        capturerObserver: CapturerObserver
    ) {
        helper = surfaceTextureHelper
        observador = capturerObserver
        // Si el usuario detiene la proyección desde el aviso del sistema, se cierra sola.
        runCatching {
            proyeccion.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        L.w(TAG, "la proyección se detuvo desde el sistema")
                        vivo = false
                        hiloPrincipal.post { alCancelar?.invoke() }
                    }

                    /**
                     * Android 14+ avisa cuando el contenido cambia de forma: pasa cuando el usuario
                     * elige **compartir una sola app** (el aviso nuevo de Android 15/16/17) y esa
                     * app no tiene la misma proporción que la pantalla. Se ajusta el espejo para
                     * que no salga con franjas negras.
                     */
                    override fun onCapturedContentResize(width: Int, height: Int) {
                        if (width <= 0 || height <= 0) return
                        // Se mantiene el máximo de 1280 de ancho, conservando la proporción.
                        val escala = minOf(1280f / width, 1f)
                        val w = (((width * escala).toInt()) / 2) * 2
                        val h = (((height * escala).toInt()) / 2) * 2
                        cambiarCaptureFormat(w.coerceAtLeast(2), h.coerceAtLeast(2))
                    }
                },
                hiloPrincipal
            )
        }
    }

    override fun startCapture(width: Int, height: Int, framerate: Int) {
        val h = helper ?: return
        ancho = width
        alto = height
        fps = framerate
        try {
            // El orden importa (lo hace así el capturador de pantalla de WebRTC): primero el
            // tamaño de la textura y el escucha de cuadros, y **después** se crea el display.
            // Al revés, el espejo se quedaba congelado en el primer cuadro.
            h.setTextureSize(width, height)
            h.startListening(object : VideoSink {
                override fun onFrame(frame: VideoFrame) {
                    // El cuadro lo libera `SurfaceTextureHelper` después de entregarlo: aquí NO se
                    // toca (liberarlo cerraba la app con «release() called on an object with
                    // refcount < 1», 9/12/2026).
                    if (!vivo) return
                    cuadrosVistos++
                    // Se mide de vez en cuando (no solo al arrancar): así se ve si el espejo de la
                    // pantalla se quedó congelado en el primer cuadro.
                    if (cuadrosVistos <= 5L || cuadrosVistos % 300L == 0L) {
                        medirLuma(frame)
                    }
                    observador?.onFrameCaptured(frame)
                }
            })

            val superficieTextura = h.surfaceTexture ?: return
            val s = Surface(superficieTextura)
            superficie = s
            vivo = true
            val densidad = app.resources.displayMetrics.densityDpi
            display = proyeccion.createVirtualDisplay(
                "JFR Pantalla",
                width,
                height,
                densidad,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                s,
                null,
                null
            )
            observador?.onCapturerStarted(true)
            L.i(TAG, "pantalla capturando a ${width}x$height@$fps")
        } catch (t: Throwable) {
            L.e(TAG, "no se pudo capturar la pantalla", t)
            observador?.onCapturerStarted(false)
            detenerInterno()
        }
    }

    override fun stopCapture() {
        if (!vivo) return
        vivo = false
        detenerInterno()
        observador?.onCapturerStopped()
        L.i(TAG, "pantalla detenida")
    }

    override fun changeCaptureFormat(width: Int, height: Int, framerate: Int) {
        ancho = width
        alto = height
        fps = framerate
        // Se redimensiona el display sin soltarlo: al girar el juego cambia la forma.
        runCatching {
            display?.resize(width, height, app.resources.displayMetrics.densityDpi)
            helper?.setTextureSize(width, height)
            L.i(TAG, "pantalla redimensionada a ${width}x$height")
        }
    }

    /** Atajo para el aviso de Android de que el contenido cambió de forma. */
    private fun cambiarCaptureFormat(width: Int, height: Int) {
        changeCaptureFormat(width, height, fps)
    }

    override fun dispose() {
        detenerInterno()
        runCatching { proyeccion.stop() }
    }

    override fun isScreencast(): Boolean = true

    /**
     * Mide el brillo de los primeros cuadros y lo deja en el log.
     *
     * Sirve para saber si el problema es de la captura (luma ~0 = Android no está entregando la
     * pantalla) o del envío (luma alto y aun así se ve negro en la tablet). Se mide con el plano Y
     * del I420, que es el brillo.
     */
    private fun medirLuma(frame: VideoFrame) {
        runCatching {
            val bufer = frame.buffer
            val i420 = (bufer as? VideoFrame.I420Buffer) ?: bufer.toI420() ?: return
            try {
                val y = i420.dataY
                val desde = y.position()
                val total = y.remaining()
                var suma = 0L
                var muestras = 0
                var i = 0
                while (i < total && muestras < 500) {
                    suma += (y.get(desde + i).toInt() and 0xFF)
                    muestras++
                    i += (total / 500).coerceAtLeast(1)
                }
                val media = if (muestras > 0) suma / muestras else -1
                L.i(TAG, "cuadro ${i420.width}x${i420.height} · brillo medio $media")
            } finally {
                if (bufer !is VideoFrame.I420Buffer) i420.release()
            }
        }
    }

    /** Tamaño real de la pantalla, ya recortado al máximo que se pide por calidad. */
    fun tamanoObjetivo(anchoMax: Int, altoMax: Int): Pair<Int, Int> {
        val m = app.resources.displayMetrics
        val anchoPantalla = maxOf(m.widthPixels, m.heightPixels)
        val altoPantalla = minOf(m.widthPixels, m.heightPixels)
        val escala = minOf(
            anchoMax.toFloat() / anchoPantalla,
            altoMax.toFloat() / altoPantalla,
            1f
        )
        // Múltiplos de 2: algunos codificadores de hardware rechazan los impares.
        val w = ((anchoPantalla * escala).toInt() / 2) * 2
        val h = ((altoPantalla * escala).toInt() / 2) * 2
        return w.coerceAtLeast(2) to h.coerceAtLeast(2)
    }

    private fun detenerInterno() {
        runCatching { helper?.stopListening() }
        runCatching { display?.release() }
        display = null
        runCatching { superficie?.release() }
        superficie = null
    }

    private companion object {
        const val TAG = "pantalla"
    }
}
