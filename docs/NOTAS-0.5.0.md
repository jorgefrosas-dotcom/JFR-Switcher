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
- Si el celular deja de mandar audio, la mezcla sigue con el micrófono sin cortarse.

## Lo que se probó en la tablet (9/12/2026)

- Modo Gaming: layout, seis botones de composición y transición al aire.
- Compartir pantalla desde la propia tablet: imagen en la tarjeta, en el preview y en el programa.
- **Pantalla + cámara a la vez**: la tablet mostró las dos fuentes (2 / 6) y la composición
  «Juego + cam» quedó al aire con la cámara en la esquina.
- El canal de audio del juego se conectó y el decodificador arrancó a 48 kHz.

## Lo que falta probar (con los celulares de verdad)

- Un juego real en el POCO y en el S20+: que la pantalla salga con sus colores y que el **sonido
  del juego** llegue a la tablet (aquí se probó con el audio de la propia tablet, que está en
  silencio).
- Un directo de Gaming completo con las dos fuentes y el audio mezclado.
- Si el audio y la imagen del juego quedan desfasados, ajustar el búfer del mezclador.
