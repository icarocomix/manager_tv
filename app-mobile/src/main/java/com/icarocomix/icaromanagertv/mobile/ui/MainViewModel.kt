package com.icarocomix.icaromanagertv.mobile.ui

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.icarocomix.icaromanagertv.common.protocol.AppVersions
import com.icarocomix.icaromanagertv.common.protocol.ClientMessage
import com.icarocomix.icaromanagertv.mobile.R
import com.icarocomix.icaromanagertv.mobile.client.Connection
import com.icarocomix.icaromanagertv.mobile.client.RemoteClient
import com.icarocomix.icaromanagertv.mobile.client.TvLogsUnsupportedException
import com.icarocomix.icaromanagertv.mobile.diagnostics.CombinedLogExporter
import com.icarocomix.icaromanagertv.mobile.launch.AtvIdentity
import com.icarocomix.icaromanagertv.mobile.launch.AtvServiceFinder
import com.icarocomix.icaromanagertv.mobile.launch.PairingStore
import com.icarocomix.icaromanagertv.mobile.launch.TvStarter
import com.icarocomix.icaromanagertv.mobile.remote.CommandResult
import com.icarocomix.icaromanagertv.mobile.remote.CompanionPort
import com.icarocomix.icaromanagertv.mobile.remote.QuickApp
import com.icarocomix.icaromanagertv.mobile.remote.RoutingPolicy
import com.icarocomix.icaromanagertv.mobile.remote.SendOutcome
import com.icarocomix.icaromanagertv.mobile.remote.SystemAvailability
import com.icarocomix.icaromanagertv.mobile.remote.SystemPort
import com.icarocomix.icaromanagertv.mobile.remote.SystemRemoteSession
import com.icarocomix.icaromanagertv.mobile.remote.SystemRemoteState
import com.icarocomix.icaromanagertv.mobile.remote.TvCommand
import com.icarocomix.icaromanagertv.mobile.remote.TvControlRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Possiede il [RemoteClient] (companion) e la sessione del telecomando di sistema: sopravvive
 * alle rotazioni dello schermo senza far cadere i collegamenti. In background il collegamento resta aperto per un breve periodo di grazia
 * (cambio rapido di app), poi si chiude per non consumare batteria e rete.
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

    val client = RemoteClient(application, viewModelScope)

    private val pairingStore = PairingStore(application)
    private val atvIdentity = AtvIdentity()

    /**
     * Telecomando generale: sessione persistente con il servizio di sistema della TV (Android TV
     * Remote v2), attiva anche quando Manager TV non è in esecuzione. Richiede l'abbinamento.
     */
    val systemRemote = SystemRemoteSession(application, viewModelScope, pairingStore, atvIdentity, AtvServiceFinder(application))

    /** Apertura dell'app sulla TV, anche quando è chiusa (vedi [TvStarter]). */
    val starter = TvStarter(application, client, viewModelScope, pairingStore, atvIdentity, systemRemote)

    /**
     * Apertura di Manager TV chiesta dal riquadro del Telecomando (v1.17.0): riuscita l'apertura
     * sulla TV, anche il telefono passa al file manager. Tenuta qui e non nell'activity perché
     * l'esito può arrivare dopo una rotazione dello schermo.
     */
    private var filesAfterOpen = false

    fun openManagerOnTv() {
        filesAfterOpen = true
        starter.openOnTv()
    }

    /** Da chiamare all'esito dell'apertura: true se il telefono deve passare al file manager. */
    fun consumeFilesAfterOpen(success: Boolean): Boolean {
        val pending = filesAfterOpen
        filesAfterOpen = false
        return pending && success
    }

    private val companionPort = object : CompanionPort {
        override val connected: Boolean get() = client.connection.value is Connection.Connected
        override val playbackActive: Boolean get() = client.playback.value.active
        override val launchesApps: Boolean
            get() = (client.connection.value as? Connection.Connected)
                ?.let { AppVersions.atLeast(it.serverVersion, AppVersions.APP_LAUNCH) } == true
        override val uiCovered: Boolean get() = client.status.value?.uiCovered == true
        override fun send(message: ClientMessage): Boolean = client.send(message)
    }

    private val systemPort = object : SystemPort {
        override val availability: SystemAvailability
            get() = when (systemRemote.state.value) {
                is SystemRemoteState.Ready -> SystemAvailability.READY
                SystemRemoteState.NotPaired, is SystemRemoteState.NeedsPairing -> SystemAvailability.UNPAIRED
                else -> SystemAvailability.PAIRED
            }
        override val foregroundApp: String? get() = systemRemote.status.value.foregroundApp
        override suspend fun press(keyCode: Int): SendOutcome = systemRemote.press(keyCode)
        override suspend fun openLink(link: String): SendOutcome = systemRemote.openLink(link)
    }

    /** Instradamento dei comandi tra companion e servizio di sistema (vedi [RoutingPolicy]). */
    private val router = TvControlRouter(companionPort, systemPort, viewModelScope, onLaunchProblem = ::onLaunchProblem)
    private var lastFailureText: String? = null
    private var lastFailureAt = 0L
    private var stopJob: Job? = null
    private val logExporter = CombinedLogExporter(application, client)

    private val _exportingLogs = MutableStateFlow(false)

    /** Esportazione dei log in corso: la voce di menu resta disattivata fino alla fine. */
    val exportingLogs: StateFlow<Boolean> = _exportingLogs.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** Esiti da mostrare all'utente; sopravvivono alla ricreazione dell'activity. */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _launching = MutableStateFlow<QuickApp?>(null)

    /**
     * App di cui è in corso l'apertura sulla TV (riscontro sotto i riquadri): resta finché la TV
     * non la riporta in primo piano, oppure per [LAUNCH_FEEDBACK_MS] se la TV non lo comunica.
     */
    val launching: StateFlow<QuickApp?> = _launching.asStateFlow()
    private var launchJob: Job? = null

    init {
        // L'app TV ha appena risposto: la TV è sicuramente accesa e in rete, quindi sollecito
        // anche la sessione di sistema se era in attesa del tentativo successivo.
        viewModelScope.launch {
            client.connection.collect { if (it is Connection.Connected) systemRemote.reconnectNow() }
        }
    }

    fun onForeground() {
        stopJob?.cancel()
        stopJob = null
        client.start()
        systemRemote.start()
    }

    fun onBackground() {
        stopJob?.cancel()
        stopJob = viewModelScope.launch {
            delay(BACKGROUND_GRACE_MS)
            client.stop()
            systemRemote.stop()
        }
    }

    fun send(message: ClientMessage): Boolean = client.send(message)

    /**
     * Comando del telecomando: il router sceglie il canale e fa da ripiego. Fuori dal main
     * thread per la parte di rete; l'esito negativo diventa un messaggio (diradato, così una
     * raffica di tasti senza TV non produce una raffica di avvisi).
     */
    fun command(command: TvCommand) {
        if (command is TvCommand.LaunchApp) {
            launchApp(command)
            return
        }
        viewModelScope.launch {
            val result = router.send(command)
            if (result is CommandResult.NotSent) reportFailure(result.reason)
        }
    }

    /**
     * Apertura di un'app con riscontro visibile: «Apertura di …» finché la TV non la mostra in
     * primo piano. Un comando non consegnato chiude subito il riscontro con il motivo; un'app
     * che non compare viene segnalata dal router ([onLaunchProblem]) o, se l'ha aperta Manager
     * TV, dal toast della TV inoltrato al telefono.
     */
    private fun launchApp(command: TvCommand.LaunchApp) {
        launchJob?.cancel()
        _launching.value = command.app
        launchJob = viewModelScope.launch {
            val result = router.send(command)
            if (result is CommandResult.NotSent) {
                _launching.value = null
                reportFailure(result.reason)
                return@launch
            }
            withTimeoutOrNull(LAUNCH_FEEDBACK_MS) {
                systemRemote.status.first { it.foregroundApp == command.app.packageName }
            }
            if (_launching.value == command.app) _launching.value = null
        }
    }

    private fun onLaunchProblem(app: QuickApp) {
        val res = getApplication<Application>()
        if (_launching.value == app) _launching.value = null
        _messages.tryEmit(res.getString(R.string.remote_app_not_opened, res.getString(app.label)))
    }

    /** Il volume si può comandare da qui (per i tasti fisici del telefono sulla schermata Telecomando). */
    fun canRoute(command: TvCommand): Boolean = RoutingPolicy.routes(command, router.context()).isNotEmpty()

    private suspend fun reportFailure(reason: CommandResult.Reason) {
        val app = getApplication<Application>()
        val text = when (reason) {
            CommandResult.Reason.NOT_PAIRED -> app.getString(R.string.remote_not_paired)
            CommandResult.Reason.NEEDS_PAIRING -> app.getString(R.string.remote_needs_pairing)
            CommandResult.Reason.COMPANION_OFFLINE -> app.getString(R.string.not_connected)
            CommandResult.Reason.UNREACHABLE -> app.getString(R.string.remote_unreachable)
        }
        val now = SystemClock.elapsedRealtime()
        if (text == lastFailureText && now - lastFailureAt < FAILURE_REPEAT_MS) return
        lastFailureText = text
        lastFailureAt = now
        _messages.emit(text)
    }

    /** Salva in [destination] il pacchetto di log TV + telefono, fuori dal main thread. */
    fun exportLogs(destination: Uri) {
        if (_exportingLogs.value) return
        _exportingLogs.value = true
        val app = getApplication<Application>()
        viewModelScope.launch {
            val message = try {
                val result = withContext(Dispatchers.IO) { logExporter.exportTo(destination) }
                when (result.tvError) {
                    null -> app.getString(R.string.logs_saved_both)
                    else -> app.getString(R.string.logs_saved_phone_only, result.tvError)
                }
            } catch (e: TvLogsUnsupportedException) {
                app.getString(R.string.logs_saved_phone_only, e.message)
            } catch (e: Exception) {
                Log.e(TAG, "Esportazione dei log non riuscita", e)
                app.getString(R.string.logs_failed, e.message ?: e.javaClass.simpleName)
            } finally {
                _exportingLogs.value = false
            }
            _messages.emit(message)
        }
    }

    override fun onCleared() {
        starter.cancel()
        systemRemote.stop()
        client.stop()
        super.onCleared()
    }

    private companion object {
        const val TAG = "MainViewModel"
        const val BACKGROUND_GRACE_MS = 30_000L
        const val FAILURE_REPEAT_MS = 4_000L
        const val LAUNCH_FEEDBACK_MS = 8_000L
    }
}
