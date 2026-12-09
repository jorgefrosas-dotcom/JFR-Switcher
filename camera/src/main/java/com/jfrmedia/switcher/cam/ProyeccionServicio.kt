package com.jfrmedia.switcher.cam

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jfrmedia.switcher.core.util.L

/**
 * Servicio en primer plano que mantiene viva la app **mientras se comparte la pantalla**.
 *
 * Sin él Android mata la app cuando el juego pasa al frente (es justo lo que va a pasar siempre
 * en el Modo Gaming) y el switcher se queda sin imagen. También es obligatorio en Android 14+
 * para usar el tipo `mediaProjection`, y el orden importa: **primero** el servicio en primer
 * plano y **después** `getMediaProjection()` (si se pide primero, Android lanza
 * SecurityException).
 *
 * Por eso el permiso de pantalla se le entrega al servicio: él arranca, se pone en primer plano y
 * recién entonces crea la proyección, que entrega por [alListo].
 */
class ProyeccionServicio : Service() {

    companion object {
        private const val CANAL = "jfr_proyeccion"
        private const val ID = 4101
        const val ACCION_DETENER = "jfr.proyeccion.DETENER"

        private const val EXTRA_RESULTADO = "resultado"
        private const val EXTRA_DATOS = "datos"
        private const val EXTRA_CAMARA = "camara"
        private const val EXTRA_AUDIO = "audio"

        /** Se pone en true mientras el servicio está vivo (lo consulta la pantalla). */
        @Volatile
        var activo: Boolean = false
            private set

        /** La proyección ya creada y lista para usarse. */
        @Volatile
        var proyeccion: MediaProjection? = null
            private set

        /** Se llama (en el hilo principal) en cuanto la proyección está lista. */
        @Volatile
        var alListo: ((MediaProjection) -> Unit)? = null

        /** Se llama si el usuario detiene la proyección desde el aviso del sistema. */
        @Volatile
        var alDetener: (() -> Unit)? = null

        /**
         * Arranca el servicio con el permiso de pantalla ya autorizado.
         *
         * [conCamara] pide también el tipo `camera` (cuando además se manda la cámara frontal) y
         * [conAudio] el tipo `microphone` (para capturar el sonido del juego).
         */
        fun iniciar(
            contexto: Context,
            resultado: Intent,
            conCamara: Boolean,
            conAudio: Boolean
        ) {
            val i = Intent(contexto, ProyeccionServicio::class.java)
                .putExtra(EXTRA_RESULTADO, Activity.RESULT_OK)
                .putExtra(EXTRA_DATOS, resultado)
                .putExtra(EXTRA_CAMARA, conCamara)
                .putExtra(EXTRA_AUDIO, conAudio)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                contexto.startForegroundService(i)
            } else {
                contexto.startService(i)
            }
        }

        fun detener(contexto: Context) {
            contexto.stopService(Intent(contexto, ProyeccionServicio::class.java))
        }

        fun olvidar() {
            // La proyección NO se borra aquí: la detiene `onDestroy` del servicio. Si se borrara
            // antes, el aviso de «compartiendo pantalla» de Android se quedaba encendido.
            alListo = null
            alDetener = null
        }
    }

    private var tipos = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activo = true
        crearCanal()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACCION_DETENER) {
            stopSelf()
            return START_NOT_STICKY
        }
        val conCamara = intent?.getBooleanExtra(EXTRA_CAMARA, false) == true
        val conAudio = intent?.getBooleanExtra(EXTRA_AUDIO, false) == true
        tipos = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (conCamara) tipos = tipos or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (conAudio) tipos = tipos or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        val notificacion = construirNotificacion()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(ID, notificacion, tipos)
        } else {
            startForeground(ID, notificacion)
        }

        // Con el servicio ya en primer plano, ahora sí se puede crear la proyección.
        if (proyeccion == null) {
            @Suppress("DEPRECATION")
            val datos: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                intent?.getParcelableExtra(EXTRA_DATOS, Intent::class.java)
            } else {
                intent?.getParcelableExtra(EXTRA_DATOS)
            }
            val resultado = intent?.getIntExtra(EXTRA_RESULTADO, Activity.RESULT_CANCELED)
                ?: Activity.RESULT_CANCELED
            if (datos != null && resultado == Activity.RESULT_OK) {
                val gestor = getSystemService(MediaProjectionManager::class.java)
                val mp = runCatching { gestor.getMediaProjection(resultado, datos) }.getOrNull()
                if (mp == null) {
                    L.e("proyeccion", "Android no entregó la proyección")
                    stopSelf()
                    return START_NOT_STICKY
                }
                mp.registerCallback(
                    object : MediaProjection.Callback() {
                        override fun onStop() {
                            L.i("proyeccion", "el usuario detuvo la proyección")
                            alDetener?.invoke()
                            stopSelf()
                        }
                    },
                    android.os.Handler(android.os.Looper.getMainLooper())
                )
                proyeccion = mp
                L.i("proyeccion", "proyección lista (tipos $tipos)")
                alListo?.invoke(mp)
            } else {
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        activo = false
        val mp = proyeccion
        proyeccion = null
        // Si el servicio termina (botón «Detener» del aviso, o porque la app ya no lo necesita)
        // hay que apagar la proyección: si no, Android deja el aviso de «compartiendo pantalla»
        // encendido aunque ya no haya nada compartiendo (Jorge, 9/12/2026 con el S20+).
        runCatching { mp?.stop() }
        L.i("proyeccion", "servicio detenido")
        super.onDestroy()
    }

    private fun crearCanal() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val gestor = getSystemService(NotificationManager::class.java) ?: return
        if (gestor.getNotificationChannel(CANAL) != null) return
        gestor.createNotificationChannel(
            NotificationChannel(
                CANAL,
                "Compartir pantalla con el switcher",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Se muestra mientras el switcher recibe la pantalla del juego"
                setShowBadge(false)
            }
        )
    }

    private fun construirNotificacion(): Notification {
        val detener = PendingIntent.getService(
            this,
            1,
            Intent(this, ProyeccionServicio::class.java).setAction(ACCION_DETENER),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val sinPermiso = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, "android.permission.POST_NOTIFICATIONS") !=
            PackageManager.PERMISSION_GRANTED
        return NotificationCompat.Builder(this, CANAL)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("JFR Camera · pantalla compartida")
            .setContentText(
                if (sinPermiso) "Compartiendo la pantalla con el switcher"
                else "Compartiendo la pantalla con el switcher"
            )
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "Detener", detener)
            .build()
    }
}
