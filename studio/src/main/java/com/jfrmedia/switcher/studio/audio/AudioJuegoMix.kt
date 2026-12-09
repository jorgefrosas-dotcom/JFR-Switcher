package com.jfrmedia.switcher.studio.audio

/**
 * Mezclador del **sonido del juego** que llega de los celulares.
 *
 * Los celulares mandan su audio interno ya comprimido; la tablet lo decodifica a PCM y lo deja
 * aquí. Cada bloque del micrófono que se va a grabar o transmitir pide su parte aquí y se **suma**
 * al del micrófono: en el archivo y en el directo sale una sola pista con las dos cosas.
 *
 * Es un búfer circular de 3 segundos: si la red se atora un momento, el audio no se corta; si se
 * acumula de más (el celular manda más rápido de lo que se consume) se descarta lo nuevo para no
 * ir creciendo en memoria. Se prefiere perder un pedazo antes que retrasar todo el directo.
 */
object AudioJuegoMix {

    /** 3 segundos de PCM 16 bits mono a 48 kHz. */
    private const val CAPACIDAD = 48_000 * 2 * 3

    /**
     * Cuánto audio se deja en cola como máximo: **200 ms**.
     *
     * Un búfer más grande aguanta mejor los tirones de la red, pero retrasa el sonido respecto al
     * video: si se deja crecer a 3 s, el juego se oye 3 segundos tarde. Cuando se pasa de 200 ms se
     * **descarta lo más viejo**, así el retraso no crece (Jorge, 9/12/2026).
     */
    private const val OBJETIVO = 48_000 * 2 * 200 / 1000

    private val buffer = ByteArray(CAPACIDAD)
    private var lectura = 0
    private var escritura = 0
    private var disponibles = 0
    private val candado = Any()

    /** Cuántos celulares están mandando sonido ahora mismo. */
    @Volatile
    var fuentes: Int = 0
        private set

    /** true si hay al menos un celular mandando sonido. */
    val activo: Boolean get() = fuentes > 0

    /** Datos perdidos por llenarse el búfer (solo para diagnóstico). */
    @Volatile
    var perdidos: Long = 0
        private set

    /** Cuántos bytes se han recibido en total (diagnóstico). */
    @Volatile
    var recibidos: Long = 0
        private set

    private var ultimoAviso = 0L

    /** Pico más alto visto desde el último aviso (para saber si el juego suena de verdad). */
    private var picoAviso = 0

    fun conectar() {
        synchronized(candado) { fuentes++ }
    }

    fun desconectar() {
        synchronized(candado) {
            fuentes = (fuentes - 1).coerceAtLeast(0)
            if (fuentes == 0) vaciarInterno()
        }
    }

    fun vaciar() {
        synchronized(candado) { vaciarInterno() }
    }

    private fun vaciarInterno() {
        lectura = 0
        escritura = 0
        disponibles = 0
    }

    /** Guarda un bloque de PCM mono 16 bits que llegó de un celular. */
    fun empujar(pcm: ByteArray, bytes: Int) {
        if (bytes <= 0) return
        synchronized(candado) {
            var restantes = bytes
            if (restantes > CAPACIDAD - disponibles) {
                // Se llenó: se descarta lo que sobra del bloque nuevo.
                perdidos += (restantes - (CAPACIDAD - disponibles)).toLong()
                restantes = CAPACIDAD - disponibles
            }
            // Pares completos (16 bits).
            restantes -= restantes % 2
            var i = 0
            while (i < restantes) {
                buffer[escritura] = pcm[i]
                escritura = (escritura + 1) % CAPACIDAD
                i++
            }
            // Pico del bloque para el diagnóstico (16 bits little endian).
            var j = 0
            while (j + 1 < restantes) {
                val s = ((pcm[j + 1].toInt() shl 8) or (pcm[j].toInt() and 0xFF)).toShort().toInt()
                val abs = if (s < 0) -s else s
                if (abs > picoAviso) picoAviso = abs
                j += 2
            }
            disponibles += restantes
            recibidos += restantes.toLong()
            // Si se acumula más de lo que se quiere de retraso, se descarta lo más viejo.
            if (disponibles > OBJETIVO) {
                val sobran = disponibles - OBJETIVO
                lectura = (lectura + sobran) % CAPACIDAD
                disponibles = OBJETIVO
                perdidos += sobran.toLong()
            }
            avisarCadaRato()
        }
    }

    /**
     * Deja en el log, cada 5 s, cuánto audio del juego ha llegado y cuánto queda en cola.
     * Es la forma de comprobar que el sonido del celular está entrando (y si se está perdiendo).
     */
    private fun avisarCadaRato() {
        val ahora = System.currentTimeMillis()
        if (ahora - ultimoAviso < 5000) return
        ultimoAviso = ahora
        if (fuentes <= 0) return
        fun ms(bytes: Long): Long = bytes / 2 * 1000 / 48_000
        com.jfrmedia.switcher.core.util.L.i(
            "juego",
            "audio del juego: ${ms(recibidos)} ms recibidos · " +
                "${ms(perdidos)} ms perdidos · ${ms(disponibles.toLong())} ms en cola · " +
                "pico ${picoAviso}"
        )
        picoAviso = 0
    }

    /**
     * Suma el sonido del juego al bloque `destino` (PCM mono 16 bits) y lo consume del búfer.
     * Si no hay datos, deja el bloque como está.
     */
    fun mezclar(destino: ByteArray, bytes: Int) {
        if (bytes <= 0 || fuentes == 0) return
        synchronized(candado) {
            if (disponibles < 2) return
            var i = 0
            while (i + 1 < bytes) {
                if (disponibles < 2) break
                val lo = buffer[lectura].toInt() and 0xFF
                lectura = (lectura + 1) % CAPACIDAD
                val hi = buffer[lectura].toInt()
                lectura = (lectura + 1) % CAPACIDAD
                disponibles -= 2

                val juego = ((hi shl 8) or lo).toShort().toInt()
                val micro = ((destino[i + 1].toInt() shl 8) or (destino[i].toInt() and 0xFF)).toShort().toInt()
                val suma = (juego + micro).coerceIn(-32768, 32767)
                destino[i] = (suma and 0xFF).toByte()
                destino[i + 1] = ((suma shr 8) and 0xFF).toByte()
                i += 2
            }
        }
    }

    /** Cuántos milisegundos de sonido hay guardados (diagnóstico). */
    fun retrasoMs(): Int = synchronized(candado) { disponibles / 2 * 1000 / 48_000 }
}
