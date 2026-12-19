# Cambios sin publicar

> Aquí se anota, **una línea por cambio**, lo que ya está hecho y probado en los equipos pero
> **todavía no tiene versión publicada**. Cuando Jorge diga «sacamos versión», esta lista se convierte
> en las **notas del Release** (que son las que la app muestra en el aviso de actualización) y el
> archivo se vacía.
>
> Referencia: la última versión publicada está en
> https://github.com/jorgefrosas-dotcom/JFR-Switcher/releases/latest

**Última versión publicada:** 0.7.17 (19/12/2026) — tag `v0.7.17` — «Respaldo local en cada cámara
(1080p/4K), calidades separadas de transmisión y grabación». Notas completas en
`docs/NOTAS-0.7.17.md`.

## Sin publicar — Audio del micrófono en el respaldo local (19/12/2026)

- **Cada cámara graba ahora el audio de su micrófono dentro del MP4 de respaldo** (AAC-LC 48 kHz
  mono, 128 kbps), alineado con el video. **No se manda al switcher**: la transmisión sigue solo con
  video, como antes. Si el switcher se cae o la red falla, el archivo del celular tiene video y
  audio.
- El permiso de **micrófono** se pide al abrir la app (si se niega, el respaldo sigue solo con video
  y la app lo avisa). El archivo sigue abriéndose en `Películas/JFR Camera`.
- Sincronía: el audio se marca en el mismo reloj que los cuadros de la cámara (el que use el equipo:
  realtime o monotónico, se detecta solo); la primera muestra queda en el MP4 donde realmente
  empezó el micrófono (~0.45 s después del primer cuadro en la prueba).
- **Probado con el switcher real en la tablet + POCO**: 4K a ~40 Mbps y audio en el mismo archivo
  (25 s → 1173 muestras AAC, 400 KB; 16 s → 781 muestras). El nivel del micrófono subió de −30 dB
  (cuarto callado) a −5.2 dB al sonar un tono en el altavoz del propio celular.
- Archivos: `camera` → `GrabadorLocal.kt` (hilo `jfr-grab-audio`: AudioRecord + MediaCodec AAC
  + pista de audio en cada segmento del muxer), `CameraActivity.kt` (permiso `RECORD_AUDIO`),
  `strings.xml`. El manifest ya traía `RECORD_AUDIO`.
