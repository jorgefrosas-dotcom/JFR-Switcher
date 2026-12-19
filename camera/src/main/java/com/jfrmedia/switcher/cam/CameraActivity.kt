package com.jfrmedia.switcher.cam

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.webrtc.RendererCommon
import com.jfrmedia.switcher.cam.databinding.ActivityCameraBinding
import com.jfrmedia.switcher.core.media.VideoPreset
import com.jfrmedia.switcher.core.media.VideoPresets
import com.jfrmedia.switcher.core.net.QrLink
import com.jfrmedia.switcher.core.proto.Proto
import com.jfrmedia.switcher.core.upd.Actualizaciones
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

/** Qué manda este celular al switcher. */
enum class Fuente { CAMARA, PANTALLA, PANTALLA_CAMARA }

/**
 * Pantalla única de la app de cámara (celular en horizontal).
 *
 * Solo pinta el estado: toda la lógica de red y de WebRTC vive en [CamEngine].
 */
class CameraActivity : AppCompatActivity(), CamEngine.Escucha {

    private lateinit var binding: ActivityCameraBinding
    private lateinit var motor: CamEngine
    private lateinit var pantalla: PantallaEngine
    private lateinit var prefs: SharedPreferences

    /** Qué manda este celular: cámara (como siempre), pantalla del juego, o las dos. */
    private var fuente: Fuente = Fuente.CAMARA

    /** Dirección pendiente mientras Jorge autoriza el permiso de pantalla. */
    private var ipPendiente = ""
    private var puertoPendiente = Proto.DEFAULT_PORT

    private var permisoCamara = false

    /** Último lienzo que avisó el switcher (true = vertical). Manda la orientación de la app. */
    private var lienzoVertical = false

    /** true mientras el switcher graba o transmite: la rotación no se toca. */
    private var rotacionBloqueada = false

    /** true cuando hay enlace con el switcher: él decide la orientación. */
    private var conectada = false

    /** true mientras esta cámara graba su MP4 de respaldo (lo ordena la grabación del switcher). */
    private var respaldoActivo = false

    /** Último estado real del video (para no pisar el aviso del respaldo). */
    private var enVivoAhora = false

    /** Si el usuario pulsó Conectar sin permiso, se reintenta al concederlo. */
    private var conectarAlConceder = false

    /** Permiso del micrófono (el audio del respaldo local). */
    private var permisoMicrofono = false

    /** Momento (ms) de la última consulta de versión, para no preguntar a GitHub en cada conexión. */
    private var ultimaConsultaVersion = 0L

    private val solicitudCamara =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { concedido ->
            permisoCamara = concedido
            if (concedido) {
                // El respaldo local graba el audio del celular: se pide enseguida.
                pedirMicrofonoSiFalta()
                if (conectarAlConceder) {
                    conectarAlConceder = false
                    conectar()
                }
            } else {
                conectarAlConceder = false
                mostrarEstado(EstadoEnlace.ERROR, getString(R.string.sin_permiso_camara))
                Toast.makeText(this, R.string.permiso_camara_explicacion, Toast.LENGTH_LONG).show()
            }
        }

    /** Permiso del micrófono: solo hace falta para el audio del respaldo local. */
    private val solicitudMicrofono =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { concedido ->
            permisoMicrofono = concedido
            if (!concedido) {
                Toast.makeText(this, R.string.permiso_microfono_explicacion, Toast.LENGTH_LONG).show()
            }
        }

    /**
     * Lector del QR de emparejamiento. La tablet codifica `jfr://IP:PUERTO`, así que se copian
     * los dos: el campo queda como `IP:PUERTO` (el puerto puede no ser el 8787 si en la tablet
     * estaba ocupado) y se conecta con ese puerto.
     */
    private val escanearQr =
        registerForActivityResult(ScanContract()) { resultado ->
            val contenido = resultado.contents?.trim().orEmpty()
            if (contenido.isEmpty()) return@registerForActivityResult
            val ip = QrLink.ipDe(contenido)
            if (ip == null) {
                Toast.makeText(this, R.string.qr_ajeno, Toast.LENGTH_LONG).show()
                return@registerForActivityResult
            }
            val puerto = QrLink.puertoDe(contenido)
            val destino = if (puerto != null) "$ip:$puerto" else ip
            binding.campoIp.setText(destino)
            prefs.edit().putString(CLAVE_IP, destino).apply()
            if (puerto != null && puerto != Proto.DEFAULT_PORT) {
                Toast.makeText(this, getString(R.string.qr_puerto, puerto), Toast.LENGTH_LONG).show()
            }
            conectar()
        }

