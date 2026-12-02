package com.jfrmedia.switcher.studio.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.jfrmedia.switcher.core.util.L
import com.jfrmedia.switcher.studio.rec.Recorder
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Nivel del micrófono **antes de grabar o transmitir**, para que el vúmetro se mueva desde que se
 * abre la app y se vea cómo está entrando el audio (si el micrófono está mudo, si hay ruido, si se
 * está acercando al recorte).
 *
 * Abre el micrófono con la **misma fuente y los mismos ajustes** que el grabador (mudo,
 * ecualizador y ganancia), así lo que marca la barra es lo que se va a grabar.
 *
 * Se cierra **antes** de que el grabador abra el micrófono: dos capturas a la vez se pelean por el
 * aparato y el grabador se quedaría sin audio (grabaría solo video, sin avisar).
 */
class AudioVivo(context: Context, private val grabador: Recorder) {

    companion object {
        private const val TAG = "audio-vivo"
        private const val SAMPLE_RATE = 48000

        /** Misma escala que el grabador: el RMS se multiplica por 4.5 para que la barra se vea. */
        private const val ESCALA = 4.5f
    }

    private val app = context.applicationContext

    /** Nivel RMS 0..1: el que usa el vúmetro. */
    @Volatile
    var nivel: Float = 0f
        private set

    /** Pico 0..1 del último bloque: el que usa el monitor de onda. */
    @Volatile
    var pico: Float = 0f
        private set

    /** true mientras el micrófono está abierto para medir. */
    @Volatile
    var activo: Boolean = false
        private set

    private var record: AudioRecord? = null
    private var hilo: Thread? = null
    private var tamBuffer = 0

    /** Canales que entrega la entrada: 2 si el USB ofrece dos (dos transmisores), 1 si no. */
    private var canales = 1

    /** Diagnóstico: picos de L y R en los primeros segundos, para saber si son canales distintos. */
    private var inicioMs = 0L
    private var picoL = 0.0
    private var picoR = 0.0
    private var limpio = false
    private var reportado = false

    @Volatile
    private var corriendo = false

