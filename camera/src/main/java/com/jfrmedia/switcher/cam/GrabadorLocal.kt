package com.jfrmedia.switcher.cam

import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import com.jfrmedia.switcher.core.media.VideoPreset
import com.jfrmedia.switcher.core.media.VideoPresets
import com.jfrmedia.switcher.core.net.Net
import com.jfrmedia.switcher.core.util.L
import org.webrtc.EncodedImage
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoEncoder
import org.webrtc.VideoEncoderFactory
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Grabación local de **respaldo** en la propia cámara.
 *
 * Recibe los cuadros de la pista que sale al switcher (como un visor más) y los codifica con su
 * **propio codificador H.264** (no con el del envío WebRTC). Así el archivo:
 *  - no depende de la calidad que el switcher haya pedido para el envío ni de sus reajustes;
 *  - sigue creciendo aunque el switcher se desconecte o la app del switcher se cierre, porque
 *    la captura y este codificador viven aparte del enlace;
 *  - se guarda en **Películas/JFR Camera** (visible en la Galería y por USB) con el nombre
 *    `JFR_<modelo>_<fecha>_<hora>.mp4`.
 *
 * El MP4 se abre con el primer cuadro clave (que trae SPS/PPS) y se cierra al detenerse. Si la
 * resolución cambia a mitad de la sesión, se cierra el archivo y se abre el siguiente (`_2`,
 * `_3`…) para que el anterior quede reproducible.
 *
 * Reglas de hilos:
 *  - `onFrame` llega del hilo de captura: solo retiene el cuadro y lo encola (máx. 2 en cola).
 *  - El codificador se crea, se usa y se suelta **siempre** en el hilo `jfr-grab`.
 *  - `onEncodedFrame` llega del hilo de salida del codificador y escribe en el MP4 (con candado).
 */
