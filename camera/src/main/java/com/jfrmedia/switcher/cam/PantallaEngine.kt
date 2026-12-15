package com.jfrmedia.switcher.cam

import android.content.Context
import android.media.projection.MediaProjection
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.jfrmedia.switcher.core.media.SdpMunger
import com.jfrmedia.switcher.core.net.Net
import com.jfrmedia.switcher.core.proto.FramedSocket
import com.jfrmedia.switcher.core.proto.Msg
import com.jfrmedia.switcher.core.proto.Proto
import com.jfrmedia.switcher.core.util.L
import org.webrtc.CapturerObserver
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpParameters
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

/**
 * Enlace de **pantalla** con la tablet: manda lo que se ve en el celular (el juego) como una
 * fuente más del switcher, y además el sonido del juego.
 *
 * Es un motor aparte de [CamEngine] a propósito:
 *  - La cámara y la pantalla pueden viajar **a la vez** (dos conexiones), porque cada una es una
 *    fuente independiente para la tablet. Así el modo Gaming puede componer «juego + cámara».
 *  - Si algo falla en la pantalla no se lleva por delante el enlace de la cámara (y al revés).
 *
 * La cámara se comporta como siempre (la tablet la ve como una cámara más); la pantalla se
 * identifica en el saludo con `fuente = pantalla`, para que el switcher la etiquete y la trate
 * como pantalla de juego.
 */
class PantallaEngine(contexto: Context, private val escucha: Escucha) {

    interface Escucha {
        fun onEstado(estado: EstadoEnlace, mensaje: String)
        fun onVivo(enVivo: Boolean)
        fun onAlAire(enAire: Boolean)
        fun onSonido(activo: Boolean)
    }

    private val app: Context = contexto.applicationContext
    private val hiloPrincipal = Handler(Looper.getMainLooper())

    var estado: EstadoEnlace = EstadoEnlace.SIN_CONECTAR
        private set

    @Volatile
    var alAire: Boolean = false
        private set

    private var socket: Socket? = null
    private var canal: FramedSocket? = null
    private var hiloLectura: Thread? = null

    private var egl: EglBase? = null
    private var fabrica: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var helper: SurfaceTextureHelper? = null
    private var fuenteVideo: VideoSource? = null
    private var pista: VideoTrack? = null
    private var capturador: PantallaCaptura? = null

    private val candidatosPendientes = ArrayList<IceCandidate>()
    @Volatile
    private var descripcionRemotaLista = false
    private val contadorFrames = AtomicInteger(0)

    private var sonido: AudioJuego? = null
    private var ultimoHost: String = ""
    private var ultimoPuerto: Int = Proto.DEFAULT_PORT

    /** true mientras el hilo de cierre está soltando todo (evita cerrar dos veces). */
    @Volatile
    private var cerrando = false

    /** Llamado si Android cancela la proyección (el usuario pulsó «Detener» en el aviso). */
    var alCancelarProyeccion: (() -> Unit)? = null

    // =====================================================================
    // Conexión
    // =====================================================================

    fun conectar(ip: String, puerto: Int = Proto.DEFAULT_PORT, proyeccion: MediaProjection) {
        if (estado == EstadoEnlace.CONECTANDO || estado == EstadoEnlace.CONECTADA) return
        ultimoHost = ip
        ultimoPuerto = puerto
        cambiarEstado(EstadoEnlace.CONECTANDO, "Conectando la pantalla…")
        hiloLectura = Thread({ bucle(ip, puerto, proyeccion) }, "jfr-pantalla-red").also {
            it.isDaemon = true
            it.start()
        }
    }

    fun desconectar(motivo: String? = null) = cerrar(motivo, liberarRecursos = false)

    fun liberar() = cerrar(null, liberarRecursos = true)