    /**
     * Permiso de pantalla. Android devuelve un «vale» (Intent) que **solo se puede canjear una
     * vez**; se le entrega al [ProyeccionServicio], que se pone en primer plano y recién entonces
     * crea la proyección (Android 14 exige ese orden).
     */
    private val pedirPantalla =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { resultado ->
            val datos = resultado.data
            if (resultado.resultCode == Activity.RESULT_OK && datos != null) {
                ProyeccionServicio.alListo = { proyeccion -> arrancarPantalla(proyeccion) }
                ProyeccionServicio.alDetener = {
                    runOnUiThread {
                        detenerTodo(getString(R.string.pantalla_detener))
                    }
                }
                ProyeccionServicio.iniciar(
                    this,
                    datos,
                    conCamara = fuente == Fuente.PANTALLA_CAMARA,
                    conAudio = true
                )
            } else {
                mostrarEstado(EstadoEnlace.ERROR, getString(R.string.pantalla_sin_permiso))
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCameraBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Android 15+ dibuja de borde a borde: sin esto la UI queda debajo de las barras.
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val barras = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(barras.left, barras.top, barras.right, barras.bottom)
            insets
        }

        // El celular queda montado como cámara: la pantalla no debe apagarse.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        motor = CamEngine(this, this)
        // Calidades guardadas: transmisión (480/720/1080) y grabación de respaldo (1080/4K).
        // De fábrica las dos quedan en 1080p.
        motor.configurarCalidades(presetTransmisionGuardado(), presetGrabacionGuardado())
        motor.adjuntarPreview(binding.preview)
        pantalla = PantallaEngine(this, escuchaPantalla)
        pantalla.alCancelarProyeccion = {
            runOnUiThread { detenerTodo(getString(R.string.pantalla_detener)) }
        }
        fuente = when (prefs.getString(CLAVE_FUENTE, null)) {
            FUENTE_PANTALLA -> Fuente.PANTALLA
            FUENTE_PANTALLA_CAMARA -> Fuente.PANTALLA_CAMARA
            else -> Fuente.CAMARA
        }
        // FIT = se ve el cuadro completo de la cámara (sin recortes); el resto se ve en negro.
        binding.preview.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)

        prepararControles()
        actualizarBotonFuente()
        mostrarAjustes(motor.ajustes)
        mostrarEstado(EstadoEnlace.SIN_CONECTAR, "")
        consultarPermiso()

        binding.campoIp.setText(prefs.getString(CLAVE_IP, ""))