class GrabadorLocal(
    private val context: Context,
    private val fabricaEncoder: () -> VideoEncoderFactory?
) : VideoSink {

    /** Calidad de grabación vigente de la cámara (1080p o 4K, nunca menos de 1080p). */
    @Volatile
    var preset: VideoPreset = VideoPresets.GRAB_1080

    /** true desde que el switcher pide grabar hasta que se detiene o falla. */
    @Volatile
    var activa: Boolean = false
        private set

    /**
     * true mientras el hilo `jfr-grab` todavía no prepara la sesión (nombre y micrófono). Evita que
     * un cuadro se cuele antes de que el audio esté listo y abra el primer MP4 sin su pista.
     */
    @Volatile
    private var preparando = false

    /**
     * Avisos de verdad (corren en el hilo del grabador):
     *  - `(true, "JFR_….mp4", null)` cuando el archivo se está escribiendo;
     *  - `(false, "JFR_….mp4", null)` cuando se cerró y quedó guardado;
     *  - `(false, null, "motivo")` cuando falló.
     */
    var alCambiar: ((Boolean, String?, String?) -> Unit)? = null

    private val hilo = HandlerThread("jfr-grab", Process.THREAD_PRIORITY_VIDEO).apply { start() }
    private val manejador = Handler(hilo.looper)
    private val pendientes = AtomicInteger(0)
    private val candado = Any()

    @Volatile
    private var liberado = false

    // ---- Codificador (solo se toca en el hilo `jfr-grab`) ----
    private var codificador: VideoEncoder? = null
    private var infoH264: VideoCodecInfo? = null
    private var anchoCod = 0
    private var altoCod = 0
    private var pedirClave = true
    private var ultimoClaveMs = 0L

    // Resumen para el registro: cuadros y Mbps de los últimos 5 s.
    private var cuadrosVentana = 0
    private var bytesVentana = 0L
    private var inicioVentanaMs = 0L

    // ---- MP4 en curso (bajo `candado`) ----
    private var muxer: MediaMuxer? = null
    private var pista = -1
    private var uriSalida: Uri? = null
    private var archivoSalida: File? = null
    private var pfdSalida: ParcelFileDescriptor? = null
    private var nombreSalida: String? = null
    private var anchoArchivo = 0
    private var altoArchivo = 0
    private var rotacionArchivo = 0
    private var baseNs = 0L
    private var ultimoPtsUs = -1L
    private var baseNombre = ""
    private var segmento = 0
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null
    private val infoMuestra = MediaCodec.BufferInfo()

    // ---- Audio del respaldo (micrófono del celular; solo para el MP4, no se manda al switcher) ----
    /** true mientras el hilo de audio debe seguir; lo apaga `detenerAudio()`. */
    @Volatile
    private var audioActivo = false

    /** El micrófono ya dio su formato y al menos una muestra AAC (el muxer ya puede tener su pista). */
    private var audioListo = false

    /** El micrófono no se pudo abrir o dejó de dar datos: el respaldo sigue solo con video. */
    private var audioFallo = false

    private var hiloAudio: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var audioCodec: MediaCodec? = null
    private var formatoAudio: MediaFormat? = null
    private val audioLock = Any()
    private val colaAudio = ArrayDeque<MuestraAudio>()
    private val infoAudio = MediaCodec.BufferInfo()

    /** Pista de audio del MP4 en curso y base de tiempo de ese segmento (bajo `candado`). */
    private var pistaAudio = -1
    private var baseSegmentoUs = -1L

    /** Solo para el registro: avisar una vez dónde cae la primera muestra de audio del archivo. */
    private var logPrimeraMuestra = false

    /**
     * Reloj en que llegan las marcas del video (se detecta con el primer cuadro): `nanoTime` o
     * `elapsedRealtimeNanos`. El audio se marca en ese mismo reloj para que quede sincronizado.
     */
    @Volatile
    private var relojVideoListo = false

    @Volatile
    private var relojVideoBoot = true

    private class MuestraAudio(val datos: ByteArray, val ptsAbsUs: Long)

    private val callback = object : VideoEncoder.Callback {
        override fun onEncodedFrame(
            encodedFrame: EncodedImage,
            codecSpecificInfo: VideoEncoder.CodecSpecificInfo?
        ) {
            if (!activa) return
            try {
                escribir(encodedFrame)
            } catch (t: Throwable) {
                fallar("No se pudo escribir el respaldo: ${t.message}")
            }
        }
    }

    // =====================================================================
    // API desde el motor (hilo principal)
    // =====================================================================

    /** El switcher empezó a grabar: arrancar el respaldo local (si ya está, no se toca). */
    fun iniciar() {
        if (liberado || activa) return
        relojVideoListo = false
        preparando = true
        activa = true
        segmento = 0
        manejador.post {
            try {
                if (!activa) return@post
                val modelo = Net.deviceLabel()
                    .replace(Regex("[^A-Za-z0-9]+"), "_")
                    .trim('_')
                    .ifEmpty { "Camara" }
                val sello = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                baseNombre = "JFR_${modelo}_${sello}"
                logPrimeraMuestra = false
                L.i(TAG, "respaldo local: preparando ($baseNombre)")
                synchronized(audioLock) {
                    audioListo = false
                    audioFallo = false
                    formatoAudio = null
                    colaAudio.clear()
                    (audioLock as Object).notifyAll()
                }
                synchronized(candado) {
                    pistaAudio = -1
                    baseSegmentoUs = -1L
                }
                iniciarAudio()
            } finally {
                preparando = false
            }
        }
    }

    /** Detener el respaldo (orden del switcher, desconexión manual o 10 min sin switcher). */
    fun detener(motivo: String) {
        if (!activa) return
        activa = false
        if (!liberado) manejador.post { terminar(motivo) }
    }

    /** Suelta el hilo y el codificador al cerrar la app. Espera a que el MP4 se cierre. */
    fun liberar() {
        activa = false
        if (liberado) return
        liberado = true
        if (!hilo.isAlive) return
        val espera = CountDownLatch(1)
        val encolado = manejador.post {
            try {
                cerrarCodificador()
                detenerAudio()
                cerrarSegmento()
            } finally {
                espera.countDown()
                hilo.quitSafely()
            }
        }
        if (encolado) runCatching { espera.await(2, TimeUnit.SECONDS) }
    }

    // =====================================================================
    // Pista de video -> codificador local
    // =====================================================================

    override fun onFrame(frame: VideoFrame) {
        if (!activa || preparando || liberado || !hilo.isAlive) return
        // Si el codificador local no da abasto, se descartan cuadros (nunca se frena la captura).
        if (pendientes.get() >= 2) return
        pendientes.incrementAndGet()
        frame.retain()
        val encolado = manejador.post {
            try {
                codificar(frame)
            } catch (t: Throwable) {
                fallar("Codificador local: ${t.message}")
            } finally {
                frame.release()
                pendientes.decrementAndGet()
            }
        }
        if (!encolado) {
            frame.release()
            pendientes.decrementAndGet()
        }
    }

    /** Corre en el hilo `jfr-grab`. */
    private fun codificar(frame: VideoFrame) {
        if (!activa) return
        if (!relojVideoListo && frame.timestampNs > 0) {
            val ts = frame.timestampNs
            val ahoraBoot = SystemClock.elapsedRealtimeNanos()
            val ahoraMono = System.nanoTime()
            relojVideoBoot = kotlin.math.abs(ahoraBoot - ts) <= kotlin.math.abs(ahoraMono - ts)
            relojVideoListo = true
            L.i(
                TAG,
                "reloj del video: ${if (relojVideoBoot) "realtime" else "monotónico"} " +
                    "(boot-mono ${(ahoraBoot - ahoraMono) / 1_000_000.0} ms)"
            )
        }
        val w = frame.buffer.width
        val h = frame.buffer.height
        if (w <= 0 || h <= 0) return
        if (codificador == null || w != anchoCod || h != altoCod) {
            // Arranque o cambio de resolución pedido por el switcher: el archivo anterior se
            // cierra y el nuevo empieza con el codificador nuevo (así ambos quedan legibles).
            cerrarCodificador()
            cerrarSegmento()
            if (!activa) return
            if (!crearCodificador(w, h)) return
        }
        // Cuadro clave cada 2 s: el respaldo se puede cortar/reanudar por segmentos y el MP4
        // queda buscable al editar. Además, sin esto el codificador podía no volver a dar otro
        // IDR y, tras un cambio de formato/giro, el archivo siguiente nunca se abría.
        val ahora = SystemClock.elapsedRealtime()
        val forzarClave = pedirClave || ahora - ultimoClaveMs >= INTERVALO_CLAVE_MS
        if (forzarClave) ultimoClaveMs = ahora
        pedirClave = false
        val tipo = if (forzarClave) {
            EncodedImage.FrameType.VideoFrameKey
        } else {
            EncodedImage.FrameType.VideoFrameDelta
        }
        val estado = codificador?.encode(frame, VideoEncoder.EncodeInfo(arrayOf(tipo)))
        if (estado == VideoCodecStatus.ERROR) {
            L.w(TAG, "el codificador local devolvió ERROR")
            cerrarCodificador()
        }
    }

    private fun crearCodificador(w: Int, h: Int): Boolean {
        val fabrica = fabricaEncoder() ?: run {
            fallar("Sin fábrica de codificador")
            return false
        }
        val info = infoH264 ?: runCatching {
            fabrica.supportedCodecs.firstOrNull { it.name.equals("H264", ignoreCase = true) }
        }.getOrNull()
        if (info == null) {
            fallar("Este equipo no tiene H.264")
            return false
        }
        infoH264 = info
        val creado = runCatching { fabrica.createEncoder(info) }.getOrNull()
        if (creado == null) {
            fallar("No se pudo crear el codificador local")
            return false
        }
        val p = preset
        // OJO: VideoEncoder.Settings.startBitrate va en **kbps** (WebRTC lo multiplica por
        // 1000; pasar bps desborda el int y el encoder acaba grabando a 100 Mbps sin control).
        val ajustes = VideoEncoder.Settings(
            Runtime.getRuntime().availableProcessors(),
            w,
            h,
            p.kbps,
            p.fps,
            1,
            false
        )
        val estado = runCatching { creado.initEncode(ajustes, callback) }.getOrNull()
        if (estado != VideoCodecStatus.OK) {
            runCatching { creado.release() }
            fallar("El codificador local no arrancó ($estado)")
            return false
        }
        codificador = creado
        anchoCod = w
        altoCod = h
        pedirClave = true
        L.i(
            TAG,
            "codificador local: ${creado.implementationName} ${w}x$h@${p.fps} (${p.kbps} kbps)"
        )
        return true
    }

    /** Corre en el hilo `jfr-grab`; `release()` espera a que se vacíe la salida. */
    private fun cerrarCodificador() {
        val c = codificador ?: return
        codificador = null
        runCatching { c.release() }
        anchoCod = 0
        altoCod = 0
    }

    // =====================================================================
    // MP4
    // =====================================================================

    /** Cierra el codificador y el archivo en curso. Corre en el hilo `jfr-grab`. */
    private fun terminar(motivo: String) {
        cerrarCodificador()
        detenerAudio()
        val nombre = cerrarSegmento()
        L.i(TAG, "respaldo local: detenido ($motivo) → ${nombre ?: "sin archivo"}")
        alCambiar?.invoke(false, nombre, null)
    }

    /** Un fallo grave detiene el respaldo y avisa; el enlace con el switcher sigue igual. */
    private fun fallar(mensaje: String) {
        if (!activa) return
        activa = false
        L.e(TAG, "respaldo local: $mensaje")
        alCambiar?.invoke(false, null, mensaje)
        if (!liberado) {
            manejador.post {
                cerrarCodificador()
                detenerAudio()
                cerrarSegmento()
            }
        }
    }

    /** Corre en el hilo de salida del codificador. */
    private fun escribir(image: EncodedImage) {
        val w = image.encodedWidth
        val h = image.encodedHeight
        if (w <= 0 || h <= 0) return
        val clave = image.frameType == EncodedImage.FrameType.VideoFrameKey
        val origen = image.buffer ?: return
        val desde = origen.position()
        val hasta = origen.limit()
        if (hasta <= desde) return
        val datos = ByteArray(hasta - desde)
        origen.duplicate().apply {
            position(desde)
            limit(hasta)
        }.get(datos)
        val rot = image.rotation
        val ns = image.captureTimeNs
        synchronized(candado) {
            if (!activa) return
            if (muxer == null) {
                if (!clave) return
                if (!abrirSegmento(w, h, rot, datos)) return
            } else if (w != anchoArchivo || h != altoArchivo || rot != rotacionArchivo) {
                // Cambió el formato sin pasar por codificar() (no debería): se segmenta igual.
                cerrarSegmento()
                if (!clave) return
                if (!abrirSegmento(w, h, rot, datos)) return
            }
            val m = muxer ?: return
            val pts = calcularPtsUs(ns)
            // El audio se escribe relativo a la misma base que el video de este segmento.
            if (baseSegmentoUs < 0 && baseNs > 0) {
                baseSegmentoUs = baseNs / 1000L
                L.i(TAG, "respaldo local: base de video ${baseNs / 1_000_000.0} ms")
            }
            infoMuestra.set(
                0,
                datos.size,
                pts,
                if (clave) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            )
            m.writeSampleData(pista, ByteBuffer.wrap(datos), infoMuestra)
            anotarVentana(datos.size)
        }
    }

    /** Cada ~5 s deja en el registro el ritmo real del respaldo (fps y Mbps). */
    private fun anotarVentana(bytes: Int) {
        val ahora = SystemClock.elapsedRealtime()
        if (inicioVentanaMs == 0L) inicioVentanaMs = ahora
        cuadrosVentana++
        bytesVentana += bytes
        val transcurrido = ahora - inicioVentanaMs
        if (transcurrido >= 5000) {
            val segundos = transcurrido / 1000.0
            L.i(
                TAG,
                String.format(
                    Locale.US,
                    "respaldo local: %.1f fps · %.2f Mbps",
                    cuadrosVentana / segundos,
                    bytesVentana * 8 / segundos / 1_000_000.0
                )
            )
            cuadrosVentana = 0
            bytesVentana = 0L
            inicioVentanaMs = ahora
        }
    }

    private fun calcularPtsUs(ns: Long): Long {
        var pts: Long
        if (ns > 0) {
            if (baseNs == 0L) baseNs = ns
            pts = ((ns - baseNs) / 1000L).coerceAtLeast(0L)
        } else {
            pts = ultimoPtsUs + 1
        }
        if (pts <= ultimoPtsUs) pts = ultimoPtsUs + 1
        ultimoPtsUs = pts
        return pts
    }

    private class Destino(
        val uri: Uri?,
        val archivo: File?,
        val pfd: ParcelFileDescriptor?
    )

    /** Abre el MP4 con el SPS/PPS del primer cuadro clave. Se llama con `candado`. */
    private fun abrirSegmento(w: Int, h: Int, rot: Int, datos: ByteArray): Boolean {
        val nal = buscarSpsPps(datos)
        if (nal != null) {
            sps = nal.first
            pps = nal.second
        }
        val s = sps
        val p = pps
        if (s == null || p == null) {
            L.w(TAG, "el cuadro clave aún no trae SPS/PPS")
            return false
        }
        val nombre = if (segmento == 0) "$baseNombre.mp4" else "${baseNombre}_${segmento + 1}.mp4"
        val destino = crearDestino(nombre) ?: run {
            fallar("No se pudo crear el archivo (almacenamiento)")
            return false
        }
        try {
            val m = if (destino.pfd != null) {
                MediaMuxer(destino.pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            } else {
                MediaMuxer(
                    destino.archivo!!.absolutePath,
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                )
            }
            val formato = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
            formato.setByteBuffer("csd-0", ByteBuffer.wrap(s))
            formato.setByteBuffer("csd-1", ByteBuffer.wrap(p))
            val t = m.addTrack(formato)
            // Audio del respaldo: si el micrófono ya está grabando y dio su formato, se agrega su
            // pista ANTES de iniciar el muxer (MediaMuxer exige todas las pistas antes de start).
            var tAudio = -1
            if (audioActivo || audioListo) {
                val tope = SystemClock.elapsedRealtime() + ESPERA_AUDIO_MS
                synchronized(audioLock) {
                    while (!audioListo && !audioFallo && audioActivo &&
                        SystemClock.elapsedRealtime() < tope
                    ) {
                        (audioLock as Object).wait(50L)
                    }
                }
                val fa = synchronized(audioLock) {
                    if (audioListo && !audioFallo) formatoAudio else null
                }
                if (fa != null) tAudio = runCatching { m.addTrack(fa) }.getOrDefault(-1)
            }
            if (rot != 0) runCatching { m.setOrientationHint(rot) }
            m.start()
            muxer = m
            pista = t
            pistaAudio = tAudio
            anchoArchivo = w
            altoArchivo = h
            rotacionArchivo = rot
            baseNs = 0L
            baseSegmentoUs = -1L
            ultimoPtsUs = -1L
            uriSalida = destino.uri
            archivoSalida = destino.archivo
            pfdSalida = destino.pfd
            nombreSalida = nombre
            segmento++
            L.i(
                TAG,
                "respaldo local: $nombre (${w}x$h, giro $rot" +
                    (if (tAudio >= 0) ", con audio" else "") + ")"
            )
            alCambiar?.invoke(true, nombre, null)
            return true
        } catch (t: Throwable) {
            runCatching { destino.pfd?.close() }
            runCatching { destino.uri?.let { context.contentResolver.delete(it, null, null) } }
            runCatching { destino.archivo?.delete() }
            fallar("No se pudo abrir el respaldo: ${t.message}")
            return false
        }
    }

    /** Cierra el MP4 en curso y devuelve su nombre (o null si no había). Se llama con `candado`. */
    private fun cerrarSegmento(): String? {
        synchronized(candado) {
            val m = muxer ?: return null
            val nombre = nombreSalida
            val uri = uriSalida
            val arch = archivoSalida
            val duracionSeg = ultimoPtsUs / 1_000_000L
            var ok = true
            try {
                m.stop()
            } catch (t: Throwable) {
                ok = false
                L.e(TAG, "al cerrar el MP4 de respaldo: ${t.message}", t)
            }
            runCatching { m.release() }
            runCatching { pfdSalida?.close() }
            if (uri != null) {
                if (ok) {
                    val v = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                    runCatching { context.contentResolver.update(uri, v, null, null) }
                } else {
                    runCatching { context.contentResolver.delete(uri, null, null) }
                }
            } else if (!ok) {
                runCatching { arch?.delete() }
            }
            muxer = null
            pista = -1
            pistaAudio = -1
            baseSegmentoUs = -1L
            uriSalida = null
            archivoSalida = null
            pfdSalida = null
            nombreSalida = null
            anchoArchivo = 0
            altoArchivo = 0
            rotacionArchivo = 0
            baseNs = 0L
            ultimoPtsUs = -1L
            if (ok && nombre != null) {
                L.i(TAG, "respaldo guardado: $nombre (${duracionSeg}s)")
                return nombre
            }
            return null
        }
    }

    // =====================================================================
    // Audio del respaldo (micrófono del celular)
    // =====================================================================

    /** Arranca el hilo del micrófono (solo corre en `jfr-grab`, después de cerrar el anterior). */
    private fun iniciarAudio() {
        if (hiloAudio?.isAlive == true) return
        audioActivo = true
        hiloAudio = Thread({ bucleAudio() }, "jfr-grab-audio").apply { start() }
    }

    /** Apaga el micrófono y espera a que vacíe el codificador (corre en `jfr-grab`). */
    private fun detenerAudio() {
        audioActivo = false
        val h = hiloAudio
        if (h != null && h !== Thread.currentThread()) {
            runCatching { h.join(3000) }
        }
        hiloAudio = null
    }

    /** Hilo `jfr-grab-audio`: micrófono -> AAC -> cola que escribe el MP4. */
    private fun bucleAudio() {
        val sampleRate = AUDIO_SR
        var rec: AudioRecord? = null
        var codec: MediaCodec? = null
        try {
            // El video llega con las marcas de la cámara: se detecta en el primer cuadro para
            // marcar el audio en el mismo reloj (si no, se desincroniza por el tiempo dormido).
            val topeReloj = SystemClock.elapsedRealtime() + 1500
            while (!relojVideoListo && audioActivo && SystemClock.elapsedRealtime() < topeReloj) {
                Thread.sleep(5)
            }
            val usarBoot = if (relojVideoListo) relojVideoBoot else true
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) throw IllegalStateException("El micrófono no da un búfer válido")
            val tamBuf = minBuf.coerceAtLeast(4096) * 2
            rec = AudioRecord(
                MediaRecorder.AudioSource.CAMCORDER,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                tamBuf
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException("El micrófono no arrancó")
            }
            val formato = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                sampleRate,
                1
            ).apply {
                setInteger(
                    MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC
                )
                setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_KBPS)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(formato, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            audioRecord = rec
            audioCodec = codec
            rec.startRecording()
            L.i(
                TAG,
                "audio del respaldo: $sampleRate Hz mono, AAC ${AUDIO_KBPS / 1000} kbps " +
                    "(reloj ${if (usarBoot) "realtime" else "monotónico"})"
            )

            val pcm = ByteArray(tamBuf)
            val info = MediaCodec.BufferInfo()
            var total = 0L
            var baseUs = Long.MIN_VALUE
            var pico = 0
            var inicioVentana = SystemClock.elapsedRealtime()
            var vacias = 0

            while (audioActivo) {
                val leido = rec.read(pcm, 0, pcm.size)
                if (leido <= 0) {
                    if (leido < 0 && ++vacias > 200) {
                        audioFallo = true
                        synchronized(audioLock) { (audioLock as Object).notifyAll() }
                        L.w(TAG, "audio del respaldo: el micrófono dejó de entregar datos")
                        break
                    }
                    continue
                }
                vacias = 0
                val bytes = leido and 1.inv()
                val bloques = bytes / 2
                if (bloques <= 0) continue
                // Nivel del micrófono para el registro (pico de cada 5 s).
                var i = 0
                while (i + 1 < bytes) {
                    val s = ((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8))
                        .toShort().toInt()
                    val abs = if (s < 0) -s else s
                    if (abs > pico) pico = abs
                    i += 2
                }
                val ahoraMs = SystemClock.elapsedRealtime()
                if (ahoraMs - inicioVentana >= 5000) {
                    val db = if (pico <= 0) -96.0 else 20.0 * kotlin.math.log10(pico / 32768.0)
                    L.i(TAG, String.format(Locale.US, "audio del respaldo: pico %.1f dB", db))
                    pico = 0
                    inicioVentana = ahoraMs
                }
                if (baseUs == Long.MIN_VALUE) {
                    baseUs = baseDelAudio(rec, sampleRate, bloques, usarBoot)
                    L.i(TAG, "audio del respaldo: base ${baseUs / 1000.0} ms")
                }
                val ptsUs = baseUs + total * 1_000_000L / sampleRate
                total += bloques
                val inIdx = codec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val buf = codec.getInputBuffer(inIdx)
                    if (buf != null) {
                        buf.clear()
                        buf.put(pcm, 0, bytes)
                        codec.queueInputBuffer(inIdx, 0, bytes, ptsUs, 0)
                    } else {
                        codec.queueInputBuffer(inIdx, 0, 0, ptsUs, 0)
                    }
                }
                vaciarCodificadorAudio(codec, info)
                escribirAudioPendiente()
            }

            // Cierre: se leen los últimos bloques del micrófono y se vacía el codificador (si no,
            // el audio termina antes que el video y el último cuadro AAC queda cortado).
            val finLectura = SystemClock.elapsedRealtime() + 150
            var extras = 0
            while (extras < 4 && SystemClock.elapsedRealtime() < finLectura) {
                val leido = runCatching { rec.read(pcm, 0, pcm.size) }.getOrDefault(-1)
                if (leido <= 0) break
                val bytes = leido and 1.inv()
                if (bytes <= 0) break
                if (baseUs == Long.MIN_VALUE) {
                    baseUs = baseDelAudio(rec, sampleRate, bytes / 2, usarBoot)
                }
                val ptsUs = baseUs + total * 1_000_000L / sampleRate
                total += bytes / 2
                val inIdx = codec.dequeueInputBuffer(50_000)
                if (inIdx < 0) break
                val buf = codec.getInputBuffer(inIdx) ?: break
                buf.clear()
                buf.put(pcm, 0, bytes)
                codec.queueInputBuffer(inIdx, 0, bytes, ptsUs, 0)
                extras++
            }
            var eos = false
            runCatching {
                val inIdx = codec.dequeueInputBuffer(100_000)
                if (inIdx >= 0) {
                    val ptsFin = if (baseUs == Long.MIN_VALUE) {
                        0L
                    } else {
                        baseUs + total * 1_000_000L / sampleRate
                    }
                    codec.queueInputBuffer(
                        inIdx, 0, 0, ptsFin, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                    )
                    eos = true
                }
            }
            val limite = SystemClock.elapsedRealtime() + 500
            while (eos && SystemClock.elapsedRealtime() < limite) {
                val outIdx = codec.dequeueOutputBuffer(info, 20_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> synchronized(audioLock) {
                        formatoAudio = codec.outputFormat
                        (audioLock as Object).notifyAll()
                    }

                    outIdx >= 0 -> {
                        guardarMuestraAudio(codec, outIdx, info)
                        val fin = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        codec.releaseOutputBuffer(outIdx, false)
                        if (fin) break
                    }
                }
                escribirAudioPendiente()
            }
        } catch (t: Throwable) {
            synchronized(audioLock) {
                audioFallo = true
                (audioLock as Object).notifyAll()
            }
            L.w(
                TAG,
                "audio del respaldo desactivado: ${t.javaClass.simpleName}: ${t.message}"
            )
        } finally {
            audioActivo = false
            runCatching { audioRecord?.stop() }
            runCatching { audioRecord?.release() }
            runCatching { audioCodec?.stop() }
            runCatching { audioCodec?.release() }
            audioRecord = null
            audioCodec = null
            synchronized(audioLock) { (audioLock as Object).notifyAll() }
        }
    }

    /** Lee lo que el codificador AAC tenga listo y lo guarda en la cola del MP4. */
    private fun vaciarCodificadorAudio(codec: MediaCodec, info: MediaCodec.BufferInfo) {
        while (true) {
            val outIdx = codec.dequeueOutputBuffer(info, 0)
            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> synchronized(audioLock) {
                    formatoAudio = codec.outputFormat
                    (audioLock as Object).notifyAll()
                }

                outIdx >= 0 -> {
                    guardarMuestraAudio(codec, outIdx, info)
                    codec.releaseOutputBuffer(outIdx, false)
                }

                else -> return
            }
        }
    }

    private fun guardarMuestraAudio(codec: MediaCodec, outIdx: Int, info: MediaCodec.BufferInfo) {
        if (info.size <= 0 || (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) return
        val ob = codec.getOutputBuffer(outIdx) ?: return
        val datos = ByteArray(info.size)
        ob.position(info.offset)
        ob.limit(info.offset + info.size)
        ob.get(datos)
        synchronized(audioLock) {
            colaAudio.addLast(MuestraAudio(datos, info.presentationTimeUs))
            while (colaAudio.size > MAX_MUESTRAS_AUDIO) colaAudio.removeFirst()
            if (!audioListo) audioListo = true
            (audioLock as Object).notifyAll()
        }
    }

    /**
     * Momento (µs) de la primera muestra del bloque, en el mismo reloj que los cuadros de video.
     * `AudioRecord.getTimestamp` da la posición exacta del hardware; si no está, se estima con el
     * momento de lectura menos la duración del bloque.
     */
    private fun baseDelAudio(
        rec: AudioRecord,
        sampleRate: Int,
        bloques: Int,
        usarBoot: Boolean
    ): Long {
        val ts = AudioTimestamp()
        val timebase = if (usarBoot) {
            AudioTimestamp.TIMEBASE_BOOTTIME
        } else {
            AudioTimestamp.TIMEBASE_MONOTONIC
        }
        val ok = runCatching { rec.getTimestamp(ts, timebase) > 0 }.getOrDefault(false)
        if (ok && ts.framePosition >= 0 && ts.nanoTime > 0) {
            return ts.nanoTime / 1000 - ts.framePosition * 1_000_000L / sampleRate
        }
        val ahoraNs = if (usarBoot) SystemClock.elapsedRealtimeNanos() else System.nanoTime()
        return ahoraNs / 1000 - bloques * 1_000_000L / sampleRate
    }

    /**
     * Escribe en el MP4 las muestras de audio encoladas. Las anteriores a la base del segmento se
     * descartan (el video de ese segmento empieza en su primer cuadro clave).
     */
    private fun escribirAudioPendiente() {
        while (true) {
            val muestra = synchronized(audioLock) { colaAudio.pollFirst() } ?: return
            var consumida = false
            synchronized(candado) {
                val m = muxer
                val tr = pistaAudio
                val base = baseSegmentoUs
                if (m != null && tr >= 0 && base >= 0) {
                    consumida = true
                    val rel = muestra.ptsAbsUs - base
                    if (rel >= 0) {
                        if (!logPrimeraMuestra) {
                            logPrimeraMuestra = true
                            L.i(TAG, "audio del respaldo: primera muestra a ${rel / 1000.0} ms")
                        }
                        try {
                            infoAudio.set(0, muestra.datos.size, rel, 0)
                            m.writeSampleData(tr, ByteBuffer.wrap(muestra.datos), infoAudio)
                        } catch (t: Throwable) {
                            L.e(TAG, "audio en el MP4 del respaldo: ${t.message}")
                        }
                    }
                }
            }
            if (!consumida) {
                // El MP4 aún no está abierto (o se cerró): la muestra espera al siguiente segmento.
                synchronized(audioLock) {
                    if (colaAudio.size < MAX_MUESTRAS_AUDIO) colaAudio.addFirst(muestra)
                }
                return
            }
        }
    }

    private fun crearDestino(nombre: String): Destino? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val cr = context.contentResolver
                val valores = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, nombre)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(
                        MediaStore.Video.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_MOVIES + "/JFR Camera"
                    )
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val uri = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, valores)
                    ?: return null
                val pfd = cr.openFileDescriptor(uri, "rw")
                if (pfd == null) {
                    runCatching { cr.delete(uri, null, null) }
                    return null
                }
                Destino(uri, null, pfd)
            } else {
                val dir = File(
                    context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir,
                    "JFR Camera"
                )
                if (!dir.exists()) dir.mkdirs()
                Destino(null, File(dir, nombre), null)
            }
        } catch (t: Throwable) {
            L.e(TAG, "no se pudo crear el archivo de respaldo: ${t.message}", t)
            null
        }
    }

    /**
     * Busca el SPS (tipo 7) y el PPS (tipo 8) en un cuadro clave H.264 Annex-B.
     * Devuelve cada NAL con su código de inicio incluido (es lo que espera MediaMuxer).
     */
    private fun buscarSpsPps(datos: ByteArray): Pair<ByteArray, ByteArray>? {
        var spsNal: ByteArray? = null
        var ppsNal: ByteArray? = null
        var i = 0
        val n = datos.size
        while (i + 3 < n) {
            val largoIni = when {
                datos[i].toInt() == 0 && datos[i + 1].toInt() == 0 &&
                    datos[i + 2].toInt() == 0 && datos[i + 3].toInt() == 1 -> 4

                datos[i].toInt() == 0 && datos[i + 1].toInt() == 0 &&
                    datos[i + 2].toInt() == 1 -> 3

                else -> 0
            }
            if (largoIni == 0) {
                i++
                continue
            }
            val inicioNal = i + largoIni
            if (inicioNal >= n) break
            var j = inicioNal + 1
            var finNal = n
            while (j + 2 < n) {
                val tres = datos[j].toInt() == 0 && datos[j + 1].toInt() == 0 &&
                    datos[j + 2].toInt() == 1
                val cuatro = j + 3 < n && datos[j].toInt() == 0 &&
                    datos[j + 1].toInt() == 0 && datos[j + 2].toInt() == 0 &&
                    datos[j + 3].toInt() == 1
                if (tres || cuatro) {
                    finNal = j
                    break
                }
                j++
            }
            val tipo = datos[inicioNal].toInt() and 0x1F
            if (tipo == 7 && spsNal == null) spsNal = datos.copyOfRange(i, finNal)
            else if (tipo == 8 && ppsNal == null) ppsNal = datos.copyOfRange(i, finNal)
            i = if (finNal < n) finNal else n
            if (spsNal != null && ppsNal != null) break
        }
        return if (spsNal != null && ppsNal != null) spsNal to ppsNal else null
    }

    private companion object {
        const val TAG = "grabadoLocal"
        /** Se pide un cuadro clave (IDR) al menos cada 2 s. */
        const val INTERVALO_CLAVE_MS = 2000L

        /** Audio del respaldo: 48 kHz mono AAC-LC a 128 kbps (igual que el switcher). */
        const val AUDIO_SR = 48_000
        const val AUDIO_KBPS = 128_000

        /** Al abrir el MP4 se espera este tiempo a que el micrófono dé su primera muestra. */
        const val ESPERA_AUDIO_MS = 1500L

        /** Tope de muestras AAC en cola (~6 s) si el MP4 todavía no está abierto. */
        const val MAX_MUESTRAS_AUDIO = 300
    }
}
