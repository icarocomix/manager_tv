package com.icarocomix.icaromanagertv.common.protocol

/**
 * Voce di un elenco. Il client non conosce percorsi né URI: identifica una voce con la coppia
 * (sequenza dell'elenco, indice), che il server convalida. Così un client non può chiedere di
 * aprire nulla che la TV non stia già mostrando.
 *
 * [detail]: informazione accessoria (cartella di appartenenza nei risultati di ricerca,
 * descrizione del volume alla radice).
 */
data class Entry(
    val name: String,
    val kind: EntryKind,
    val size: Long = -1,
    val modified: Long = 0,
    val detail: String? = null,
)

/**
 * Contenuto mostrato dalla TV: cartella corrente o risultati di una ricerca ricorsiva.
 * [seq] cresce a ogni nuovo elenco; [crumbs] è il percorso (vuoto = radice con i volumi).
 */
data class Listing(
    val seq: Int,
    val crumbs: List<String>,
    val entries: List<Entry>,
    val searchResults: Boolean = false,
    val complete: Boolean = true,
) {
    companion object {
        val EMPTY = Listing(seq = 0, crumbs = emptyList(), entries = emptyList())
    }
}

/**
 * Avanzamento di riproduzione delle voci dell'elenco [seq], per la barra nelle righe. Viaggia in
 * un messaggio proprio (`progress`, dalla v1.2): i salvataggi durante la riproduzione lo
 * aggiornano ogni pochi secondi e non devono ritrasmettere l'elenco né cambiarne la sequenza.
 *
 * [permille]: indice in `Listing.entries` → avanzamento in millesimi (1..999). Mappa sparsa:
 * contiene solo i file con una posizione salvata, di solito pochi anche in cartelle enormi.
 */
data class ListingProgress(val seq: Int, val permille: Map<Int, Int>) {
    /** Avanzamento della voce [index] in millesimi, -1 se assente. */
    fun of(index: Int): Int = permille[index] ?: -1

    companion object {
        val EMPTY = ListingProgress(seq = 0, permille = emptyMap())

        /** Millesimi da posizione e durata; -1 se la durata è ignota. Mai 0 né 1000: la barra resta visibile e mai piena. */
        fun permilleOf(positionMs: Long, durationMs: Long): Int =
            if (durationMs <= 0 || positionMs < 0) -1 else (positionMs * 1000 / durationMs).toInt().coerceIn(1, 999)
    }
}

/**
 * Stato interattivo della TV, piccolo e frequente: viaggia separato da [Listing] così la
 * digitazione o lo spostamento della selezione non ritrasmettono l'elenco intero.
 *
 * [selected] è l'indice in `Listing.entries` (non nell'elenco filtrato), -1 se nessuna voce.
 */
data class RemoteState(
    val listingSeq: Int = 0,
    val query: String = "",
    /** Ricerca anche nelle sottocartelle: attiva di default (v1.7), disattivabile dall'utente. */
    val recursive: Boolean = true,
    val searching: Boolean = false,
    val selected: Int = -1,
    val message: String? = null,
    val nowPlaying: String? = null,
    /**
     * Prima riga visibile sul telefono (indice in `Listing.entries`), -1 se non indicata (v1.9).
     * La TV, con la sincronizzazione attiva, scorre l'elenco per mostrarla in cima.
     */
    val scrollTop: Int = -1,
)

/**
 * Stato della TV comune a tutti i client e indipendente dalla cartella mostrata (v1.9): viaggia
 * nel messaggio `status`, separato dallo stato del file manager.
 *
 * - [synced]: il telefono comanda la stessa navigazione della TV (default). Disattivata, il
 *   telecomando della TV e il telefono si muovono ciascuno per conto proprio;
 * - [clipCount]/[clipName]/[clipMove]: contenuto degli appunti (unici, sulla TV);
 * - [opText]/[opPermille]: operazione sui file in corso (null se nessuna), avanzamento in
 *   millesimi o -1 se non stimabile; [opCancelable] se si può annullare;
 * - [uiCovered] (v1.15.3): l'interfaccia di Manager TV è aperta ma il focus ce l'ha una finestra
 *   di un'altra app o del sistema (es. la conferma di installazione di un APK). Manager TV non
 *   può consegnarle i tasti (serve il permesso INJECT_EVENTS, riservato al sistema): il telefono
 *   li manda al servizio di sistema della TV. Assente nei server precedenti → false.
 */
