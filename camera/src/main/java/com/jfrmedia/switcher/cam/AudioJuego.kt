package com.jfrmedia.switcher.cam

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Build
import com.jfrmedia.switcher.core.proto.Msg
import com.jfrmedia.switcher.core.proto.Proto
import com.jfrmedia.switcher.core.util.L
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Base64

/**
 * Sonido **del juego**: lo captura del celular y lo manda a la tablet por su propio canal TCP.
 *
 * Cómo funciona:
 *  1. Android no deja «escuchar» a otra app por el micrófono. Lo que sí permite es capturar el
 *     audio que el equipo está reproduciendo, con el **mismo permiso de pantalla** que ya se pidió
 *     (`AudioPlaybackCaptureConfiguration`). Requiere Android 10 o más.
 *  2. Se captura PCM 48 kHz estéreo, se comprime a **AAC** con MediaCodec (128 kbps) y se manda en
 *     tramas de 4 bytes de largo + datos AAC.
 *  3. El primer mensaje es un JSON con la configuración (`csd`), para que la tablet pueda abrir su
 *     decodificador.
 *
 * El canal es aparte del de video a propósito: si se cae el audio no arrastra la imagen, y al
 * revés tampoco. La tablet lo mezcla con el micrófono al grabar y al transmitir.
 */
class AudioJuego(private val app: Context) {

    @Volatile
    private var corriendo = false
    private var hilo: Thread? = null
    private var socket: Socket? = null

    /** Se llama si el audio no se pudo capturar (para avisar en la pantalla del celular). */
    var alFallar: ((String) -> Unit)? = null

    /** true mientras hay una captura de audio activa. */
    val activo: Boolean get() = corriendo

