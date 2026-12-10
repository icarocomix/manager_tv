package com.icarocomix.icaromanagertv.common.protocol

/**
 * Costanti condivise del protocollo tra app TV (server) e app mobile (client).
 *
 * Trasporto: WebSocket su HTTP in chiaro nella rete locale, messaggi di testo JSON (vedi
 * [ProtocolCodec]). Scoperta: NSD/mDNS con tipo [SERVICE_TYPE] e, in parallelo, beacon UDP in
 * broadcast su [BEACON_PORT] per le reti in cui il multicast viene filtrato dal router.
 */
object Protocol {

    /**
     * Versione del protocollo. Va incrementata (insieme alla MAJOR dell'app) solo per modifiche
     * non retrocompatibili dei messaggi: il server rifiuta i client con versione diversa.
     */
    const val VERSION = 1

    /**
     * Firma dei pacchetti UDP: scarto qualunque datagramma che non la riporti. È un dettaglio
     * del protocollo, mai mostrato: resta il nome storico per non rompere la compatibilità tra
     * versioni di TV e telefono.
     */
    const val MAGIC = "IcaroManagerTV"

    /** Tipo di servizio DNS-SD: il nome dell'etichetta resta entro i 15 caratteri dell'RFC 6763. */
    const val SERVICE_TYPE = "_icaromgrtv._tcp."

    /**
     * Prefisso del nome del servizio annunciato, seguito dal nome del televisore. È visibile
     * nei browser di rete, quindi segue il nome dell'app (v1.8).
     */
    const val SERVICE_NAME_PREFIX = "Manager TV · "

    /** Prefisso delle TV precedenti alla v1.8: il telefono le riconosce ancora. */
    const val LEGACY_SERVICE_NAME_PREFIX = "IcaroManagerTV · "

    /** Nome del televisore da un nome di servizio annunciato, o null se non è una TV dell'app. */
    fun tvNameFromService(serviceName: String): String? =
        listOf(SERVICE_NAME_PREFIX, LEGACY_SERVICE_NAME_PREFIX)
            .firstOrNull { serviceName.startsWith(it.trim()) }
            ?.let { serviceName.removePrefix(it).removePrefix(it.trim()).trim() }

    /** Attributo TXT con l'identificativo stabile della TV (sopravvive ai cambi di IP). */
    const val TXT_ID = "id"

    /** Porta TCP preferita del server: se occupata il server ripiega su una porta libera. */
    const val DEFAULT_PORT = 47810

    /** Porta UDP di beacon (TV → broadcast) e sonde di ricerca (telefono → broadcast). */
    const val BEACON_PORT = 47811

    /** Intervallo dei beacon periodici della TV. */
    const val BEACON_INTERVAL_MS = 2_000L

    /** Percorso dell'endpoint WebSocket. */
    const val WS_PATH = "/ws"

    /** Percorso dell'endpoint HTTP informativo (diagnostica dal browser). */
    const val INFO_PATH = "/api/info"

    /**
     * Pacchetto ZIP dei log della TV (dalla v1.3). Richiede il parametro [LOGS_ID_PARAM] con
     * l'identificativo della TV ricevuto nel saluto: solo un telefono già collegato lo conosce.
     */
    const val LOGS_PATH = "/api/logs"

    /** Parametro di [LOGS_PATH] con l'identificativo della TV. */
    const val LOGS_ID_PARAM = "id"

    /**
     * Caricamento di un file dal telefono nella cartella della TV (v1.9): POST con il contenuto
     * del file come corpo (Content-Length obbligatorio) e i parametri [LOGS_ID_PARAM],
     * [SEQ_PARAM] (elenco mostrato al telefono quando ha scelto la destinazione) e [NAME_PARAM].
     * Risposta JSON con il nome definitivo (`name`), che può differire se il nome era già usato.
     */
    const val UPLOAD_PATH = "/api/upload"

    /**
     * Scaricamento di un file della TV sul telefono (v1.9): GET con [LOGS_ID_PARAM], [SEQ_PARAM] e
     * [INDEX_PARAM], cioè la stessa coppia (elenco, indice) usata dai comandi sul WebSocket.
     */
    const val DOWNLOAD_PATH = "/api/download"

    /** Sequenza dell'elenco a cui si riferiscono [UPLOAD_PATH] e [DOWNLOAD_PATH]. */
    const val SEQ_PARAM = "seq"

    /** Indice della voce nell'elenco per [DOWNLOAD_PATH]. */
    const val INDEX_PARAM = "index"

    /** Nome del file caricato con [UPLOAD_PATH]. */
    const val NAME_PARAM = "name"

