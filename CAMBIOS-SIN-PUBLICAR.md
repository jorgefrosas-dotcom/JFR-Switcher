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
