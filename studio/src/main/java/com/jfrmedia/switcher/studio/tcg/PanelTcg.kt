package com.jfrmedia.switcher.studio.tcg

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Un comentario del stream tal como se muestra en el panel: con **la plataforma de donde viene**
 * (Facebook o YouTube), el autor y el texto (Jorge, 25/11/2026).
 */
data class ComentarioPanel(val origen: String, val autor: String, val texto: String)

/**
 * Banda de controles del Modo Pokémon TCG, en una sola fila como el diseño aprobado:
 *
 *     [ Jugador 1 ] [ turno · resultado · herramientas ] [ Jugador 2 ]
 *
 * Cada tarjeta lleva el nombre, el récord del evento, **el mazo que está jugando**, las 6 pokebolas
 * con −/+ y los chips de la mesa. El centro lleva de quién es el turno, el botón de pasar turno, el
 * resultado por nombre y las herramientas de la partida.
 *
 * En el formato **9:16** ([enColumna] = true) las dos tarjetas se apilan una debajo de otra: así
 * ocupan todo el ancho de la pantalla de pie y se leen completas (Jorge, 26/11/2026).
 */
class PanelTcg(
    contexto: Context,
    private val escucha: Escucha,
    /** Devuelve los iconos ya bajados de un mazo (por id); vacío si no hay. */
    private val iconos: (String) -> List<Bitmap> = { emptyList() },
    /** true = las dos tarjetas van en columna, una debajo de otra (Modo Pokémon en 9:16). */
    private val enColumna: Boolean = false,
    /**
     * true = el recuadro de herramientas es una **banda a todo lo ancho** (tablet acostada):
     * cronómetro, espectadores y comentarios lado a lado, con lugar para varios comentarios.
     */
    private val bandaAncha: Boolean = false,
) {

    interface Escucha {
        fun onEditarNombre(lado: Int)
        fun onCambiarDebilitados(lado: Int, delta: Int)
        fun onCambiarChip(lado: Int, chip: Int)
        fun onPasarTurno()
        fun onResultado(resultado: Int)     // 1 = gana el 1 · 0 = empate · 2 = gana el 2
        fun onNuevaPartida()
        fun onReiniciarMarcador()
        fun onCambiarPaleta()
        fun onAlternarAmbiente()
        fun onAbrirEvento()

        /** Abre el cuadro del QR / IP para conectar otra cámara sin salir del modo. */
        fun onConectarCamara()

        /** Abre la lista de mazos del formato para asignarle uno a ese jugador. */
        fun onElegirMazo(lado: Int)

        /** Cronómetro de la partida: [arrancar] = true lo pone a correr o lo pausa; si no, lo reinicia. */
        fun onCronometro(arrancar: Boolean)
    }

    val vista: View

    private val tarjetaUno: LinearLayout
    private val tarjetaDos: LinearLayout
    private val centro: LinearLayout

    init {
        val fila = LinearLayout(contexto).apply {
            orientation = if (enColumna) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(0, dp(contexto, 6f), 0, 0)
        }
        tarjetaUno = LinearLayout(contexto)
        centro = LinearLayout(contexto)
        tarjetaDos = LinearLayout(contexto)

        // La fila se queda solo con los dos cuadros: el centro pasa a ser la columna de al lado.
        // En vertical (9:16) cada tarjeta ocupa todo el ancho y la segunda va debajo.
        if (enColumna) {
            fila.addView(
                tarjetaUno,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(contexto, 6f) }
            )
            fila.addView(
                tarjetaDos,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        } else {
            fila.addView(
                tarjetaUno,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { rightMargin = dp(contexto, 8f) }
            )
            fila.addView(
                tarjetaDos,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            )
        }
        vista = fila

        centro.orientation = LinearLayout.VERTICAL
        centro.background = caja(contexto, 0xFF16181E.toInt(), 0xFF2C303A.toInt(), 12f)
        centro.setPadding(dp(contexto, 8f), dp(contexto, 8f), dp(contexto, 8f), dp(contexto, 8f))
    }

    /** Columna de herramientas (turno, resultado y herramientas) para ponerla al lado del monitor. */
    val vistaHerramientas: View get() = centro

    /** Última partida pintada: de aquí sale el **turno** que se muestra en la franja de 9:16. */
    private var ultimoEstado: EstadoTcg? = null

    fun refrescar(estado: EstadoTcg) {
        ultimoEstado = estado
        pintarTarjeta(tarjetaUno, estado, 0)
        pintarTarjeta(tarjetaDos, estado, 1)
        pintarComentarios()
    }

    // ------------------------------------------------------------------ comentarios

    /** Cuántos están viendo (número grande: la suma de las dos plataformas). */
    private var espectadores: String = ""

    /** Desglose por plataforma, debajo del número grande («Facebook 3 · YouTube 5»). */
    private var detalleEspectadores: String = ""

    /** Últimos comentarios, con la plataforma de donde vienen. */
    private var comentarios: List<ComentarioPanel> = emptyList()

    /** Lo llama la pantalla cuando llegan datos de Facebook o de YouTube. */
    fun comentarios(
        espectadores: String,
        lista: List<ComentarioPanel>,
        detalleEspectadores: String = "",
    ) {
        // Se cuentan los comentarios nuevos de arriba para animarlos: si no, el bloque cambiaba de
        // golpe cada 30 segundos y no se sabía cuál había entrado.
        val nuevos = if (lista == comentarios) {
            0
        } else {
            val primeroViejo = comentarios.firstOrNull()
            val i = if (primeroViejo == null) lista.size else lista.indexOfFirst { it == primeroViejo }
            if (i >= 0) i else lista.size
        }
        this.espectadores = espectadores
        this.detalleEspectadores = detalleEspectadores
        this.comentarios = lista
        pintarComentarios(animar = nuevos)
    }

    /** Cronómetro de la partida en el panel (texto y si está corriendo). */
    private var cronoTexto: TextView? = null
    private var cronoBoton: TextView? = null
    private var cronoCorriendo = false

    /** Actualiza el cronómetro del panel sin rehacer todo (se llama cada segundo). */
    fun cronometro(texto: String, corriendo: Boolean) {
        cronoCorriendo = corriendo
        cronoTexto?.text = texto
        cronoBoton?.text = if (corriendo) "⏸" else "▶"
    }

    /**
     * Recuadro de la derecha: **contador de espectadores y comentarios del stream**.
     * Ocupa el lugar donde antes estaban los botones del turno (Jorge, 24/11/2026).
     */
    private fun pintarComentarios(animar: Int = 0) {
        val c = centro
        val contexto = c.context
        c.removeAllViews()
        // En la tablet acostada la franja es ancha: se reparte en tres bloques lado a lado.
        if (bandaAncha) {
            pintarBandaAncha()
            return
        }
        c.orientation = LinearLayout.VERTICAL
        c.background = caja(contexto, 0xFF16181E.toInt(), 0xFF2C303A.toInt(), 12f)
        c.setPadding(dp(contexto, 10f), dp(contexto, 8f), dp(contexto, 10f), dp(contexto, 8f))

        // --- Cronómetro de la partida: ▶ / ⏸ y reiniciar (lo controla Jorge a mano) ---
        val filaCrono = LinearLayout(contexto).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(contexto, 6f))
        }
        val rotuloCrono = TextView(contexto).apply {
            text = "PARTIDA"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTextColor(0xFF9AA0AA.toInt())
        }
        filaCrono.addView(rotuloCrono)
        val valorCrono = TextView(contexto).apply {
            text = "00:00"
            // En 9:16 el reloj va grande: Jorge lo mira de lejos mientras comenta.
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (enColumna) 30f else 20f)
            setTextColor(0xFFFFD21F.toInt())
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.DEFAULT_BOLD.style)
            setPadding(dp(contexto, 8f), 0, dp(contexto, 6f), 0)
            isSingleLine = true
            maxLines = 1
        }
        filaCrono.addView(valorCrono)
        // Empuja los botones a la derecha sin estrujar el número.
        filaCrono.addView(
            android.view.View(contexto),
            LinearLayout.LayoutParams(0, 1, 1f)
        )
        val botonCrono = TextView(contexto).apply {
            text = if (cronoCorriendo) "⏸" else "▶"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(dp(contexto, 9f), dp(contexto, 4f), dp(contexto, 9f), dp(contexto, 4f))
            background = caja(contexto, 0xFF2C303A.toInt(), 0xFF3E4552.toInt(), 8f)
            setOnClickListener { escucha.onCronometro(!cronoCorriendo) }
        }
        filaCrono.addView(botonCrono)
        val botonReiniciar = TextView(contexto).apply {
            text = "↺"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(0xFFE0E4EC.toInt())
            setPadding(dp(contexto, 9f), dp(contexto, 4f), dp(contexto, 9f), dp(contexto, 4f))
            setOnClickListener { escucha.onCronometro(false) }
        }
        filaCrono.addView(
            botonReiniciar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(contexto, 5f) }
        )
        c.addView(filaCrono)
        cronoTexto = valorCrono
        cronoBoton = botonCrono

        // En 9:16 se dice **de quién es el turno** junto al reloj: se ve de lejos en el stream.
        if (enColumna) {
            val partida = ultimoEstado
            val nombre = when {
                partida == null -> ""
                partida.turno == 0 -> partida.uno.nombre
                else -> partida.dos.nombre
            }
            c.addView(
                TextView(contexto).apply {
                    text = if (nombre.isBlank()) "TURNO" else "TURNO · $nombre"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    setTextColor(0xFFFF6B35.toInt())
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, dp(contexto, 2f), 0, dp(contexto, 6f))
                }
            )
        }

        c.addView(
            TextView(contexto).apply {
                text = "ESPECTADORES"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setTextColor(0xFF9AA0AA.toInt())
            }
        )
        c.addView(
            TextView(contexto).apply {
                val sinDatos = espectadores.isBlank()
                text = if (sinDatos) "sin conexión" else espectadores
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (sinDatos) 14f else 34f)
                setTextColor(if (sinDatos) 0xFF6E7686.toInt() else 0xFF58C88C.toInt())
                typeface = Typeface.DEFAULT_BOLD
            }
        )
        if (espectadores.isNotBlank()) {
            // Desglose por plataforma: «Facebook 3 · YouTube 5».
            if (detalleEspectadores.isNotBlank()) {
                c.addView(
                    TextView(contexto).apply {
                        text = detalleEspectadores
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                        setTextColor(0xFFB9C2D2.toInt())
                        setPadding(0, dp(contexto, -4f), 0, dp(contexto, 2f))
                    }
                )
            }
            c.addView(
                TextView(contexto).apply {
                    text = "viendo ahora"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    setTextColor(0xFF9AA0AA.toInt())
                    setPadding(0, dp(contexto, -2f), 0, dp(contexto, 8f))
                }
            )
        } else {
            c.addView(
                TextView(contexto).apply {
                    text = ""
                    setPadding(0, 0, 0, dp(contexto, 8f))
                }
            )
        }
        c.addView(
            TextView(contexto).apply {
                text = "COMENTARIOS"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setTextColor(0xFF9AA0AA.toInt())
                setPadding(0, 0, 0, dp(contexto, 4f))
            }
        )
        if (comentarios.isEmpty()) {
            c.addView(
                TextView(contexto).apply {
                    text = if (espectadores.isBlank()) {
                        "Toca «Conectar» y pega el token de la Página para ver aquí los espectadores y los comentarios del stream."
                    } else {
                        "Todavía no hay comentarios."
                    }
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setTextColor(0xFF6E7686.toInt())
                }
            )
            return
        }
        val columna = LinearLayout(contexto).apply { orientation = LinearLayout.VERTICAL }
        comentarios.forEach { par ->
            val fila = LinearLayout(contexto).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 0, 0, dp(contexto, 6f))
            }
            // De dónde viene el comentario (Facebook o YouTube) y quién lo escribió.
            val cabecera = LinearLayout(contexto).apply { orientation = LinearLayout.HORIZONTAL }
            val deYoutube = par.origen.equals("YouTube", ignoreCase = true)
            cabecera.addView(
                TextView(contexto).apply {
                    text = if (deYoutube) "YT" else "FB"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                    setTextColor(if (deYoutube) 0xFFFF6B6B.toInt() else 0xFF96BEFF.toInt())
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, 0, dp(contexto, 5f), 0)
                }
            )
            // Si Facebook no manda el autor, no se inventa un «Alguien»: queda solo el texto.
            if (par.autor.isNotBlank() && par.autor != "Alguien") {
                cabecera.addView(
                    TextView(contexto).apply {
                        text = par.autor
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        setTextColor(0xFFD7DCE6.toInt())
                        typeface = Typeface.DEFAULT_BOLD
                    }
                )
            }
            fila.addView(cabecera)
            fila.addView(
                TextView(contexto).apply {
                    text = par.texto
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(0xFFECEEF2.toInt())
                    maxLines = 4
                }
            )
            columna.addView(fila)
        }
        c.addView(
            android.widget.ScrollView(contexto).apply { addView(columna) },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )
        // Los comentarios que acaban de entrar aparecen deslizándose y con un fundido, para que se
        // note cuál es el nuevo (antes el bloque cambiaba de golpe).
        for (i in 0 until animar.coerceAtMost(columna.childCount)) {
            val vista = columna.getChildAt(i)
            vista.alpha = 0f
            vista.translationY = -dp(contexto, 10f).toFloat()
            vista.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay((i * 70L))
                .setDuration(260L)
                .start()
        }
    }

    /**
     * Franja de herramientas **a todo lo ancho** (tablet acostada, 16:9).
     *
     * Antes esta zona quedaba vacía debajo de las tarjetas de jugador, y los comentarios vivían en
     * una columnita de 208 dp al lado del monitor: se leían mal y había que esperar a que bajaran.
     * Ahora el ancho se reparte en tres bloques —cronómetro, espectadores y comentarios— y entran
     * varios comentarios completos de un golpe (Jorge, 13/12/2026).
     */
    private fun pintarBandaAncha() {
        val c = centro
        val contexto = c.context
        c.orientation = LinearLayout.HORIZONTAL
        c.background = caja(contexto, 0xFF16181E.toInt(), 0xFF2C303A.toInt(), 12f)
        c.setPadding(dp(contexto, 14f), dp(contexto, 6f), dp(contexto, 14f), dp(contexto, 6f))

        fun rotulo(t: String) = TextView(contexto).apply {
            text = t
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTextColor(0xFF9AA0AA.toInt())
        }

        // 1) Cronómetro grande, con sus dos botones.
        val colCrono = LinearLayout(contexto).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, dp(contexto, 18f), 0)
        }
        colCrono.addView(rotulo("PARTIDA"))
        val filaCrono = LinearLayout(contexto).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val valorCrono = TextView(contexto).apply {
            text = "00:00"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            setTextColor(0xFFFFD21F.toInt())
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.DEFAULT_BOLD.style)
            isSingleLine = true
            maxLines = 1
        }
        filaCrono.addView(valorCrono)
        val botonCrono = TextView(contexto).apply {
            text = if (cronoCorriendo) "⏸" else "▶"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(dp(contexto, 10f), dp(contexto, 4f), dp(contexto, 10f), dp(contexto, 4f))
            background = caja(contexto, 0xFF2C303A.toInt(), 0xFF3E4552.toInt(), 8f)
            setOnClickListener { escucha.onCronometro(!cronoCorriendo) }
        }
        filaCrono.addView(
            botonCrono,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(contexto, 8f) }
        )
        val botonReiniciar = TextView(contexto).apply {
            text = "⟲"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(0xFFE0E4EC.toInt())
            setPadding(dp(contexto, 9f), dp(contexto, 4f), dp(contexto, 9f), dp(contexto, 4f))
            setOnClickListener { escucha.onCronometro(false) }
        }
        filaCrono.addView(
            botonReiniciar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(contexto, 6f) }
        )
        colCrono.addView(filaCrono)
        cronoTexto = valorCrono
        cronoBoton = botonCrono
        c.addView(
            colCrono,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        )

        // 2) Espectadores.
        val colVista = LinearLayout(contexto).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(contexto, 18f), 0, dp(contexto, 18f), 0)
        }
        colVista.addView(rotulo("ESPECTADORES"))
        val sinDatos = espectadores.isBlank()
        colVista.addView(
            TextView(contexto).apply {
                text = if (sinDatos) "sin conexión" else espectadores
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (sinDatos) 14f else 34f)
                setTextColor(if (sinDatos) 0xFF6E7686.toInt() else 0xFF58C88C.toInt())
                typeface = Typeface.DEFAULT_BOLD
            }
        )
        if (!sinDatos) {
            if (detalleEspectadores.isNotBlank()) {
                colVista.addView(
                    TextView(contexto).apply {
                        text = detalleEspectadores
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                        setTextColor(0xFFB9C2D2.toInt())
                    }
                )
            }
            colVista.addView(
                TextView(contexto).apply {
                    text = "viendo ahora"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    setTextColor(0xFF9AA0AA.toInt())
                }
            )
        }
        c.addView(
            colVista,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        )

        // 3) Comentarios: se llevan todo el ancho que sobra.
        val colCom = LinearLayout(contexto).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(contexto, 6f), 0, 0, 0)
        }
        colCom.addView(rotulo("COMENTARIOS · EN VIVO"))
        if (comentarios.isEmpty()) {
            colCom.addView(
                TextView(contexto).apply {
                    text = if (sinDatos) {
                        "Toca «Conectar» y pega el token de la Página para ver aquí los espectadores y los comentarios del stream."
                    } else {
                        "Todavía no hay comentarios."
                    }
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(0xFF6E7686.toInt())
                }
            )
        } else {
            val columna = LinearLayout(contexto).apply { orientation = LinearLayout.VERTICAL }
            comentarios.forEach { par ->
                val fila = LinearLayout(contexto).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, 0, 0, dp(contexto, 4f))
                }
                val cabecera = LinearLayout(contexto).apply { orientation = LinearLayout.HORIZONTAL }
                val deYoutube = par.origen.equals("YouTube", ignoreCase = true)
                cabecera.addView(
                    TextView(contexto).apply {
                        text = if (deYoutube) "YT" else "FB"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                        setTextColor(if (deYoutube) 0xFFFF6B6B.toInt() else 0xFF96BEFF.toInt())
                        typeface = Typeface.DEFAULT_BOLD
                        setPadding(0, 0, dp(contexto, 5f), 0)
                    }
                )
                if (par.autor.isNotBlank() && par.autor != "Alguien") {
                    cabecera.addView(
                        TextView(contexto).apply {
                            text = par.autor
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                            setTextColor(0xFFD7DCE6.toInt())
                            typeface = Typeface.DEFAULT_BOLD
                        }
                    )
                }
                fila.addView(cabecera)
                fila.addView(
                    TextView(contexto).apply {
                        text = par.texto
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        setTextColor(0xFFECEEF2.toInt())
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    }
                )
                columna.addView(fila)
            }
            colCom.addView(
                android.widget.ScrollView(contexto).apply { addView(columna) },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
                )
            )
        }
        c.addView(
            colCom,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        )
    }

    // ------------------------------------------------------------------ tarjetas

    private fun pintarTarjeta(fila: LinearLayout, estado: EstadoTcg, lado: Int) {
        val contexto = fila.context
        val jugador = if (lado == 0) estado.uno else estado.dos
        val enTurno = estado.turno == lado
        fila.removeAllViews()
        fila.orientation = LinearLayout.VERTICAL
        fila.background = caja(contexto, 0xFF1A1C22.toInt(), if (enTurno) 0xFFFF6B35.toInt() else 0xFF2C303A.toInt(), 12f)
        // En 9:16 (columna) la tarjeta va más apretada en vertical: así el monitor de programa gana
        // alto para el formato vertical (Jorge, 26/11/2026).
        if (enColumna) {
            fila.setPadding(dp(contexto, 10f), dp(contexto, 5f), dp(contexto, 10f), dp(contexto, 6f))
        } else {
            fila.setPadding(dp(contexto, 12f), dp(contexto, 8f), dp(contexto, 12f), dp(contexto, 10f))
        }

        // Nombre + récord del evento
        val cabecera = LinearLayout(contexto).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        cabecera.addView(
            TextView(contexto).apply {
                text = (if (enTurno) "▶ " else "") + jugador.nombre
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (enColumna) 14f else 15f)
                setTextColor(0xFFECEEF2.toInt())
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, 0, dp(contexto, 10f), 0)
                setOnClickListener { escucha.onEditarNombre(lado) }
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        cabecera.addView(
            TextView(contexto).apply {
                text = "Torneo ${jugador.record}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(0xFF96BEFF.toInt())
            }
        )
        fila.addView(cabecera)

        // Mazo del jugador: icono + nombre, arriba de las pokebolas. Se toca para elegirlo de la
        // lista de los mazos más usados del formato.
        val filaMazo = LinearLayout(contexto).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // El botón de elegir mazo es de los más usados: en la tablet acostada va más alto y con
            // letra grande, igual que «Pasar turno» (Jorge, 13/12/2026).
            val rellenoH = if (enColumna) 6f else 12f
            val rellenoV = if (enColumna) 7f else 11f
            setPadding(dp(contexto, rellenoH), dp(contexto, rellenoV), dp(contexto, rellenoH), dp(contexto, rellenoV))
            background = caja(contexto, 0xFF1E222A.toInt(), 0xFF2C303A.toInt(), 10f)
            minimumHeight = dp(contexto, if (enColumna) 42f else 52f)
            setOnClickListener { escucha.onElegirMazo(lado) }
        }
        val iconosMazo = if (jugador.mazoId.isNotBlank()) iconos(jugador.mazoId) else emptyList()
        iconosMazo.filter { !it.isRecycled }.take(2).forEach { bmp ->
            filaMazo.addView(
                ImageView(contexto).apply {
                    setImageBitmap(bmp)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                },
                LinearLayout.LayoutParams(
                    dp(contexto, if (enColumna) 28f else 34f),
                    dp(contexto, if (enColumna) 28f else 34f)
                ).apply {
                    rightMargin = dp(contexto, 8f)
                }
            )
        }
        filaMazo.addView(
            TextView(contexto).apply {
                val sinMazo = jugador.mazo.isBlank()
                text = if (sinMazo) "＋ Elegir mazo" else jugador.mazo
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (enColumna) 13.5f else 15f)
                setTextColor(if (sinMazo) 0xFF9AA0AA.toInt() else 0xFFECEEF2.toInt())
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        fila.addView(
            filaMazo,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(contexto, if (enColumna) 3f else 5f) }
        )

        // Pasar turno y «Ganó» **dentro de la tarjeta del jugador**, arriba de las pokebolas
        // (Jorge, 24/11/2026: antes estaban en la columna de la derecha, que ahora es de los
        // comentarios).
        val acciones = LinearLayout(contexto).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(contexto, if (enColumna) 3f else 6f), 0, 0)
        }
        acciones.addView(
            boton(contexto, "Pasar turno", 0xFF23262E.toInt(), 0xFFECEEF2.toInt(), if (enColumna) 13f else 15f) {
                escucha.onPasarTurno()
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(contexto, 4f)
            }
        )
        acciones.addView(
            boton(contexto, "Ganó " + jugador.nombre, 0xFF1A4A30.toInt(), 0xFFD6FFE8.toInt(), if (enColumna) 13f else 15f) {
                escucha.onResultado(lado + 1)
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        fila.addView(acciones)

        // Pokebolas: − ●●●●●● +
        val premios = LinearLayout(contexto).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(contexto, if (enColumna) 3f else 6f), 0, 0)
        }
        premios.addView(etiqueta(contexto, "Pokémon", 0xFF9AA0AA.toInt()))
        // `debilitados` cuenta las pokebolas ya gastadas, así que quitar una bola con el «−» suma
        // uno. Antes estaban al revés y había que apretar «+» para gastar (Jorge, 22/11/2026).
        premios.addView(boton(contexto, "−", 0xFF23262E.toInt(), 0xFFECEEF2.toInt(), if (enColumna) 15f else 16f) {
            escucha.onCambiarDebilitados(lado, +1)
        })
        val altoBolas = if (enColumna) 24f else 30f
        premios.addView(
            // Pokebolas dibujadas (iconos), no círculos de texto.
            android.widget.ImageView(contexto).apply {
                setImageBitmap(Banners.dibujarPokebolas(jugador.debilitados, 420, dp(contexto, altoBolas)))
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            },
            LinearLayout.LayoutParams(0, dp(contexto, altoBolas), 1f)
        )
        premios.addView(boton(contexto, "+", 0xFF23262E.toInt(), 0xFFECEEF2.toInt(), if (enColumna) 15f else 16f) {
            // Poner una pokebola de vuelta (un Pokémon menos debilitado).
            escucha.onCambiarDebilitados(lado, -1)
        })
        fila.addView(premios)

        // Chips de la mesa
        val fichas = LinearLayout(contexto).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(contexto, if (enColumna) 3f else 6f), 0, 0)
        }
        fichas.addView(etiqueta(contexto, "Mesa", 0xFF9AA0AA.toInt()))
        val nombres = arrayOf("Energy", "Supporter", "Retreat")
        val activos = intArrayOf(0xFF58C88C.toInt(), 0xFF7A98F4.toInt(), 0xFFF2AC52.toInt())
        for (i in 0 until 3) {
            val encendido = jugador.chips[i]
            fichas.addView(
                TextView(contexto).apply {
                    text = nombres[i]
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (enColumna) 11f else 12f)
                    setTextColor(if (encendido) 0xFF121214.toInt() else 0xFF6C809E.toInt())
                    background = caja(
                        contexto,
                        if (encendido) activos[i] else 0xFF161B28.toInt(),
                        if (encendido) 0xFFFFFFFF.toInt() else 0xFF3E4E6E.toInt(),
                        11f
                    )
                    val rellenoV = if (enColumna) 7f else 9f
                    setPadding(dp(contexto, 9f), dp(contexto, rellenoV), dp(contexto, 9f), dp(contexto, rellenoV))
                    alpha = if (enTurno) 1f else 0.45f
                    setOnClickListener { if (enTurno) escucha.onCambiarChip(lado, i) }
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = dp(contexto, 6f) }
            )
        }
        fila.addView(fichas)

        // En la tablet acostada la tarjeta es alta: el contenido se centra en vertical con dos
        // separadores que se reparten el alto. Antes cada fila se estiraba a partes iguales y los
        // botones quedaban recortados por su fila (Jorge, 13/12/2026).
        if (!enColumna) {
            val separadorArriba = android.view.View(contexto)
            val separadorAbajo = android.view.View(contexto)
            fila.addView(separadorArriba, 0, LinearLayout.LayoutParams(1, 0, 1f))
            fila.addView(separadorAbajo, LinearLayout.LayoutParams(1, 0, 1f))
        }
    }

    // ------------------------------------------------------------------ ayudas

    private fun etiqueta(contexto: Context, t: String, color: Int): TextView = TextView(contexto).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTextColor(color)
        setPadding(0, 0, dp(contexto, 6f), 0)
    }

    private fun boton(
        contexto: Context,
        t: String,
        fondo: Int,
        texto: Int,
        tam: Float = 12f,
        accion: () -> Unit,
    ): TextView = TextView(contexto).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, tam)
        setTextColor(texto)
        background = caja(contexto, fondo, 0xFF343A46.toInt(), 13f)
        // En la tablet acostada las tarjetas son más altas: los botones suben de 4 a 8 dp de
        // relleno vertical y llevan alto mínimo, para pulsarlos cómodo con el dedo (Jorge, 13/12/2026).
        val rellenoV = if (enColumna) 9f else 12f
        setPadding(dp(contexto, 8f), dp(contexto, rellenoV), dp(contexto, 8f), dp(contexto, rellenoV))
        minHeight = dp(contexto, if (enColumna) 40f else 52f)
        setOnClickListener { accion() }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(contexto, 5f) }
    }

    private fun caja(contexto: Context, fondo: Int, borde: Int, radio: Float) = GradientDrawable().apply {
        setColor(fondo)
        cornerRadius = dp(contexto, radio).toFloat()
        setStroke(dp(contexto, 1f).toInt().coerceAtLeast(1), borde)
    }

    private fun dp(contexto: Context, v: Float): Int =
        (v * contexto.resources.displayMetrics.density).toInt()
}