    /**
     * Cierra el enlace y suelta todo.
     *
     * **El desmontaje NO se hace en el hilo que llama** (que suele ser el de la pantalla, porque
     * viene del botón, del aviso de Android o del servicio): soltar el `VirtualDisplay`, la textura
     * y WebRTC puede tardar y dejaba la app congelada («no responde») y el aviso de «compartiendo
     * pantalla» encendido para siempre (le pasó a Jorge el 9/12/2026 con el S20+).
     */
    private fun cerrar(motivo: String?, liberarRecursos: Boolean) {
        cambiarEstado(EstadoEnlace.SIN_CONECTAR, motivo ?: "Compartir pantalla detenido")
        if (cerrando) return
        cerrando = true
        Thread({
            runCatching {
                sonido?.detener()
                sonido = null
                runCatching { canal?.send(Msg.builder(Proto.BYE).build()) }
                cerrarTodo()
                if (liberarRecursos) {
                    runCatching { egl?.release() }
                    egl = null
                    runCatching { fabrica?.dispose() }
                    fabrica = null
                }
            }
            cerrando = false
        }, "jfr-pantalla-cierre").apply { isDaemon = true }.start()
    }

    private fun bucle(ip: String, puerto: Int, proyeccion: MediaProjection) {
        try {
            val s = Socket()
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(ip, puerto), 6000)
            socket = s
            val c = FramedSocket(s)
            canal = c
            c.send(
                Msg.builder(Proto.HELLO)
                    .put(Proto.K_VERSION, Proto.VERSION)
                    .put(Proto.K_NAME, nombreDispositivo())
                    .put(Proto.K_MODEL, "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                    .put(Proto.K_API, Build.VERSION.SDK_INT)
                    .put(Proto.K_FUENTE, Proto.FUENTE_PANTALLA)
                    .build()
            )

            // La tablet contesta con el número de fuente y el puerto del audio del juego. Puede
            // llegar algún comando antes del saludo (la tablet avisa «al aire» en cuanto entra la
            // sesión), así que se lee hasta encontrar el `welcome`.
            var bienvenida: Msg? = null
            while (bienvenida == null) {
                val texto = c.read() ?: throw IllegalStateException("la tablet no respondió")
                val msg = Msg.parse(texto) ?: continue
                when (msg.type) {
                    Proto.WELCOME -> bienvenida = msg
                    Proto.BYE, Proto.REJECT ->
                        throw IllegalStateException("la tablet rechazó la pantalla")

                    else -> cuandoMensaje(msg)
                }
            }
            val aceptada = bienvenida ?: throw IllegalStateException("la tablet no respondió")
            L.i(TAG, "aceptada como fuente ${aceptada.int(Proto.K_INDEX)}")
            val puertoAudio = aceptada.int(Proto.K_AUDIO_PORT, 0)
            L.i(TAG, "audio del juego en el puerto $puertoAudio")

            arrancarWebRtc(proyeccion)
            cambiarEstado(EstadoEnlace.CONECTADA, "Pantalla conectada")

            if (puertoAudio > 0) {
                val audio = AudioJuego(app)
                audio.alFallar = { mensaje -> avisar(mensaje) }
                audio.iniciar(proyeccion, ip, puertoAudio)
                sonido = audio
                escucha.onSonido(audio.activo)
            }

            while (true) {
                val texto = c.read() ?: break
                val msg = Msg.parse(texto) ?: continue
                cuandoMensaje(msg)
            }
        } catch (t: Throwable) {
            if (estado != EstadoEnlace.SIN_CONECTAR) {
                L.w(TAG, "enlace de pantalla terminado: ${t.message}")
                cambiarEstado(EstadoEnlace.ERROR, t.message ?: "se perdió la pantalla")
            }
        } finally {
            sonido?.detener()
            sonido = null
            escucha.onSonido(false)
            cerrarTodo()
            // Si el enlace se cerró solo (se cerró la tablet o se cayó el WiFi), antes el estado se
            // quedaba en «conectada» y la app seguía diciendo que compartía sin mandar nada. Ahora
            // se corta de verdad y la pantalla lo avisa.
            if (estado == EstadoEnlace.CONECTADA || estado == EstadoEnlace.CONECTANDO) {
                cambiarEstado(
                    EstadoEnlace.SIN_CONECTAR,
                    "Se cerró el enlace de la pantalla con la tablet"
                )
            }
        }
    }

