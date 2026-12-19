# 0.7.18 — Audio en el respaldo local de cada cámara

## Audio en el respaldo de cada celular (nuevo)

- **JFR Camera graba el sonido de su micrófono dentro del MP4 de respaldo**, además del video:
  AAC-LC 48 kHz mono a 128 kbps. **No se manda al switcher**: la transmisión sigue siendo solo
  video y la tablet sigue grabando el audio general.
- **Sincronizado con el video**: el audio se marca en el mismo reloj que los cuadros de la cámara y
  la primera muestra cae donde realmente empezó el micrófono (en las pruebas, ~0.45 s después del
  primer cuadro; ese arranque puede ir sin sonido).
- **Permiso de micrófono**: al abrir JFR Camera hay que permitirlo. Si se niega, el respaldo se
  guarda solo con video y la app avisa «Respaldo sin audio».
- Se agrega la pista de audio en cada archivo/segmento (también si cambia la resolución o el giro).
- Probado en el POCO 2412DPC0AG con el switcher real en la tablet: 4K (~40 Mbps) + audio en el
  mismo MP4; 25 s → 1173 muestras AAC; el nivel subió de −30 dB (ambiente) a −5.2 dB con un tono en
  el altavoz.

Recuerda: el respaldo local arranca cuando el switcher empieza a grabar y sigue aunque se pierda el
enlace (hasta 10 min sin switcher). Instala los APK encima de lo que ya tengas (misma firma).
