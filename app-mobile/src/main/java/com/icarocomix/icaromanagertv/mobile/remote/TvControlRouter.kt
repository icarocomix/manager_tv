package com.icarocomix.icaromanagertv.mobile.remote

import android.util.Log
import com.icarocomix.icaromanagertv.common.protocol.ClientMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Canale companion (Manager TV via WebSocket), visto dal router. */
interface CompanionPort {
    val connected: Boolean
    val playbackActive: Boolean

    /** Non bloccante: false se il collegamento non c'è. */
    fun send(message: ClientMessage): Boolean
}

/** Canale di sistema (Android TV Remote v2), visto dal router. */
interface SystemPort {
    val availability: SystemAvailability
    val foregroundApp: String?
    suspend fun press(keyCode: Int): SendOutcome
    suspend fun openLink(link: String): SendOutcome
}

/** Esito di un comando per la UI. */
sealed class CommandResult {
    data class Sent(val route: Route) : CommandResult()

    /** Nessun canale ha eseguito il comando: [reason] dice cosa manca. */
    data class NotSent(val reason: Reason) : CommandResult()

    enum class Reason {
        /** Serve l'abbinamento con la TV (telecomando generale) e il companion non basta. */
        NOT_PAIRED,

        /** Abbinamento da rifare. */
        NEEDS_PAIRING,

        /** Comando proprio di Manager TV, ma l'app TV non è collegata. */
        COMPANION_OFFLINE,

        /** Canali previsti, ma la TV non ha risposto. */
        UNREACHABLE,
    }
}

/**
 * Orchestratore dei comandi: chiede a [RoutingPolicy] l'ordine dei canali e li prova in sequenza
 * finché uno consegna il comando (ripiego pulito: se il companion cade si passa al sistema e
 * viceversa). Non lancia eccezioni e non blocca chi chiama oltre l'attesa breve del canale di
 * sistema in collegamento.
 */
class TvControlRouter(
    private val companion: CompanionPort,
    private val system: SystemPort,
    private val scope: CoroutineScope,
    private val appCheckDelayMs: Long = APP_CHECK_DELAY_MS,
) {

    fun context(): RoutingContext = RoutingContext(
        companionConnected = companion.connected,
        companionPlaybackActive = companion.playbackActive,
        system = system.availability,
        foregroundApp = system.foregroundApp,
    )

    suspend fun send(command: TvCommand): CommandResult {
        val ctx = context()
        val routes = RoutingPolicy.routes(command, ctx)
        if (routes.isEmpty()) return CommandResult.NotSent(missingReason(command, ctx))

        var lastSystem: SendOutcome? = null
        for (route in routes) {
            when (route) {
                Route.COMPANION -> {
                    val message = command.companionMessage ?: continue
                    if (companion.send(message)) return CommandResult.Sent(Route.COMPANION)
                    Log.d(TAG, "Companion non disponibile per $command: provo il canale successivo")
                }
                Route.SYSTEM -> {
                    val outcome = sendToSystem(command)
                    if (outcome == SendOutcome.SENT) return CommandResult.Sent(Route.SYSTEM)
                    lastSystem = outcome
                    Log.d(TAG, "Servizio di sistema non disponibile per $command ($outcome)")
                }
            }
        }
        return CommandResult.NotSent(
            when (lastSystem) {
                SendOutcome.NOT_PAIRED -> CommandResult.Reason.NOT_PAIRED
                SendOutcome.NEEDS_PAIRING -> CommandResult.Reason.NEEDS_PAIRING
                null -> CommandResult.Reason.COMPANION_OFFLINE
                else -> CommandResult.Reason.UNREACHABLE
            },
        )
    }

    private suspend fun sendToSystem(command: TvCommand): SendOutcome {
        if (command is TvCommand.LaunchApp) return launchApp(command.app)
        val keyCode = command.systemKeyCode ?: return SendOutcome.FAILED
        return system.press(keyCode)
    }

    /**
     * Apro l'app con il suo link; se dopo qualche secondo la TV riporta in primo piano un'altra
     * app (link non gestito da quel firmware o da quella versione dell'app) ripiego sull'apertura
     * per pacchetto. Se la TV non comunica l'app in primo piano non tento il ripiego, per non
     * aprire due volte la stessa app. La verifica gira a parte: la UI ha subito l'esito.
     */
    private suspend fun launchApp(app: QuickApp): SendOutcome {
        val outcome = system.openLink(app.link)
        if (outcome != SendOutcome.SENT) return outcome
        scope.launch {
            delay(appCheckDelayMs)
            val current = system.foregroundApp ?: return@launch
            if (current != app.packageName) {
                Log.i(TAG, "${app.name} non in primo piano dopo il link (ora: $current): apro per pacchetto")
                system.openLink(app.storeLink)
            }
        }
        return outcome
    }

    private fun missingReason(command: TvCommand, ctx: RoutingContext): CommandResult.Reason {
        // Nessun canale utilizzabile: se il comando ha bisogno del sistema e manca
        // l'abbinamento lo dico, altrimenti manca il companion.
        val needsSystem = command.companionMessage == null || !ctx.companionConnected
        return if (needsSystem && ctx.system == SystemAvailability.UNPAIRED) {
            CommandResult.Reason.NOT_PAIRED
        } else {
            CommandResult.Reason.COMPANION_OFFLINE
        }
    }

    private companion object {
        const val TAG = "TvControlRouter"
        const val APP_CHECK_DELAY_MS = 4_000L
    }
}
