package com.jfrmedia.switcher.cam

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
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
        activa = true
        segmento = 0
        manejador.post {
            if (!activa) return@post
            val modelo = Net.deviceLabel()
                .replace(Regex("[^A-Za-z0-9]+"), "_")
                .trim('_')
                .ifEmpty { "Camara" }
            val sello = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            baseNombre = "JFR_${modelo}_${sello}"
            L.i(TAG, "respaldo local: preparando ($baseNombre)")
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
        if (!activa || liberado || !hilo.isAlive) return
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
            if (rot != 0) runCatching { m.setOrientationHint(rot) }
            m.start()
            muxer = m
            pista = t
            anchoArchivo = w
            altoArchivo = h
            rotacionArchivo = rot
            baseNs = 0L
            ultimoPtsUs = -1L
            uriSalida = destino.uri
            archivoSalida = destino.archivo
            pfdSalida = destino.pfd
            nombreSalida = nombre
            segmento++
            L.i(TAG, "respaldo local: $nombre (${w}x$h, giro $rot)")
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
    }
}
