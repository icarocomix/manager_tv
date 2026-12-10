package com.icarocomix.icaromanagertv.mobile.watch

import androidx.media3.common.PlaybackException
import com.icarocomix.icaromanagertv.common.protocol.Protocol
import com.icarocomix.icaromanagertv.common.protocol.StreamTicket
import com.icarocomix.icaromanagertv.mobile.discovery.TvEndpoint

/**
 * Sessione di visione sul telefono (v1.14): stato e decisioni, senza Android né player, così le
 * regole sono verificabili con test JVM. L'activity del player la alimenta con gli eventi del
 * player e ne esegue le decisioni.
 *
 * Indipendenza dalla TV per costruzione: la sessione non ha alcun canale verso la TV. Conosce
 * solo l'indirizzo da cui leggere il flusso e il gettone del file; fermarla rilascia il player
 * locale e basta. Allo stesso modo nessun evento del player della TV entra qui: la TV può
 * fermarsi, cambiare file o chiudere la propria app senza effetti sulla visione del telefono,
 * finché il server della TV resta raggiungibile.
 */
class PhoneWatchSession(
    ticket: StreamTicket,
    tv: TvEndpoint,
    private val policy: RetryPolicy = RetryPolicy(),
) {

    /** Stati della visione. */
    sealed class State {
        /** Player in preparazione o in riproduzione (anche in pausa: la pausa è del player). */
        data object Active : State()

        /** Flusso interrotto per un errore transitorio: nuovo tentativo tra [delayMs]. */
        data class Retrying(val attempt: Int, val delayMs: Long) : State()

        /** Visione interrotta: [retryable] = l'utente può riprovare a mano. */
        data class Failed(val reason: StreamError, val retryable: Boolean) : State()

        /** Visione chiusa dall'utente sul telefono. Stato finale. */
        data object Stopped : State()
    }

    /** Cause di interruzione già classificate dall'activity. */
    enum class StreamError {
        /** Rete o TV momentaneamente irraggiungibili (Wi-Fi, IP cambiato, server riavviato). */
        NETWORK,

        /** Gettone scaduto o file non più leggibile sulla TV (410): va riaperto dall'elenco. */
        GONE,

        /** Identificativo della TV rifiutato (403): l'app TV è stata reinstallata. */
        FORBIDDEN,

        /** Formato o codec non supportato dal telefono: riprovare non serve. */
        UNSUPPORTED,

        /** Qualunque altra risposta della TV (5xx, 4xx inattesi). */
        SERVER,
    }

    /** Ritentativi automatici: [maxAttempts] con attesa crescente fino a [maxDelayMs]. */
    data class RetryPolicy(val maxAttempts: Int = 5, val baseDelayMs: Long = 1_000, val maxDelayMs: Long = 8_000) {
        fun delayFor(attempt: Int): Long = (baseDelayMs shl (attempt - 1).coerceIn(0, 20)).coerceAtMost(maxDelayMs)
    }

    var ticket: StreamTicket = ticket
        private set

    /** TV da cui leggo il flusso; l'id resta, host e porta seguono la TV se cambia indirizzo. */
    var tv: TvEndpoint = tv
        private set

    var state: State = State.Active
        private set

    /** Ultima posizione nota del player del telefono: un nuovo tentativo riparte da qui. */
    var positionMs: Long = ticket.startMs
        private set

    private var attempts = 0

    /** URL del flusso con l'indirizzo attuale della TV. */
    fun streamUrl(): String = buildUrl(tv, ticket.token)

    /** Il player ha riprodotto di nuovo: il conteggio dei tentativi riparte da zero. */
    fun onPlaying(positionMs: Long) {
        if (state == State.Stopped) return
        updatePosition(positionMs)
        attempts = 0
        state = State.Active
    }

    fun updatePosition(positionMs: Long) {
        if (state != State.Stopped && positionMs >= 0) this.positionMs = positionMs
    }

    /**
     * Nuovo indirizzo noto di una TV. Lo adotto solo se è la stessa TV (stesso id): un'altra TV
     * non conosce il gettone e risponderebbe 403. Restituisce true se l'URL è cambiato.
     */
    fun onTvEndpoint(endpoint: TvEndpoint?): Boolean {
        if (endpoint == null || endpoint.id != tv.id) return false
        if (endpoint.host == tv.host && endpoint.port == tv.port) return false
        tv = tv.copy(host = endpoint.host, port = endpoint.port)
        return true
    }

    /** Errore del player: decido se ritentare da solo, lasciare la scelta all'utente o chiudere. */
    fun onError(error: StreamError): State {
        if (state == State.Stopped) return state
        state = when (error) {
            StreamError.NETWORK, StreamError.SERVER -> {
                attempts++
                if (attempts <= policy.maxAttempts) {
                    State.Retrying(attempts, policy.delayFor(attempts))
                } else {
                    State.Failed(error, retryable = true)
                }
            }
            StreamError.GONE, StreamError.FORBIDDEN, StreamError.UNSUPPORTED -> State.Failed(error, retryable = false)
        }
        return state
    }

    /** «Riprova» dell'utente dopo un errore ritentabile: nuovo ciclo di tentativi. */
    fun retryNow(): Boolean {
        val failed = state as? State.Failed ?: return state is State.Retrying
        if (!failed.retryable) return false
        attempts = 0
        state = State.Active
        return true
    }

    /** Tentativo automatico scattato: il player riparte da [positionMs] con [streamUrl]. */
    fun onRetryStarted() {
        if (state is State.Retrying) state = State.Active
    }

    /**
     * Nuovo file da guardare (aggancio di un altro file della TV mentre questa visione è
     * aperta): stessa sessione, stato e tentativi azzerati.
     */
    fun replace(newTicket: StreamTicket, newTv: TvEndpoint) {
        ticket = newTicket
        tv = newTv
        positionMs = newTicket.startMs
        attempts = 0
        state = State.Active
    }

    /** Chiusura sul telefono: solo locale, la TV non ne è informata né coinvolta. */
    fun stop() {
        state = State.Stopped
    }

    companion object {
        fun buildUrl(tv: TvEndpoint, token: String): String {
            // IPv6 tra parentesi quadre; id e gettone sono già sicuri (esadecimale/UUID), ma li
            // codifico comunque per non fidarmi del formato.
            val host = if (tv.host.contains(':') && !tv.host.startsWith("[")) "[${tv.host}]" else tv.host
            return "http://$host:${tv.port}${Protocol.STREAM_PATH}" +
                "?${Protocol.LOGS_ID_PARAM}=${encode(tv.id)}&${Protocol.TOKEN_PARAM}=${encode(token)}"
        }

        private fun encode(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")

        /**
         * Classificazione di un errore del player del telefono dal codice Media3
         * (`PlaybackException.errorCode`, raggruppato per migliaia) e dall'eventuale stato HTTP.
         * Funzione pura: il codice viaggia come intero, testabile senza player.
         */
        fun classify(errorCode: Int, httpStatus: Int?): StreamError {
            if (httpStatus != null) return errorForHttpStatus(httpStatus)
            return when (errorCode / 1000) {
                // 1xxx: generici; il timeout (1003) è quasi sempre la rete.
                1 -> if (errorCode == PlaybackException.ERROR_CODE_TIMEOUT) StreamError.NETWORK else StreamError.SERVER
                // 2xxx: ingresso/uscita (connessione caduta, timeout di rete, stato HTTP).
                2 -> StreamError.NETWORK
                // 3xxx contenitore illeggibile, 4xxx decodifica, 5xxx uscita audio: il telefono
                // non sa riprodurre il file; riprovare non cambia nulla.
                3, 4, 5 -> StreamError.UNSUPPORTED
                else -> StreamError.SERVER
            }
        }

        /** Classificazione di una risposta HTTP non riuscita del flusso. */
        fun errorForHttpStatus(code: Int): StreamError = when (code) {
            403 -> StreamError.FORBIDDEN
            404, 410 -> StreamError.GONE
            // 416: il file sulla TV è più corto di quanto il player sapeva (sostituito): va riaperto.
            416 -> StreamError.GONE
            408, 429, 503 -> StreamError.NETWORK
            else -> StreamError.SERVER
        }
    }
}
