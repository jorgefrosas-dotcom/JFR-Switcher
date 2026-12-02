# Cambios sin publicar

> Aquí se anota, **una línea por cambio**, lo que ya está hecho y probado en los equipos pero
> **todavía no tiene versión publicada**. Cuando Jorge diga «sacamos versión», esta lista se convierte
> en las **notas del Release** (que son las que la app muestra en el aviso de actualización) y el
> archivo se vacía.
>
> Referencia: la última versión publicada está en
> https://github.com/jorgefrosas-dotcom/JFR-Switcher/releases/latest

**Última versión publicada:** 0.4.0 (25/11/2026) — tag `v0.4.0` — «Modo Pokémon en 9:16 vertical
para TikTok, Reels y Shorts, con fondo del color del banner y multistream Facebook + YouTube
preparado para TikTok por RTMP».
Notas completas en `docs/NOTAS-0.4.0.md`.

## Sin publicar

### 2026-12-02 — Micrófono USB (CM28) en grabación, vúmetro y directo

- **Causa:** al elegir una entrada externa la app llamaba `AudioManager.setCommunicationDevice()`
  con un puerto de **entrada**. Android lo rechaza (`invalid portID`) y la app lo daba por bueno, así
  que la captura se quedaba en el micrófono interno aunque la pantalla dijera «Micrófono USB».
- **Arreglo:** la entrada se fuerza en el `AudioRecord` con `setPreferredDevice`. Se usa la fuente
  `MIC` para entradas externas (audio limpio, sin el procesado de llamada), `CAMCORDER` para el
  interno y `VOICE_COMMUNICATION` solo para Bluetooth. Igual en el vúmetro y en el emisor del directo.
- **Extra:** la app detecta cuando se conecta o desconecta un micrófono y vuelve a aplicar el elegido
  (solo sin sesión). El vúmetro ya no abre el micrófono mientras el emisor graba el respaldo.
- **Probado en la tablet (2/12):** grabación con `entrada real: Micrófono USB`; transmisión con
  `micrófono del directo: Micrófono USB (preferido=true)` contra un servidor RTMP local.
- **Nota de hardware:** el receptor CM28 necesita el **cable blanco (datos)**. El OTG mini que viene
  en la caja no lo enumeró en la tablet; con un HUB USB-C y el cable blanco sí aparece.