    /**
     * Apertura di un flusso per la visione sul telefono (v1.14): GET con [LOGS_ID_PARAM] e, in
     * alternativa, [SEQ_PARAM] + [INDEX_PARAM] (voce dell'elenco mostrato al telefono) oppure
     * [SOURCE_PARAM] = [SOURCE_TV] (file in riproduzione sulla TV in questo momento). Risposta
     * JSON [StreamTicket] destinata solo a chi la chiede: il gettone identifica il file e resta
     * valido anche se la TV cambia elenco, file o chiude il proprio player.
     */
    const val STREAM_OPEN_PATH = "/api/stream/open"

    /**
     * Flusso del file del gettone [TOKEN_PARAM] (v1.14): GET con [LOGS_ID_PARAM], richieste
     * `Range` a intervallo singolo (206), 416 per intervalli fuori dal file, 410 per gettoni
     * scaduti o file non più leggibile.
     */
    const val STREAM_PATH = "/api/stream"

    /** Gettone di flusso emesso da [STREAM_OPEN_PATH]. */
    const val TOKEN_PARAM = "t"

    /** Origine del file per [STREAM_OPEN_PATH] quando non si indica una voce dell'elenco. */
    const val SOURCE_PARAM = "src"

    /** Valore di [SOURCE_PARAM]: il file che la TV sta riproducendo. */
    const val SOURCE_TV = "tv"

    /**
     * Stato del player della TV per la visione sincronizzata (v1.15): GET con [LOGS_ID_PARAM],
     * risposta JSON `SyncSnapshot` (file attuale con il suo gettone, posizione estrapolata
     * all'istante della risposta, riproduzione, velocità). Il telefono la interroga a intervalli
     * brevi e misura il tempo di andata e ritorno per compensare la latenza.
     */
    const val STREAM_SYNC_PATH = "/api/stream/sync"

    /**
     * Comando della visione sincronizzata al player della TV (v1.15): POST senza corpo con
     * [LOGS_ID_PARAM], [TOKEN_PARAM] (file su cui agisce il telefono: se la TV è passata a un
     * altro file risponde 409 e non esegue), [COMMAND_PARAM] e, per il salto, [POSITION_PARAM].
     */
    const val STREAM_CONTROL_PATH = "/api/stream/control"

    /** Comando per [STREAM_CONTROL_PATH]: [CMD_PLAY], [CMD_PAUSE] o [CMD_SEEK]. */
    const val COMMAND_PARAM = "cmd"

    /** Posizione in millisecondi per [CMD_SEEK]. */
    const val POSITION_PARAM = "pos"

    const val CMD_PLAY = "play"
    const val CMD_PAUSE = "pause"
    const val CMD_SEEK = "seek"

    /** Limite di risultati della ricerca ricorsiva: oltre, la lista diventa inutilizzabile. */
    const val MAX_SEARCH_RESULTS = 1_000

    /** Pacchetto dell'app TV: serve al telefono per farla aprire dal servizio di sistema della TV. */
    const val TV_PACKAGE = "com.icarocomix.icaromanagertv.tv"

    /**
     * Deep link che apre l'interfaccia della TV (v1.7). Lo usa il telefono tramite il servizio
     * di controllo remoto di Android TV, che lo apre anche se l'app TV non è mai stata avviata
     * o non è in esecuzione (TV appena riaccesa).
     */
    const val TV_APP_LINK = "icaromanagertv://open"

    /**
     * Apertura di un'app della TV attraverso Manager TV (v1.13): il servizio di sistema apre
     * questo link, un'activity invisibile di Manager TV, già in primo piano e quindi libera di
     * avviare altre activity, apre l'app [APP_LAUNCH_PARAM] dal launcher e si chiude. Serve alle
     * app che non dichiarano un proprio link (Palinsesto): `market://launch` non le avvia se
     * sono installate fuori dal Play Store.
     */
    const val APP_LAUNCH_LINK = "icaromanagertv://launch"
    const val APP_LAUNCH_PARAM = "pkg"

    fun appLaunchLink(packageName: String): String = "$APP_LAUNCH_LINK?$APP_LAUNCH_PARAM=$packageName"

    /** Ripiego per lo stesso scopo: apertura dell'app tramite il Play Store della TV. */
    const val TV_STORE_LINK = "market://launch?id=$TV_PACKAGE"
}

/** Tipologia di una voce del file manager, con il codice usato sul filo. */
enum class EntryKind(val wire: String) {
    VOLUME("vol"),
    DIRECTORY("dir"),
    VIDEO("video"),
    AUDIO("audio"),
    IMAGE("image"),
    OTHER("file");

    val isContainer: Boolean get() = this == VOLUME || this == DIRECTORY

    companion object {
        fun fromWire(code: String?): EntryKind = entries.firstOrNull { it.wire == code } ?: OTHER
    }
}

