# Cambios sin publicar

> Aquí se anota, **una línea por cambio**, lo que ya está hecho y probado en los equipos pero
> **todavía no tiene versión publicada**. Cuando Jorge diga «sacamos versión», esta lista se convierte
> en las **notas del Release** (que son las que la app muestra en el aviso de actualización) y el
> archivo se vacía.
>
> Referencia: la última versión publicada está en
> https://github.com/jorgefrosas-dotcom/JFR-Switcher/releases/latest

**Última versión publicada:** 0.4.1 (2/12/2026) — tag `v0.4.1` — «Micrófono USB (CM28) usado de
verdad al grabar y al transmitir, captura a 48 kHz y dos canales mezclados a mono».
Notas completas en `docs/NOTAS-0.4.1.md`.

## Sin publicar — Respaldo local en cada cámara (18/12/2026)

- **JFR Camera graba su propio MP4 de respaldo mientras el switcher graba.** El switcher manda un
  comando nuevo (`rec`) al empezar y al detener su grabación; al transmitir sin grabar no se pide.
  La cámara confirma con `recActivo` y el switcher pinta `· REC local` en su tarjeta (o `· sin
  respaldo` si la cámara no lo confirmó).
- **Dos calidades separadas** en la app de cámara (botón «Calidad»): **Transmisión** 480p / 720p /
  1080p (es un tope; si el switcher pide menos, se manda menos) y **Grabación de respaldo**
  **1080p** (por defecto) o **4K** (nunca menos de 1080p). La captura se hace a la calidad de
  grabación y la transmisión se adapta aparte con `VideoSource.adaptOutputFormat`.
- **Archivo** en `Películas/JFR Camera/JFR_<modelo>_<fecha>_<hora>.mp4` (Galería y USB), H.264 con
  cuadro clave cada 2 s; si cambia la resolución o el giro se abre un archivo nuevo (`_2`, `_3`…).
- **Si se pierde el switcher, la cámara sigue grabando y reintentando cada 3 s.** Sólo se detiene
  cuando el switcher detiene la grabación o tras **10 min** sin recuperar el enlace; al reconectar
  el switcher le reenvía el estado. La cámara muestra `● REC` y «Grabando respaldo».
- **Probado en el POCO 2412DPC0AG (Android 17) con un switcher de prueba por adb**: 1080p 30 fps
  ~15 Mbps (10 s = 19.5 MB), 4K 30 fps ~40 Mbps (11 s = 58 MB); grabó 30 s sin switcher y cerró el
  archivo al reconectar; se detuvo por orden del switcher; corte definitivo → se detuvo a los 10 min.
- **Probado de punta a punta con el switcher real en la tablet TB710FU (19/12 00:01)**: al grabar en
  la tablet el POCO grabó su 1080p y su tarjeta mostró `REC local`; se apagó la WiFi de la tablet
  ~15 s y el POCO siguió grabando; al volver la WiFi reconectó y continuó el mismo archivo; al
  detener la tablet el POCO cerró el archivo (121 s, 225 MB). Las tarjetas de OnePlus y Samsung
  mostraban `sin respaldo` porque aún tienen el APK viejo de cámara.
- **Falta instalar** `JFR-Camera-0.7.16-respaldo.apk` en OnePlus HD1925 y Samsung S928B (no estaban
  accesibles por adb/usb). El estado de la grabación remota sólo se pide si el switcher está grabando.
- Archivos: `core` → `Proto` (`A_REC`, `K_REC_ACTIVO`, `K_REC_ARCHIVO`, `K_REC_ERROR`),
  `VideoPresets` (`GRAB_1080`, `GRAB_4K`); `camera` → `GrabadorLocal.kt` (nuevo), `CamEngine.kt`,
  `CameraActivity.kt`, layout y strings; `studio` → `CameraHub.kt`, `CameraSession.kt`,
  `StudioActivity.kt`, `SourceTileView.kt`.

## Sin publicar — 0.5.0 (compilada el 9/12/2026, sin subir)

- **Modo Gaming** (Ajustes → Modo de trabajo): tercera forma de trabajo, 16:9 fijo, con PREVIEW y
  PROGRAMA y **seis composiciones** (juego, juego + cámara, dos juegos, dos juegos con sus cámaras,
  dos cámaras + juego, cámara completa). No toca el Modo Studio ni el Modo Pokémon.
- **Compartir la pantalla del celular** desde JFR Camera: botón de fuente con **Cámara**,
  **Pantalla** y **Pantalla + cám** (pantalla y cámara frontal a la vez, como dos fuentes).
- **Sonido del juego**: el celular manda su audio interno (AAC 48 kHz) por un canal aparte y la
  tablet lo mezcla con el micrófono al grabar y al transmitir. Va **al ritmo real** y con solo
  200 ms en cola (si se acumula más se descarta lo viejo, para que no se oiga con retraso).
- **Arreglo de protocolo:** la tablet ya no manda comandos antes del saludo de bienvenida (rompía
  el enlace nuevo de pantalla).
- **Probado con el S20+ real:** pantalla compartida al switcher y grabación de 26.31 s con video
  1280×720 y pista de audio de 26.22 s.
- Notas completas en `docs/NOTAS-0.5.0.md`. Pendiente de probar con un juego de verdad (contenido
  del sonido) y un directo de Gaming completo.