data class TvStatus(
    val synced: Boolean = true,
    val clipCount: Int = 0,
    val clipName: String? = null,
    val clipMove: Boolean = false,
    val opText: String? = null,
    val opPermille: Int = -1,
    val opCancelable: Boolean = false,
    val uiCovered: Boolean = false,
) {
    val hasClip: Boolean get() = clipCount > 0
    val busy: Boolean get() = opText != null

    companion object {
        val DEFAULT = TvStatus()
    }
}

/** Messaggi dalla TV al telefono. */
sealed class ServerMessage {
    data class Hello(val protocol: Int, val name: String, val appVersion: String, val id: String) : ServerMessage()
    data class ListingMsg(val listing: Listing) : ServerMessage()
    data class StateMsg(val state: RemoteState) : ServerMessage()
    data class Toast(val text: String) : ServerMessage()

    /** Stato del player integrato della TV (dalla v1.1: i client precedenti lo ignorano). */
    data class PlaybackMsg(val playback: PlaybackState) : ServerMessage()

    /** Avanzamento delle voci dell'elenco (dalla v1.2: i client precedenti lo ignorano). */
    data class ProgressMsg(val progress: ListingProgress) : ServerMessage()

    /** Sincronizzazione, appunti e operazione in corso (dalla v1.9: i client precedenti lo ignorano). */
    data class StatusMsg(val status: TvStatus) : ServerMessage()

    /** Errore fatale lato protocollo (es. versione incompatibile): il server chiude subito dopo. */
    data class Error(val text: String) : ServerMessage()
}

/** Messaggi dal telefono alla TV. */
sealed class ClientMessage {
    data class Hello(val protocol: Int, val name: String) : ClientMessage()

    /** Apre la voce: entra in volume/cartella, avvia la riproduzione di un file. */
    data class Open(val seq: Int, val index: Int) : ClientMessage()

    /** Seleziona la voce (evidenza sulla TV senza aprirla). */
    data class Select(val seq: Int, val index: Int) : ClientMessage()
    data object Up : ClientMessage()
    data object Root : ClientMessage()

    /** Risale al livello [depth] del percorso (0 = radice). */
    data class Crumb(val depth: Int) : ClientMessage()
    data class Query(val text: String) : ClientMessage()
    data class Recursive(val enabled: Boolean) : ClientMessage()
    data class Key(val key: RemoteKey) : ClientMessage()
    data object Refresh : ClientMessage()

    // ---- Player integrato (v1.1). Un server precedente li scarta come messaggi sconosciuti.

    /** Comando di trasporto sul file in riproduzione (pausa, salti, precedente/successivo…). */
    data class Player(val action: PlayerAction) : ClientMessage()

    /** Posizionamento assoluto (barra di avanzamento del telefono). */
    data class SeekTo(val positionMs: Long) : ClientMessage()

    /** Attiva o disattiva il passaggio automatico al file successivo della playlist. */
    data class Autoplay(val enabled: Boolean) : ClientMessage()

    /** Risposta alla domanda di ripresa: true = riprendi dal punto salvato, false = dall'inizio. */
    data class Resume(val fromSaved: Boolean) : ClientMessage()

    /** Disposizione del player sullo schermo della TV (schermo intero o miniatura). */
    data class Layout(val view: TvView) : ClientMessage()

    /** Volume di sistema della TV a un livello assoluto, 0..`PlaybackState.volumeMax` (v1.4). */
    data class Volume(val level: Int) : ClientMessage()

    /**
     * Comando all'interfaccia della TV (v1.6): portarla in primo piano, aprire impostazioni o
     * sottotitoli del player. Se l'app della TV non è visibile viene prima portata in primo piano.
     */
    data class Ui(val command: UiCommand) : ClientMessage()