/** Tasti del pad direzionale inviati dal telefono. */
enum class RemoteKey(val wire: String) {
    UP("up"),
    DOWN("down"),
    LEFT("left"),
    RIGHT("right"),
    OK("ok"),
    BACK("back");

    companion object {
        fun fromWire(code: String?): RemoteKey? = entries.firstOrNull { it.wire == code }
    }
}

/** Comandi di trasporto del player integrato. */
enum class PlayerAction(val wire: String) {
    PLAY_PAUSE("toggle"),
    STOP("stop"),
    /** Torna all'inizio del file corrente. */
    SEEK_START("start"),
    /** Salta agli ultimi secondi del file corrente (vedi `PlaybackController`). */
    SEEK_END("end"),
    REWIND("rew"),
    FORWARD("ffw"),
    PREVIOUS("prev"),
    NEXT("next"),

    // ---- Volume di sistema della TV (v1.4). Un server precedente li scarta come sconosciuti.

    /** Alza il volume di un passo (anche con volume fisso: la TV lo inoltra via HDMI-CEC). */
    VOLUME_UP("volup"),

    /** Abbassa il volume di un passo. */
    VOLUME_DOWN("voldown"),

    /** Attiva o disattiva l'audio. */
    MUTE("mute");

    /** Comando di volume: non riguarda il file in riproduzione. */
    val isVolume: Boolean get() = this == VOLUME_UP || this == VOLUME_DOWN || this == MUTE

    companion object {
        fun fromWire(code: String?): PlayerAction? = entries.firstOrNull { it.wire == code }
    }
}

/** Disposizione del player sullo schermo della TV. */
enum class TvView(val wire: String) {
    /** Video a tutto schermo con i controlli del player. */
    FULLSCREEN("full"),

    /** File manager visibile, video in una miniatura nell'angolo in basso a destra. */
    MINI("mini");

    companion object {
        fun fromWire(code: String?): TvView? = entries.firstOrNull { it.wire == code }
    }
}

/**
 * Comandi rivolti all'interfaccia della TV, non al file in riproduzione (v1.6). Un server
 * precedente li scarta come messaggi sconosciuti.
 */
enum class UiCommand(val wire: String) {
    /** Avvia l'app della TV, o la riporta in primo piano se è in background. */
    BRING_TO_FRONT("front"),

    /** Apre il pannello impostazioni del player della TV (traccia audio, velocità). */
    PLAYER_SETTINGS("settings"),

    /** Apre il selettore dei sottotitoli del player della TV. */
    PLAYER_SUBTITLES("subtitles"),

    /**
     * Tasto Home del pad (v1.7): schermata principale dell'app sulla TV, cioè app in primo piano,
     * video a schermo intero ridotto a miniatura (continua) ed elenco degli archivi senza ricerca.
     */
    HOME("home");

    /** Comando che agisce sul player a schermo intero (non solo sull'app). */
    val isPlayerPanel: Boolean get() = this == PLAYER_SETTINGS || this == PLAYER_SUBTITLES

    companion object {
        fun fromWire(code: String?): UiCommand? = entries.firstOrNull { it.wire == code }
    }
}

/**
 * Operazioni sui file del disco della TV (v1.9). Gli appunti sono unici e vivono sulla TV: un
 * file copiato dal telefono si può incollare dal telecomando e viceversa.
 */
enum class FileOpKind(val wire: String) {
    /** Mette la voce negli appunti per una copia. */
    COPY("copy"),

    /** Mette la voce negli appunti per uno spostamento. */
    CUT("cut"),

    /** Incolla gli appunti nella cartella aperta da chi invia il comando. */
    PASTE("paste"),

    /** Elimina la voce (le cartelle con tutto il contenuto). La conferma la chiede l'interfaccia. */
    DELETE("delete"),

    /** Rinomina la voce con il nome indicato. */
    RENAME("rename"),

    /** Crea una cartella con il nome indicato nella cartella aperta. */
    MKDIR("mkdir"),

    /** Annulla l'operazione in corso. */
    CANCEL("cancel"),

    /** Svuota gli appunti. */
    CLEAR("clear");

    /** Operazione riferita a una voce dell'elenco (richiede sequenza e indice). */
    val needsEntry: Boolean get() = this == COPY || this == CUT || this == DELETE || this == RENAME

    /** Operazione che accetta più voci insieme (v1.12). */
    val allowsMany: Boolean get() = this == COPY || this == CUT || this == DELETE

    /** Operazione che richiede un nome. */
    val needsName: Boolean get() = this == RENAME || this == MKDIR

    companion object {
        fun fromWire(code: String?): FileOpKind? = entries.firstOrNull { it.wire == code }
    }
}
