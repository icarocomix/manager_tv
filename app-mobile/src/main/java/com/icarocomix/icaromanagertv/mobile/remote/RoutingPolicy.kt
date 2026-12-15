package com.icarocomix.icaromanagertv.mobile.remote

import com.icarocomix.icaromanagertv.common.protocol.Protocol

/** Canale di consegna di un comando. */
enum class Route { COMPANION, SYSTEM }

/** Disponibilità del servizio di sistema della TV dal punto di vista dell'instradamento. */
enum class SystemAvailability {
    /** Sessione attiva. */
    READY,

    /** Abbinata ma non ancora (o non più) collegata: un comando la sollecita e attende un attimo. */
    PAIRED,

    /** Nessun abbinamento valido: canale da non usare. */
    UNPAIRED,
}

/** Fotografia dello stato usata per decidere: tutti valori già noti, nessuna attesa. */
data class RoutingContext(
    val companionConnected: Boolean,
    val companionPlaybackActive: Boolean,
    val system: SystemAvailability,
    /** App in primo piano sulla TV secondo il servizio di sistema; null se ignota. */
    val foregroundApp: String?,
    /** Manager TV collegata e abbastanza recente da aprire app per pacchetto (v1.13). */
    val companionLaunchesApps: Boolean = false,
    /**
     * Manager TV segnala (v1.15.3) che sopra la sua interfaccia c'è una finestra esterna con il
     * focus (conferma di installazione di un APK, finestre di sistema): non può consegnarle i
     * tasti, quindi vanno al servizio di sistema anche se l'app in primo piano risulta Manager TV.
     */
    val companionUiCovered: Boolean = false,
)

/**
 * Regola di instradamento, funzione pura (coperta da test JVM):
 *
 * - tasti di navigazione: al companion quando Manager TV è in primo piano sulla TV (o se l'app in
 *   primo piano non è nota e il companion è collegato), perché nell'elenco hanno una semantica
 *   propria (Sinistra risale, OK apre); in ogni altra app, o con una finestra esterna sopra
 *   Manager TV ([RoutingContext.companionUiCovered]), vanno al sistema come eventi D-pad veri;
 * - tasti multimediali: al companion solo se il suo player integrato è attivo e Manager TV è in
 *   primo piano, altrimenti al sistema (che li consegna all'app in riproduzione);
 * - volume: al sistema (vale per qualunque app e anche per l'audio via HDMI-CEC), con il
 *   companion come ripiego;
 * - Home di sistema, accensione, altri tasti di sistema: solo sistema;
 * - app esterne: prima il sistema con il link dell'app (per Palinsesto quello di Manager TV),
 *   poi Manager TV con l'apertura per pacchetto (utile senza abbinamento).
 *
 * Il risultato è l'elenco ordinato dei canali da provare, già filtrato per disponibilità: vuoto
 * se nessun canale può eseguire il comando ora.
 */
object RoutingPolicy {

    fun routes(command: TvCommand, ctx: RoutingContext): List<Route> {
        val tvAppInFront = ctx.foregroundApp == Protocol.TV_PACKAGE
        val foregroundUnknown = ctx.foregroundApp == null
        val companionOwnsKeys = ctx.companionConnected && !ctx.companionUiCovered && (tvAppInFront || foregroundUnknown)

        val preferred = when (command) {
            is TvCommand.Nav -> if (companionOwnsKeys) listOf(Route.COMPANION, Route.SYSTEM) else listOf(Route.SYSTEM)
            is TvCommand.Media ->
                if (companionOwnsKeys && ctx.companionPlaybackActive) listOf(Route.COMPANION, Route.SYSTEM) else listOf(Route.SYSTEM)
            is TvCommand.Volume -> listOf(Route.SYSTEM, Route.COMPANION)
            TvCommand.SystemHome, TvCommand.Power, is TvCommand.SystemKey -> listOf(Route.SYSTEM)
            is TvCommand.LaunchApp -> listOf(Route.SYSTEM, Route.COMPANION)
        }
        return preferred.filter { route ->
            when (route) {
                Route.COMPANION -> ctx.companionConnected && command.companionMessage != null &&
                    (command !is TvCommand.LaunchApp || ctx.companionLaunchesApps)
                Route.SYSTEM -> ctx.system != SystemAvailability.UNPAIRED
            }
        }
    }
}