    fun iniciar(proyeccion: MediaProjection, host: String, puerto: Int) {
        if (corriendo) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            alFallar?.invoke("El sonido del juego necesita Android 10 o más")
            return
        }
        if (app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            alFallar?.invoke("Falta el permiso de micrófono para capturar el sonido del juego")
            return
        }
        corriendo = true
        hilo = Thread({ bucle(proyeccion, host, puerto) }, "jfr-audio-juego").also {
            it.isDaemon = true
            it.start()
        }
    }

    fun detener() {
        corriendo = false
        runCatching { socket?.close() }
        socket = null
        hilo?.let { runCatching { it.join(1500) } }
        hilo = null
    }

    private fun bucle(proyeccion: MediaProjection, host: String, puerto: Int) {
        var grabador: AudioRecord? = null
        var codificador: MediaCodec? = null
        var salida: DataOutputStream? = null
        try {
            val conexion = Socket()
            conexion.tcpNoDelay = true
            conexion.connect(InetSocketAddress(host, puerto), 4000)
            socket = conexion
            val flujo = DataOutputStream(BufferedOutputStream(conexion.getOutputStream()))

            val configuracion = AudioPlaybackCaptureConfiguration.Builder(proyeccion)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            val formatoPcm = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()

            val tamanoMinimo = AudioRecord.getMinBufferSize(
                RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufferBytes = maxOf(tamanoMinimo * 2, BLOQUE_BYTES * 4)
            grabador = AudioRecord.Builder()
                .setAudioFormat(formatoPcm)
                .setBufferSizeInBytes(bufferBytes)
                .setAudioPlaybackCaptureConfig(configuracion)
                .build()
            if (grabador.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException("el equipo no permite capturar el audio interno")
            }
            grabador.startRecording()

            val formato = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, CANALES)
                .apply {
                    setInteger(
                        MediaFormat.KEY_AAC_PROFILE,
                        MediaCodecInfo.CodecProfileLevel.AACObjectLC
                    )
                    setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
                }
            codificador = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codificador.configure(formato, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codificador.start()

            salida = flujo
            L.i(TAG, "audio del juego: capturando y enviando a $host:$puerto")

            val pcm = ByteArray(BLOQUE_BYTES)
            val info = MediaCodec.BufferInfo()
            var csd: ByteArray? = null
            var saludoEnviado = false
            val marca = System.nanoTime()
            // Control de ritmo: algunos equipos entregan el audio interno más rápido que el tiempo
            // real cuando no hay nada sonando. Sin esto, el celular mandaba 20 veces más audio del
            // que dura el sonido y la tablet no alcanzaba a consumirlo (visto el 9/12/2026).
            var muestrasCapturadas = 0L

            while (corriendo) {
                // 1) audio interno del juego -> codificador
                val leido = grabador.read(pcm, 0, pcm.size)
                if (leido <= 0) {
                    Thread.sleep(5)
                    continue
                }
                // Se avanza el reloj de las muestras y, si vamos adelantados, se espera.
                muestrasCapturadas += leido / (2 * CANALES)
                val esperadoNs = muestrasCapturadas * 1_000_000_000L / RATE
                val transcurridoNs = System.nanoTime() - marca
                val sobraNs = esperadoNs - transcurridoNs
                if (sobraNs > 2_000_000L) {
                    Thread.sleep((sobraNs / 1_000_000L).coerceAtMost(50L))
                }

                val entrada = codificador.dequeueInputBuffer(10_000)
                if (entrada >= 0) {
                    val buf = codificador.getInputBuffer(entrada) ?: continue
                    buf.clear()
                    buf.put(pcm, 0, leido)
                    val pts = (System.nanoTime() - marca) / 1000
                    codificador.queueInputBuffer(entrada, 0, leido, pts, 0)
                }

                // 2) codificador -> canal
                while (true) {
                    val indice = codificador.dequeueOutputBuffer(info, 0)
                    if (indice == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        csd = leerCsd(codificador.outputFormat) ?: csd
                        continue
                    }
                    if (indice < 0) break
                    val buf = codificador.getOutputBuffer(indice)
                    if (buf != null && info.size > 0) {
                        val datos = ByteArray(info.size)
                        buf.position(info.offset)
                        buf.get(datos)
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                            csd = datos
                        } else if (!saludoEnviado) {
                            enviarSaludo(flujo, csd)
                            saludoEnviado = true
                        }
                        if (saludoEnviado && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            escribirTrama(flujo, datos)
                        }
                    }
                    codificador.releaseOutputBuffer(indice, false)
                }
            }
        } catch (t: Throwable) {
            if (corriendo) {
                L.w(TAG, "audio del juego se detuvo: ${t.message}")
                alFallar?.invoke("No se pudo mandar el sonido del juego: ${t.message ?: "error"}")
            }
        } finally {
            corriendo = false
            runCatching { grabador?.stop() }
            runCatching { grabador?.release() }
            runCatching { codificador?.stop() }
            runCatching { codificador?.release() }
            runCatching { salida?.flush() }
            runCatching { socket?.close() }
            socket = null
            L.i(TAG, "audio del juego detenido")
        }
    }

    /** Primer mensaje del canal: texto JSON con el formato, para que la tablet abra el decodificador. */
    private fun enviarSaludo(salida: DataOutputStream, csd: ByteArray?) {
        val json = Msg.builder(Proto.AUDIO_HELLO)
            .put("rate", RATE)
            .put("ch", CANALES)
            .put(Proto.K_CODEC, "aac")
            .put(Proto.K_CSD, csd?.let { Base64.getEncoder().encodeToString(it) })
            .build()
        val bytes = json.toByteArray(Charsets.UTF_8)
        salida.writeInt(bytes.size)
        salida.write(bytes)
        salida.flush()
        L.i(TAG, "audio del juego: saludo enviado (csd=${csd?.size ?: 0} bytes)")
    }

    private fun escribirTrama(salida: DataOutputStream, datos: ByteArray) {
        salida.writeInt(datos.size)
        salida.write(datos)
        salida.flush()
    }

    private fun leerCsd(formato: MediaFormat): ByteArray? = runCatching {
        val buf = formato.getByteBuffer("csd-0") ?: return null
        val copia = ByteArray(buf.remaining())
        buf.get(copia)
        copia
    }.getOrNull()

    private companion object {
        const val TAG = "audio-juego"
        const val RATE = 48_000
        const val CANALES = 2

        /** ~20 ms de PCM estéreo a 48 kHz: 48000 * 0.02 * 2 canales * 2 bytes. */
        const val BLOQUE_BYTES = 3840
    }
}
