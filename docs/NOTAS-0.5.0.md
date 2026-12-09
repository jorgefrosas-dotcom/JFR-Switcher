# Notas de la versión 0.5.0 — Modo Gaming (9/12/2026)

**Un tercer modo de trabajo: los celulares pueden compartir la pantalla del juego (y su cámara
frontal a la vez) y el programa se arma con seis composiciones propias.**

## Modo Gaming (nuevo)

- Se elige en **Ajustes → Modo de trabajo → Modo Gaming**. Es independiente del Modo Studio y del
  Modo Pokémon TCG: no cambia nada de ellos.
- La tablet trabaja siempre en **16:9 horizontal**, con **PREVIEW** y **PROGRAMA** como el Modo
  Studio: se compone en el preview y se pasa al aire con la transición de siempre.
- **Seis composiciones** de un toque (quedan al aire con la transición):
  1. **Juego** — la pantalla del juego a cuadro completo.
  2. **Juego + cam** — el juego completo y la cámara chica en la esquina.
  3. **2 juegos** — dos pantallas, 50 % cada una.
  4. **2 juegos + cams** — dos juegos arriba y sus cámaras abajo.
  5. **2 cams + juego** — dos cámaras grandes y el juego chico al centro.
  6. **Cámara** — una cámara a cuadro completo (presentador o entrevista).
- En este modo **no se usa la cámara de la tablet** y se ocultan los ajustes de imagen: el
  encuadre y el color los manda el juego.

## Compartir la pantalla del celular

- En la app **JFR Camera**, el botón de la fuente ofrece **Cámara**, **Pantalla** y
  **Pantalla + cám**:
  - **Cámara**: como siempre.
  - **Pantalla**: comparte lo que se ve en el celular (el juego).
  - **Pantalla + cám**: el juego **y** la cámara frontal al mismo tiempo; la tablet los ve como
    dos fuentes distintas.
- Android pide **una vez** el permiso de «Empezar a transmitir»; mientras el juego está al frente
  la app sigue viva con un aviso en la barra de notificaciones (con su botón **Detener**).
- La pantalla viaja hasta 1280×720 a 30 fps y **se encaja completa** en el programa: no se recorta
  el HUD del juego.

## Sonido del juego

- Con la pantalla compartida, el celular manda también el **audio interno** (AAC 48 kHz), en su
  propio canal de red.
- La tablet lo decodifica y lo **mezcla con el micrófono** al grabar y al transmitir: el archivo y
  el directo llevan una sola pista con las dos cosas.
- El sonido se captura **con el mismo permiso de pantalla**: no hay que conceder nada más.
- La tablet guarda como máximo **200 ms** de audio en cola: si la red se atora un momento no se
  corta, y si se acumula más se descarta lo más viejo para que el juego no se oiga con retraso.
- El envío va **al ritmo real** del audio. Algunos equipos entregan el audio interno más rápido de
  lo que dura; sin ese control el celular mandaba 20 veces más sonido y la tablet lo perdía
  (corregido el 9/12/2026, probado con el S20+).
- Si el celular deja de mandar audio, la mezcla sigue con el micrófono sin cortarse.

## Lo que se probó (9/12/2026)

- **En la tablet, con ella misma como fuente:** layout de Modo Gaming, seis composiciones,
  transición al aire, compartir pantalla y **pantalla + cámara a la vez** (2 / 6 fuentes).
- **Con el S20+ de verdad (Android 13):** compartió su pantalla al switcher; la tablet recibió la
  imagen (1280×630) y el **audio del juego al ritmo correcto**, y se grabó un clip de 26.31 s con
  video 1280×720 (29.6 fps) y **pista de audio de 26.22 s** en el mismo archivo.
- **Contenido del audio comprobado:** con música reproduciéndose en el equipo que comparte la
  pantalla, el medidor del mezclador pasó de **pico 0 a 19 663** y la grabación de esa prueba salió
  de **38.97 s con video 1280×720 (29.5 fps) y audio 38.91 s**. Es decir, el sonido entra, se
  decodifica, se mezcla y queda en el archivo.

## Ojo con el aviso de pantalla según el Android

- **Android 13 y anteriores** (S20+): el aviso es «¿Iniciar grabación o envío de contenido?» y se
  elige **Empezar ahora** → se comparte **toda la pantalla**.
