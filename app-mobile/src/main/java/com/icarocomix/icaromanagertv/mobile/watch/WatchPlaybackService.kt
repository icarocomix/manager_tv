package com.icarocomix.icaromanagertv.mobile.watch

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.icarocomix.icaromanagertv.common.R as CommonR
import com.icarocomix.icaromanagertv.mobile.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Ponte, a livello di processo, tra la visione sul telefono ([PhonePlayerActivity], che possiede
 * il player) e il suo servizio in primo piano ([WatchPlaybackService]): l'activity pubblica cosa
 * sta riproducendo, il servizio pubblica i comandi dati dalla notifica.
 */
object WatchPlayback {

    /** Visione in corso: titolo del file e intenzione di riproduzione (non lo stato del buffer). */
    data class Info(val title: String, val playing: Boolean)

    enum class Command { TOGGLE, STOP }

    private val _info = MutableStateFlow<Info?>(null)
    val info: StateFlow<Info?> = _info.asStateFlow()

    private val _commands = MutableSharedFlow<Command>(extraBufferCapacity = 8)
    val commands: SharedFlow<Command> = _commands.asSharedFlow()

    /**
     * Da chiamare dall'activity. Con una visione appena aperta avvia il servizio: va fatto con
     * l'activity visibile (anche in finestrella), perché da Android 12 un servizio in primo piano
     * non si avvia da background. Null chiude il servizio.
     */
    fun publish(context: Context, info: Info?) {
        val wasNull = _info.value == null
        _info.value = info
        if (info != null && wasNull) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, WatchPlaybackService::class.java))
            } catch (e: RuntimeException) {
                // ForegroundServiceStartNotAllowedException o simili: la visione resta, ma con lo
                // schermo spento il sistema potrebbe sospenderla. Lo registro e proseguo.
                Log.w("WatchPlayback", "Servizio della visione non avviato", e)
            }
        }
    }

    internal fun send(command: Command) {
        _commands.tryEmit(command)
    }
}

/**
 * Servizio in primo piano della visione sul telefono (v1.17.0), tipo `mediaPlayback`: con lo
 * schermo spento il processo e la rete restano attivi e l'audio continua. Non possiede il player
 * (che resta nell'activity, con PlayerView, finestrella e sincronizzazione con la TV): tiene
 * - la notifica obbligatoria, con Pausa/Riprendi e Chiudi, che riporta alla visione al tocco;
 * - un wake lock parziale e un Wi-Fi lock solo mentre si riproduce: il flusso arriva dalla TV in
 *   Wi-Fi e senza lock molti telefoni abbassano o spengono la radio a schermo spento (ExoPlayer
 *   saprebbe farlo da solo con il wake mode, libVLC no: li gestisco qui per entrambi).
 */
class WatchPlaybackService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var notifications: NotificationManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.watch_channel), NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                },
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> WatchPlayback.send(WatchPlayback.Command.TOGGLE)
            ACTION_STOP -> WatchPlayback.send(WatchPlayback.Command.STOP)
        }
        val info = WatchPlayback.info.value
        // Da Android 8 startForeground va chiamato subito dopo startForegroundService, anche se
        // nel frattempo la visione è già finita: in quel caso mi fermo subito dopo.
        if (!foreground) {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(info ?: WatchPlayback.Info("", false)), type)
            foreground = true
            observe()
        }
        if (info == null) shutdown()
        return START_NOT_STICKY
    }

    /** Seguo la visione: notifica e lock aggiornati a ogni cambio, chiusura quando finisce. */
    private fun observe() {
        scope.launch {
            WatchPlayback.info.collect { info ->
                if (info == null) {
                    shutdown()
                    return@collect
                }
                notifications.notify(NOTIFICATION_ID, buildNotification(info))
                setLocks(info.playing)
            }
        }
    }

    private fun shutdown() {
        setLocks(false)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foreground = false
        stopSelf()
    }

    @SuppressLint("WakelockTimeout")
    private fun setLocks(held: Boolean) {
        if (held) {
            // Senza timeout: il lock vive quanto la riproduzione e lo rilascio a ogni pausa,
            // fine della visione o distruzione del servizio.
            val wl = wakeLock ?: getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ManagerTV:watch")
                .apply { setReferenceCounted(false) }
                .also { wakeLock = it }
            if (!wl.isHeld) wl.acquire()
            val wifi = wifiLock ?: applicationContext.getSystemService(WifiManager::class.java)
                ?.createWifiLock(wifiLockMode(), "ManagerTV:watch")
                ?.apply { setReferenceCounted(false) }
                ?.also { wifiLock = it }
            if (wifi != null && !wifi.isHeld) wifi.acquire()
        } else {
            wakeLock?.takeIf { it.isHeld }?.release()
            wifiLock?.takeIf { it.isHeld }?.release()
        }
    }

    @Suppress("DEPRECATION")
    private fun wifiLockMode(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF

    private fun buildNotification(info: WatchPlayback.Info): Notification {
        val immutable = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, PhonePlayerActivity.showIntent(this), immutable)
        val toggle = PendingIntent.getService(this, 1, Intent(this, WatchPlaybackService::class.java).setAction(ACTION_TOGGLE), immutable)
        val stop = PendingIntent.getService(this, 2, Intent(this, WatchPlaybackService::class.java).setAction(ACTION_STOP), immutable)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_watch_phone)
            .setContentTitle(info.title)
            .setContentText(getString(if (info.playing) R.string.watch_notification_playing else R.string.watch_notification_paused))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(
                if (info.playing) CommonR.drawable.ic_pause else CommonR.drawable.ic_play,
                getString(if (info.playing) R.string.watch_notification_pause else R.string.watch_notification_play),
                toggle,
            )
            .addAction(CommonR.drawable.ic_close, getString(R.string.watch_close_label), stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    override fun onDestroy() {
        setLocks(false)
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "watch"
        const val NOTIFICATION_ID = 0x5741
        const val ACTION_TOGGLE = "com.icarocomix.icaromanagertv.mobile.watch.TOGGLE"
        const val ACTION_STOP = "com.icarocomix.icaromanagertv.mobile.watch.STOP"
    }
}
