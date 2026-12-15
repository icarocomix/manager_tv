package com.icarocomix.icaromanagertv.common.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.util.Locale
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IVLCVout

/**
 * Motore di riproduzione di riserva basato su libVLC, esposto come [Player] di Media3.
 *
 * ExoPlayer usa i decoder della piattaforma: sulle TV e sui telefoni mancano spesso DivX 3,
 * MPEG-4 ASP (Xvid/DivX 5 con B-frame), MJPEG, WMV, RealVideo, audio DTS/AC3. libVLC decodifica in
 * software quasi tutto, e usa comunque i decoder hardware (MediaCodec) quando ci sono. Esporlo
 * come `Player` permette di riusare senza modifiche PlayerView (controlli, superficie, aspetto),
 * MediaSession e la logica dell'app (ripresa, playlist, sincronizzazione con il telefono).
 *
 * Copertura dell'interfaccia: playlist con passaggio automatico (o pausa a fine file con
 * [pauseAtEndOfMediaItems], come ExoPlayer), play/pausa, salti, velocità, superficie video
 * (SurfaceView, TextureView, Surface), primo fotogramma, dimensione del video, errori. Tracce e
 * selezione dei sottotitoli non sono esposte (Tracks vuote): libVLC mostra da solo la traccia di
 * sottotitoli predefinita del file.
 *
 * Sorgenti: `file://`, `content://` (aperto con un descrittore, così funziona anche con gli
 * alberi SAF), `http(s)://` (flusso della TV verso il telefono). Va usato sul main thread.
 */
@UnstableApi
class VlcPlayer(context: Context) : SimpleBasePlayer(Looper.getMainLooper()) {

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val libVlc = LibVLC(app, VLC_OPTIONS)
    private val mp = MediaPlayer(libVlc)

    /** Fine di ogni file: pausa invece del passaggio al successivo (come ExoPlayer). */
    var pauseAtEndOfMediaItems = false

    // Stato pubblicato da getState(), aggiornato dagli handler e dagli eventi di libVLC.
    private var items: List<MediaItem> = emptyList()
    private var index = 0
    private var playWhenReady = false
    private var playWhenReadyReason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
    private var playbackState = Player.STATE_IDLE
    private var error: PlaybackException? = null
    private var durationMs = C.TIME_UNSET
    private var videoSize = VideoSize.UNKNOWN
    private var speed = 1f
    private var firstFrame = false
    private var discontinuity: Int? = null

    /** Media caricato nel player di libVLC (false prima di prepare e dopo stop/errore/fine). */
    private var loaded = false

    /** libVLC ha finito il file corrente: un nuovo play ricarica (o passa al successivo). */
    private var ended = false

    /** File aperto davvero (primo Playing/Paused): prima libVLC ignora i salti. */
    private var opened = false

    /** Posizione da mostrare finché libVLC non riporta il tempo reale dopo un caricamento o un salto. */
    private var pendingPositionMs = 0L
    private var pendingSince = 0L

    /** Descrittore del file aperto per un `content://`: chiuso al cambio di file. */
    private var openFd: ParcelFileDescriptor? = null