    /**
     * Abre el micrófono para medir. Devuelve false si no se puede: sin permiso, ocupado por otra
     * app o sin micrófono. El que llama decide si reintenta.
     */
    @SuppressLint("MissingPermission")
    fun arrancar(): Boolean {
        if (corriendo) return true
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            L.i(TAG, "sin permiso de micrófono: el vúmetro queda en cero")
            return false
        }
        // La misma fuente y el mismo aparato que usará la grabación (antes solo cambiaba la
        // fuente y el USB podía quedar fuera).
        val entrada = grabador.entradaDispositivo
        val maxCanales = runCatching { entrada?.channelCounts?.maxOrNull() ?: 1 }.getOrDefault(1)
        canales = if (entrada != null && maxCanales >= 2) 2 else 1
        val mascara = if (canales == 2) {
            AudioFormat.CHANNEL_IN_STEREO
        } else {
            AudioFormat.CHANNEL_IN_MONO
        }
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, mascara, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return false
        tamBuffer = minBuf.coerceAtLeast(4096) * 2
        val fuente = when {
            grabador.entradaBluetooth -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
            entrada != null -> MediaRecorder.AudioSource.MIC
            grabador.entradaExterna -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
            else -> MediaRecorder.AudioSource.CAMCORDER
        }
        val rec = try {
            AudioRecord(
                fuente,
                SAMPLE_RATE,
                mascara,
                AudioFormat.ENCODING_PCM_16BIT,
                tamBuffer
            )
        } catch (t: Throwable) {
            L.w(TAG, "no se pudo crear el micrófono: ${t.message}")
            return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec.release() }
            L.w(TAG, "el micrófono no quedó listo (puede estar ocupado)")
            return false
        }
        return try {
            inicioMs = System.currentTimeMillis()
            picoL = 0.0
            picoR = 0.0
            limpio = false
            reportado = false
            if (entrada != null) {
                val aplicada = runCatching { rec.setPreferredDevice(entrada) }.getOrDefault(false)
                L.i(
                    TAG,
                    "vúmetro con " +
                        com.jfrmedia.switcher.studio.audio.AudioRuta.nombreDeDispositivo(entrada) +
                        " (aplicada=$aplicada)"
                )
            }
            rec.startRecording()
            record = rec
            corriendo = true
            activo = true
            hilo = Thread({ leer(rec) }, "audio-vivo").also { it.start() }
            L.i(
                TAG,
                "micrófono abierto para el vúmetro (" +
                    (if (grabador.entradaBluetooth) "Bluetooth" else if (grabador.entradaExterna) "entrada externa" else "interna") + ")"
            )
            true
        } catch (t: Throwable) {
            L.w(TAG, "no se pudo empezar a leer: ${t.message}")
            runCatching { rec.release() }
            record = null
            corriendo = false
            activo = false
            false
        }
    }

    /**
     * Cierra el micrófono y **espera al hilo**: hasta que no se suelta de verdad, el grabador no
     * puede abrirlo para grabar con audio.
     */
    fun detener() {
        if (!corriendo) {
            nivel = 0f
            pico = 0f
            return
        }
        corriendo = false
        runCatching { hilo?.join(500) }
        runCatching {
            record?.stop()
            record?.release()
        }
        record = null
        hilo = null
        activo = false
        nivel = 0f
        pico = 0f
        L.i(TAG, "micrófono cerrado")
    }

    /** Lee del micrófono hasta que se cierre. La lectura ya bloquea: no hace falta esperar más. */
    private fun leer(rec: AudioRecord) {
        val crudo = ByteArray(tamBuffer)
        val mono = ByteArray(tamBuffer / 2 + 2)
        while (corriendo) {
            val leido = try {
                rec.read(crudo, 0, crudo.size)
            } catch (t: Throwable) {
                -1
            }
            if (!corriendo) break
            if (leido <= 0) {
                // Sin datos: se descansa un poco para no girar en vacío.
                try {
                    Thread.sleep(30)
                } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
                continue
            }
            if (canales == 2) {
                // Se mide cada canal (diagnóstico) y se mezclan para el vúmetro, igual que al grabar.
                medirCanales(crudo, leido)
                val bytes = mezclarAmono(crudo, leido, mono)
                procesar(mono, bytes)
                medir(mono, bytes)
            } else {
                procesar(crudo, leido)
                medir(crudo, leido)
            }
            reportarCanales()
        }
    }

    /** Pico de cada canal del bloque estéreo, acumulado para el diagnóstico de L/R. */
    private fun medirCanales(pcm: ByteArray, bytes: Int) {
        var i = 0
        while (i + 3 < bytes) {
            val l = (((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)).toShort()).toInt()
            val r = (((pcm[i + 2].toInt() and 0xFF) or (pcm[i + 3].toInt() shl 8)).toShort()).toInt()
            val al = abs(l) / 32768.0
            val ar = abs(r) / 32768.0
            if (al > picoL) picoL = al
            if (ar > picoR) picoR = ar
            i += 4
        }
    }

    /**
     * Una sola línea a los 5 s de abrir: cuánto entra por L y por R. Sirve para saber si el receptor
     * entrega un transmisor en cada canal o si manda el mismo mezclado en los dos.
     */
    private fun reportarCanales() {
        if (reportado || canales != 2) return
        val transcurrido = System.currentTimeMillis() - inicioMs
        // El primer segundo trae el chasquido de abrir el USB (pico a fondo de escala): se descarta.
        if (!limpio && transcurrido >= 5000) {
            picoL = 0.0
            picoR = 0.0
            limpio = true
            return
        }
        if (!limpio || transcurrido < 6500) return
        reportado = true
        L.i(TAG, "canales L/R (6 s): ${dB(picoL)} / ${dB(picoR)}")
    }

    private fun dB(v: Double): String =
        if (v <= 0.0) "-inf" else String.format(java.util.Locale.US, "%.1f dB", 20 * kotlin.math.log10(v))

    /** Mezcla un bloque estéreo de 16 bits a mono promediando L y R. Devuelve los bytes escritos. */
    private fun mezclarAmono(estereo: ByteArray, bytes: Int, mono: ByteArray): Int {
        var i = 0
        var j = 0
        while (i + 3 < bytes && j + 1 < mono.size) {
            val l = ((estereo[i].toInt() and 0xFF) or (estereo[i + 1].toInt() shl 8)).toShort().toInt()
            val r = ((estereo[i + 2].toInt() and 0xFF) or (estereo[i + 3].toInt() shl 8)).toShort().toInt()
            val m = ((l + r) / 2).coerceIn(-32768, 32767)
            mono[j] = (m and 0xFF).toByte()
            mono[j + 1] = ((m shr 8) and 0xFF).toByte()
            i += 4
            j += 2
        }
        return j
    }

    /** Los mismos ajustes que la grabación: mudo, ecualizador de entrada y ganancia. */
    private fun procesar(pcm: ByteArray, bytes: Int) {
        if (grabador.silencio) {
            java.util.Arrays.fill(pcm, 0, bytes, 0.toByte())
            return
        }
        val eq = grabador.eqEntrada
        val g = grabador.ganancia
        if (eq != null && eq.activo) {
            eq.procesar(pcm, bytes, g)
        } else if (g != 1f) {
            // Misma cuenta que Recorder.aplicarGanancia (allá es privada).
            var i = 0
            while (i + 1 < bytes) {
                val lo = pcm[i].toInt() and 0xFF
                val hi = pcm[i + 1].toInt()
                var s = ((hi shl 8) or lo).toShort().toInt()
                s = (s * g).toInt().coerceIn(-32768, 32767)
                pcm[i] = (s and 0xFF).toByte()
                pcm[i + 1] = ((s shr 8) and 0xFF).toByte()
                i += 2
            }
        }
    }

    /** RMS y pico con la misma calibración que el grabador. */
    private fun medir(pcm: ByteArray, bytes: Int) {
        var suma = 0.0
        var maximo = 0.0
        var n = 0
        var i = 0
        while (i + 1 < bytes) {
            val muestra = ((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)).toShort().toInt()
            val v = muestra / 32768.0
            suma += v * v
            val a = abs(v)
            if (a > maximo) maximo = a
            n++
            i += 2
        }
        if (n == 0) return
        pico = maximo.toFloat().coerceIn(0f, 1f)
        nivel = (sqrt(suma / n) * ESCALA).toFloat().coerceIn(0f, 1f)
    }
}
