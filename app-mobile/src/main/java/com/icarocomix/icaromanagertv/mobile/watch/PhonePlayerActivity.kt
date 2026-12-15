package com.icarocomix.icaromanagertv.mobile.watch

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.icarocomix.icaromanagertv.common.player.VlcPlayer
import com.icarocomix.icaromanagertv.common.protocol.EntryKind
import com.icarocomix.icaromanagertv.common.protocol.Protocol
import com.icarocomix.icaromanagertv.common.protocol.StreamTicket
import com.icarocomix.icaromanagertv.mobile.R
import com.icarocomix.icaromanagertv.mobile.discovery.TvEndpoint
import com.icarocomix.icaromanagertv.mobile.watch.PhoneWatchSession.State
import com.icarocomix.icaromanagertv.mobile.watch.PhoneWatchSession.StreamError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Visione sul telefono di un file del disco della TV (v1.14). Il player è locale e legge il
 * flusso HTTP della TV: chiuderlo o perderlo non manda alcun comando alla TV.
 *
 * Due modi:
 * - **sincronizzato** (v1.15, «Guarda anche sul telefono» con una TV ≥ 1.15): il player segue
 *   quello della TV (posizione, play/pausa, velocità, passaggio al file successivo) secondo
 *   [TvSyncPolicy], interrogando la TV via [TvSyncClient]; play, pausa e salti dati sul telefono
 *   vanno anche alla TV, perché è un'unica visione su due schermi. Se la TV chiude il player,
 *   la visione prosegue solo sul telefono, sganciata;
 * - **indipendente** (voce dell'elenco, o TV 1.14): la TV può fermarsi o cambiare file senza che
 *   questa visione se ne accorga.
 *
 * Gira in un task proprio (manifest) per il Picture-in-Picture: ridotta a finestrella, lascia
 * libera la `MainActivity` per comandare la TV, compreso avviare o fermare la riproduzione lì.
 *
 * Ciclo di vita (v1.17.0): durante la riproduzione di un video lo schermo resta acceso; se
 * l'utente lo spegne la visione continua (si sente l'audio) grazie al servizio in primo piano
 * [WatchPlaybackService], con Pausa/Chiudi nella notifica. Uscendo dall'app senza finestrella e
 * con lo schermo acceso metto invece in pausa (niente audio nascosto). Chiusura della
 * finestrella PiP, Indietro, «Chiudi» o Chiudi nella notifica → fine della visione.
 */
@OptIn(UnstableApi::class)
class PhonePlayerActivity : AppCompatActivity() {

    private lateinit var playerView: PlayerView
    private lateinit var topBar: View
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var retryingView: TextView
    private lateinit var errorPanel: View
    private lateinit var errorText: TextView
    private lateinit var errorRetry: Button

    private var session: PhoneWatchSession? = null
    private var player: Player? = null

    /**
     * Motore in uso: ExoPlayer, o libVLC ([VlcPlayer]) per i formati che il telefono non
     * decodifica. [vlcToken]: gettone del file per cui ExoPlayer ha già fallito, che resta su
     * libVLC anche nei ritentativi.
     */
    private var usingVlc = false
    private var vlcToken: String? = null
    private var retryJob: Job? = null
    private var tickJob: Job? = null
    private var videoAspect: Rational? = null

    // ---- Visione sincronizzata (v1.15)
    private var syncMode = false

    /**
     * Controlli sul formato del file corrente (v1.15.2): tracce già esaminate, primo fotogramma
     * disegnato e riproduzione effettiva trascorsa senza fotogrammi.
     */
    private var tracksChecked = false
    private var firstFrameRendered = false
    private var playingWithoutFrameMs = 0L
    private var syncJob: Job? = null

