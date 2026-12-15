package com.icarocomix.icaromanagertv.mobile.ui

import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import com.icarocomix.icaromanagertv.common.atv.AtvKeys
import com.icarocomix.icaromanagertv.common.protocol.EntryKind
import com.icarocomix.icaromanagertv.common.protocol.PlaybackState
import com.icarocomix.icaromanagertv.common.util.TimeFormat
import com.icarocomix.icaromanagertv.mobile.R
import com.icarocomix.icaromanagertv.mobile.client.Connection
import com.icarocomix.icaromanagertv.mobile.launch.AtvException
import com.icarocomix.icaromanagertv.mobile.remote.MediaKey
import com.icarocomix.icaromanagertv.mobile.remote.NavKey
import com.icarocomix.icaromanagertv.mobile.remote.QuickApp
import com.icarocomix.icaromanagertv.mobile.remote.SystemRemoteState
import com.icarocomix.icaromanagertv.mobile.remote.SystemTvStatus
import com.icarocomix.icaromanagertv.mobile.remote.TvCommand
import com.icarocomix.icaromanagertv.mobile.remote.VolumeKey
import com.icarocomix.icaromanagertv.common.R as CommonR

/**
 * Schermata «Telecomando»: collega i tasti ai [TvCommand] (il canale lo sceglie il router nel
 * ViewModel) e mostra lo stato dei due canali, della riproduzione di Manager TV e dell'apertura
 * delle app. Tenuta fuori da [MainActivity] perché non condivide nulla con file manager e player
 * oltre al ViewModel; [onOpenPlayer] porta ai comandi completi del player.
 */