    // ---- v1.9. Un server precedente li scarta come messaggi sconosciuti.

    /**
     * Attiva o disattiva la sincronizzazione TV ↔ telefono. Riattivandola la TV si porta sulla
     * posizione del telefono (cartella, ricerca, selezione e scroll).
     */
    data class Sync(val enabled: Boolean) : ClientMessage()

    /** Prima riga visibile del telefono nell'elenco [seq] (indice in `Listing.entries`). */
    data class Scroll(val seq: Int, val index: Int) : ClientMessage()

    /**
     * Operazione sui file. [seq]/[index] identificano la voce per le operazioni che la
     * richiedono ([FileOpKind.needsEntry]); [name] è il nuovo nome per rinomina e nuova cartella.
     *
     * [indices] (v1.12): più voci dello stesso elenco per copia, taglio ed eliminazione. [index]
     * resta valorizzato con la prima voce, così una TV precedente agisce almeno su quella (il
     * telefono però avvisa e non invia operazioni multiple a una TV che non le gestisce).
     */
    data class FileOp(
        val op: FileOpKind,
        val seq: Int = -1,
        val index: Int = -1,
        val name: String? = null,
        val indices: List<Int> = emptyList(),
    ) : ClientMessage() {
        /** Voci su cui agire: [indices] se presenti, altrimenti la sola [index]. */
        val targets: List<Int> get() = indices.ifEmpty { if (index >= 0) listOf(index) else emptyList() }
    }

    // ---- v1.13. Un server precedente lo scarta come messaggio sconosciuto: il telefono lo invia
    // solo a una TV che lo gestisce ([AppVersions.APP_LAUNCH]).

    /**
     * Apre sulla TV l'app [packageName] tramite il suo launcher (Leanback o normale). Ammessi solo
     * i pacchetti di [LaunchableApps]; l'esito negativo torna al telefono come toast.
     */
    data class LaunchApp(val packageName: String) : ClientMessage()
}

/**
 * Stato del player integrato della TV. Viaggia in un messaggio proprio (`playback`): durante la
 * riproduzione la posizione cambia ogni secondo e non deve ritrasmettere né elenco né stato del
 * file manager.
 *
 * - [index]/[count]: posizione nella playlist (i file della stessa famiglia della cartella o dei
 *   risultati mostrati quando la riproduzione è iniziata);
 * - [resumeFromMs] ≥ 0: la TV attende la scelta "riprendi / ricomincia" per il file corrente;
 * - [view]: disposizione sulla TV, condivisa così il telefono può cambiarla;
 * - [volume]/[volumeMax]/[muted] (v1.4): volume di sistema della TV. [volume] = -1 quando il
 *   livello non è regolabile in assoluto (volume fisso dei box HDMI, gestito dal televisore via
 *   CEC): restano utilizzabili solo i comandi relativi su/giù/muto.
 * - [subtitles] (v1.6): il file corrente ha tracce di sottotitoli selezionabili sulla TV.
 */
data class PlaybackState(
    val active: Boolean = false,
    val title: String? = null,
    val kind: EntryKind = EntryKind.VIDEO,
    val positionMs: Long = 0,
    val durationMs: Long = -1,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val index: Int = -1,
    val count: Int = 0,
    val autoplay: Boolean = true,
    val view: TvView = TvView.FULLSCREEN,
    val resumeFromMs: Long = -1,
    val volume: Int = -1,
    val volumeMax: Int = 0,
    val muted: Boolean = false,
    val subtitles: Boolean = false,
) {
    /** Livello assoluto noto e regolabile: il telefono può mostrare il cursore. */
    val volumeAdjustable: Boolean get() = volumeMax > 0 && volume in 0..volumeMax

    val hasPrevious: Boolean get() = active && index > 0
    val hasNext: Boolean get() = active && index in 0 until count - 1
    val resumePending: Boolean get() = active && resumeFromMs >= 0

    companion object {
        val IDLE = PlaybackState()
    }
}
