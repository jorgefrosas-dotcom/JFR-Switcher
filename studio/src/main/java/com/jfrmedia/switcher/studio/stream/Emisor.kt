package com.jfrmedia.switcher.studio.stream

import android.content.Context
import android.media.MediaRecorder
import android.view.Surface
import android.graphics.SurfaceTexture
import com.jfrmedia.switcher.core.util.L
import com.jfrmedia.switcher.studio.audio.AudioEq
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.audio.CustomAudioEffect
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.video.NoVideoSource
import com.pedro.library.multiple.MultiStream
import com.pedro.library.multiple.MultiType
import kotlin.math.abs

/**
 * Motor de salida del switcher sobre RootEncoder.
 *
 * Codifica **una sola vez** lo que dibuja el compositor y lo reparte a:
 *  - la transmisión RTMP/RTMPS (Facebook, YouTube, etc.),
 *  - el archivo MP4 local, si se está grabando.
 *
 * El video entra como un [Surface] que se le pide a RootEncoder
 * ([superficieDeVideo]); el compositor dibuja ahí en vez de hacerlo en su propia
 * ventana. El audio entra por el micrófono del sistema y pasa por nuestro
 * ecualizador antes de codificarse.
 */
class Emisor(
    contexto: Context,
    alEstadoInicial: (Estado, String) -> Unit
) : ConnectChecker {

    /**
     * A quién avisar de los cambios de estado.
     *
     * Es `var` a propósito: la pantalla que escucha cambia cuando Android la recrea, pero el
     * emisor sigue siendo el mismo (vive en [Emision]). Si fuera fijo, la pantalla nueva se
     * quedaría sin noticias y mostraría «Transmitir» con el directo en el aire.
     */
    @Volatile
    var alEstado: (Estado, String) -> Unit = alEstadoInicial

    /** Ancho y alto configurados (los necesita el compositor al reconectarse). */
    val anchoVideo: Int get() = ancho
    val altoVideo: Int get() = alto

    /** Superficie para que el compositor dibuje el programa, o null si no está preparado. */
    fun superficieParaCompositor(): Surface? = superficie?.let { Surface(it) }

    /** Estado de la salida, para reflejarlo en la interfaz. */
    enum class Estado { LISTO, CONECTANDO, TRANSMITIENDO, GRABANDO, ERROR, DETENIDO }

    private val microfono = MicrophoneSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)

    /** Destinos RTMP al aire (0 = principal, 1 = adicional, para el multistream). */
    private val destinosActivos = ArrayList<Int>()

    /** Quiénes están al aire ahora mismo, para la interfaz. */
    val destinosAlAire: List<Int> get() = destinosActivos.toList()

    /**
     * Motor de salida. Se pide **multi** para poder repartir el mismo cuadro a varias direcciones.
     * Los cuatro arreglos son los vigilantes de cada protocolo (RTMP, RTSP, SRT, UDP); solo se usan
     * los **tres** puestos de RTMP: Facebook, YouTube y TikTok a la vez (Jorge, 26/11/2026).
     */
    private val flujo = MultiStream(
        contexto,
        arrayOf(Vigilante(0), Vigilante(1), Vigilante(2)),
        emptyArray(),
        emptyArray(),
        emptyArray(),
        NoVideoSource(),
        microfono
    )

    /** Avisa de lo que pasa en cada destino, sin que la pantalla tenga que saber los índices. */
    private inner class Vigilante(private val indice: Int) : ConnectChecker {
        override fun onConnectionStarted(url: String) = this@Emisor.onConnectionStarted(url)

        override fun onConnectionSuccess() = this@Emisor.onConnectionSuccess()

        override fun onConnectionFailed(reason: String) =
            this@Emisor.onConnectionFailed(if (indice == 0) reason else "destino ${indice + 1}: $reason")

        override fun onNewBitrate(bitrate: Long) {}

        override fun onDisconnect() = this@Emisor.onDisconnect()

        override fun onAuthError() = this@Emisor.onAuthError()

        override fun onAuthSuccess() = this@Emisor.onAuthSuccess()
    }

    /** Ecualizador que se aplica al audio antes de codificar. */
    val eq = AudioEq(48000)

    /** Volumen lineal de entrada (ganancia). */
    @Volatile
    var ganancia: Float = 1f

    /** Silencia el audio sin cortar la transmisión. */
    @Volatile
    var silencio: Boolean = false

    /**
     * Entrada elegida en Audio, para que el directo use el mismo micrófono que la grabación.
     * Se aplica a la fuente del emisor con `setPreferredDevice` al preparar.
     */
    @Volatile
    var entradaDispositivo: android.media.AudioDeviceInfo? = null

    /** true si la entrada elegida es Bluetooth: el SCO exige la fuente VOICE_COMMUNICATION. */
    @Volatile
    var entradaBluetooth: Boolean = false

    /** Nivel actual del audio (0..1), para el medidor. */
    @Volatile
    var nivel: Float = 0f
        private set

    var transmitiendo: Boolean = false
        private set

    /**
     * El cliente RTMP detecta que la red no aguanta el bitrate (su cola de envío crece).
     * Es la señal honesta de «red floja»: no depende de lo que pese la imagen.
     */
    val congestionada: Boolean
        get() = runCatching { flujo.getStreamClient().hasCongestion() }.getOrDefault(false)

    /**
     * Avisa cuando el MP4 de respaldo quedó cerrado, con su ruta. La pantalla lo usa para
     * publicarlo en la galería al detener el directo.
     */
    @Volatile
    var alCerrarGrabacion: ((String) -> Unit)? = null

    /** Compensa la inversión de Y de la salida de RootEncoder (SurfaceTexture). */
    var volteoVertical: Boolean = false
    var grabando: Boolean = false
        private set

    /**
     * Se puso en `true` cuando el codificador de audio falló y el directo salió **sin sonido**
     * (pasa en el emulador, que no tiene micrófono utilizable).
     */
    var sinAudio: Boolean = false
        private set

    private var superficie: SurfaceTexture? = null
    private var ancho = 1280
    private var alto = 720
    private var listo = false

    init {
        microfono.setAudioEffect(object : CustomAudioEffect() {
            override fun process(pcmBuffer: ByteArray): ByteArray {
                procesarAudio(pcmBuffer)
                return pcmBuffer
            }
        })
    }

    /** Aplica silencio, ecualizador y ganancia al bloque de audio; mide el nivel. */
    private fun procesarAudio(pcm: ByteArray) {
        if (silencio) {
            java.util.Arrays.fill(pcm, 0.toByte())
            // El sonido del juego no depende del micrófono: sigue saliendo al aire.
            com.jfrmedia.switcher.studio.audio.AudioJuegoMix.mezclar(pcm, pcm.size)
            nivel = 0f
            return
        }
        val bytes = pcm.size
        if (eq.activo) {
            eq.procesar(pcm, bytes, ganancia)
        } else if (ganancia != 1f) {
            var i = 0
            while (i + 1 < bytes) {
                val lo = pcm[i].toInt() and 0xFF
                val hi = pcm[i + 1].toInt()
                var s = ((hi shl 8) or lo).toShort().toInt()
                s = (s * ganancia).toInt().coerceIn(-32768, 32767)
                pcm[i] = (s and 0xFF).toByte()
                pcm[i + 1] = ((s shr 8) and 0xFF).toByte()
                i += 2
            }
        }
        // Se suma el sonido que los celulares mandan del juego (si hay alguno).
        com.jfrmedia.switcher.studio.audio.AudioJuegoMix.mezclar(pcm, bytes)
        // Nivel aproximado (pico del bloque).
        var pico = 0
        var i = 0
        while (i + 1 < bytes) {
            val s = (((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort()).toInt()
            if (abs(s) > pico) pico = abs(s)
            i += 2
        }
        nivel = (pico / 32768f).coerceIn(0f, 1f)
    }

    // ------------------------------------------------------------------ video

    /**
     * Prepara los codificadores y devuelve la superficie donde el compositor debe
     * dibujar el programa. Devuelve null si el equipo no soporta la configuración.
     *
     * [vertical] le dice a RootEncoder la forma del cuadro: su cálculo de viewport
     * (`SizeCalculator.calculateViewPortEncoder`) asume entrada horizontal, así que con un
     * lienzo 9:16 y esta bandera en false encaja la imagen con barras negras arriba y abajo
     * (visto en el directo vertical del 27/10: 720×1280 con el cuadro a 720×405).
     */
    fun preparar(anchoVideo: Int, altoVideo: Int, kbps: Int, fps: Int, vertical: Boolean): Surface? {
        if (listo) return superficie?.let { Surface(it) }
        // RootEncoder se niega a preparar («Stream, record and preview must be stopped before
        // prepareVideo») si quedó una sesión a medias — pasa cuando la grabación de respaldo no pudo
        // crearse por falta de micrófono. Se limpia antes de preparar (Jorge, 25/11/2026).
        runCatching { if (flujo.isRecording) flujo.stopRecord() }
        runCatching { if (flujo.isStreaming) flujo.stopStream() }
        ancho = anchoVideo
        alto = altoVideo
        return try {
            val video = flujo.prepareVideo(
                width = ancho,
                height = alto,
                bitrate = kbps * 1000,
                fps = fps,
                iFrameInterval = 2
            )
            // La entrada elegida en Audio manda también en el directo: antes el emisor iba fijo a
            // VOICE_COMMUNICATION y un micrófono USB podía quedar fuera (2/12/2026).
            val entrada = entradaDispositivo
            microfono.audioSource = when {
                entradaBluetooth -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
                entrada != null -> MediaRecorder.AudioSource.MIC
                else -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
            }
            val audio = runCatching {
                flujo.prepareAudio(
                    sampleRate = 48000,
                    isStereo = false,
                    bitrate = 128 * 1024,
                    echoCanceler = false,
                    noiseSuppressor = false
                )
            }.getOrElse { t ->
                // En el emulador (y en un equipo sin micrófono usable) el codificador de audio rechaza
                // los parámetros y antes se abortaba TODA la transmisión. Mejor salir al aire sin audio
                // y avisarlo, que no transmitir (Jorge, 25/11/2026).
                L.w(TAG, "audio no disponible: ${t.message}")
                false
            }
            if (audio) {
                if (entrada != null) {
                    val aplicada = runCatching { microfono.setPreferredDevice(entrada) }
                        .getOrDefault(false)
                    L.i(
                        TAG,
                        "micrófono del directo: " +
                            com.jfrmedia.switcher.studio.audio.AudioRuta.nombreDeDispositivo(entrada) +
                            " (preferido=$aplicada)"
                    )
                } else {
                    // Se limpia para no quedarse con el USB de una sesión anterior.
                    runCatching { microfono.setPreferredDevice(null) }
                }
            }
            if (!video) {
                L.w(TAG, "no se pudo preparar el codificador (video=$video audio=$audio)")
                alEstado(Estado.ERROR, "El equipo no soporta esta configuración")
                return null
            }
            if (!audio) {
                L.w(TAG, "se transmite SIN audio: el equipo no tiene micrófono utilizable")
                sinAudio = true
            }
            // El SurfaceTexture solo existe cuando el GL interno está arrancado.
            val gl = flujo.getGlInterface()
            if (!gl.isRunning) gl.start()
            // Nuestro compositor ya entrega el cuadro derecho: se anula la rotación que
            // RootEncoder aplica por defecto (270°) y se compensa el volteo vertical.
            gl.setCameraOrientation(0)
            gl.setIsPortrait(vertical)
            gl.setStreamRotation(0)
            gl.setIsStreamVerticalFlip(volteoVertical)
            val st = gl.surfaceTexture
            st.setDefaultBufferSize(ancho, alto)
            superficie = st
            listo = true
            L.i(TAG, "emisor listo ${ancho}x$alto @ ${kbps} kbps")
            alEstado(Estado.LISTO, "Listo")
            Surface(st)
        } catch (t: Throwable) {
            L.e(TAG, "preparar emisor: ${t.message}", t)
            alEstado(Estado.ERROR, t.message ?: "Error al preparar")
            null
        }
    }

    // --------------------------------------------------------------- transmisión

    /**
     * Sale al aire en el **destino 0** (índice 0 de la lista de emisores).
     *
     * El motor es un [MultiStream]: codifica una sola vez y puede repartir el mismo video a **dos
     * direcciones** a la vez (por ejemplo Facebook y YouTube), que es lo que hacía falta para el
     * multistream (Jorge, 25/11/2026).
     */
    fun transmitir(url: String): Boolean = transmitirEn(0, url)

    /** Agrega un **segundo** destino a la transmisión que ya está al aire. */
    fun transmitirAdemas(url: String): Boolean = transmitirEn(1, url)

    /**
     * Agrega otro destino por su índice: 0 = principal, 1 y 2 = adicionales.
     * Es lo que permite salir a **Facebook, YouTube y TikTok** a la vez.
     */
    fun transmitirEnDestino(indice: Int, url: String): Boolean = transmitirEn(indice, url)

    private fun transmitirEn(indice: Int, url: String): Boolean = try {
        flujo.startStream(MultiType.RTMP, indice, url)
        if (!destinosActivos.contains(indice)) destinosActivos.add(indice)
        transmitiendo = true
        alEstado(Estado.CONECTANDO, "Conectando…")
        L.i(TAG, "destino $indice: ${if (indice == 0) "principal" else "adicional"} → $url")
        true
    } catch (t: Throwable) {
        L.e(TAG, "transmitir destino $indice: ${t.message}", t)
        alEstado(Estado.ERROR, t.message ?: "No se pudo transmitir")
        false
    }

    fun detenerTransmision() {
        if (!transmitiendo) return
        runCatching { flujo.stopStream() }
        destinosActivos.clear()
        transmitiendo = false
        // RootEncoder suelta su GL y su SurfaceTexture al parar. Si no se olvida la
        // superficie, la siguiente transmisión del mismo proceso cree que ya está lista y
        // entrega una superficie muerta: «EGL_BAD_SURFACE», cero cuadros enviados y una
        // grabación de 0 bytes (pasó de verdad el 27/10).
        soltarSuperficie()
        alEstado(if (grabando) Estado.GRABANDO else Estado.DETENIDO, "Transmisión detenida")
    }

    /** Obliga a preparar codificadores y superficie en la próxima transmisión. */
    private fun soltarSuperficie() {
        listo = false
        superficie = null
    }

    // ------------------------------------------------------------------- grabación

    fun grabar(ruta: String): Boolean {
        if (grabando) return true
        return try {
            flujo.startRecord(
            ruta,
            // Con NoVideoSource la biblioteca grabaría solo audio: se piden ambas pistas. Si el
            // equipo no tiene micrófono usable (pasa en el emulador) se graba solo el video, en
            // lugar de quedarse sin grabación y con el codificador a medias.
            tracks = if (sinAudio) {
                com.pedro.library.base.recording.RecordController.RecordTracks.VIDEO
            } else {
                com.pedro.library.base.recording.RecordController.RecordTracks.ALL
            },
                listener = object : com.pedro.library.base.recording.RecordController.Listener {
                    override fun onStatusChange(
                        status: com.pedro.library.base.recording.RecordController.Status
                    ) {
                        L.i(TAG, "grabación: $status")
                        if (status == com.pedro.library.base.recording.RecordController.Status.STOPPED) {
                            grabando = false
                            alCerrarGrabacion?.invoke(ruta)
                        }
                    }

                }
            )
            grabando = true
            alEstado(Estado.GRABANDO, "Grabando")
            true
        } catch (t: Throwable) {
            L.e(TAG, "grabar: ${t.message}", t)
            alEstado(Estado.ERROR, t.message ?: "No se pudo grabar")
            false
        }
    }

    fun detenerGrabacion() {
        if (!grabando) return
        runCatching { flujo.stopRecord() }
        grabando = false
        alEstado(if (transmitiendo) Estado.TRANSMITIENDO else Estado.DETENIDO, "Grabación detenida")
    }

    fun liberar() {
        runCatching { detenerTransmision() }
        runCatching { detenerGrabacion() }
        runCatching { flujo.release() }
        superficie = null
        listo = false
    }

    // -------------------------------------------------- callbacks de RootEncoder

    override fun onConnectionStarted(url: String) {
        alEstado(Estado.CONECTANDO, "Conectando…")
    }

    override fun onConnectionSuccess() {
        alEstado(Estado.TRANSMITIENDO, "En vivo")
        L.i(TAG, "transmisión conectada")
    }

    override fun onConnectionFailed(reason: String) {
        transmitiendo = false
        // Si la conexión falla con la grabación de respaldo abierta, se cierra: si no, el
        // MP4 sigue creciendo sin que la pantalla lo muestre ni pueda detenerlo.
        if (grabando) detenerGrabacion()
        soltarSuperficie()
        alEstado(Estado.ERROR, reason)
        L.w(TAG, "transmisión falló: $reason")
        // Tras un fallo el cliente queda en estado «iniciado» y el siguiente intento rebota con
        // «Stream already started». Se suelta un momento después, no en medio del próximo intento.
        Thread {
            try {
                Thread.sleep(400)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return@Thread
            }
            runCatching { flujo.stopStream() }
            L.i(TAG, "cliente de envío liberado tras el fallo")
        }.start()
    }

    override fun onDisconnect() {
        transmitiendo = false
        if (grabando) detenerGrabacion()
        soltarSuperficie()
        alEstado(Estado.DETENIDO, "Desconectado")
    }

    override fun onAuthError() {
        alEstado(Estado.ERROR, "Clave o URL rechazada")
    }

    override fun onAuthSuccess() {}

    companion object {
        private const val TAG = "emisor"
    }
}