        // Versión a la vista (en el rótulo) y aviso si hay una nueva. Tocar el rótulo busca a mano.
        binding.txtMarca.text = "JFR Camera · v${versionInstalada()}"
        binding.txtMarca.setOnClickListener { buscarActualizacion(manual = true) }
        buscarActualizacion(manual = false)
    }

    // ------------------------------------------------------- versión y actualizaciones

    private fun versionInstalada(): String = runCatching {
        packageManager.getPackageInfo(packageName, 0).versionName
    }.getOrNull() ?: "?"

    /** Consulta GitHub; si hay una versión más nueva, avisa. [manual] = lo pidió el usuario. */
    private fun buscarActualizacion(manual: Boolean) {
        ultimaConsultaVersion = System.currentTimeMillis()
        val instalada = versionInstalada()
        if (manual) Toast.makeText(this, "Buscando actualización…", Toast.LENGTH_SHORT).show()
        Thread {
            val ultima = Actualizaciones.ultima()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when {
                    ultima == null -> if (manual) Toast.makeText(
                        this, "No se pudo consultar: revisa la conexión", Toast.LENGTH_LONG
                    ).show()

                    !Actualizaciones.hayNueva(instalada, ultima.version) -> if (manual) Toast.makeText(
                        this, "Estás en la última versión ($instalada)", Toast.LENGTH_LONG
                    ).show()

                    else -> avisarActualizacion(instalada, ultima)
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /** Cuadro con las novedades de la versión nueva y el botón para descargarla. */
    private fun avisarActualizacion(instalada: String, ultima: Actualizaciones.Publicada) {
        val notas = limpiarNotas(ultima.notas).ifEmpty { "Sin notas de esta versión." }
        val cuerpo = "Tienes la $instalada y ya salió la ${ultima.version}.\n\nQué cambia:\n\n$notas"
        val vista = TextView(this).apply {
            text = cuerpo
            setTextSize(13.5f)
            setTextColor(ContextCompat.getColor(context, R.color.texto_principal))
            val pad = (18 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        AlertDialog.Builder(this)
            .setTitle("Versión ${ultima.version} disponible")
            .setView(android.widget.ScrollView(this).apply { addView(vista) })
            .setPositiveButton("Descargar") { _, _ -> abrirEnNavegador(ultima.apkCamara) }
            .setNegativeButton("Ahora no", null)
            .show()
    }

    /** Quita el formato Markdown de las notas para que se lean bien en el cuadro. */
    private fun limpiarNotas(texto: String): String = texto
        .replace(Regex("(?m)^#{1,6}\\s*"), "")
        .replace("**", "")
        .replace("`", "")
        .trim()

    /** Abre una dirección en el navegador (Chrome si está; si no, el que haya). */
    private fun abrirEnNavegador(url: String) {
        val directo = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(Intent(directo).setPackage("com.android.chrome")) }
            .recoverCatching { startActivity(directo) }
            .onFailure {
                Toast.makeText(this, "No hay navegador para abrir la descarga", Toast.LENGTH_LONG).show()
            }
    }

    override fun onDestroy() {
        if (::motor.isInitialized) {
            binding.preview.let {
                motor.separarPreview(it)
                it.release()
            }
            motor.liberar()
        }
        if (::pantalla.isInitialized) {
            pantalla.liberar()
            ProyeccionServicio.detener(this)
            ProyeccionServicio.olvidar()
        }
        super.onDestroy()
    }

    // =====================================================================
    // Controles
    // =====================================================================

    private fun prepararControles() {
        binding.btnConectar.setOnClickListener { conectarODesconectar() }
        binding.btnQr.setOnClickListener { escanearQrConPermiso() }
        binding.btnFuente.setOnClickListener { elegirFuente() }

        binding.campoIp.setOnEditorActionListener { _, accion, _ ->
            if (accion == EditorInfo.IME_ACTION_GO || accion == EditorInfo.IME_ACTION_DONE) {
                conectarODesconectar()
                true
            } else {
                false
            }
        }

        binding.btnVoltear.setOnClickListener { motor.alternarCamara() }
        binding.btnLinterna.setOnClickListener { motor.fijarLinterna(!motor.ajustes.linterna) }
        binding.btnCalidad.setOnClickListener { abrirDialogoCalidad() }
    }

    private fun conectarODesconectar() {
        if (hayEnlace()) {
            detenerTodo("")
            return
        }
        conectar()
    }

    private fun hayEnlace(): Boolean =
        motor.estado == EstadoEnlace.CONECTADA || motor.estado == EstadoEnlace.CONECTANDO ||
            pantalla.estado == EstadoEnlace.CONECTADA || pantalla.estado == EstadoEnlace.CONECTANDO

    private fun conectar() {
        val texto = binding.campoIp.text?.toString()?.trim().orEmpty()
        // El campo acepta «192.168.1.7», «192.168.1.7:8788» o el enlace completo del QR.
        val ip = QrLink.ipDe(texto)
        if (ip == null) {
            mostrarEstado(EstadoEnlace.ERROR, getString(R.string.falta_ip))
            return
        }
        val puerto = QrLink.puertoDe(texto) ?: Proto.DEFAULT_PORT
        // Se recuerda la última dirección usada para no teclearla en cada evento.
        prefs.edit().putString(CLAVE_IP, texto).apply()
        ocultarTeclado()

        // La cámara siempre necesita su permiso; la pantalla sola, no.
        if ((fuente == Fuente.CAMARA || fuente == Fuente.PANTALLA_CAMARA) && !permisoCamara) {
            conectarAlConceder = true
            solicitudCamara.launch(Manifest.permission.CAMERA)
            return
        }
        if (fuente == Fuente.CAMARA && !permisoMicrofono) pedirMicrofonoSiFalta()
        if (fuente == Fuente.CAMARA) {
            motor.conectar(ip, puerto)
            return
        }
        ipPendiente = ip
        puertoPendiente = puerto
        val gestor = getSystemService(MediaProjectionManager::class.java)
        pedirPantalla.launch(gestor.createScreenCaptureIntent())
    }

    /** Con el permiso de pantalla ya creado: se encienden los motores que toquen. */
    private fun arrancarPantalla(proyeccion: MediaProjection) {
        if (fuente == Fuente.PANTALLA_CAMARA && permisoCamara) {
            motor.conectar(ipPendiente, puertoPendiente)
        }
        pantalla.conectar(ipPendiente, puertoPendiente, proyeccion)
    }

    /** Corte total: motores, servicio y pantalla. [motivo] se muestra en el chip de estado. */
    private fun detenerTodo(motivo: String) {
        runCatching { pantalla.desconectar() }
        runCatching { motor.desconectar() }
        ProyeccionServicio.detener(this)
        ProyeccionServicio.olvidar()
        mostrarEstado(EstadoEnlace.SIN_CONECTAR, motivo)
    }

    /** Elige qué manda el celular. Con enlace abierto, primero se corta. */
    private fun elegirFuente() {
        val actual = when (fuente) {
            Fuente.CAMARA -> 0
            Fuente.PANTALLA -> 1
            Fuente.PANTALLA_CAMARA -> 2
        }
        // Se arma la lista con el punto en la opción activa: con `setItems` el cuadro sí muestra
        // las tres opciones en cualquier versión de Android (con `setSingleChoiceItems` la lista
        // salía vacía en esta tablet).
        val base = arrayOf(
            getString(R.string.fuente_camara),
            getString(R.string.fuente_pantalla),
            getString(R.string.fuente_pantalla_camara)
        )
        val opciones = base.mapIndexed { i, texto -> if (i == actual) "● $texto" else "○ $texto" }
            .toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.fuente_titulo)
            // Sin `setMessage`: en este cuadro el mensaje y la lista no caben juntos y Android se
            // queda con el mensaje, dejando la lista vacía (pasó en la tablet, 9/12/2026).
            .setItems(opciones) { _, cual ->
                val nueva = when (cual) {
                    1 -> Fuente.PANTALLA
                    2 -> Fuente.PANTALLA_CAMARA
                    else -> Fuente.CAMARA
                }
                if (nueva == fuente) return@setItems
                if (hayEnlace()) detenerTodo("Fuente cambiada: vuelve a conectar")
                fuente = nueva
                prefs.edit()
                    .putString(
                        CLAVE_FUENTE,
                        when (nueva) {
                            Fuente.CAMARA -> FUENTE_CAMARA
                            Fuente.PANTALLA -> FUENTE_PANTALLA
                            Fuente.PANTALLA_CAMARA -> FUENTE_PANTALLA_CAMARA
                        }
                    )
                    .apply()
                actualizarBotonFuente()
            }
            .setNegativeButton(R.string.cancelar, null)
            .show()
    }

    private fun actualizarBotonFuente() {
        binding.btnFuente.text = when (fuente) {
            Fuente.CAMARA -> getString(R.string.fuente_camara)
            Fuente.PANTALLA -> getString(R.string.fuente_pantalla)
            Fuente.PANTALLA_CAMARA -> getString(R.string.fuente_pantalla_camara)
        }
        // La linterna y el volteo no aplican cuando se comparte la pantalla (el juego manda).
        val camaraActiva = fuente != Fuente.PANTALLA
        binding.btnVoltear.isEnabled = camaraActiva && motor.estado == EstadoEnlace.CONECTADA
        binding.btnLinterna.isEnabled =
            camaraActiva && motor.estado == EstadoEnlace.CONECTADA && motor.hayLinterna()
        binding.preview.visibility = if (camaraActiva) View.VISIBLE else View.INVISIBLE
        binding.txtInstrucciones.text = if (camaraActiva) {
            getString(R.string.instrucciones)
        } else {
            "1. Conecta esta pantalla a la tablet.\n2. Abre el juego: lo que se ve se va al switcher.\n3. Vuelve a esta app cuando quieras cortar."
        }
    }

    /** Abre el lector de QR; si falta el permiso de cámara, lo pide primero. */
    private fun escanearQrConPermiso() {
        if (!permisoCamara) {
            solicitudCamara.launch(Manifest.permission.CAMERA)
            return
        }
        escanearQr.launch(
            ScanOptions().apply {
                setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                setPrompt(getString(R.string.qr_prompt))
                setBeepEnabled(false)
                setBarcodeImageEnabled(false)
                setOrientationLocked(false)
            }
        )
    }

    private fun presetTransmisionGuardado(): VideoPreset {
        val etiqueta = prefs.getString(CLAVE_TRANSMISION, "1080p") ?: "1080p"
        return VideoPresets.transmisiones.firstOrNull { it.label == etiqueta } ?: VideoPresets.FULL
    }

    private fun presetGrabacionGuardado(): VideoPreset {
        val etiqueta = prefs.getString(CLAVE_GRABACION, "1080p") ?: "1080p"
        return VideoPresets.grabaciones.firstOrNull { it.label == etiqueta }
            ?: VideoPresets.GRAB_1080
    }

    /** true si la cámara trasera de este equipo puede abrir ese tamaño (para el 4K). */
    private fun soportaTamano(preset: VideoPreset): Boolean {
        if (preset.width <= 1280) return true
        return runCatching {
            val gestor = getSystemService(android.hardware.camera2.CameraManager::class.java)
                ?: return false
            val ids = gestor.cameraIdList
            val id = ids.firstOrNull { id ->
                gestor.getCameraCharacteristics(id).get(
                    android.hardware.camera2.CameraCharacteristics.LENS_FACING
                ) == android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK
            } ?: ids.firstOrNull() ?: return false
            val mapa = gestor.getCameraCharacteristics(id).get(
                android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP
            ) ?: return false
            mapa.getOutputSizes(android.graphics.SurfaceTexture::class.java).any {
                it.width >= preset.width && it.height >= preset.height
            }
        }.getOrDefault(false)
    }

    /**
     * Configura dos cosas por separado:
     *  - **Transmisión** (lo que va al switcher): 480p / 720p / 1080p. Es el máximo; si el
     *    switcher pide menos, se manda menos.
     *  - **Grabación de respaldo** (lo que se guarda en el celular): 1080p o 4K. Nunca menos
     *    de 1080p. Se guarda en Películas/JFR Camera.
     */
    private fun abrirDialogoCalidad() {
        val dens = resources.displayMetrics.density
        fun dp(v: Int) = (v * dens).toInt()
        val raiz = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        fun titulo(t: String) = TextView(this).apply {
            text = t
            setTextSize(12f)
            setTextColor(0xFF9AA4B2.toInt())
            setPadding(0, dp(10), 0, dp(2))
        }
        val ajustes = motor.ajustes
        // --- Transmisión ---
        raiz.addView(titulo("TRANSMISIÓN AL SWITCHER"))
        val grupoTx = android.widget.RadioGroup(this)
        val opcionesTx = ArrayList<Pair<VideoPreset, android.widget.RadioButton>>()
        VideoPresets.transmisiones.forEach { p ->
            val r = android.widget.RadioButton(this).apply {
                id = android.view.View.generateViewId()
                text = "${p.label}   ${p.width}×${p.height} · ${p.fps} fps"
                textSize = 14f
                isChecked = p.label == ajustes.transMax.label
            }
            opcionesTx.add(p to r)
            grupoTx.addView(r)
        }
        raiz.addView(grupoTx)
        // --- Grabación ---
        raiz.addView(titulo("GRABACIÓN DE RESPALDO (EN ESTE CELULAR)"))
        val grupoRec = android.widget.RadioGroup(this)
        val opcionesRec = ArrayList<Pair<VideoPreset, android.widget.RadioButton>>()
        VideoPresets.grabaciones.forEach { p ->
            val soporta = soportaTamano(p)
            val r = android.widget.RadioButton(this).apply {
                id = android.view.View.generateViewId()
                text = if (soporta) {
                    "${p.label}   ${p.width}×${p.height} · ${p.fps} fps · ${p.kbps / 1000} Mbps"
                } else {
                    "${p.label}   (no disponible en este equipo)"
                }
                textSize = 14f
                isEnabled = soporta
                isChecked = soporta && p.label == ajustes.grabacion.label
            }
            if (soporta) opcionesRec.add(p to r)
            grupoRec.addView(r)
        }
        raiz.addView(grupoRec)
        raiz.addView(TextView(this).apply {
            text = "Se guarda en Películas/JFR Camera. Se graba mientras el switcher graba, " +
                "y sigue si se pierde el enlace (hasta 10 min sin recuperarlo)."
            setTextSize(11.5f)
            setTextColor(0xFF9AA4B2.toInt())
            setPadding(0, dp(8), 0, 0)
        })
        AlertDialog.Builder(this)
            .setTitle(R.string.calidad_titulo)
            .setView(android.widget.ScrollView(this).apply { addView(raiz) })
            .setNegativeButton(R.string.cancelar, null)
            .setPositiveButton("Aplicar") { _, _ ->
                val txElegida = opcionesTx.firstOrNull { it.second.isChecked }?.first
                val recElegida = opcionesRec.firstOrNull { it.second.isChecked }?.first
                if (txElegida != null && txElegida.label != motor.ajustes.transMax.label) {
                    motor.fijarTransmision(txElegida)
                    prefs.edit().putString(CLAVE_TRANSMISION, txElegida.label).apply()
                }
                if (recElegida != null && recElegida.label != motor.ajustes.grabacion.label) {
                    motor.fijarGrabacion(recElegida)
                    prefs.edit().putString(CLAVE_GRABACION, recElegida.label).apply()
                }
            }
            .show()
    }

    private fun ocultarTeclado() {
        val teclado = getSystemService(InputMethodManager::class.java) ?: return
        teclado.hideSoftInputFromWindow(binding.campoIp.windowToken, 0)
    }

    // =====================================================================
    // Permisos
    // =====================================================================

    private fun consultarPermiso() {
        permisoCamara = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (!permisoCamara) solicitudCamara.launch(Manifest.permission.CAMERA)
        else pedirMicrofonoSiFalta()
    }

    /**
     * Pide el micrófono si falta. El respaldo local se graba con el audio del celular; si no hay
     * permiso, el enlace y el video siguen funcionando, pero el MP4 queda sin sonido.
     */
    private fun pedirMicrofonoSiFalta() {
        permisoMicrofono = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!permisoMicrofono) solicitudMicrofono.launch(Manifest.permission.RECORD_AUDIO)
    }

    // =====================================================================
    // Callbacks del motor
    // =====================================================================

    /** Lo que reporta el motor de pantalla (compartir el juego). */
    private val escuchaPantalla = object : PantallaEngine.Escucha {
        override fun onEstado(estado: EstadoEnlace, mensaje: String) {
            runOnUiThread {
                if (fuente == Fuente.CAMARA) return@runOnUiThread
                mostrarEstado(estado, mensaje)
                conectada = estado == EstadoEnlace.CONECTADA
                // Si el enlace de pantalla se cerró, el servicio en primer plano ya no sirve y su
                // aviso se quedaba encendido: se apaga para que no siga diciendo que comparte.
                if (estado == EstadoEnlace.SIN_CONECTAR || estado == EstadoEnlace.ERROR) {
                    ProyeccionServicio.detener(this@CameraActivity)
                }
            }
        }

        override fun onVivo(enVivo: Boolean) {
            runOnUiThread { if (fuente != Fuente.CAMARA) mostrarVivo(enVivo) }
        }

        override fun onAlAire(enAire: Boolean) {
            runOnUiThread { pintarAlAire(enAire) }
        }

        override fun onSonido(activo: Boolean) {
            runOnUiThread {
                if (activo) Toast.makeText(this@CameraActivity, R.string.audio_juego, Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onEstado(estado: EstadoEnlace, mensaje: String) {
        runOnUiThread {
            mostrarEstado(estado, mensaje)
            // Con o sin enlace cambia quién manda la orientación (el switcher o el teléfono).
            val antes = conectada
            conectada = estado == EstadoEnlace.CONECTADA
            if (antes != conectada) aplicarOrientacion()
        }
    }

    override fun onVivo(enVivo: Boolean) {
        runOnUiThread { mostrarVivo(enVivo) }
    }

    /** El switcher avisa si esta cámara está en el visor. */
    override fun onAlAire(enAire: Boolean) {
        runOnUiThread { pintarAlAire(enAire) }
    }

    /**
     * Respaldo local: el switcher empezó (o terminó) a grabar. La cámara guarda su propio MP4 en
     * la galería («Películas/JFR Camera») y lo sigue grabando si se pierde el enlace.
     */
    override fun onRespaldo(activo: Boolean, archivo: String?, detalle: String) {
        runOnUiThread {
            val antes = respaldoActivo
            respaldoActivo = activo
            binding.chipRespaldo?.visibility = if (activo) View.VISIBLE else View.GONE
            if (activo && !antes) {
                if (permisoMicrofono) {
                    Toast.makeText(this, "Respaldo local: grabando en el celular", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, R.string.respaldo_sin_microfono, Toast.LENGTH_LONG).show()
                }
            }
            if (!activo) {
                when {
                    detalle.isNotEmpty() -> Toast.makeText(this, "Respaldo: $detalle", Toast.LENGTH_LONG).show()
                    archivo != null -> Toast.makeText(this, "Respaldo guardado: $archivo", Toast.LENGTH_LONG).show()
                }
            }
            binding.overlayInstrucciones.visibility =
                if (conectada || activo) View.GONE else View.VISIBLE
            mostrarVivo(enVivoAhora)
        }
    }

    private fun pintarAlAire(enAire: Boolean) {
        val chip = findViewById<TextView>(R.id.chipAlAire) ?: return
        chip.text = if (enAire) "AL AIRE" else "FUERA DE AIRE"
        chip.setTextColor(
            if (enAire) 0xFF0C0E11.toInt() else 0xFF9AA4B2.toInt()
        )
        chip.setBackgroundResource(
            if (enAire) R.drawable.bg_badge_aire else R.drawable.bg_chip
        )
    }

    override fun onAjustes(ajustes: AjustesCamara) {
        runOnUiThread { mostrarAjustes(ajustes) }
    }

    /**
     * El switcher manda el formato con el que se está produciendo (lienzo 9:16 o 16:9). Mientras
     * hay conexión, **la orientación la decide el switcher**, no el teléfono.
     */
    override fun onOrientacion(vertical: Boolean) {
        runOnUiThread {
            lienzoVertical = vertical
            aplicarOrientacion()
            Toast.makeText(
                this,
                if (vertical) "Lienzo vertical: cámara en vertical"
                else "Lienzo horizontal: cámara en horizontal",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    /**
     * El switcher está grabando o transmitiendo: se congela la rotación del teléfono para que la
     * cámara no cambie de formato a media sesión. Al terminar vuelve a obedecer al switcher.
     */
    override fun onBloqueoRotacion(bloqueado: Boolean) {
        runOnUiThread {
            rotacionBloqueada = bloqueado
            aplicarOrientacion()
            Toast.makeText(
                this,
                if (bloqueado) "Grabando: rotación bloqueada"
                else "Sesión terminada: rotación liberada",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    /**
     * Una sola regla para la orientación de la app de cámara:
     *
     * 1. **Sesión en curso** (el switcher graba o transmite) → congelada donde está.
     * 2. **Conectada** → manda el switcher: vertical u horizontal según su lienzo.
     * 3. **Suelta** (sin conexión) → sigue la posición del teléfono, para poder montarlo como sea.
     */
    private fun aplicarOrientacion() {
        val objetivo = when {
            rotacionBloqueada -> ActivityInfo.SCREEN_ORIENTATION_LOCKED
            conectada -> if (lienzoVertical) {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            else -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
        if (requestedOrientation != objetivo) requestedOrientation = objetivo
    }

    // =====================================================================
    // Pintado
    // =====================================================================

    private fun mostrarEstado(estado: EstadoEnlace, mensaje: String) {
        val conPantalla = fuente != Fuente.CAMARA
        val texto = when (estado) {
            EstadoEnlace.SIN_CONECTAR ->
                mensaje.ifBlank { getString(R.string.estado_sin_conectar) }

            EstadoEnlace.CONECTANDO -> getString(R.string.estado_conectando)

            EstadoEnlace.CONECTADA -> when {
                !conPantalla -> getString(R.string.estado_camara, motor.indiceCamara)
                fuente == Fuente.PANTALLA_CAMARA &&
                    motor.estado == EstadoEnlace.CONECTADA -> getString(R.string.estado_pantalla_camara)
                else -> getString(R.string.estado_pantalla)
            }

            EstadoEnlace.ERROR ->
                mensaje.ifBlank { getString(R.string.estado_error) }
        }
        val color = when (estado) {
            EstadoEnlace.SIN_CONECTAR -> R.color.estado_gris
            EstadoEnlace.CONECTANDO -> R.color.estado_amarillo
            EstadoEnlace.CONECTADA -> R.color.estado_verde
            EstadoEnlace.ERROR -> R.color.estado_rojo
        }

        binding.chipEstado.text = texto
        binding.chipEstado.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, color))

        val conectado = estado == EstadoEnlace.CONECTADA
        val enCurso = conectado || estado == EstadoEnlace.CONECTANDO
        binding.btnConectar.text =
            getString(if (enCurso) R.string.desconectar else R.string.conectar)
        binding.btnVoltear.isEnabled = conectado && fuente != Fuente.PANTALLA
        binding.btnLinterna.isEnabled =
            conectado && fuente != Fuente.PANTALLA && motor.hayLinterna()

        // Sin enlace no hay video: se muestran las instrucciones, salvo que el respaldo local
        // siga grabando (ahí la vista previa es la prueba de que la cámara no se apagó).
        binding.overlayInstrucciones.visibility =
            if (conectado || respaldoActivo) View.GONE else View.VISIBLE
        if (!conectado) mostrarVivo(false)

        // Cada vez que se conecta (cada sesión) se mira si hay versión nueva.
        if (conectado) revisarVersionCadaSesion()
    }

    /**
     * Comprobación al conectar. El celular puede quedarse abierto horas, así que no basta con mirar
     * al arrancar: se revisa en cada conexión, con un mínimo de 5 minutos entre consultas.
     */
    private fun revisarVersionCadaSesion() {
        val ahora = System.currentTimeMillis()
        if (ahora - ultimaConsultaVersion < 5 * 60_000L) return
        buscarActualizacion(manual = false)
    }

    private fun mostrarVivo(enVivo: Boolean) {
        enVivoAhora = enVivo
        if (respaldoActivo) {
            val colorRespaldo = ContextCompat.getColor(this, R.color.accent)
            binding.puntoVivo.backgroundTintList = ColorStateList.valueOf(colorRespaldo)
            binding.txtVivo.text = getString(R.string.respaldo_grabando)
            binding.txtVivo.setTextColor(colorRespaldo)
            binding.overlayInstrucciones.visibility = View.GONE
            return
        }
        val color = ContextCompat.getColor(
            this,
            if (enVivo) R.color.live_green else R.color.estado_gris
        )
        binding.puntoVivo.backgroundTintList = ColorStateList.valueOf(color)
        binding.txtVivo.text =
            getString(if (enVivo) R.string.en_vivo else R.string.sin_senal)
        binding.txtVivo.setTextColor(color)
        // Si llega video real, las instrucciones ya no hacen falta.
        if (enVivo) binding.overlayInstrucciones.visibility = View.GONE
    }

    private fun mostrarAjustes(ajustes: AjustesCamara) {
        binding.btnCalidad.text = getString(
            R.string.calidad_con_preset_completa,
            ajustes.preset.label,
            ajustes.grabacion.label
        )

        val colorIcono = ContextCompat.getColor(
            this,
            if (ajustes.linterna) R.color.accent else R.color.texto_principal
        )
        binding.btnLinterna.iconTint = ColorStateList.valueOf(colorIcono)
        binding.btnLinterna.setTextColor(colorIcono)
        binding.btnLinterna.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(
                this,
                if (ajustes.linterna) R.color.linterna_encendida else R.color.bg_panel_2
            )
        )
    }

    private companion object {
        const val PREFS = "jfr_cam"
        const val CLAVE_IP = "ultima_ip"
        const val CLAVE_FUENTE = "fuente"
        const val CLAVE_TRANSMISION = "calidad_transmision"
        const val CLAVE_GRABACION = "calidad_grabacion"
        const val FUENTE_CAMARA = "camara"
        const val FUENTE_PANTALLA = "pantalla"
        const val FUENTE_PANTALLA_CAMARA = "pantalla_camara"
    }
}
