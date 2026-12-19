# 0.7.17 — Respaldo local en cada cámara (1080p/4K)

## Respaldo local en cada cámara (nuevo)

- **JFR Camera graba su propio MP4 mientras el switcher graba.** El archivo queda en
  `Películas/JFR Camera` del celular (visible en la Galería y por USB). Al **transmitir sin grabar**
  no se pide respaldo.
- **Grabación de respaldo a 1080p por defecto, con opción de 4K** (nunca menos de 1080p).
  **Transmisión** configurable en 480p / 720p / 1080p. Las dos se eligen por separado en el botón
  **Calidad** de la cámara; de fábrica quedan en 1080p. La captura va a la calidad de grabación y la
  transmisión se adapta aparte (si el switcher pide menos, se manda menos).
- **Si se pierde el switcher, la cámara sigue grabando** y reintenta cada 3 s. Sólo se detiene
  cuando el switcher detiene la grabación o tras **10 minutos** sin recuperar el enlace. Al
  reconectar, el switcher le reenvía el estado. La cámara muestra `● REC` y «Grabando respaldo»; la
  tarjeta del switcher muestra `· REC local` o `· sin respaldo`.
- MP4 H.264 con cuadro clave cada 2 s (buscable al editar). Si cambia la resolución o el giro se
  abre otro archivo (`_2`, `_3`…). El archivo de la cámara no lleva audio (el audio lo graba la
  tablet).

## También nuevo desde la 0.7.3

- **Batería**: porcentaje grande en cada tarjeta y alerta naranja parpadeante al 20 % o menos (también
  en la sesión de pantalla).
- **Switcher activo en segundo plano**: las cámaras no se desconectan al salir a la galería o al
  navegador.
- **Overlays y textos**: biblioteca compartida entre escenas (apagar/encender, arrastrar al monitor,
  duplicar, X para eliminar).
- **Modo Gaming**: cambio de escena en vivo, chips con nombre y miniatura real, cámaras vivas al
  conectar y escena de 6 fuentes; al reabrir, posiciones correctas y huecos sin conectar con color y
  recorte. Tocar una cámara «Sin conectar» abre el QR.
- **Modo Studio**: audio a la derecha bajo los controles de imagen, fuera el chip de sistema/RAM de
  la barra y menos CPU en reposo.

Instala los APK encima de lo que ya tengas (misma firma; Android 8 o superior).