class RemoteScreen(
    private val root: View,
    private val viewModel: MainViewModel,
    private val onOpenPlayer: () -> Unit,
) {

    private val context = root.context
    private val status: TextView = root.findViewById(R.id.remote_status)
    private val pair: Button = root.findViewById(R.id.remote_pair)
    private val volumeValue: TextView = root.findViewById(R.id.remote_volume_value)
    private val playPause: ImageButton = root.findViewById(R.id.remote_play_pause)
    private val now: View = root.findViewById(R.id.remote_now)
    private val nowIcon: ImageView = root.findViewById(R.id.remote_now_icon)
    private val nowTitle: TextView = root.findViewById(R.id.remote_now_title)
    private val nowState: TextView = root.findViewById(R.id.remote_now_state)
    private val launching: View = root.findViewById(R.id.remote_launching)
    private val launchingText: TextView = root.findViewById(R.id.remote_launching_text)

    /** Ultimo stato mostrato dal tasto play/pausa: evito di ridisegnarlo a ogni secondo. */
    private var shownPlaying: Boolean? = null

    /** Controlli che esistono solo grazie al servizio di sistema: attenuati senza abbinamento. */
    private val systemOnly = mutableListOf<View>()

    init {
        val pad = root.findViewById<View>(R.id.remote_pad)
        bind(pad, R.id.pad_up, TvCommand.Nav(NavKey.UP))
        bind(pad, R.id.pad_down, TvCommand.Nav(NavKey.DOWN))
        bind(pad, R.id.pad_left, TvCommand.Nav(NavKey.LEFT))
        bind(pad, R.id.pad_right, TvCommand.Nav(NavKey.RIGHT))
        bind(pad, R.id.pad_ok, TvCommand.Nav(NavKey.OK))
        bind(pad, R.id.pad_back, TvCommand.Nav(NavKey.BACK))
        // Nel telecomando generale la casetta è la Home di sistema della TV, non quella di
        // Manager TV (che resta sul pad del file manager).
        pad.findViewById<ImageButton>(R.id.pad_home).contentDescription = context.getString(R.string.remote_system_home)
        systemOnly += bind(pad, R.id.pad_home, TvCommand.SystemHome)

        systemOnly += bind(root, R.id.remote_power, TvCommand.Power)
        systemOnly += bind(root, R.id.remote_input, TvCommand.SystemKey(AtvKeys.TV_INPUT))
        systemOnly += bind(root, R.id.remote_settings, TvCommand.SystemKey(AtvKeys.SETTINGS))

        bind(root, R.id.remote_volume_down, TvCommand.Volume(VolumeKey.DOWN))
        bind(root, R.id.remote_volume_up, TvCommand.Volume(VolumeKey.UP))
        bind(root, R.id.remote_mute, TvCommand.Volume(VolumeKey.MUTE))

        bind(root, R.id.remote_previous, TvCommand.Media(MediaKey.PREVIOUS))
        bind(root, R.id.remote_rewind, TvCommand.Media(MediaKey.REWIND))
        bind(root, R.id.remote_play_pause, TvCommand.Media(MediaKey.PLAY_PAUSE))
        bind(root, R.id.remote_forward, TvCommand.Media(MediaKey.FAST_FORWARD))
        bind(root, R.id.remote_next, TvCommand.Media(MediaKey.NEXT))

        for (tile in APP_TILES) {
            val view = bind(root, tile.viewId, TvCommand.LaunchApp(tile.app)) as TextView
            setTileIcon(view, iconFor(tile))
            systemOnly += view
        }
        // Manager TV: percorso esistente, che usa l'app TV se risponde e il sistema come ripiego.
        // Aperta sulla TV, anche il telefono passa al file manager (vedi MainActivity.renderStart).
        root.findViewById<TextView>(R.id.app_manager_tv).apply {
            setTileIcon(this, ContextCompat.getDrawable(context, CommonR.mipmap.ic_launcher))
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                viewModel.openManagerOnTv()
            }
        }
        pair.setOnClickListener { viewModel.starter.pairNow() }
        now.setOnClickListener { onOpenPlayer() }
    }

    /**
     * Icona del riquadro: quella inclusa nell'app (Palinsesto), altrimenti l'icona vera della
     * versione per telefono se installata (nessun logo di terzi incluso nell'APK), altrimenti un
     * monogramma nel colore del marchio.
     */
    private fun iconFor(tile: AppTile): Drawable {
        tile.bundledIcon?.let { res -> ContextCompat.getDrawable(context, res)?.let { return it } }
        val installed = tile.app.phonePackage?.let { pkg ->
            try {
                context.packageManager.getApplicationIcon(pkg)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
        }
        return installed ?: MonogramDrawable(tile.monogram, tile.brandColor)
    }

    /** Icona sopra il nome, sempre della stessa dimensione qualunque sia la sorgente. */
    private fun setTileIcon(view: TextView, icon: Drawable?) {
        if (icon == null) return
        val size = context.resources.getDimensionPixelSize(R.dimen.app_tile_icon)
        icon.setBounds(0, 0, size, size)
        view.setCompoundDrawablesRelative(null, icon, null, null)
    }

    private fun bind(container: View, id: Int, command: TvCommand): View =
        container.findViewById<View>(id).apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                viewModel.command(command)
            }
        }

    fun render(connection: Connection, state: SystemRemoteState, tv: SystemTvStatus) {
        val base = when (state) {
            SystemRemoteState.NotPaired -> context.getString(R.string.remote_state_not_paired)
            is SystemRemoteState.Stopped -> context.getString(R.string.remote_state_stopped, state.tvName)
            is SystemRemoteState.Connecting -> context.getString(R.string.remote_state_connecting, state.tvName)
            is SystemRemoteState.Ready ->
                context.getString(if (tv.poweredOn == false) R.string.remote_state_standby else R.string.remote_state_ready, state.tvName)
            is SystemRemoteState.Waiting -> context.getString(
                if (state.reason == AtvException.Reason.REFUSED) R.string.remote_state_refused else R.string.remote_state_waiting,
                state.tvName,
                ((state.retryInMs + 999) / 1000).toInt(),
            )
            is SystemRemoteState.NeedsPairing -> context.getString(R.string.remote_state_needs_pairing, state.tvName)
        }
        val unpaired = state is SystemRemoteState.NotPaired || state is SystemRemoteState.NeedsPairing
        // Una sola riga di stato: con Manager TV collegata e telecomando non abbinato conta che i
        // tasti funzionano (via Manager TV); il pulsante «Abbina» resta comunque visibile.
        status.text = when {
            connection !is Connection.Connected -> base
            state is SystemRemoteState.NotPaired -> context.getString(R.string.remote_state_manager_only, connection.serverName)
            else -> context.getString(R.string.remote_state_with_manager, base)
        }
        pair.visibility = if (unpaired) View.VISIBLE else View.GONE
        // Restano cliccabili: il tocco spiega che cosa manca (messaggio dal router).
        systemOnly.forEach { it.alpha = if (unpaired) DISABLED_ALPHA else 1f }

        val volume = tv.volume
        volumeValue.visibility = if (volume != null) View.VISIBLE else View.GONE
        if (volume != null) {
            volumeValue.text = if (volume.muted) {
                context.getString(R.string.remote_volume_muted)
            } else {
                context.getString(R.string.remote_volume_value, volume.level, volume.max)
            }
        }
    }

    /**
     * Stato del player di Manager TV, la stessa fonte di verità dei tasti del Manager
     * ([PlaybackState.playing] è l'intenzione play/pausa pubblicata dalla TV, non lo stato
     * istantaneo del buffer: il tasto non lampeggia durante le ricariche). Vale qualunque sia
     * l'origine del cambio: questo tasto, il Manager, il telecomando fisico o la TV stessa.
     *
     * Senza riproduzione in Manager TV (o senza collegamento) lo stato di un'altra app non è
     * noto al telefono: il tasto mostra «Riproduci» e invia comunque play/pausa all'app attiva.
     */
    fun renderPlayback(connection: Connection, playback: PlaybackState) {
        val active = connection is Connection.Connected && playback.active
        val playing = active && playback.playing
        if (shownPlaying != playing) {
            shownPlaying = playing
            playPause.setImageResource(if (playing) CommonR.drawable.ic_pause else CommonR.drawable.ic_play)
            playPause.contentDescription = context.getString(if (playing) R.string.remote_pause else R.string.remote_play)
        }

        now.visibility = if (active) View.VISIBLE else View.GONE
        if (!active) return
        nowIcon.setImageResource(if (playback.kind == EntryKind.AUDIO) CommonR.drawable.ic_music else CommonR.drawable.ic_movie)
        nowTitle.text = playback.title.orEmpty()
        val time = if (playback.durationMs > 0) {
            "${TimeFormat.format(playback.positionMs)} / ${TimeFormat.format(playback.durationMs)}"
        } else {
            TimeFormat.format(playback.positionMs)
        }
        nowState.text = when {
            playback.resumePending -> context.getString(R.string.remote_now_resume)
            playback.buffering && playback.playing -> context.getString(R.string.remote_now_buffering, time)
            playback.playing -> context.getString(R.string.remote_now_playing, time)
            else -> context.getString(R.string.remote_now_paused, time)
        }
    }

    /** Riscontro dell'apertura di un'app in corso (null: nessuna). */
    fun renderLaunching(app: QuickApp?) {
        launching.visibility = if (app != null) View.VISIBLE else View.GONE
        if (app != null) launchingText.text = context.getString(R.string.remote_app_launching, context.getString(app.label))
    }

    /** Riquadro di un'app: vista, app, icona inclusa (se c'è) e monogramma di ripiego. */
    private class AppTile(
        val viewId: Int,
        val app: QuickApp,
        val monogram: String,
        val brandColor: Int,
        @DrawableRes val bundledIcon: Int? = null,
    )

    private companion object {
        // 0,55: testo attenuato almeno 3:1 sul fondo (target per lo stato disattivato), ancora
        // ben distinguibile dai controlli attivi.
        const val DISABLED_ALPHA = 0.55f

        val APP_TILES = listOf(
            AppTile(R.id.app_netflix, QuickApp.NETFLIX, "N", 0xFFE50914.toInt()),
            AppTile(R.id.app_disney_plus, QuickApp.DISNEY_PLUS, "D+", 0xFF113CCF.toInt()),
            AppTile(R.id.app_prime_video, QuickApp.PRIME_VIDEO, "P", 0xFF00739F.toInt()),
            AppTile(R.id.app_palinsesto, QuickApp.PALINSESTO, "P", 0xFF1F4C7A.toInt(), R.drawable.app_palinsesto),
        )
    }
}
