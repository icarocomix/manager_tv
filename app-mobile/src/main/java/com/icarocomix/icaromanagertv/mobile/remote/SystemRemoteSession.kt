package com.icarocomix.icaromanagertv.mobile.remote

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.icarocomix.icaromanagertv.common.atv.AtvRemoteProtocol
import com.icarocomix.icaromanagertv.common.atv.AtvRemoteProtocol.KeyDirection
import com.icarocomix.icaromanagertv.common.atv.AtvRemoteProtocol.RemoteInbound
import com.icarocomix.icaromanagertv.common.atv.ProtoFraming
import com.icarocomix.icaromanagertv.mobile.launch.AtvException
import com.icarocomix.icaromanagertv.mobile.launch.AtvIdentity
import com.icarocomix.icaromanagertv.mobile.launch.AtvServiceFinder
import com.icarocomix.icaromanagertv.mobile.launch.AtvSockets
import com.icarocomix.icaromanagertv.mobile.launch.Pairing
import com.icarocomix.icaromanagertv.mobile.launch.PairingStore
import com.icarocomix.icaromanagertv.mobile.launch.atvDeviceInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.SocketTimeoutException
import javax.net.ssl.SSLSocket

/** Stato del canale "telecomando generale" verso il servizio di sistema della TV. */
sealed class SystemRemoteState {

    /** Nessun abbinamento: il telecomando generale non è disponibile (si abbina su richiesta). */
    data object NotPaired : SystemRemoteState()

    /** Sessione ferma: app del telefono in background. */
    data class Stopped(val tvName: String) : SystemRemoteState()

    data class Connecting(val tvName: String, val attempt: Int) : SystemRemoteState()

    /** Sessione attiva: i comandi partono subito. */
    data class Ready(val tvName: String, val host: String) : SystemRemoteState()

    /** TV non raggiungibile (spenta, in avvio, standby profondo): nuovo tentativo tra [retryInMs]. */
    data class Waiting(val tvName: String, val reason: AtvException.Reason, val retryInMs: Long) : SystemRemoteState()

    /** La TV non riconosce più il telefono o ha cambiato identità: serve un nuovo abbinamento. */
    data class NeedsPairing(val tvName: String, val reason: AtvException.Reason) : SystemRemoteState()
}

/** Volume di sistema riportato dalla TV. */
data class SystemVolume(val level: Int, val max: Int, val muted: Boolean)

/**
 * Stato della TV come lo comunica il servizio di sistema: valori null finché la TV non li ha
 * ancora inviati in questa sessione (non li invento).
 */
data class SystemTvStatus(
    val poweredOn: Boolean? = null,
    val volume: SystemVolume? = null,
    val foregroundApp: String? = null,
)

/** Esito di un invio: mai un'eccezione verso chi chiama (UI). */
enum class SendOutcome {
    SENT,

    /** Nessun abbinamento con il servizio di sistema della TV. */
    NOT_PAIRED,

    /** Abbinamento da rifare (TV ripristinata o telefono dimenticato). */
    NEEDS_PAIRING,

    /** TV non raggiungibile entro l'attesa concessa. */
    UNAVAILABLE,

    /** Invio iniziato ma non concluso: canale caduto. */
    FAILED,
}

/**
 * Sessione **persistente** con il servizio di controllo remoto di Android TV (porta 6466): la
 * stessa usata dall'app Google TV, attiva sulla TV indipendentemente da Manager TV. Mentre il
 * telefono è in primo piano tengo il canale TLS aperto, così un tasto parte in pochi millisecondi
 * invece di pagare a ogni pressione collegamento, TLS e presentazione (1–2 s).
 *
 * - Un solo ciclo di collegamento (coroutine su IO) legge i messaggi della TV, risponde ai ping e
 *   aggiorna [status] (accensione, volume, app in primo piano).
 * - Gli invii passano da un dispatcher a parallelismo 1 con timeout: se la scrittura si blocca
 *   (rete caduta) chiudo il socket, il che sblocca la scrittura e fa ripartire il ciclo.
 * - Riconnessione con attesa crescente (1 → 15 s), interrotta da [reconnectNow]; ogni tre
 *   fallimenti cerco di nuovo la TV in mDNS, perché dopo un riavvio può aver cambiato IP.
 * - Gli errori di identità (telefono non riconosciuto, certificato della TV cambiato) fermano i
 *   tentativi fino a un nuovo abbinamento: ritentare non servirebbe.
 */