    /**
     * Pausa decisa da me perché l'utente è uscito dall'app (schermo acceso, niente finestrella):
     * finché dura la sincronizzazione non deve riprendere la riproduzione seguendo la TV.
     */
    private var pausedInBackground = false
    private val syncPolicy = TvSyncPolicy()
    private val syncClient = TvSyncClient()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_phone_player)
        playerView = findViewById(R.id.watch_player)
        topBar = findViewById(R.id.watch_top_bar)
        titleView = findViewById(R.id.watch_title)
        subtitleView = findViewById(R.id.watch_subtitle)
        retryingView = findViewById(R.id.watch_retrying)
        errorPanel = findViewById(R.id.watch_error)
        errorText = findViewById(R.id.watch_error_text)
        errorRetry = findViewById(R.id.watch_error_retry)

        findViewById<ImageButton>(R.id.watch_close).setOnClickListener { stopViewing() }
        findViewById<Button>(R.id.watch_error_close).setOnClickListener { stopViewing() }
        findViewById<ImageButton>(R.id.watch_pip).setOnClickListener { enterPip() }
        errorRetry.setOnClickListener { retryByUser() }
        // La barra superiore segue i controlli del player: compaiono e spariscono insieme.
        playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                if (!isInPipMode()) topBar.visibility = visibility
            },
        )
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = stopViewing()
            },
        )
        hideSystemBars()

        // Seguo la TV se cambia indirizzo (DHCP, riavvio del router): se sto ritentando riparto
        // subito con il nuovo indirizzo invece di attendere il tentativo successivo.
        lifecycleScope.launch {
            KnownTvs.latest.collect { endpoint ->
                val s = session ?: return@collect
                if (s.onTvEndpoint(endpoint) && s.state is State.Retrying) {
                    Log.i(TAG, "TV raggiungibile a un nuovo indirizzo: ${s.tv.host}:${s.tv.port}, riprovo subito")
                    retryJob?.cancel()
                    s.onRetryStarted()
                    startPlayback()
                }
            }
        }

        // Comandi della notifica: arrivano anche con lo schermo spento, quando l'activity è
        // ferma ma viva (il servizio in primo piano tiene vivo il processo).
        lifecycleScope.launch {
            WatchPlayback.commands.collect { command ->
                when (command) {
                    WatchPlayback.Command.TOGGLE -> togglePlayback()
                    WatchPlayback.Command.STOP -> stopViewing()
                }
            }
        }

        if (!handleIntent(intent)) finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Nuovo file mentre questa visione è aperta (anche in PiP): lo sostituisco.
        handleIntent(intent)
    }

    /** Legge gettone e TV dall'intent e avvia la visione; false se l'intent non è valido. */
    private fun handleIntent(intent: Intent): Boolean {
        // Tocco sulla notifica: riporto in vista la visione in corso, senza riavviarla. Con
        // l'activity ricreata da zero non c'è più nulla da mostrare.
        if (intent.action == ACTION_SHOW) return session != null
        val ticket = intent.getStringExtra(EXTRA_TICKET)?.let(StreamTicket::decode)
        val tv = readTv(intent)
        if (ticket == null || tv == null) {
            Log.w(TAG, "Intent della visione sul telefono non valido")
            Toast.makeText(this, R.string.watch_err_invalid, Toast.LENGTH_LONG).show()
            return false
        }
        retryJob?.cancel()
        syncMode = intent.getBooleanExtra(EXTRA_SYNC, false)
        // Aggancio alla TV: parto un poco più avanti della sua posizione, per compensare il
        // tempo di caricamento del telefono (l'anticipo si affina con i salti successivi).
        val start = if (syncMode) ticket.copy(startMs = ticket.startMs + syncPolicy.seekLeadMs) else ticket
        val s = session
        if (s == null) session = PhoneWatchSession(start, tv) else s.replace(start, tv)
        if (syncMode) syncPolicy.onFileChanged(SystemClock.elapsedRealtime())
        // Una visione nuova azzera l'aspetto della finestrella: lo ricalcolo dal video.
        videoAspect = null
        Log.i(TAG, "Visione sul telefono di «${ticket.name}» da ${tv.name} (${tv.host}:${tv.port}), da ${start.startMs} ms, sincronizzata: $syncMode")
        showTitles(ticket, tv)
        // Audio: niente video da guardare, i controlli restano sempre visibili.
        val audio = ticket.kind == EntryKind.AUDIO
        playerView.controllerShowTimeoutMs = if (audio) 0 else CONTROLLER_TIMEOUT_MS
        playerView.controllerHideOnTouch = !audio
        player?.setPlaybackSpeed(1f)
        startPlayback()
        if (syncMode) startSyncLoop() else stopSyncLoop()
        return true
    }

    private fun showTitles(ticket: StreamTicket, tv: TvEndpoint) {
        titleView.text = ticket.name
        subtitleView.text = getString(if (syncMode) R.string.watch_subtitle_sync else R.string.watch_subtitle, tv.name)
    }

    // ------------------------------------------------------------------ player

    /** Player del motore richiesto: riuso quello attivo se è dello stesso tipo. */
    private fun ensurePlayer(vlc: Boolean): Player {
        player?.let { current ->
            if (usingVlc == vlc) return current
            releaseEngine()
        }
        val p = if (vlc) VlcPlayer(this) else createExoPlayer()
        usingVlc = vlc
        p.addListener(listener)
        // I controlli a schermo passano dall'involucro: nel modo sincronizzato inoltra alla TV.
        playerView.player = SyncControls(p)
        player = p
        startTicking()
        Log.i(TAG, "Player del telefono: ${if (vlc) "libVLC" else "ExoPlayer"}")
        return p
    }

    /** Rilascia il solo player (cambio di motore): sessione, sincronizzazione e attese restano. */
    private fun releaseEngine() {
        player?.let { p ->
            p.removeListener(listener)
            playerView.player = null
            p.release()
        }
        player = null
    }

    /**
     * ExoPlayer non sa riprodurre il file sul telefono: riparto con libVLC dalla posizione
     * raggiunta. Se era già libVLC, il formato non è riproducibile: lo dico all'utente.
     */
    private fun switchToVlc(messageIfFailed: Int) {
        val s = session ?: return
        if (usingVlc) {
            failUnsupported(messageIfFailed)
            return
        }
        player?.let { s.updatePosition(it.currentPosition) }
        Log.w(TAG, "Formato di «${s.ticket.name}» non riproducibile con ExoPlayer: passo a libVLC")
        vlcToken = s.ticket.token
        Toast.makeText(this, R.string.watch_switch_vlc, Toast.LENGTH_SHORT).show()
        startPlayback()
    }

    private fun createExoPlayer(): ExoPlayer {
        // Timeout ampi: la TV legge da USB e il Wi-Fi può avere picchi; i ritentativi a livello
        // di caricamento li fa già ExoPlayer, quelli a livello di sessione li decido io.
        val http = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
            .setReadTimeoutMs(READ_TIMEOUT_MS)
            .setAllowCrossProtocolRedirects(false)
            .setUserAgent("ManagerTV-Remote")
        val p = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(http))
            .setHandleAudioBecomingNoisy(true)
            .build()
        return p
    }

    /** (Ri)avvia il flusso dalla posizione della sessione, con l'indirizzo attuale della TV. */
    private fun startPlayback() {
        val s = session ?: return
        // AVI, WMV, RealMedia…: subito libVLC; per gli altri formati libVLC solo dopo che
        // ExoPlayer ha fallito su questo file.
        val p = ensurePlayer(vlc = vlcToken == s.ticket.token || VlcPlayer.prefersVlc(s.ticket.name))
        hideProblems()
        val item = MediaItem.Builder()
            .setUri(s.streamUrl())
            .setMediaMetadata(MediaMetadata.Builder().setTitle(s.ticket.name).build())
            .build()
        tracksChecked = false
        firstFrameRendered = false
        playingWithoutFrameMs = 0
        p.setMediaItem(item, s.positionMs)
        p.prepare()
        p.playWhenReady = true
        publishPlayback()
    }

    /**
     * Stato per il servizio in primo piano (notifica e lock). «In riproduzione» anche durante
     * caricamento e ritentativi: i lock servono proprio perché la rete regga a schermo spento.
     */
    private fun publishPlayback() {
        val s = session
        val p = player
        val info = if (s == null || s.state == State.Stopped) {
            null
        } else {
            val loading = p != null && p.playbackState != Player.STATE_IDLE
            WatchPlayback.Info(s.ticket.name, p?.playWhenReady == true && (loading || s.state is State.Retrying))
        }
        WatchPlayback.publish(this, info)
    }

    /** Pausa/Riprendi dalla notifica: come i controlli a schermo, quindi vale anche per la TV se sincronizzata. */
    private fun togglePlayback() {
        val controls = playerView.player ?: return
        if (controls.playWhenReady) {
            controls.pause()
        } else {
            pausedInBackground = false
            controls.play()
        }
    }

    private fun startTicking() {
        tickJob?.cancel()
        tickJob = lifecycleScope.launch {
            while (isActive) {
                player?.let { p ->
                    session?.updatePosition(p.currentPosition)
                    checkFirstFrame(p)
                }
                delay(TICK_MS)
            }
        }
    }

    private val listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Cuffie scollegate: pausa decisa dal telefono, che nel modo sincronizzato vale per
            // la visione intera (altrimenti il giro successivo la annullerebbe riprendendo).
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
                sendSyncCommand(Protocol.CMD_PAUSE)
            }
            publishPlayback()
        }

        override fun onPlaybackStateChanged(playbackState: Int) = publishPlayback()

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val p = player ?: return
            if (isPlaying) {
                session?.onPlaying(p.currentPosition)
                hideProblems()
            }
            // Video in riproduzione: lo schermo non va in standby (in pausa sì, come ogni player).
            playerView.keepScreenOn = isPlaying && session?.ticket?.kind == EntryKind.VIDEO
            updatePipParams()
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (tracksChecked || tracks.isEmpty) return
            tracksChecked = true
            val kind = session?.ticket?.kind ?: return
            // ExoPlayer scarta in silenzio le tracce che il telefono non sa decodificare e
            // l'estrattore quelle di codec che non riconosce (AVI con DivX 3, MJPEG…): senza
            // questi controlli il telefono mostrava uno schermo nero, o un video muto, senza
            // alcuna spiegazione.
            val videoUsable = tracks.containsType(C.TRACK_TYPE_VIDEO) && tracks.isTypeSupported(C.TRACK_TYPE_VIDEO)
            val audioLost = tracks.containsType(C.TRACK_TYPE_AUDIO) && !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO)
            Log.i(TAG, "Tracce di «${session?.ticket?.name}»: video utilizzabile=$videoUsable, audio non decodificabile=$audioLost")
            when {
                kind == EntryKind.VIDEO && !videoUsable -> switchToVlc(R.string.watch_err_video_unsupported)
                kind == EntryKind.AUDIO && audioLost -> switchToVlc(R.string.watch_err_audio_unsupported)
                audioLost -> switchToVlc(R.string.watch_err_audio_unsupported)
            }
        }

        override fun onRenderedFirstFrame() {
            firstFrameRendered = true
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                val w = (videoSize.width * videoSize.pixelWidthHeightRatio).toInt().coerceAtLeast(1)
                videoAspect = clampAspect(Rational(w, videoSize.height))
                updatePipParams()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val s = session ?: return
            player?.let { s.updatePosition(it.currentPosition) }
            val httpStatus = generateSequence(error.cause) { it.cause }
                .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                .firstOrNull()?.responseCode
            val kind = PhoneWatchSession.classify(error.errorCode, httpStatus)
            if (kind == StreamError.UNSUPPORTED && !usingVlc) {
                Log.w(TAG, "Errore di formato con ExoPlayer (${error.errorCodeName})", error)
                switchToVlc(R.string.watch_err_unsupported)
                return
            }
            Log.w(TAG, "Errore della visione sul telefono (${error.errorCodeName}, HTTP ${httpStatus ?: "-"}) → $kind", error)
            when (val state = s.onError(kind)) {
                is State.Retrying -> scheduleRetry(state)
                is State.Failed -> showFailure(state)
                else -> Unit
            }
        }
    }

    /**
     * Video che avanza senza immagini: il decoder del telefono accetta il formato ma non produce
     * fotogrammi (tipico degli AVI MPEG-4 ASP). Dopo [FIRST_FRAME_TIMEOUT_MS] di riproduzione
     * effettiva, con l'activity visibile, lo dichiaro non supportato invece di lasciare il nero.
     */
    private fun checkFirstFrame(p: Player) {
        val s = session ?: return
        if (firstFrameRendered || s.state != State.Active || s.ticket.kind != EntryKind.VIDEO) return
        if (!p.isPlaying || !p.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        playingWithoutFrameMs += TICK_MS
        if (playingWithoutFrameMs < FIRST_FRAME_TIMEOUT_MS) return
        Log.w(TAG, "Nessun fotogramma di «${s.ticket.name}» dopo $playingWithoutFrameMs ms di riproduzione")
        switchToVlc(R.string.watch_err_video_unsupported)
    }

    /** Formato non riproducibile sul telefono: fermo il player locale e lo spiego. La TV non cambia. */
    private fun failUnsupported(messageRes: Int) {
        val s = session ?: return
        player?.let { p ->
            s.updatePosition(p.currentPosition)
            p.stop()
        }
        val state = s.onError(StreamError.UNSUPPORTED) as? State.Failed ?: return
        showFailure(state, messageRes)
    }

    private fun scheduleRetry(state: State.Retrying) {
        retryJob?.cancel()
        // Il player è fermo ma la visione no: tengo i lock durante l'attesa del tentativo.
        publishPlayback()
        retryingView.text = getString(R.string.watch_retrying, state.attempt, PhoneWatchSession.RetryPolicy().maxAttempts)
        retryingView.visibility = View.VISIBLE
        errorPanel.visibility = View.GONE
        retryJob = lifecycleScope.launch {
            delay(state.delayMs)
            val s = session ?: return@launch
            // Indirizzo più recente della stessa TV, se nel frattempo è cambiato.
            s.onTvEndpoint(KnownTvs.latest.value)
            s.onRetryStarted()
            startPlayback()
        }
    }

    private fun retryByUser() {
        val s = session ?: return
        s.onTvEndpoint(KnownTvs.latest.value)
        if (s.retryNow()) startPlayback()
    }

    private fun showFailure(state: State.Failed, messageRes: Int? = null) {
        retryJob?.cancel()
        publishPlayback()
        retryingView.visibility = View.GONE
        errorText.setText(
            messageRes ?: when (state.reason) {
                StreamError.NETWORK -> R.string.watch_err_network
                StreamError.SERVER -> R.string.watch_err_server
                StreamError.GONE -> R.string.watch_err_gone
                StreamError.FORBIDDEN -> R.string.watch_err_forbidden
                StreamError.UNSUPPORTED -> R.string.watch_err_unsupported
            },
        )
        errorRetry.visibility = if (state.retryable) View.VISIBLE else View.GONE
        errorPanel.visibility = View.VISIBLE
        topBar.visibility = View.VISIBLE
    }

    private fun hideProblems() {
        retryingView.visibility = View.GONE
        errorPanel.visibility = View.GONE
    }

    // ------------------------------------------------------------------ sincronizzazione

    /**
     * Ciclo di sincronizzazione: attivo per tutta la visione, anche a schermo spento (v1.17.0:
     * l'audio continua e deve seguire pause e salti della TV). Con la pausa per uscita dall'app
     * ([pausedInBackground]) i giri non agiscono; al ritorno il primo giro riallinea il telefono.
     */
    private fun startSyncLoop() {
        if (syncJob?.isActive == true) return
        syncJob = lifecycleScope.launch {
            while (isActive && syncMode) {
                if (!pausedInBackground) syncOnce()
                delay(SYNC_INTERVAL_MS)
            }
        }
    }

    private fun stopSyncLoop() {
        syncJob?.cancel()
        syncJob = null
    }

    private suspend fun syncOnce() {
        val s = session ?: return
        // Durante ritentativi ed errori decide la sessione del flusso, non la TV.
        if (s.state != State.Active) return
        val tv = s.tv
        val sample = withContext(Dispatchers.IO) { runCatching { syncClient.fetch(tv) } }.getOrElse { e ->
            // Un giro perso non è un problema: il telefono continua e riprova tra poco.
            Log.d(TAG, "Stato della TV non letto: ${e.message}")
            return
        }
        if (!syncMode || session !== s || s.state != State.Active) return
        val snap = sample.snapshot
        val tvTicket = snap.ticket
        if (!snap.active || tvTicket == null) {
            detachFromTv()
            return
        }
        val p = player ?: return
        val now = SystemClock.elapsedRealtime()
        // Posizione della TV riportata a ora: metà dell'andata e ritorno più il tempo trascorso
        // dalla ricezione, solo se la sua posizione sta avanzando.
        val tvPos = if (snap.advancing) {
            snap.positionMs + ((sample.rttMs / 2 + (now - sample.receivedAtMs)) * snap.speed).toLong()
        } else {
            snap.positionMs
        }
        if (tvTicket.token != s.ticket.token) {
            Log.i(TAG, "La TV è passata a «${tvTicket.name}»: la seguo")
            s.replace(tvTicket.copy(startMs = tvPos + (syncPolicy.seekLeadMs * snap.speed).toLong()), s.tv)
            syncPolicy.onFileChanged(now)
            videoAspect = null
            showTitles(tvTicket, s.tv)
            p.setPlaybackSpeed(1f)
            startPlayback()
            return
        }
        val action = syncPolicy.decide(
            TvSyncPolicy.Observation(
                nowMs = now,
                tvPositionMs = tvPos,
                tvAdvancing = snap.advancing,
                tvSpeed = snap.speed,
                phonePositionMs = p.currentPosition,
                phoneReady = p.playbackState == Player.STATE_READY,
                rttMs = sample.rttMs,
            ),
        ) ?: return
        action.seekToMs?.let { target ->
            Log.i(TAG, "Riallineo alla TV: ${p.currentPosition} → $target ms (TV $tvPos, rtt ${sample.rttMs} ms)")
            p.seekTo(target)
        }
        if (kotlin.math.abs(p.playbackParameters.speed - action.speed) > SPEED_EPSILON) p.setPlaybackSpeed(action.speed)
        if (p.playWhenReady != action.play) p.playWhenReady = action.play
    }

    /** La TV ha chiuso il player: la visione resta sul telefono, ormai indipendente. */
    private fun detachFromTv() {
        Log.i(TAG, "La TV non riproduce più: la visione prosegue solo sul telefono")
        syncMode = false
        stopSyncLoop()
        player?.setPlaybackSpeed(1f)
        session?.let { showTitles(it.ticket, it.tv) }
        Toast.makeText(this, R.string.watch_sync_detached, Toast.LENGTH_LONG).show()
    }

    /** Comando dato sul telefono nel modo sincronizzato: lo inoltro alla TV sul file in comune. */
    private fun sendSyncCommand(command: String, positionMs: Long? = null) {
        if (!syncMode) return
        val s = session ?: return
        syncPolicy.onLocalCommand(SystemClock.elapsedRealtime(), seeked = command == Protocol.CMD_SEEK)
        val tv = s.tv
        val token = s.ticket.token
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { syncClient.command(tv, token, command, positionMs) }
            when (result) {
                TvSyncClient.CommandResult.DONE -> Unit
                // La TV è passata a un altro file: il giro successivo porta il telefono lì.
                TvSyncClient.CommandResult.STALE -> Log.i(TAG, "Comando $command superato: la TV riproduce un altro file")
                TvSyncClient.CommandResult.FAILED -> {
                    Log.w(TAG, "Comando $command non consegnato alla TV")
                    Toast.makeText(this@PhonePlayerActivity, R.string.watch_sync_cmd_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /**
     * Involucro del player per i controlli a schermo: esegue il comando sul telefono e, nel modo
     * sincronizzato, lo inoltra alla TV. Le correzioni della sincronizzazione agiscono invece
     * direttamente sul player, senza passare da qui (niente rimbalzi verso la TV).
     */
    private inner class SyncControls(private val exo: Player) : ForwardingPlayer(exo) {
        override fun play() {
            super.play()
            sendSyncCommand(Protocol.CMD_PLAY)
        }

        override fun pause() {
            super.pause()
            sendSyncCommand(Protocol.CMD_PAUSE)
        }

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            super.setPlayWhenReady(playWhenReady)
            sendSyncCommand(if (playWhenReady) Protocol.CMD_PLAY else Protocol.CMD_PAUSE)
        }

        override fun seekTo(positionMs: Long) {
            super.seekTo(positionMs)
            sendSyncCommand(Protocol.CMD_SEEK, positionMs)
        }

        override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
            super.seekTo(mediaItemIndex, positionMs)
            sendSyncCommand(Protocol.CMD_SEEK, positionMs)
        }

        // Avanti/indietro rapidi: li converto in un salto assoluto, lo stesso per i due schermi.
        override fun seekBack() = seekTo((exo.currentPosition - exo.seekBackIncrement).coerceAtLeast(0))

        override fun seekForward() {
            val target = exo.currentPosition + exo.seekForwardIncrement
            val duration = exo.duration
            seekTo(if (duration > 0) target.coerceAtMost(duration) else target)
        }
    }

    /** Fine della visione sul telefono: solo locale, la TV continua per conto suo. */
    private fun stopViewing() {
        Log.i(TAG, "Visione sul telefono chiusa dall'utente")
        stopSyncLoop()
        session?.stop()
        releasePlayer()
        finishAndRemoveTask()
    }

    private fun releasePlayer() {
        WatchPlayback.publish(this, null)
        playerView.keepScreenOn = false
        retryJob?.cancel()
        stopSyncLoop()
        tickJob?.cancel()
        player?.let { p ->
            p.removeListener(listener)
            playerView.player = null
            p.release()
        }
        player = null
    }

    // ------------------------------------------------------------------ PiP e ciclo di vita

    private fun isInPipMode(): Boolean = isInPictureInPictureMode

    private fun pipParams(): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
        videoAspect?.let(builder::setAspectRatio)
        // Android 12+: con un video in riproduzione la finestrella si apre da sola uscendo.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setAutoEnterEnabled(player?.isPlaying == true)
        return builder.build()
    }

    private fun updatePipParams() {
        if (!packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        try {
            setPictureInPictureParams(pipParams())
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Parametri PiP rifiutati", e)
        }
    }

    private fun enterPip() {
        if (!packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            Toast.makeText(this, R.string.watch_pip_unsupported, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            enterPictureInPictureMode(pipParams())
        } catch (e: IllegalStateException) {
            Log.w(TAG, "PiP non disponibile", e)
            Toast.makeText(this, R.string.watch_pip_unsupported, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 8–11: l'ingresso automatico va chiesto qui, quando l'utente esce con Home.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && player?.isPlaying == true) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            playerView.hideController()
            playerView.useController = false
            topBar.visibility = View.GONE
        } else {
            playerView.useController = true
            // Finestrella chiusa con la X: l'activity resta ferma in background, la visione finisce.
            if (lifecycle.currentState == Lifecycle.State.CREATED) {
                stopViewing()
            } else {
                hideSystemBars()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Di nuovo visibile dopo una pausa per uscita dall'app: nel modo sincronizzato il giro
        // successivo riallinea il telefono alla TV e riprende se la TV riproduce.
        pausedInBackground = false
    }

    override fun onStop() {
        super.onStop()
        if (isInPipMode()) return
        // Schermo spento (tasto di accensione o spegnimento automatico): la visione continua e si
        // sente l'audio, come chiesto per l'ascolto in tasca; il servizio tiene vivi CPU e Wi-Fi.
        if (!getSystemService(PowerManager::class.java).isInteractive) {
            Log.i(TAG, "Schermo spento: la visione continua in audio")
            return
        }
        // Uscita dall'app senza finestrella: pausa solo locale (non inoltrata alla TV), la
        // visione resta pronta a riprendere.
        if (player?.playWhenReady == true) {
            pausedInBackground = true
            player?.pause()
        }
    }

    override fun onDestroy() {
        releasePlayer()
        super.onDestroy()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    companion object {
        private const val TAG = "PhonePlayer"

        /** Riporta in vista la visione in corso (tocco sulla notifica del servizio). */
        private const val ACTION_SHOW = "com.icarocomix.icaromanagertv.mobile.watch.SHOW"

        private const val EXTRA_TICKET = "ticket"
        private const val EXTRA_TV_ID = "tv_id"
        private const val EXTRA_TV_NAME = "tv_name"
        private const val EXTRA_TV_HOST = "tv_host"
        private const val EXTRA_TV_PORT = "tv_port"

        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val READ_TIMEOUT_MS = 20_000
        private const val CONTROLLER_TIMEOUT_MS = 3_000
        private const val TICK_MS = 1_000L

        /** Riproduzione effettiva senza alcun fotogramma oltre la quale il decoder è inadatto. */
        private const val FIRST_FRAME_TIMEOUT_MS = 8_000L
        private const val EXTRA_SYNC = "sync"

        /** Intervallo tra due letture dello stato della TV nella visione sincronizzata. */
        private const val SYNC_INTERVAL_MS = 1_000L
        private const val SPEED_EPSILON = 0.001f

        /** Limiti di Android per l'aspetto della finestrella PiP. */
        private val MIN_ASPECT = Rational(100, 239)
        private val MAX_ASPECT = Rational(239, 100)

        /** [synced]: la visione segue il player della TV (v1.15, richiede una TV ≥ 1.15). */
        fun intent(context: Context, ticket: StreamTicket, tv: TvEndpoint, synced: Boolean = false): Intent =
            Intent(context, PhonePlayerActivity::class.java)
                .putExtra(EXTRA_TICKET, ticket.encode())
                .putExtra(EXTRA_SYNC, synced)
                .putExtra(EXTRA_TV_ID, tv.id)
                .putExtra(EXTRA_TV_NAME, tv.name)
                .putExtra(EXTRA_TV_HOST, tv.host)
                .putExtra(EXTRA_TV_PORT, tv.port)

        fun showIntent(context: Context): Intent =
            Intent(context, PhonePlayerActivity::class.java).setAction(ACTION_SHOW)

        private fun readTv(intent: Intent): TvEndpoint? {
            val id = intent.getStringExtra(EXTRA_TV_ID) ?: return null
            val host = intent.getStringExtra(EXTRA_TV_HOST) ?: return null
            val port = intent.getIntExtra(EXTRA_TV_PORT, 0).takeIf { it in 1..65535 } ?: return null
            return TvEndpoint(id, intent.getStringExtra(EXTRA_TV_NAME) ?: host, host, port)
        }

        private fun clampAspect(r: Rational): Rational = when {
            r.toFloat() < MIN_ASPECT.toFloat() -> MIN_ASPECT
            r.toFloat() > MAX_ASPECT.toFloat() -> MAX_ASPECT
            else -> r
        }
    }
}