    // Uscita video.
    private var videoOutput: Any? = null
    private var surfaceView: SurfaceView? = null
    private var waitingForOutput = false
    private val sizeListener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
        if (v.width > 0 && v.height > 0) mp.vlcVout.setWindowSize(v.width, v.height)
    }

    /**
     * Superficie della SurfaceView distrutta e ricreata (schermo spento e riacceso, app in
     * background e ritorno): alla distruzione libVLC scollega da sé l'uscita video e non la
     * ricollega più, mentre PlayerView non ripassa la vista al player perché per lei non è
     * cambiata. Senza questo si sentiva solo l'audio su schermo nero. La ricollego io, dopo che
     * la superficie nuova è pronta.
     */
    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            main.post(::reattachRecreatedSurface)
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

        override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
    }
    private val layoutListener = IVLCVout.OnNewVideoLayoutListener { _, width, height, visibleWidth, visibleHeight, sarNum, sarDen ->
        val w = if (visibleWidth > 0) visibleWidth else width
        val h = if (visibleHeight > 0) visibleHeight else height
        if (w > 0 && h > 0) {
            val sar = if (sarNum > 0 && sarDen > 0) sarNum.toFloat() / sarDen else 1f
            videoSize = VideoSize(w, h, sar)
            invalidateState()
        }
    }
    private val startWithoutOutput = Runnable {
        // Nessuna superficie arrivata (contenuto solo audio o vista non ancora collegata):
        // parto comunque; la superficie collegata dopo riattiva il video (vedi attachOutput).
        if (waitingForOutput) {
            waitingForOutput = false
            mp.play()
        }
    }

    init {
        mp.setEventListener { event -> if (Looper.myLooper() == Looper.getMainLooper()) onVlcEvent(event) else main.post { onVlcEvent(event) } }
        mp.videoScale = MediaPlayer.ScaleType.SURFACE_BEST_FIT
    }

    // ------------------------------------------------------------------ stato

    override fun getState(): State {
        val playlist = items.mapIndexed { i, item ->
            MediaItemData.Builder(i.toLong() to item.mediaId)
                .setMediaItem(item)
                .setIsSeekable(true)
                .setDurationUs(if (i == index && durationMs != C.TIME_UNSET) durationMs * 1000 else C.TIME_UNSET)
                .build()
        }
        val builder = State.Builder()
            .setAvailableCommands(COMMANDS)
            .setPlaylist(playlist)
            .setPlayWhenReady(playWhenReady, playWhenReadyReason)
            .setPlaybackState(if (items.isEmpty() && playbackState != Player.STATE_IDLE) Player.STATE_ENDED else playbackState)
            .setPlayerError(error)
            .setPlaybackParameters(PlaybackParameters(speed))
            .setVideoSize(videoSize)
            .setNewlyRenderedFirstFrame(firstFrame.also { firstFrame = false })
            .setSeekBackIncrementMs(SEEK_BACK_MS)
            .setSeekForwardIncrementMs(SEEK_FORWARD_MS)
            .setContentPositionMs { currentPositionMs() }
            .setContentBufferedPositionMs { currentPositionMs() }
        if (items.isNotEmpty()) builder.setCurrentMediaItemIndex(index.coerceIn(0, items.lastIndex))
        discontinuity?.let { reason ->
            builder.setPositionDiscontinuity(reason, currentPositionMs())
            discontinuity = null
        }
        return builder.build()
    }

    private fun currentPositionMs(): Long {
        if (!loaded) return pendingPositionMs
        if (ended) return if (durationMs != C.TIME_UNSET) durationMs else pendingPositionMs
        val time = mp.time
        // Dopo un caricamento o un salto libVLC riporta per un attimo il tempo precedente.
        if (pendingSince != 0L) {
            val settled = time >= 0 && kotlin.math.abs(time - pendingPositionMs) < SEEK_SETTLE_TOLERANCE_MS
            if (settled || SystemClock.elapsedRealtime() - pendingSince > SEEK_SETTLE_TIMEOUT_MS) pendingSince = 0 else return pendingPositionMs
        }
        return time.coerceAtLeast(0)
    }

    // ------------------------------------------------------------------ comandi

    override fun handleSetMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        unload()
        items = mediaItems.toList()
        index = if (startIndex == C.INDEX_UNSET) 0 else startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        pendingPositionMs = if (startPositionMs == C.TIME_UNSET) 0 else startPositionMs.coerceAtLeast(0)
        durationMs = C.TIME_UNSET
        if (playbackState != Player.STATE_IDLE) load(index, pendingPositionMs)
        return done()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        error = null
        if (items.isEmpty()) {
            playbackState = Player.STATE_ENDED
            return done()
        }
        load(index, pendingPositionMs)
        return done()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        this.playWhenReady = playWhenReady
        playWhenReadyReason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
        when {
            !loaded -> Unit
            playWhenReady && ended -> {
                // Play a fine file (pausa a fine file o fine della playlist): come ExoPlayer,
                // passo al successivo se c'è, altrimenti riparto dal punto attuale (fine).
                if (index < items.lastIndex) advanceTo(index + 1) else load(index, pendingPositionMs)
            }
            playWhenReady -> if (waitingForOutput) Unit else mp.play()
            else -> mp.pause()
        }
        return done()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val target = if (positionMs == C.TIME_UNSET) 0 else positionMs.coerceAtLeast(0)
        val targetIndex = if (mediaItemIndex == C.INDEX_UNSET) index else mediaItemIndex
        if (targetIndex !in items.indices) return done()
        if (targetIndex != index || !loaded || ended || !opened) {
            if (targetIndex != index) durationMs = C.TIME_UNSET
            index = targetIndex
            pendingPositionMs = target
            if (playbackState != Player.STATE_IDLE) load(index, target)
        } else {
            pendingPositionMs = target
            pendingSince = SystemClock.elapsedRealtime()
            mp.setTime(target, false)
        }
        return done()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        speed = playbackParameters.speed
        mp.rate = speed
        return done()
    }

    override fun handleStop(): ListenableFuture<*> {
        pendingPositionMs = currentPositionMs()
        unload()
        playbackState = Player.STATE_IDLE
        return done()
    }

    override fun handleRelease(): ListenableFuture<*> {
        main.removeCallbacks(startWithoutOutput)
        detachOutput()
        unload()
        mp.setEventListener(null)
        mp.release()
        libVlc.release()
        return done()
    }

    override fun handleSetVideoOutput(videoOutput: Any): ListenableFuture<*> {
        if (videoOutput === this.videoOutput) return done()
        detachOutput()
        this.videoOutput = videoOutput
        attachOutput(videoOutput)
        return done()
    }

    override fun handleClearVideoOutput(videoOutput: Any?): ListenableFuture<*> {
        if (videoOutput == null || videoOutput === this.videoOutput) {
            detachOutput()
            this.videoOutput = null
        }
        return done()
    }

    // ------------------------------------------------------------------ superficie

    private fun attachOutput(output: Any) {
        val vout = mp.vlcVout
        when (output) {
            is SurfaceView -> {
                vout.setVideoView(output)
                surfaceView = output
                output.addOnLayoutChangeListener(sizeListener)
                output.holder.addCallback(surfaceCallback)
            }
            is TextureView -> vout.setVideoView(output)
            is SurfaceHolder -> vout.setVideoSurface(output.surface, output)
            is Surface -> vout.setVideoSurface(output, null)
            else -> {
                Log.w(TAG, "Uscita video non gestita: ${output.javaClass.simpleName}")
                return
            }
        }
        vout.attachViews(layoutListener)
        (output as? View)?.let { v -> if (v.width > 0 && v.height > 0) vout.setWindowSize(v.width, v.height) }
        if (waitingForOutput) {
            waitingForOutput = false
            main.removeCallbacks(startWithoutOutput)
            mp.play()
        } else if (loaded && !ended) {
            // Superficie arrivata a riproduzione avviata: libVLC crea l'uscita video solo
            // all'attivazione della traccia, quindi la riattivo.
            mp.setVideoTrackEnabled(false)
            mp.setVideoTrackEnabled(true)
        }
    }

    private fun detachOutput() {
        surfaceView?.removeOnLayoutChangeListener(sizeListener)
        surfaceView?.holder?.removeCallback(surfaceCallback)
        surfaceView = null
        if (mp.vlcVout.areViewsAttached()) mp.vlcVout.detachViews()
    }

    private fun reattachRecreatedSurface() {
        val view = surfaceView ?: return
        // Ancora la stessa uscita e libVLC l'ha davvero scollegata (al primo collegamento la
        // superficie nasce dopo attachViews, che resta valido: nulla da fare).
        if (videoOutput !== view || mp.vlcVout.areViewsAttached()) return
        Log.i(TAG, "Superficie video ricreata: ricollego l'uscita video di libVLC")
        detachOutput()
        attachOutput(view)
    }

    // ------------------------------------------------------------------ caricamento

    /** Carica il file [i] dalla posizione [positionMs] e lo avvia (o lo lascia in pausa). */
    private fun load(i: Int, positionMs: Long) {
        val item = items.getOrNull(i) ?: return
        unload()
        val media = try {
            mediaFor(item)
        } catch (e: Exception) {
            Log.w(TAG, "File non apribile: ${item.localConfiguration?.uri}", e)
            fail(PlaybackException("File non apribile", e, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND))
            return
        }
        // Decoder hardware quando possibile, software altrimenti (non forzato).
        media.setHWDecoderEnabled(true, false)
        if (positionMs > 0) media.addOption(":start-time=${String.format(Locale.ROOT, "%.3f", positionMs / 1000.0)}")
        // Senza autoplay il file si apre fermo: così la domanda di ripresa non sente l'audio.
        if (!playWhenReady) media.addOption(":start-paused")
        mp.media = media
        media.release()
        loaded = true
        ended = false
        opened = false
        error = null
        videoSize = VideoSize.UNKNOWN
        pendingPositionMs = positionMs
        pendingSince = SystemClock.elapsedRealtime()
        playbackState = Player.STATE_BUFFERING
        if (videoOutput == null) {
            // La vista arriva di solito subito dopo: attendo un istante prima di partire.
            waitingForOutput = true
            main.removeCallbacks(startWithoutOutput)
            main.postDelayed(startWithoutOutput, OUTPUT_WAIT_MS)
        } else {
            mp.play()
        }
    }

    private fun mediaFor(item: MediaItem): Media {
        val uri = item.localConfiguration?.uri ?: throw IllegalArgumentException("MediaItem senza URI")
        return when (uri.scheme?.lowercase(Locale.ROOT)) {
            "file", null -> Media(libVlc, uri.path ?: throw IllegalArgumentException("Percorso assente"))
            "content" -> {
                val fd = app.contentResolver.openFileDescriptor(uri, "r") ?: throw IllegalArgumentException("Descrittore nullo")
                openFd = fd
                Media(libVlc, fd.fileDescriptor)
            }
            else -> Media(libVlc, uri)
        }
    }

    private fun unload() {
        main.removeCallbacks(startWithoutOutput)
        waitingForOutput = false
        if (loaded) mp.stop()
        loaded = false
        ended = false
        try {
            openFd?.close()
        } catch (_: Exception) {
        }
        openFd = null
    }

    private fun advanceTo(next: Int) {
        index = next
        durationMs = C.TIME_UNSET
        discontinuity = Player.DISCONTINUITY_REASON_AUTO_TRANSITION
        load(next, 0)
        invalidateState()
    }

    private fun fail(e: PlaybackException) {
        Log.w(TAG, "Errore di libVLC: ${e.message}")
        unload()
        error = e
        playbackState = Player.STATE_IDLE
        invalidateState()
    }

    // ------------------------------------------------------------------ eventi di libVLC

    private fun onVlcEvent(event: MediaPlayer.Event) {
        if (!loaded) return
        when (event.type) {
            MediaPlayer.Event.Opening -> playbackState = Player.STATE_BUFFERING
            MediaPlayer.Event.Buffering -> {
                if (event.buffering >= 100f && playbackState == Player.STATE_BUFFERING) playbackState = Player.STATE_READY
            }
            MediaPlayer.Event.Playing -> {
                opened = true
                playbackState = Player.STATE_READY
                // libVLC segue sempre l'intenzione pubblicata: una pausa chiesta mentre il file si
                // apriva (o prima che arrivasse la superficie) vale anche ora.
                if (!playWhenReady) mp.pause()
            }
            MediaPlayer.Event.Paused -> {
                opened = true
                playbackState = Player.STATE_READY
                // File aperto fermo (":start-paused") ma nel frattempo è arrivato il play.
                if (playWhenReady && !ended) mp.play()
            }
            MediaPlayer.Event.LengthChanged -> durationMs = event.lengthChanged.takeIf { it > 0 } ?: C.TIME_UNSET
            MediaPlayer.Event.Vout -> if (mp.vlcVout.areViewsAttached()) firstFrame = true
            MediaPlayer.Event.TimeChanged -> return
            MediaPlayer.Event.EndReached -> onEnded()
            MediaPlayer.Event.EncounteredError -> {
                fail(PlaybackException("Errore di lettura o decodifica in libVLC", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
                return
            }
            else -> return
        }
        invalidateState()
    }

    private fun onEnded() {
        ended = true
        if (durationMs != C.TIME_UNSET) pendingPositionMs = durationMs
        when {
            index < items.lastIndex && !pauseAtEndOfMediaItems && playWhenReady -> advanceTo(index + 1)
            index < items.lastIndex -> {
                // Pausa a fine file, come ExoPlayer con pauseAtEndOfMediaItems.
                playWhenReady = false
                playWhenReadyReason = Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
                playbackState = Player.STATE_READY
            }
            else -> playbackState = Player.STATE_ENDED
        }
    }

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    companion object {
        private const val TAG = "VlcPlayer"
        private const val SEEK_BACK_MS = 10_000L
        private const val SEEK_FORWARD_MS = 30_000L
        private const val OUTPUT_WAIT_MS = 600L
        private const val SEEK_SETTLE_TOLERANCE_MS = 2_000L
        private const val SEEK_SETTLE_TIMEOUT_MS = 3_000L

        /** Allungamento del tempo per le velocità ≠ 1 senza cambiare l'altezza del suono. */
        private val VLC_OPTIONS = arrayListOf("--audio-time-stretch", "--http-reconnect")

        private val COMMANDS = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
                Player.COMMAND_STOP,
                Player.COMMAND_RELEASE,
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_SET_SPEED_AND_PITCH,
                Player.COMMAND_SET_MEDIA_ITEM,
                Player.COMMAND_CHANGE_MEDIA_ITEMS,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_SET_VIDEO_SURFACE,
            )
            .build()

        /**
         * Estensioni che conviene aprire subito con libVLC: contenitori o codec tipici che
         * ExoPlayer non gestisce (WMV/ASF, RealMedia, APE) o che sui decoder della piattaforma
         * falliscono quasi sempre (AVI/DivX con MPEG-4 ASP, FLV con Sorenson/VP6, OGM).
         */
        private val VLC_FIRST = setOf("avi", "divx", "xvid", "wmv", "asf", "wma", "rm", "rmvb", "ra", "ape", "flv", "ogm", "dv")

        fun prefersVlc(fileName: String): Boolean =
            fileName.substringAfterLast('.', "").lowercase(Locale.ROOT) in VLC_FIRST
    }
}
