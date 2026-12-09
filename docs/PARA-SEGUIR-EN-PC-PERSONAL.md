# JFR Switcher — cómo seguir en la PC personal (9/12/2026)

> Deja este documento a la mano: dice **dónde quedó todo**, **qué falta probar** y **cómo
> continuar** en la otra computadora sin repetir lo ya hecho.

## 1. Estado

- **Versión: 0.5.0 (código 32)**. Compilada, instalada en la tablet y **NO publicada** en GitHub
  (Jorge decide cuándo «sacamos versión»).
- Repo local (PC de trabajo): `C:\Users\user\Documents\DeepSeek\JFR-Switcher`
- Rama: **`calidad-1080p`** — último commit **de código**: **`a700fd3`** (después van solo notas y
  esta guía).
- Bundle: **`E:\CyberPower1\espejo\proyectos\JFR-Switcher\repo.bundle`** (regenerado el 9/12 a las
  15:46, con la rama `calidad-1080p` completa) y, en el grupo Documentos, **el bundle más reciente
  del 9/12**.
- APK listos para instalar: `_material\JFR-Switcher-0.5.0.apk` y `_material\JFR-Camera-0.5.0.apk`
  (también copiados al USB en `espejo\entregables\`).

## 2. Qué se terminó hoy (Modo Gaming)

- **Modo Gaming** en Ajustes: tercera forma de trabajo, 16:9 fijo, con **PREVIEW** y **PROGRAMA**.
- Los celulares pueden mandar **su cámara**, **su pantalla** o **las dos a la vez** (botón de fuente
  en JFR Camera: Cámara / Pantalla / Pantalla + cám).
- **Sonido del juego**: el celular manda su audio interno (AAC 48 kHz) y la tablet lo **mezcla con
  el micrófono** al grabar y al transmitir. Va al **ritmo real** y con **200 ms** de cola como
  máximo (si se acumula, se descarta lo viejo para que no se oiga con retraso).
- **Escena libre**: se tocaron y luego se quitaron los seis botones de composición fija. Ahora:
  - tocar una tarjeta pone la fuente en el **preview**,
  - **un dedo mueve** el recuadro, **dos dedos lo estiran** (solo en el preview; el programa está
    bloqueado a propósito),
  - la escena admite **6 fuentes**,
  - botones **＋ Texto**, **＋ Overlay**, **＋ Medio** y **⇄ TRANSICIONAR**.
- **La pantalla de un celular entra completa** (encajada): si es más alargada que 16:9, quedan
  franjas, nunca se recorta ni se deforma.
- **Programa en 1080**: la tablet quedó con Resolución de grabación 1080p (1920×1080). La
  **transmisión** sigue en 720p.
- **Arreglos de estabilidad**:
  - la tablet ya no manda comandos antes del saludo (rompía el enlace de pantalla),
  - el capturador de pantalla engancha la textura **antes** de crear el espejo (antes se quedaba
    congelado en el primer cuadro),
  - el desmontaje va en un hilo aparte: la app ya no se queda «sin responder» ni deja el aviso de
    «compartiendo pantalla» encendido,
  - el audio del juego se manda al ritmo real (antes iba 20 veces más rápido y se perdía).

## 3. Qué está probado

- Modo Gaming armado en la tablet; pantalla compartida desde la tablet y desde el **S20+ real**.
- **Pantalla + cámara del mismo celular** a la vez (2 / 6 fuentes).
- **Arrastrar y estirar** fuentes en el preview.
- **Grabación en Gaming**: 1920×1080 con pista de audio (9.11 s de prueba) y un clip de 26.31 s del
  S20+ (1280×720) con audio de 26.22 s.
- **Contenido del audio del juego**: con música sonando, el medidor del mezclador pasó de **pico 0
  a 19 663** (entra, se decodifica, se mezcla y queda en el archivo).
- **Modo Studio** sigue armándose bien (regresión revisada).

## 4. Qué falta (para retomar)

1. **Un juego real** en el POCO y el S20+ (que se vea y suene bien; el camino del audio ya está
   probado con música).
2. **Un directo de Gaming completo** con las dos fuentes y el audio mezclado (no se pudo probar
   sin un servidor RTMP).
3. Poner **dos celulares a la vez** y acomodar dos juegos.
4. Decidir si la **transmisión** sube a 1080p (hoy 720p).

## 5. Cómo continuar en la PC personal

### 5.1 Traer el trabajo

Con el bundle (del grupo Documentos o del USB):

```cmd
cd <carpeta de trabajo>
git clone "JFR-Switcher-8f8c565-20261209-1506.bundle" JFR-Switcher
cd JFR-Switcher
git checkout calidad-1080p
```

Si ya existe el repo en la PC personal:

```cmd
git fetch "<ruta al bundle>" "refs/heads/*:refs/remotes/respaldo/*"
git checkout -B calidad-1080p respaldo/calidad-1080p
```

### 5.2 Poder compilar

La llave de firma **no está en el bundle**: vive en el USB (`espejo\privado\proyectos\JFR-Switcher\`).
Hay que copiar a la carpeta del proyecto:

- `keystore\jfr-upload.jks`
- `keystore.properties`

Sin los dos, Gradle se niega a compilar (es a propósito, para que no salgan APK firmados distintos).

### 5.3 Instalar y probar

```cmd
adb install -r _material\JFR-Switcher-0.5.0.apk
adb install -r _material\JFR-Camera-0.5.0.apk
```

- **POCO**: acepta USB. Si rechaza la instalación: `adb install -r -i com.android.vending -g <apk>`.
- **S20+**: **no da datos por USB**; se trabaja por **depuración inalámbrica**. Hay que emparejar
  en esa PC: en el celular, Depuración inalámbrica → «Emparejar con código», y en la PC:
  `adb pair IP:PUERTO CODIGO` y luego `adb connect IP:PUERTO` (los puertos cambian; se ven en la
  pantalla del celular). El código de pareja caduca, no se puede reusar el de hoy.

### 5.4 Configurar la tablet

- Ajustes → Modo de trabajo → **Modo Gaming**.
- Ajustes → Resolución de grabación → **1080p** (ya quedó así en esta tablet).
- **No instalar JFR Camera en la tablet**: se usó para pruebas y se desinstaló; esa app es solo
  para los celulares (si se instala, el switcher puede recibir su propia pantalla y estorba).

## 6. Avisos importantes

- **Aviso de pantalla según Android**: en Android 13 y anteriores (S20+) es «Empezar ahora» y
  comparte toda la pantalla. En Android 15/16/17 (POCO) hay que elegir **toda la pantalla** o
  **una sola app**; para jugar, **toda la pantalla** (o la app del juego).
- **Nada se sube a GitHub** hasta que Jorge diga «sacamos versión».
- **La app de cámara de los celulares** debe ser la 0.5.0; la 0.4.1 no manda pantalla ni audio.

## 7. Dónde está cada cosa

- **USB** (`E:\CyberPower1\`):
  - `espejo\proyectos\JFR-Switcher\repo.bundle` — todo el historial de git (regenerado el 9/12).
  - `espejo\privado\proyectos\JFR-Switcher\` — `keystore.properties` y `keystore\jfr-upload.jks`.
  - `espejo\entregables\` — los APK 0.5.0 y esta misma guía.
  - `espejo\memoria\` — esta guía y el resto de la memoria compartida.
- **Grupo Documentos (Telegram)**: el bundle más reciente del 9/12.
- **En el proyecto**: `docs\NOTAS-0.5.0.md` (notas de versión),
  `docs\PARA-SEGUIR-EN-PC-PERSONAL.md` (esta guía) y `CAMBIOS-SIN-PUBLICAR.md`.