class SystemRemoteSession(
    context: Context,
    private val scope: CoroutineScope,
    private val store: PairingStore,
    private val identity: AtvIdentity,
    private val finder: AtvServiceFinder,
) {

    private val appContext = context.applicationContext
    private val deviceInfo by lazy { atvDeviceInfo(appContext) }

    private val _state = MutableStateFlow(idleState())
    val state: StateFlow<SystemRemoteState> = _state.asStateFlow()

    private val _status = MutableStateFlow(SystemTvStatus())
    val status: StateFlow<SystemTvStatus> = _status.asStateFlow()

    /** Sveglia del ciclo: interrompe l'attesa tra un tentativo e l'altro. */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    // Scritture serializzate: il protocollo richiede messaggi interi e ordinati sul canale.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val writer = Dispatchers.IO.limitedParallelism(1)
    private val writeLock = Any()

    private class Link(val socket: SSLSocket, val output: OutputStream, val host: String)

    /** Canale pronto per i comandi (null finché la TV non ha attivato la sessione). */
    @Volatile private var ready: Link? = null

    /** Socket in apertura o aperto: lo chiudo da [stop] per sbloccare la lettura. */
    @Volatile private var openSocket: SSLSocket? = null

    private var loopJob: Job? = null
    private var storeJob: Job? = null

    // ------------------------------------------------------------------ ciclo di vita

    fun start() {
        if (loopJob?.isActive == true) return
        // Nuovo abbinamento o indirizzo aggiornato: riparto subito con i nuovi dati.
        storeJob = scope.launch {
            store.pairing.drop(1).collect {
                closeSocket()
                wake.trySend(Unit)
            }
        }
        loopJob = scope.launch(Dispatchers.IO) { connectionLoop() }
    }

    fun stop() {
        loopJob?.cancel()
        loopJob = null
        storeJob?.cancel()
        storeJob = null
        closeSocket()
        _state.value = idleState()
        _status.value = SystemTvStatus()
    }

    /** Ritenta subito (TV appena trovata dal companion, abbinamento appena fatto, tasto premuto). */
    fun reconnectNow() {
        wake.trySend(Unit)
    }

    /** Indirizzo della TV se la sessione è attiva. */
    fun readyHost(): String? = ready?.host

    // ------------------------------------------------------------------ comandi

    suspend fun press(keyCode: Int): SendOutcome = send(AtvRemoteProtocol.remoteKeyPress(keyCode))

    suspend fun key(keyCode: Int, direction: KeyDirection): SendOutcome = send(AtvRemoteProtocol.remoteKey(keyCode, direction))

    suspend fun openLink(link: String): SendOutcome = send(AtvRemoteProtocol.remoteAppLink(link))

    private suspend fun send(message: ByteArray): SendOutcome {
        val link = ready ?: when (val current = _state.value) {
            SystemRemoteState.NotPaired -> return SendOutcome.NOT_PAIRED
            is SystemRemoteState.NeedsPairing -> return SendOutcome.NEEDS_PAIRING
            else -> {
                // Collegamento in corso o in attesa: lo sollecito e concedo un breve margine,
                // così il primo tasto premuto all'apertura dell'app non va perso.
                Log.d(TAG, "Sessione non pronta ($current): attendo prima di inviare")
                reconnectNow()
                awaitReady() ?: return SendOutcome.UNAVAILABLE
            }
        }
        // async + await con timeout: await è annullabile anche se la scrittura resta bloccata
        // nel socket, che poi sblocco chiudendolo.
        val write = scope.async(writer) { write(link, message) }
        val written = withTimeoutOrNull(SEND_TIMEOUT_MS) { write.await() }
        if (written == true) return SendOutcome.SENT
        Log.w(TAG, "Invio alla TV non riuscito (${if (written == null) "scrittura bloccata" else "canale chiuso"}): ricollego")
        closeSocket(link.socket)
        return SendOutcome.FAILED
    }

    private suspend fun awaitReady(): Link? {
        withTimeoutOrNull(READY_WAIT_MS) {
            _state.first { it is SystemRemoteState.Ready || it is SystemRemoteState.NeedsPairing || it is SystemRemoteState.NotPaired }
        }
        return ready
    }

    private fun write(link: Link, message: ByteArray): Boolean = try {
        synchronized(writeLock) { AtvSockets.write(link.output, message) }
        true
    } catch (e: IOException) {
        Log.w(TAG, "Scrittura verso ${link.host} non riuscita: ${e.message}")
        false
    }

    // ------------------------------------------------------------------ collegamento

    private suspend fun connectionLoop() {
        var failures = 0
        while (currentCoroutineContext().isActive) {
            val saved = store.current()
            if (saved == null) {
                _state.value = SystemRemoteState.NotPaired
                store.pairing.first { it != null }
                continue
            }
            _state.value = SystemRemoteState.Connecting(saved.tvName, failures + 1)
            val job = currentCoroutineContext()[Job]
            val error: AtvException? = try {
                serve(saved) { job?.isActive != false }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: AtvException) {
                e
            } catch (e: Exception) {
                AtvException(AtvException.Reason.PROTOCOL, e.message ?: e.javaClass.simpleName, e)
            } finally {
                ready = null
                closeSocket()
            }
            if (!currentCoroutineContext().isActive) return

            if (error == null) {
                // Sessione chiusa dopo essere stata attiva (TV spenta, rete cambiata): riprovo
                // quasi subito, è il caso più comune e di solito si risolve al primo tentativo.
                failures = 0
                _status.value = _status.value.copy(foregroundApp = null)
                waitWake(QUICK_RETRY_MS)
                continue
            }
            if (error.reason == AtvException.Reason.NOT_RECOGNISED || error.reason == AtvException.Reason.CERT_CHANGED) {
                Log.w(TAG, "La TV ${saved.tvName} richiede un nuovo abbinamento (${error.reason}): ${error.message}")
                _state.value = SystemRemoteState.NeedsPairing(saved.tvName, error.reason)
                _status.value = SystemTvStatus()
                wake.receive() // fino a un nuovo abbinamento (o a una richiesta esplicita)
                failures = 0
                continue
            }
            failures++
            val delayMs = backoff(failures)
            Log.i(TAG, "Telecomando di sistema non disponibile (${error.reason}, tentativo $failures): ${error.message}")
            _state.value = SystemRemoteState.Waiting(saved.tvName, error.reason, delayMs)
            if (failures % REDISCOVER_EVERY == 0 && saved.serviceName != null) rediscover(saved)
            waitWake(delayMs)
        }
    }

    /**
     * Apre il canale, completa la presentazione e serve i messaggi della TV finché il canale
     * resta vivo. Ritorna normalmente se il canale cade dopo essere stato attivo; lancia
     * [AtvException] se non si è mai attivato. Bloccante: gira nel ciclo su Dispatchers.IO.
     */
    private fun serve(saved: Pairing, alive: () -> Boolean) {
        val socket = AtvSockets.open(saved.host, AtvRemoteProtocol.REMOTE_PORT, identity.sslContext(saved.fingerprint))
        openSocket = socket
        // [stop] può essere arrivato mentre il collegamento era in apertura (socket non ancora
        // registrato, quindi non chiuso): in quel caso abbandono subito.
        if (!alive()) throw CancellationException("Sessione fermata durante il collegamento")
        val link = Link(socket, socket.outputStream, saved.host)
        val input = BufferedInputStream(socket.inputStream)
        val deadline = SystemClock.elapsedRealtime() + HANDSHAKE_TIMEOUT_MS
        var configured = false
        var active = false
        socket.soTimeout = AtvSockets.READ_TIMEOUT_MS
        while (true) {
            if (!active && SystemClock.elapsedRealtime() > deadline) {
                throw AtvException(AtvException.Reason.PROTOCOL, "La TV non ha completato la presentazione")
            }
            val frame = try {
                ProtoFraming.read(input)
            } catch (e: SocketTimeoutException) {
                // A sessione attiva la TV invia un ping ogni pochi secondi: il silenzio
                // prolungato vuol dire canale morto (TV spenta di colpo, Wi-Fi perso).
                if (active) return
                throw AtvException(AtvException.Reason.PROTOCOL, "La TV non risponde sul canale dei comandi", e)
            } catch (e: IOException) {
                if (active) return
                // Con TLS 1.3 il rifiuto del certificato del telefono arriva alla prima lettura.
                if (!configured) throw AtvSockets.translateTls(e)
                throw AtvException(AtvException.Reason.PROTOCOL, "Canale dei comandi interrotto: ${e.message}", e)
            }
            when (val msg = AtvRemoteProtocol.parseRemote(frame)) {
                RemoteInbound.Configure -> {
                    writeOrThrow(link, AtvRemoteProtocol.remoteConfigure(deviceInfo.model, deviceInfo.vendor, deviceInfo.appVersion))
                    configured = true
                }
                RemoteInbound.SetActive -> {
                    writeOrThrow(link, AtvRemoteProtocol.remoteSetActive())
                    if (!active) {
                        if (!alive()) throw CancellationException("Sessione fermata durante la presentazione")
                        active = true
                        socket.soTimeout = IDLE_TIMEOUT_MS
                        ready = link
                        _state.value = SystemRemoteState.Ready(saved.tvName, saved.host)
                        Log.i(TAG, "Telecomando di sistema attivo con ${saved.tvName} (${saved.host})")
                    }
                }
                is RemoteInbound.Ping -> writeOrThrow(link, AtvRemoteProtocol.remotePingResponse(msg.value))
                is RemoteInbound.Start -> _status.value = _status.value.copy(poweredOn = msg.started)
                is RemoteInbound.Volume -> _status.value = _status.value.copy(volume = SystemVolume(msg.level, msg.max, msg.muted))
                is RemoteInbound.CurrentApp -> _status.value = _status.value.copy(foregroundApp = msg.packageName)
                RemoteInbound.Error -> {
                    if (!active) throw AtvException(AtvException.Reason.PROTOCOL, "La TV ha rifiutato la configurazione del telefono")
                    // A sessione attiva un errore riguarda un singolo comando (es. link non
                    // gestito): non chiudo il canale.
                    Log.w(TAG, "La TV ha segnalato un errore su un comando")
                }
                RemoteInbound.Other -> Unit
            }
        }
    }

    private fun writeOrThrow(link: Link, message: ByteArray) {
        if (!write(link, message)) throw IOException("Canale dei comandi chiuso durante la scrittura")
    }

    /** La TV può aver cambiato indirizzo dopo un riavvio: la ritrovo col nome annunciato in mDNS. */
    private fun rediscover(saved: Pairing) {
        val found = finder.find().firstOrNull { it.name == saved.serviceName } ?: return
        if (found.host != saved.host) {
            Log.i(TAG, "${saved.tvName} ritrovata con un nuovo indirizzo: ${found.host}")
            store.updateHost(found.host)
        }
    }

    private suspend fun waitWake(ms: Long) {
        withTimeoutOrNull(ms) { wake.receive() }
    }

    private fun closeSocket(only: SSLSocket? = null) {
        val socket = openSocket ?: return
        if (only != null && socket !== only) return
        openSocket = null
        ready = null
        // Mai sul thread chiamante: stop() e il ripiego dopo un invio bloccato girano sul main
        // thread, dove la chiusura TLS (che scrive in rete) è vietata.
        AtvSockets.closeInBackground(socket)
    }

    private fun idleState(): SystemRemoteState =
        store.current()?.let { SystemRemoteState.Stopped(it.tvName) } ?: SystemRemoteState.NotPaired

    private fun backoff(failures: Int): Long =
        (MIN_RETRY_MS shl (failures - 1).coerceAtMost(4)).coerceAtMost(MAX_RETRY_MS)

    private companion object {
        const val TAG = "SystemRemoteSession"
        const val HANDSHAKE_TIMEOUT_MS = 10_000L

        /** Più di due ping persi della TV: canale considerato morto. */
        const val IDLE_TIMEOUT_MS = 20_000
        const val SEND_TIMEOUT_MS = 2_000L

        /** Attesa concessa a un comando premuto mentre la sessione si sta collegando. */
        const val READY_WAIT_MS = 4_000L
        const val QUICK_RETRY_MS = 500L
        const val MIN_RETRY_MS = 1_000L
        const val MAX_RETRY_MS = 15_000L
        const val REDISCOVER_EVERY = 3
    }
}
