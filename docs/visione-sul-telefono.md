# Visione sul telefono: sincronizzata con la TV o indipendente (v1.14, sincronizzazione dalla v1.15)

## Obiettivo

Guardare sul telefono un video o un audio del disco USB collegato alla TV. Caso d'uso principale
(«Guarda anche sul telefono»): si sta guardando un film sulla TV, ci si sposta in un'altra stanza
senza volerlo sospendere, la visione passa al telefono **senza ricominciare** e resta allineata
alla TV; tornati davanti alla TV si chiude solo il telefono e la TV è già al punto giusto. Caso
secondario (voce dell'elenco): guardare un file sul telefono senza toccare la TV. Chiudere il
telefono non ferma mai la TV. Disconnessioni, cambi di indirizzo, disco scollegato, formati non
supportati e input malformati sono gestiti in modo esplicito.

## Modello

- **Sessione TV**: il player integrato (`PlaybackController`), comandato dalla TV e dalla schermata
  «player» del telefono come prima (incluso STOP).
- **Sessione telefono**: un player locale del telefono che legge il file in streaming dal server
  HTTP della TV, identificato da un **gettone di flusso** (identificativo casuale di un file).
  Due modi:
  - **sincronizzato** (v1.15, aggancio dal player della TV con TV ≥ 1.15): il telefono interroga
    la TV circa una volta al secondo (`GET /api/stream/sync`) e segue posizione, play/pausa,
    velocità e file corrente; play, pausa e salti dati sul telefono vanno alla TV
    (`POST /api/stream/control`), perché è un'unica visione su due schermi;
  - **indipendente** (voce dell'elenco, o TV 1.14): nessun canale verso il player della TV.

### Comandi ed eventi

| Azione | Effetto sulla sessione telefono | Effetto sulla sessione TV |
|---|---|---|
| «Guarda anche sul telefono» (aggancio, TV attiva) | Gettone del file della TV, avvio dalla posizione attuale della TV più l'anticipo di caricamento; poi segue la TV | Nessuno all'apertura |
| TV in pausa, in caricamento o con la domanda di ripresa (sincronizzato) | Pausa, riallineata alla posizione della TV se lo scarto supera 400 ms | — |
| TV che salta, cambia velocità o passa al file successivo (sincronizzato) | Salto, stessa velocità, nuovo gettone dal punto della TV | — |
| Play / pausa / salto sul telefono (sincronizzato) | Eseguito subito sul telefono | Stesso comando sul player della TV, se riproduce ancora quel file (altrimenti 409 e il telefono segue il file nuovo) |
| Cuffie scollegate dal telefono (sincronizzato) | Pausa | Pausa |
| «Guarda sul telefono» da elenco (TV attiva o no) | Gettone della voce (sequenza, indice), avvio dal punto salvato dalla TV | Nessuno |
| Avvio sulla TV di un altro file mentre il telefono guarda | Sincronizzato: segue il nuovo file dal punto della TV; indipendente: nessuno | Normale apertura dall'elenco o dal Telecomando, con il telefono in Picture-in-Picture |
| Chiudi / Indietro / chiusura della finestrella sul telefono | Player rilasciato, connessione HTTP chiusa, stato finale | Nessuno: nessun messaggio inviato |
| Stop / chiusura del player sulla TV | Sincronizzato: prosegue da solo, sganciato (avviso); indipendente: nessuno | Player chiuso come prima |
| Schermo del telefono spento | La visione continua in audio, sincronizzazione compresa; Pausa/Riprendi dalla notifica valgono anche per la TV se sincronizzato | Come per i comandi del telefono |
| Telefono fuori vista, schermo acceso e non in finestrella | Pausa locale, sincronizzazione sospesa; al ritorno si riallinea alla TV | Nessuno |
| Rete interrotta, TV con nuovo IP | Ritentativi dalla posizione raggiunta, con l'indirizzo più recente della stessa TV | Nessuno |
| Disco scollegato | Gettoni dei file di quel disco ritirati → errore definitivo «riapri dall'elenco» | Torna alla radice come prima |

### Stati della sessione telefono

`Active` (preparazione, riproduzione o pausa) → su errore transitorio `Retrying(tentativo, attesa)`
→ di nuovo `Active` al tentativo; dopo 5 tentativi falliti `Failed(ritentabile)` con «Riprova»;
per gettone scaduto (410/404/416), id della TV rifiutato (403) o formato non supportato
`Failed(definitivo)`; `Stopped` alla chiusura, stato finale che ignora ogni evento successivo. Una
riproduzione riuscita azzera i tentativi; l'aggancio di un altro file con la visione già aperta
sostituisce il file e azzera lo stato.

## Decisioni in vigore

| Tema | Scelta | Alternative scartate e motivo |
|---|---|---|
| Sorgente del telefono | Flusso HTTP del file originale con richieste `Range` a intervallo singolo (200/206/416) | Replica dello schermo della TV: servirebbero cattura e codifica in tempo reale; scaricamento completo: minuti di attesa per file di GB |
| Identificazione del file | Gettone casuale di 128 bit legato al file, non all'elenco né alla playlist della TV | (sequenza, indice): scade quando la TV naviga; legarlo al player della TV romperebbe l'indipendenza |
| Richiesta del gettone | HTTP `GET /api/stream/open` con risposta solo al richiedente: voce dell'elenco oppure `src=tv` | Messaggio WebSocket: il server trasmette solo in broadcast, servirebbe un canale di risposta indirizzato |
| Registro dei gettoni | In memoria, nel processo della TV (non nel server): LRU da 32 voci, scadenza dopo 6 h senza letture, stesso file → stesso gettone, ritiro per disco scollegato | Persistenza: inutile, i nodi vanno comunque riconvalidati; registro nel server: un riavvio per cambio di rete interromperebbe le visioni |
| Sicurezza | Filtro di rete locale + id della TV (come gli altri endpoint) + gettone esadecimale convalidato su entrambi i lati; il gettone non rivela percorsi | Percorsi o URI nell'URL: esporrebbero il file system della TV |
| Lettura SAF | `openFileDescriptor` con canale posizionabile; lettura a vuoto solo come ripiego | `openInputStream`: un salto a fine film leggerebbe tutti i byte precedenti |
| Lunghezza del file | Dal descrittore aperto, non dall'elenco | Dimensione dell'elenco: può essere vecchia; un `Content-Length` errato blocca il player a fine file |
| Player del telefono | Activity dedicata con ExoPlayer Media3 1.10.0 (stessa versione della TV), task proprio e Picture-in-Picture | Schermata nella `MainActivity`: il file manager non sarebbe usabile durante la visione |
| Background del telefono | Dalla v1.17: schermo sempre acceso mentre un video è in riproduzione; schermo spento (tasto o timeout) → la visione continua in audio; uscita con Home → PiP automatico; uscita senza PiP a schermo acceso → pausa solo locale | Fino alla v1.16 ogni uscita senza PiP, compreso lo spegnimento dello schermo, metteva in pausa: lo standby interrompeva la visione |
| Audio a schermo spento | Servizio in primo piano `mediaPlayback` (`WatchPlaybackService`) che non possiede il player: notifica con Pausa/Riprendi e Chiudi (tocco = ritorno alla visione), wake lock parziale e Wi-Fi lock a bassa latenza solo durante riproduzione e ritentativi. Il ciclo di sincronizzazione con la TV resta attivo a schermo spento (pausa e salti della TV seguiti anche in tasca) | `MediaSessionService` con il player nel servizio: riscrittura di PiP, PlayerView e sincronizzazione; wake mode di ExoPlayer: non copre libVLC |
| Video dopo lo standby | libVLC, alla distruzione della superficie (schermo spento), scollega da sé l'uscita video e non la ricollega; PlayerView non ripassa la stessa SurfaceView al player. `VlcPlayer` osserva la superficie e alla sua ricreazione ricollega l'uscita e riattiva la traccia video (vale anche sulla TV, ritorno da Home) | Ricreare il player al ritorno: interruzione dell'audio e ricaricamento del flusso |
| Aggancio dal player della TV | Visione sincronizzata continua (v1.15): l'uso reale è spostare la visione, non guardarne due copie sfasate | Istantanea iniziale e sessioni indipendenti (v1.14): il telefono partiva in ritardo del tempo di caricamento e poi derivava; pausa o salto su un lato non valevano per l'altro |
| Canale della sincronizzazione | Interrogazione HTTP dal player del telefono, ~1 s, timeout 2 s, giri persi ignorati | WebSocket del file manager: vive nella `MainActivity` e si chiude 30 s dopo che va in background, cioè proprio durante la visione sul telefono; spinta dalla TV: richiederebbe un canale indirizzato |
| Posizione della TV | La TV estrapola la propria copia di stato all'istante della risposta (orologio monotono, velocità, solo se in avanzamento effettivo); il telefono aggiunge metà del tempo di andata e ritorno e il tempo dalla ricezione; stima scartata oltre 800 ms di andata e ritorno | Orologi assoluti dei due dispositivi: non sincronizzati; copia di stato grezza: fino a 1 s di ritardo |
| Correzione dello scarto | Entro 120 ms nulla; fino a 2 s velocità del telefono ±8 % proporzionale (Media3 mantiene l'altezza del suono); oltre, salto alla posizione della TV più un anticipo imparato dall'esito dei salti (0–4 s, iniziale 500 ms); nessun salto per 3 s dopo il precedente né mentre il telefono carica | Solo salti: interruzioni continue per scarti piccoli; solo velocità: minuti per recuperare l'avvio |
| Comandi dal telefono | Play e pausa espliciti (non l'alternanza) e salto assoluto, legati al gettone del file; per 1,5 s il telefono non si corregge, finché la TV non riflette il comando | Alternanza: con due schermi sfasati produrrebbe l'effetto opposto; nessun inoltro: la pausa del telefono verrebbe annullata dal giro successivo |
| Posizione iniziale (indipendente) | Da elenco: punto salvato dalla TV se vale la pena riprenderlo | — |
| Progressi | Il telefono non scrive nel registro dei progressi della TV | Scrittura condivisa: le due visioni si sovrascriverebbero il punto di ripresa |
| Ritentativi | Sessione: 5 tentativi con attesa 1, 2, 4, 8, 8 s, poi «Riprova»; caricamento: quelli di ExoPlayer | Tentativi infiniti: consumo senza feedback |
| Classificazione errori | Stato HTTP se presente (403 → id rifiutato; 404/410/416 → file non più disponibile; 408/429/503 → rete; altro → server); altrimenti famiglia del codice Media3 (1003 e 2xxx → rete; 3xxx–5xxx → formato non supportato) | Un solo messaggio generico: l'utente non saprebbe se riprovare o riaprire |
| Indirizzo della TV | Ultimo indirizzo annunciato dalla stessa TV (stesso id), condiviso a livello di processo e seguito durante i ritentativi | Indirizzo fisso dell'avvio: un rinnovo DHCP interromperebbe la visione |
| Compatibilità | Aggiunte retrocompatibili (`Protocol.VERSION` invariato, MINOR); comandi visibili solo con TV ≥ `AppVersions.PHONE_VIEWING` (1.14.0); sincronizzazione solo con TV ≥ `AppVersions.PHONE_SYNC` (1.15.0), altrimenti aggancio con istantanea come in 1.14 | — |
| Ingresso da elenco | Icona nella barra di selezione, solo con un singolo video/audio spuntato e al posto di «Seleziona tutto», che ricompare dalla seconda voce | Nona icona fissa: sui telefoni da 360 dp non resterebbe spazio per il conteggio |
| Contrasto | Barra superiore del player al 90 % di opacità sul video: testo secondario ≥ 5,8:1 anche su fotogrammi bianchi (all'80 % scendeva a 4,1:1) | — |

## Formati non riproducibili e handoff (v1.15.2)

Analisi del flusso TV → telefono (gettone da `/api/stream/open`, flusso HTTP con `Range`,
sincronizzazione `/api/stream/sync`): nessun difetto trovato nello scambio di gettone, posizione e
percorso del file, che arriva da USB tramite il server della TV (il telefono non accede mai
direttamente al disco). I fallimenti osservati con gli AVI dipendevano dai formati:
- sulla TV un AVI non decodificabile chiudeva il player integrato (ripiego sul player esterno): a
  quel punto la TV non ha più un file «in riproduzione» da agganciare (409) e la posizione del
  player esterno non è leggibile;
- sul telefono ExoPlayer scartava in silenzio tracce video o audio non decodificabili: schermo
  nero o video muto senza alcun messaggio (il messaggio «formato non supportato» scattava solo con
  un errore esplicito, che in questi casi non arriva).

Decisioni:
- la TV non chiude più il player per un formato: passa a libVLC (vedi
  `player-integrato-playlist-resume.md`), quindi resta agganciabile e sincronizzabile;
- il telefono usa lo stesso `VlcPlayer` sul flusso HTTP: subito per le estensioni tipicamente non
  supportate, altrimenti dopo traccia video assente o non decodificabile, audio non decodificabile,
  errore di formato o nessun fotogramma in 8 s; la scelta vale per il file (anche nei ritentativi).
  Se fallisce anche libVLC compare l'errore esplicito «formato non supportato», con il player
  locale fermo;
- con un player esterno sulla TV (ultimo ripiego) l'aggancio non è possibile: resta «Guarda sul
  telefono» dall'elenco, suggerito dal messaggio della TV.

## Verifica

- Test JVM della sincronizzazione (v1.15): istantanea della TV (codifica, valori assurdi
  ripuliti, «attiva» senza gettone = inattiva, soglia di versione); politica del telefono (nessuna
  correzione entro la banda, velocità nel verso giusto e limitata, velocità della TV seguita,
  salto con anticipo e apprendimento dall'esito, niente salti ripetuti, pausa e riallineamento con
  la TV ferma, nessuna correzione con telefono in caricamento o rete lenta, comando locale non
  annullato dallo stato vecchio della TV, avvio di un nuovo file, limiti dell'anticipo).
- Test JVM: intervalli `Range` (forme valide, suffissi, file da oltre 4 GB, forme ignorate, 416),
  codifica e convalida del gettone, soglia di versione; registro dei gettoni (formato, stesso file
  → stesso gettone, gettone che sopravvive all'attività della TV, scadenza e rinnovo, scarto LRU,
  ritiro per disco, emissione concorrente); sessione del telefono (aggancio dalla posizione della
  TV, ritentativi crescenti e «Riprova», azzeramento dopo una riproduzione riuscita, errori
  definitivi, riconnessione a nuovo IP della stessa TV con posizione conservata, chiusura finale e
  solo locale, sostituzione del file, classificazione degli errori).
- Prova manuale end-to-end, con TV e telefono ≥ 1.14 nella stessa rete Wi-Fi e un disco USB con
  almeno un video:
  1. avviare un video sulla TV, «Guarda anche sul telefono»: il telefono parte dallo stesso punto
     e in pochi secondi è allineato (audio dei due dispositivi quasi coincidente);
  2. pausa sulla TV → pausa sul telefono; pausa e salto sul telefono → stessi effetti sulla TV;
     fine del file con autoplay → il telefono passa al successivo;
  3. chiudere sul telefono: la TV continua al punto giusto; riaprire, poi Stop dalla TV: il
     telefono continua da solo con l'avviso;
  4. con il telefono in finestrella, avviare un altro file sulla TV dall'elenco: il telefono lo segue;
  5. «Guarda sul telefono» da tocco lungo su un video, con la TV ferma;
  6. spegnere il Wi-Fi del telefono per 10 s durante la visione: avvisi di tentativo, ripresa
     dal punto raggiunto; tenerlo spento oltre i 5 tentativi: «Riprova»;
  7. scollegare il disco durante la visione: messaggio «file non più disponibile»;
  8. un file HEVC 10 bit o con audio DTS: messaggio di formato non supportato, TV invariata;
  9. diagnostica: le richieste del flusso compaiono nei log della TV (`RemoteServer`) e gli
     errori del telefono con codice Media3 e stato HTTP (`PhonePlayer`).

## Punti aperti

- Prove sull'hardware reale: PiP su Android 8–11 (ingresso da `onUserLeaveHint`) e 12+ (automatico);
  ritorno alla schermata principale con PiP in un task separato sui diversi launcher; salti in file
  MKV/MP4 molto grandi via SAF (Android 9–10) e POSIX.
- Carico sul disco: due letture contemporanee di un 4K ad alto bitrate da USB 2.0 possono causare
  stalli sulla TV. Da misurare con i log degli stalli; eventuale limite di letture contemporanee.
- Banda Wi-Fi verso il telefono per i remux 4K: nessuna transcodifica possibile sulla TV.
- Audio in background uscendo dall'app a schermo acceso senza finestrella: resta la pausa;
  controlli sulla schermata di blocco e cuffie Bluetooth (MediaSession) non ancora esposti, la
  notifica offre solo Pausa/Riprendi e Chiudi.
- Verifica sull'hardware: consumo e tenuta del Wi-Fi a schermo spento per un intero film, sui
  telefoni con risparmio energetico aggressivo (eventuale esclusione dall'ottimizzazione batteria).
- Precisione reale dell'allineamento: dipende dalla latenza audio dei due dispositivi (Bluetooth
  sul telefono aggiunge 150–300 ms non compensati) e dalla regolarità del Wi-Fi; da misurare.
- Riaggancio dopo che la TV ha chiuso il player: oggi il telefono resta sganciato per il resto
  della visione; si riaggancia riaprendo «Guarda anche sul telefono».
- Telefono in background senza finestrella: pausa locale e sincronizzazione sospesa, nessun
  audio in background.
