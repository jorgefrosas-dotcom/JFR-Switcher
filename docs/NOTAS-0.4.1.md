# Notas de la versión 0.4.1 (2/12/2026)

**Los micrófonos USB (Neewer CM28 y cualquier interfaz USB) ya se usan de verdad al grabar y al
transmitir, y la entrada cambia sola cuando se conecta o se desconecta el receptor.**

## Micrófono USB

- La app pedía la entrada en modo «llamada» y Android podía seguir entregando el **micrófono
  interno** aunque la pantalla dijera «Micrófono USB». Ahora la entrada elegida se **fuerza en el
  capturador** (`setPreferredDevice`) y el sistema ya no puede dar otra.
- Fuente **MIC** para entradas externas (audio limpio, sin la cancelación de eco ni el supresor de
  ruido de las llamadas), **CAMCORDER** para el micrófono interno y **VOICE_COMMUNICATION** solo
  para Bluetooth.
- El **directo** usa la misma entrada que la grabación: antes el emisor iba fijo al micrófono
  interno aunque hubieras elegido el USB.
- Si conectas o desconectas el receptor **con la app abierta**, la entrada se cambia sola (siempre
  que no haya una grabación o un directo en curso).

## 48 kHz y dos canales

- La captura sube de 44,1 a **48 kHz**, que es lo que entrega el CM28: ya no hay remuestreo.
  El ecualizador, el vúmetro y el monitoreo también quedan a 48 kHz.
- Si el receptor entrega **dos canales** (sistemas de dos transmisores), se capturan los dos y se
  **mezclan a mono**: el archivo sigue saliendo mono, pero no se pierde ningún micrófono.
  El CM28 entrega el mismo nivel en L y R (ya trae los dos transmisores mezclados).

## También en esta versión (trabajo del 29/11)

- **1080p por cámara** y **preset 1080p** en la mesa del Modo Pokémon, con los **fps reales** en el
  panel.
- **Modo Pokémon en celular**: programa, stream y pestañas reacomodados para que entren sin scroll.

## Probado en la tablet (2/12/2026)

- Grabación con el CM28: `entrada real: Micrófono USB`, **2 canales a 48 kHz** mezclados a mono.
- Directo de prueba con un servidor RTMP local: el emisor tomó el micrófono USB
  (`preferido=true`) y arrancó la grabación de respaldo.
- **Nota de hardware:** el receptor necesita el **cable blanco (datos)**. El OTG mini que viene en
  la caja no lo enumeró en esta tablet; con un HUB USB-C y el cable blanco sí aparece.