    private fun cuandoMensaje(msg: Msg) {
        when (msg.type) {
            Proto.SDP -> aceptarRespuesta(msg)
            Proto.ICE -> aceptarCandidato(msg)
            Proto.CMD -> cuandoComando(msg)
            Proto.PING -> canal?.send(Msg.builder(Proto.PONG).build())
            Proto.BYE -> cerrarTodo()
            else -> Unit
        }
    }

    private fun cuandoComando(msg: Msg) {
        when (msg.str(Proto.K_ACTION)) {
            Proto.A_PROGRAM -> {
                val enAire = msg.bool(Proto.K_ON_AIR, false)
                alAire = enAire
                hiloPrincipal.post { escucha.onAlAire(enAire) }
            }

            Proto.A_AUDIO -> {
                val pedido = msg.bool(Proto.K_AUDIO, true)
                if (!pedido) {
                    sonido?.detener()
                    sonido = null
                    escucha.onSonido(false)
                }
            }

            else -> Unit
        }
    }

    // =====================================================================
    // WebRTC
    // =====================================================================

    private fun arrancarWebRtc(proyeccion: MediaProjection) {
        val eglBase = asegurarEgl() ?: throw IllegalStateException("sin contexto gráfico")
        val fab = asegurarFabrica(eglBase) ?: throw IllegalStateException("sin WebRTC")

        val (ancho, alto) = tamanoDePantalla()
        val cap = PantallaCaptura(app, proyeccion, ancho, alto, FPS)
        cap.alCancelar = {
            alCancelarProyeccion?.invoke()
            cambiarEstado(EstadoEnlace.SIN_CONECTAR, "Compartir pantalla detenido")
            desconectar()
        }
        val h = SurfaceTextureHelper.create("jfr-pantalla", eglBase.eglBaseContext)
            ?: throw IllegalStateException("sin hilo de captura")
        val fuente = fab.createVideoSource(true)
            ?: throw IllegalStateException("sin fuente de video")
        val observador = objetoObservador(fuente.capturerObserver)
        cap.initialize(h, app, observador)

        val pistaVideo = fab.createVideoTrack(PISTA, fuente)
            ?: throw IllegalStateException("sin pista de video")
        pistaVideo.addSink(object : org.webrtc.VideoSink {
            override fun onFrame(frame: org.webrtc.VideoFrame) {
                contadorFrames.incrementAndGet()
            }
        })

        helper = h
        fuenteVideo = fuente
        pista = pistaVideo
        capturador = cap

        val configuracion = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED
        }
        val conexion = fab.createPeerConnection(configuracion, observadorPc())
            ?: throw IllegalStateException("no se pudo crear la conexión WebRTC")
        pc = conexion
        conexion.addTrack(pistaVideo, listOf(STREAM))
        cap.startCapture(ancho, alto, FPS)
        aplicarBitrate()
        crearOferta(conexion)
        enviarEstado()
        iniciarTicker()
    }

    private fun observadorPc(): PeerConnection.Observer = object : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState?) {}

        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
            L.i(TAG, "ICE: $state")
            val vivo = state == PeerConnection.IceConnectionState.CONNECTED ||
                state == PeerConnection.IceConnectionState.COMPLETED
            if (vivo) {
                aplicarBitrate()
                hiloPrincipal.postDelayed({ aplicarBitrate() }, 1000)
            }
            hiloPrincipal.post { escucha.onVivo(vivo) }
        }

        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}

        override fun onIceCandidate(candidate: IceCandidate?) {
            if (candidate == null) return
            canal?.send(
                Msg.builder(Proto.ICE)
                    .put(Proto.K_CANDIDATE, candidate.sdp)
                    .put(Proto.K_MID, candidate.sdpMid ?: "0")
                    .put(Proto.K_MLINE, candidate.sdpMLineIndex)
                    .build()
            )
        }

        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
        override fun onAddStream(stream: MediaStream?) {}
        override fun onRemoveStream(stream: MediaStream?) {}
        override fun onDataChannel(channel: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {}
        override fun onTrack(transceiver: RtpTransceiver?) {}
    }

    private fun aceptarRespuesta(msg: Msg) {
        val texto = msg.str(Proto.K_SDP)
        if (texto.isEmpty()) return
        val conexion = pc ?: return
        val tipo = if (msg.str(Proto.K_KIND) == "offer") {
            SessionDescription.Type.OFFER
        } else {
            SessionDescription.Type.ANSWER
        }
        conexion.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(p0: SessionDescription?) {}
            override fun onSetSuccess() {
                descripcionRemotaLista = true
                volcarCandidatos()
            }

            override fun onCreateFailure(p0: String?) {}
            override fun onSetFailure(p0: String?) {
                L.e(TAG, "setRemoteDescription falló: $p0")
            }
        }, SessionDescription(tipo, texto))
    }

    private fun aceptarCandidato(msg: Msg) {
        val candidato = IceCandidate(
            msg.str(Proto.K_MID, "0"),
            msg.int(Proto.K_MLINE, 0),
            msg.str(Proto.K_CANDIDATE)
        )
        synchronized(candidatosPendientes) {
            if (!descripcionRemotaLista) {
                candidatosPendientes.add(candidato)
            } else {
                pc?.addIceCandidate(candidato)
            }
        }
    }

    private fun volcarCandidatos() {
        synchronized(candidatosPendientes) {
            candidatosPendientes.forEach { pc?.addIceCandidate(it) }
            candidatosPendientes.clear()
        }
    }

    private fun crearOferta(conexion: PeerConnection) {
        conexion.createOffer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                if (sdp == null) return
                val mungido = SdpMunger.h264Only(sdp.description)
                val local = SessionDescription(SessionDescription.Type.OFFER, mungido)
                conexion.setLocalDescription(object : SdpObserver {
                    override fun onCreateSuccess(p0: SessionDescription?) {}
                    override fun onSetSuccess() {
                        canal?.send(
                            Msg.builder(Proto.SDP)
                                .put(Proto.K_KIND, "offer")
                                .put(
                                    Proto.K_SDP,
                                    conexion.localDescription?.description ?: mungido
                                )
                                .build()
                        )
                        L.i(TAG, "oferta de pantalla enviada")
                    }

                    override fun onCreateFailure(p0: String?) {}
                    override fun onSetFailure(p0: String?) {}
                }, local)
            }

            override fun onSetSuccess() {}
            override fun onCreateFailure(error: String?) {
                L.e(TAG, "createOffer falló: $error")
            }

            override fun onSetFailure(error: String?) {}
        }, MediaConstraints())
    }

    private fun aplicarBitrate() {
        val conexion = pc ?: return
        runCatching {
            conexion.senders.firstOrNull { it.track()?.kind() == "video" }?.let { emisor ->
                val params = emisor.parameters
                params.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE
                if (params.encodings.isEmpty()) return@let
                params.encodings.forEach { codificacion ->
                    codificacion.maxBitrateBps = KBPS * 1000
                    codificacion.minBitrateBps = KBPS * 1000 / 3
                    codificacion.maxFramerate = FPS
                }
                emisor.parameters = params
            }
        }
    }

    private fun asegurarEgl(): EglBase? {
        egl?.let { return it }
        return runCatching { EglBase.create().also { egl = it } }.getOrNull()
    }

    private fun asegurarFabrica(eglBase: EglBase): PeerConnectionFactory? {
        fabrica?.let { return it }
        return try {
            if (!iniciada) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(app)
                        .setEnableInternalTracer(false)
                        .createInitializationOptions()
                )
                iniciada = true
            }
            PeerConnectionFactory.builder()
                .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
                .createPeerConnectionFactory()
                .also { fabrica = it }
        } catch (t: Throwable) {
            L.e(TAG, "PeerConnectionFactory falló", t)
            null
        }
    }

    /** Tamaño de captura: la pantalla real, sin pasar de 1280×720 y conservando su forma. */
    private fun tamanoDePantalla(): Pair<Int, Int> {
        val m = app.resources.displayMetrics
        val anchoReal = maxOf(m.widthPixels, m.heightPixels)
        val altoReal = minOf(m.widthPixels, m.heightPixels)
        val escala = minOf(1280f / anchoReal, 720f / altoReal, 1f)
        val w = ((anchoReal * escala).toInt() / 2) * 2
        val h = ((altoReal * escala).toInt() / 2) * 2
        return w.coerceAtLeast(2) to h.coerceAtLeast(2)
    }

    // =====================================================================
    // Estado y cierre
    // =====================================================================

    /** @JS-BATERIA-PANTALLA (14/12/2026): la sesión de pantalla también reporta la batería. */
    private var ultimaBateria = -2

    private fun nivelBateria(): Int {
        return try {
            val gestor: BatteryManager? = app.getSystemService(BatteryManager::class.java)
            val porcentaje = gestor?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            if (porcentaje in 0..100) porcentaje else -1
        } catch (e: Exception) {
            -1
        }
    }

    private fun enviarEstado() {
        canal?.send(
            Msg.builder(Proto.STATE)
                .put(Proto.K_FUENTE, Proto.FUENTE_PANTALLA)
                .put(Proto.K_BATTERY, nivelBateria())
                .put(Proto.K_ROTACION, 0)
                .build()
        )
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (canal == null) return
            val fps = (contadorFrames.getAndSet(0) * 1000L / INTERVALO_MS).toInt()
            canal?.send(
                Msg.builder(Proto.STATS)
                    .put(Proto.K_FPS, fps)
                    .put(Proto.K_KBPS, KBPS)
                    .build()
            )
            // La batería cambia despacio: solo se manda el estado cuando cambia.
            val bateria = nivelBateria()
            if (bateria != ultimaBateria) {
                ultimaBateria = bateria
                enviarEstado()
            }
            hiloPrincipal.postDelayed(this, INTERVALO_MS)
        }
    }

    private fun iniciarTicker() {
        hiloPrincipal.removeCallbacks(ticker)
        hiloPrincipal.postDelayed(ticker, INTERVALO_MS)
    }

    private fun cerrarTodo() {
        hiloPrincipal.removeCallbacks(ticker)
        runCatching { capturador?.stopCapture() }
        runCatching { capturador?.dispose() }
        capturador = null
        runCatching { pista?.dispose() }
        pista = null
        runCatching { helper?.dispose() }
        helper = null
        runCatching { fuenteVideo?.dispose() }
        fuenteVideo = null
        runCatching { pc?.close() }
        runCatching { pc?.dispose() }
        pc = null
        runCatching { canal?.close() }
        canal = null
        runCatching { socket?.close() }
        socket = null
        candidatosPendientes.clear()
        descripcionRemotaLista = false
        contadorFrames.set(0)
    }

    private fun cambiarEstado(nuevo: EstadoEnlace, mensaje: String) {
        estado = nuevo
        hiloPrincipal.post {
            if (nuevo != EstadoEnlace.CONECTADA) escucha.onVivo(false)
            escucha.onEstado(nuevo, mensaje)
        }
    }

    private fun avisar(mensaje: String) {
        L.w(TAG, mensaje)
        hiloPrincipal.post { escucha.onEstado(estado, mensaje) }
    }

    private fun nombreDispositivo(): String {
        val modelo = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        return if (modelo.isEmpty()) "Celular · pantalla" else "$modelo · pantalla"
    }

    private class ObservadorCuenta(
        private val base: CapturerObserver,
        private val contador: AtomicInteger
    ) : CapturerObserver {
        override fun onCapturerStarted(exito: Boolean) = base.onCapturerStarted(exito)
        override fun onCapturerStopped() = base.onCapturerStopped()
        override fun onFrameCaptured(frame: org.webrtc.VideoFrame) {
            contador.incrementAndGet()
            base.onFrameCaptured(frame)
        }
    }

    private fun objetoObservador(base: CapturerObserver): CapturerObserver =
        ObservadorCuenta(base, contadorFrames)

    private companion object {
        const val TAG = "pantalla"
        const val PISTA = "pantalla0"
        const val STREAM = "pantalla"
        const val FPS = 30
        const val KBPS = 5000
        const val INTERVALO_MS = 2000L

        @Volatile
        var iniciada = false
    }
}
