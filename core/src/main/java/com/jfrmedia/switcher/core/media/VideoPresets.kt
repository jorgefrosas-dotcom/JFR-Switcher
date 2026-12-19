package com.jfrmedia.switcher.core.media

/** Presets de calidad de la cámara remota (todos 16:9, que es el formato del lienzo). */
data class VideoPreset(
    val label: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val kbps: Int
)

object VideoPresets {
    val BAJA = VideoPreset("360p", 640, 360, 30, 1200)
    val MEDIA = VideoPreset("480p", 854, 480, 30, 2600)
    val ALTA = VideoPreset("720p", 1280, 720, 30, 4500)

    /**
     * 1080p para **pocas cámaras**: la grabación ya es 1080p, así que con esto el cuadro entra
     * 1:1 a la grabación en vez de escalarse, y en el Modo Pokémon se lee el texto de las cartas.
     *
     * Cuesta 2.25 veces más píxeles por cámara que 720p (decodificación en la tablet) y unos
     * 7 Mbps por cámara de red. Con 1 o 2 cámaras está bien; con más, la tablet no aguanta
     * (Jorge, 27/11/2026).
     */
    val FULL = VideoPreset("1080p", 1920, 1080, 30, 7000)

    val all = listOf(BAJA, MEDIA, ALTA, FULL)

    // ---- Grabación de respaldo en la propia cámara (nunca menos de 1080p) ----
    // Bitrate pensado para editar, no para transmitir. 1080p ~15 Mbps y 4K ~40 Mbps.
    val GRAB_1080 = VideoPreset("1080p", 1920, 1080, 30, 15_000)
    val GRAB_4K = VideoPreset("4K", 3840, 2160, 30, 40_000)

    /** Calidades de **transmisión** que ofrece la app de cámara (480 / 720 / 1080). */
    val transmisiones = listOf(MEDIA, ALTA, FULL)

    /** Calidades de **grabación local de respaldo** (1080 / 4K). */
    val grabaciones = listOf(GRAB_1080, GRAB_4K)

    fun byLabel(label: String): VideoPreset = all.firstOrNull { it.label == label } ?: MEDIA

    /** La tablet decodifica 6 flujos: por defecto calidad media para no ahogarla. */
    val default = MEDIA
}