- **Android 15, 16 y 17** (POCO): el aviso nuevo pide elegir entre **toda la pantalla** y
  **compartir una sola app**. Para jugar hay que elegir **toda la pantalla** (o la app del juego si
  se quiere compartir solo esa). Si se elige una app, solo se ve esa app.

## Arreglo del 9/12 (tarde): la pantalla se quedaba «compartiendo» y la app trabada

- **Lo reportó Jorge con el S20+:** la app decía que estaba compartiendo pantalla, la tablet no
  recibía nada y no dejaba detenerla.
- **Causa 1 — se quedaba el aviso:** si el enlace se cerraba solo (se cerró el switcher o se cayó el
  WiFi), el estado se quedaba en «conectada» y el servicio en primer plano seguía vivo con su aviso.
- **Causa 2 — la app se trababa:** al apagarse la proyección, el desmontaje (soltar el
  `VirtualDisplay`, la textura y WebRTC) se hacía **en el hilo de la pantalla** y la dejaba sin
  responder (ANR de Android).
- **Arreglo:** el desmontaje ahora va en un hilo aparte; al cerrarse el enlace la app corta sola, se
  pone en «Sin conectar» y apaga el aviso; y si el servicio termina (botón **Detener** del aviso),
  apaga también la proyección para que Android no deje el aviso encendido.
- **Probado en la tablet con la app nueva:** al matar el switcher, la app cortó sola (aviso apagado,
  proyección en `null`, servicio detenido) y siguió respondiendo; con el botón **Desconectar** de la
  app, lo mismo. Sin ANR nuevos.

## Ajuste del 9/12 (noche): escena libre en Gaming (sin escenas fijas)

- **Lo pidió Jorge:** quitar los botones de escenas fijas y poder **acomodar a su gusto** las
  cámaras y las pantallas en el **preview**, además de agregar overlays y medios.
- **Qué cambió:**
  - Fuera los seis botones de composición. Queda **⇄ TRANSICIONAR** y, a su lado, **＋ Texto**,
    **＋ Overlay** y **＋ Medio** para agregar cosas sin bajar por el panel.
  - Tocar una tarjeta pone esa fuente en el preview y la deja **seleccionada**: se arrastra, se
    estira y se le hace zoom con el dedo, como en el Modo Studio.
  - La escena admite hasta **6 fuentes** (antes 2) y cada una entra en un hueco libre: la primera
    llena y las siguientes aparecen como recuadros en las esquinas.
  - La pantalla del celular sigue entrando **completa** (sin recortes).
- **Probado en la tablet:** dos fuentes (cámara + pantalla) acomodadas a mano, y el botón
  **＋ Texto** abre el editor con sus opciones.
- **Arreglo del mismo día:** el compositor **no dejaba arrastrar las cámaras** (a propósito, porque
  en los otros modos el marco lo define el modo). En Gaming ahora **un dedo mueve** el recuadro y
  **dos dedos lo estiran**; el monitor de programa sigue sin poder editarse.
- **La app de cámara ya no está en la tablet:** se usó para las pruebas y se desinstaló, así el
  switcher no ofrece grabar su propia pantalla.

## Ajuste del 9/12 (tarde): pantalla completa sin recortes y programa en 1080

- **Lo pidió Jorge:** el programa a **1080** y la imagen del POCO **completa, sin deformarse** (le
  salía cortada porque el celular es más alargado que el lienzo 16:9).
- **Arreglo:** toda fuente que sea **pantalla de juego** se dibuja **encajada** (se achica hasta
  caber y quedan franjas si sobra), nunca recortada. Se aplica en cada refresco, así vale por
  cualquier camino: composición, tocar la tarjeta, pantalla partida o plantilla.
- **Programa en 1080:** la tablet quedó con **Resolución de grabación 1080p**; una grabación de
  prueba salió **1920×1080** (9.11 s, con audio).
- La **transmisión** sigue en 720p; se cambia en Ajustes si algún día quiere 1080p al aire.

## Lo que falta probar

- Un **juego real** en el POCO y en el S20+ (que el juego se vea y suene como debe; el camino del
  audio ya quedó probado con música).
- Un **directo de Gaming completo** con las dos fuentes y el audio mezclado (lo único que no se
  puede probar sin un servidor RTMP).
- Las composiciones de **dos juegos** y **dos cámaras** ya no existen como botones: la escena se
  arma a mano. Lo que falta probar es poner **dos celulares a la vez** y acomodarlos.
