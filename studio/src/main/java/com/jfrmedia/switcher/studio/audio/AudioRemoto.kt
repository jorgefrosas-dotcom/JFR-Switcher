package com.jfrmedia.switcher.studio.audio

import com.jfrmedia.switcher.core.proto.Msg
import com.jfrmedia.switcher.core.proto.Proto
import com.jfrmedia.switcher.core.util.L
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64

/**
 * Recibe el **sonido del juego** de los celulares.
 *
 * Es un canal TCP aparte del de video: el celular manda tramas de AAC y aquí se decodifican a PCM
 * mono, que se dejan en [AudioJuegoMix] para que se mezclen con el micrófono al grabar y al
 * transmitir.
 *
 * Se abre en un puerto propio (el siguiente al del switcher) y el celular lo recibe en el mensaje
 * de bienvenida, así que el QR y la IP no cambian.
 */
class AudioRemoto {

    private var servidor: ServerSocket? = null
    private var hilo: Thread? = null

    @Volatile
    private var corriendo = false

    /** Puerto donde quedó escuchando (0 = no arrancó). */
    @Volatile
    var puerto: Int = 0
        private set

    /** Se avisa cuando entra o sale un celular, para refrescar la pantalla. */
    @Volatile
    var alCambiar: (() -> Unit)? = null

    /** Intenta abrir el puerto. Devuelve el puerto real, o 0 si no pudo. */
    fun iniciar(preferido: Int): Int {
        if (corriendo) return puerto
        var s: ServerSocket? = null
        var p = preferido
        var intentos = 0
        while (s == null && intentos < 12) {
            try {
                s = ServerSocket(p)
                puerto = p
            } catch (e: Exception) {
                intentos++
                p = preferido + intentos
            }
        }
        if (s == null) {
            L.e("audio", "no se pudo abrir el puerto de audio del juego")
            return 0
        }
        servidor = s
        corriendo = true
        hilo = Thread({ aceptar() }, "audio-servidor").also {
            it.isDaemon = true
            it.start()
        }
        L.i("audio", "escuchando el sonido del juego en $puerto")
        return puerto
    }

    fun detener() {
        corriendo = false
        runCatching { servidor?.close() }
        servidor = null
        puerto = 0
        AudioJuegoMix.vaciar()
        alCambiar?.invoke()
    }

    private fun aceptar() {
        while (corriendo) {
            val cliente = try {
                servidor?.accept() ?: break
            } catch (e: Exception) {
                break
            }
            Thread({ atender(cliente) }, "audio-cliente").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun atender(cliente: Socket) {
        var decoder: android.media.MediaCodec? = null
        var registrado = false
        try {
            cliente.tcpNoDelay = true
            val entrada = DataInputStream(BufferedInputStream(cliente.getInputStream()))

            // Primer mensaje: JSON con el formato (texto igual que en el canal de video).
            val largoSaludo = entrada.readInt()
            if (largoSaludo <= 0 || largoSaludo > 64 * 1024) return
            val saludo = ByteArray(largoSaludo)
            entrada.readFully(saludo)
            val msg = Msg.parse(String(saludo, Charsets.UTF_8)) ?: return
            if (msg.type != Proto.AUDIO_HELLO) return
            val rate = msg.int("rate", 48_000)
            val canales = msg.int("ch", 2)
            val csd = msg.str(Proto.K_CSD, "").takeIf { it.isNotEmpty() }
                ?.let { Base64.getDecoder().decode(it) }

            decoder = crearDecoder(rate, canales, csd)
            AudioJuegoMix.conectar()
            registrado = true
            alCambiar?.invoke()
            L.i("audio", "celular conectado: $rate Hz · $canales canal(es)")

            val info = android.media.MediaCodec.BufferInfo()
            var pts = 0L
            // Cuántos canales entrega el decodificador (se averigua al primer formato de salida).
            val canalesSalida = intArrayOf(canales)
            while (corriendo) {
                val largo = entrada.readInt()
                if (largo <= 0 || largo > 128 * 1024) break
                val datos = ByteArray(largo)
                entrada.readFully(datos)

                val indice = decoder.dequeueInputBuffer(10_000)
                if (indice >= 0) {
                    val buf = decoder.getInputBuffer(indice) ?: continue
                    buf.clear()
                    buf.put(datos)
                    decoder.queueInputBuffer(indice, 0, datos.size, pts, 0)
                    pts += 21_333 // ~21 ms por trama AAC; solo para orden interno
                }
                decodificar(decoder, info, canalesSalida)
            }
        } catch (t: Throwable) {
            if (corriendo) L.w("audio", "canal de audio terminado: ${t.message}")
        } finally {
            if (registrado) {
                AudioJuegoMix.desconectar()
                alCambiar?.invoke()
            }
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { cliente.close() }
            L.i("audio", "celular de audio desconectado")
        }
    }

    private fun crearDecoder(
        rate: Int,
        canales: Int,
        csd: ByteArray?
    ): android.media.MediaCodec {
        val formato = android.media.MediaFormat.createAudioFormat(
            android.media.MediaFormat.MIMETYPE_AUDIO_AAC,
            rate,
            canales
        )
        if (csd != null) {
            formato.setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(csd))
        }
        val codec = android.media.MediaCodec.createDecoderByType(
            android.media.MediaFormat.MIMETYPE_AUDIO_AAC
        )
        codec.configure(formato, null, null, 0)
        codec.start()
        return codec
    }

    /** Saca todo el PCM disponible del decodificador y lo deja en el mezclador. */
    private fun decodificar(
        decoder: android.media.MediaCodec,
        info: android.media.MediaCodec.BufferInfo,
        canalesSalida: IntArray
    ) {
        while (true) {
            val indice = decoder.dequeueOutputBuffer(info, 0)
            if (indice == android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = decoder.outputFormat
                canalesSalida[0] = runCatching { f.getInteger("channel-count") }.getOrDefault(2)
                L.i(
                    "audio",
                    "decodificador listo: ${canalesSalida[0]} canal(es) a " +
                        "${runCatching { f.getInteger("sample-rate") }.getOrDefault(0)} Hz"
                )
                continue
            }
            if (indice < 0) return
            val buf = decoder.getOutputBuffer(indice)
            if (buf != null && info.size > 0) {
                val crudo = ByteArray(info.size)
                buf.position(info.offset)
                buf.get(crudo)
                val mono = amonofono(crudo, info.size, canalesSalida[0])
                AudioJuegoMix.empujar(mono, mono.size)
            }
            decoder.releaseOutputBuffer(indice, false)
        }
    }

    /** Promedia los dos canales (el mezclador trabaja mono, que es lo que graba el switcher). */
    private fun amonofono(estereo: ByteArray, bytes: Int, canales: Int): ByteArray {
        val total = bytes - (bytes % 2)
        if (canales <= 1) {
            val copia = ByteArray(total)
            System.arraycopy(estereo, 0, copia, 0, total)
            return copia
        }
        val mono = ByteArray(total / 2)
        var i = 0
        var j = 0
        while (i + 3 < total) {
            val izq = ((estereo[i + 1].toInt() shl 8) or (estereo[i].toInt() and 0xFF)).toShort().toInt()
            val der = ((estereo[i + 3].toInt() shl 8) or (estereo[i + 2].toInt() and 0xFF)).toShort().toInt()
            val suma = (izq + der) / 2
            mono[j] = (suma and 0xFF).toByte()
            mono[j + 1] = ((suma shr 8) and 0xFF).toByte()
            i += 4
            j += 2
        }
        return mono
    }
}
