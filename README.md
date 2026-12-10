# Manager TV

File manager per Android TV con telecomando da smartphone.

- **Manager TV** (app TV): sfoglia i dischi USB collegati al televisore e riproduce video e
  musica con il player integrato (Media3 ExoPlayer): miniatura in basso a destra mentre si sfoglia,
  ripresa dal punto interrotto (con barra della parte già vista nelle righe dell'elenco, anche
  sul telefono), file precedente/successivo e riproduzione automatica della cartella. Foto, altri formati e codec non decodificabili passano al player installato (VLC,
  MX Player, Kodi…).
- **Manager TV Remote** (app smartphone): trova da sola la TV nella rete Wi-Fi, rispecchia in
  tempo reale cartelle e selezione, cerca con la tastiera del telefono, avvia i file sulla TV,
  offre un pad direzionale e una schermata Player (pausa, salti, inizio/fine, precedente/successivo,
  autoplay, miniatura/schermo intero sulla TV, volume della TV, sottotitoli e impostazioni del
  player della TV) con mini-barra per tornarci dal file manager; apre l'app sulla TV da remoto,
  anche con la TV appena riaccesa, senza codici né passaggi sulla TV. Dalla v1.10 è anche un
  **telecomando generale** della TV (Android TV / Google TV): pad, Home, accensione/standby,
  volume, tasti multimediali e avvio rapido di Netflix, Disney+, Prime Video e Palinsesto, anche con
  Manager TV chiusa sulla TV (abbinamento una tantum).

Architettura, decisioni e limiti: [docs/icaromanagertv-architettura.md](docs/icaromanagertv-architettura.md);
player integrato, miniatura, ripresa e playlist: [docs/player-integrato-playlist-resume.md](docs/player-integrato-playlist-resume.md);
barra di avanzamento nelle righe: [docs/avanzamento-righe-elenco.md](docs/avanzamento-righe-elenco.md);
schermo sempre acceso durante la riproduzione ed esportazione dei log: [docs/schermo-acceso-ed-esportazione-log.md](docs/schermo-acceso-ed-esportazione-log.md);
volume della TV dal telefono: [docs/volume-tv-dal-telefono.md](docs/volume-tv-dal-telefono.md);
controlli del player e pad del telefono come telecomando: [docs/pad-telefono-come-telecomando.md](docs/pad-telefono-come-telecomando.md);
OK = pausa, Giù = timeline, apertura dell'app e pannelli del player dal telefono: [docs/ok-pausa-timeline-avvio-remoto.md](docs/ok-pausa-timeline-avvio-remoto.md);
Indietro a due livelli, pad del telefono, avvio a freddo dal telefono e ricerca ricorsiva di default: [docs/indietro-pad-avvio-a-freddo-ricerca.md](docs/indietro-pad-avvio-a-freddo-ricerca.md);
nuovo nome e nuova icona: [docs/nome-manager-tv-e-nuova-icona.md](docs/nome-manager-tv-e-nuova-icona.md);
scroll sincronizzato, interruttore di sincronizzazione, operazioni sui file e trasferimenti telefono ↔ TV: [docs/sincronizzazione-operazioni-file-trasferimenti.md](docs/sincronizzazione-operazioni-file-trasferimenti.md);
telecomando generale e instradamento dei comandi tra companion e servizio di sistema: [docs/telecomando-generale.md](docs/telecomando-generale.md);
visione sul telefono sincronizzata con la TV o indipendente: [docs/visione-sul-telefono.md](docs/visione-sul-telefono.md).

## Telecomando generale (v1.10)

Il telefono si apre sulla scheda **Telecomando** (barra in basso: Telecomando / File manager; se
l'ultima scheda usata era il file manager e Manager TV si collega subito, riparte da lì).

| Situazione sulla TV | Cosa funziona | Canale |
|---|---|---|
| Manager TV in primo piano e collegata | Pad con la semantica dell'elenco (Sinistra risale, OK apre), player integrato | App TV (WebSocket) |
| Altra app o schermata Home, telefono abbinato | Pad, OK, Indietro, Home, accensione, volume, tasti multimediali, Sorgente, Impostazioni, app rapide | Servizio di sistema della TV |
| Manager TV non in esecuzione, telefono abbinato | Come sopra; «Manager TV» la apre | Servizio di sistema della TV |
| Telefono non abbinato | Solo con Manager TV collegata (comportamento delle versioni precedenti) | App TV |

Abbinamento (una tantum, solo su richiesta): pulsante «Abbina» nella scheda Telecomando o menu ⋮ ›
«Abbina la TV (telecomando generale)…»; la TV mostra un codice di 6 caratteri da digitare sul
telefono. Il volume va al sistema anche con Manager TV aperta (vale per ogni app e per l'audio via
HDMI-CEC); se il canale di sistema non risponde il comando passa all'app TV e viceversa. I tasti
volume del telefono, sulla scheda Telecomando, regolano la TV.

Requisiti e limiti dipendenti dalla TV:
- TV o box **Android TV / Google TV** con il servizio di sistema «Android TV Remote» (lo stesso
  dell'app Google TV); non coperte le TV Tizen, webOS e simili;
- **accensione dallo standby**: funziona se la TV tiene la rete attiva in standby («Rete in
  standby», «Accensione remota», «Avvio rapido»: il nome dipende dal produttore); dallo standby
  profondo nessun comando via rete la raggiunge;
- **app rapide**: si aprono se installate sulla TV; se il link dell'app non viene gestito si
  ripiega sull'apertura per pacchetto (Play Store). Palinsesto non dichiara un link e il Play Store
  rifiuta un'app installata a mano: dalla v1.13.1 la apre Manager TV (serve Manager TV ≥ 1.13.1
  installata sulla TV, anche chiusa) tramite un suo link che il servizio di sistema sa aprire;
  senza abbinamento la apre Manager TV collegata. Sotto i riquadri compare «Apertura di …» e, se
  l'app non arriva in primo piano, un messaggio con il motivo probabile;
- telefono e TV sulla stessa rete; se il router filtra mDNS si usa l'ultimo indirizzo noto.

Scheda Telecomando (v1.13): una riga di stato con accensione a destra; con un file in
riproduzione su Manager TV una riga con titolo, stato (in riproduzione, in pausa, caricamento) e
tempo, che al tocco apre i comandi completi del player; il tasto play/pausa, in evidenza, mostra
Pausa durante la riproduzione e Riproduci in pausa o a player fermo, qualunque sia l'origine del
comando. Sorgente e Impostazioni della TV sono in fondo, con etichetta.

## Uso del player

| Dove | Azione | Effetto |
|---|---|---|
| TV, schermo intero | OK con i controlli nascosti | Pausa (compaiono i controlli, focus su Play) / ripresa |
| TV, schermo intero | Giù con i controlli nascosti | Controlli con il focus sulla barra temporale; Giù ancora: sottotitoli, impostazioni |
| TV, schermo intero | Su/Sinistra/Destra con i controlli nascosti | Controlli con il focus su Play/Pausa |
| TV, schermo intero | Indietro con i controlli visibili | Nasconde i controlli (il video resta a schermo intero) |
| TV, schermo intero | Indietro con i controlli nascosti | Video in miniatura, file manager navigabile (il video continua) |
| TV, miniatura | OK sulla miniatura o «Torna al player» | Schermo intero |
| TV | «Chiudi il player» / tasto Stop | Ferma e salva la posizione |
| TV | Tasti multimediali del telecomando | Play/pausa, avanti/indietro, successivo/precedente in ogni vista |
| Telefono, Player | «File manager» o Indietro | Torna all'elenco senza toccare la TV |
| Telefono, file manager | Mini-barra in basso | Torna al Player (pulsante play/pausa diretto) |
| Telefono, Player | «Miniatura sulla TV» / «Schermo intero sulla TV» | Cambia la disposizione sulla TV |
| Telefono, Player | Muto, −, cursore, + (riga «Volume della TV») | Volume di sistema della TV (indicatore visibile sulla TV) |
| Telefono, Player | Tasti volume del telefono | Alzano/abbassano il volume della TV (scollegato: volume del telefono) |
| Telefono, Player | «Telecomando» in alto a destra | Mostra il pad: sulla TV a schermo intero muove il focus tra i controlli del player, OK li attiva, Indietro riduce a miniatura |
| Telefono, Player | «Sottotitoli» / «Impostazioni» | Apre sulla TV il selettore dei sottotitoli / il pannello impostazioni (audio, velocità) e mostra il pad per sceglierne le voci |
| Telefono, menu | «Apri l'app sulla TV» (icona schermo) | Porta Manager TV in primo piano sulla TV, attendendo fino a un minuto la TV appena accesa |
| Telefono, menu ⋮ | «Abbina la TV (facoltativo)…» | Solo per TV che bloccano l'avvio automatico: abbinamento con codice al servizio di sistema, usato come ripiego |
| Telefono, pad | Home (casetta) | Schermata principale dell'app sulla TV: app in primo piano, video in miniatura, archivi |
| Telefono, file manager | Pad nell'elenco | Su/Giù selezione, Sinistra risale (alla radice: va al pannello laterale), Destra/OK apre |
| Telefono, pad | Fuori dall'elenco (pannello, ricerca, dialog, ripresa) | Stesso effetto dei tasti direzionali del telecomando della TV |
| Telefono, pad | Manager TV non in primo piano (v1.10, con abbinamento) | Tasti di sistema della TV, come il telecomando fisico |

La ricerca guarda anche nelle sottocartelle per impostazione predefinita; la casella «Anche nelle sottocartelle»
la disattiva e la TV ricorda la scelta.

Riaprendo un file già iniziato (oltre 15 s e prima degli ultimi 30 s / 95%) TV e telefono chiedono
se riprendere: risponde il primo, senza risposta la TV riprende da sola dopo 15 s. La playlist è
formata dai file dello stesso tipo (video o audio) visibili nell'elenco quando si avvia la
riproduzione, filtro di ricerca compreso.

Il volume è quello di sistema della TV: i cambi fatti con il telecomando della TV compaiono sul
telefono entro un secondo. Sui box HDMI con volume fisso (gestito dal televisore via HDMI-CEC) il
telefono mostra solo i tasti −/+/muto, senza cursore.

File molto pesanti (v1.13): il buffer del player è dimensionato sulla memoria concessa all'app
(circa un terzo dell'heap, 32–256 MB) invece dei ~20 MB predefiniti per i file locali, e un errore
transitorio di lettura o uno stallo prolungato fa ripartire il player dallo stesso punto (fino a
3 volte in 2 minuti) invece di chiuderlo. Durata e frequenza degli stalli finiscono nei log
esportabili: stalli frequenti con un remux 4K indicano un disco USB lento (meglio USB 3 e
alimentazione propria) o un file system lento (NTFS su alcune TV), non un limite del player.

Durante la riproduzione (non in pausa) la TV tiene lo schermo acceso: niente salvaschermo né
standby per inattività, che prima mettevano in pausa il video dopo circa 20 minuti.

## Visione sul telefono (v1.14, sincronizzata dalla v1.15)

Un video o un audio del disco della TV si può guardare anche sul telefono: il telefono riproduce
con un proprio player il file letto in streaming dalla TV (HTTP con richieste `Range`, salti senza
scaricare il resto).

- **Guarda anche sul telefono** (schermata del player della TV): la visione **passa al telefono
  senza ricominciare** e resta **in sincrono** con la TV (caso tipico: ci si sposta in un'altra
  stanza senza fermare il film). Il telefono segue posizione, pausa, velocità e passaggio al file
  successivo della TV, correggendo i piccoli scarti con la velocità di riproduzione (±8 %,
  impercettibile) e quelli oltre 2 s con un salto. Play, pausa e salti dati sul telefono valgono
  anche per la TV. Tornati davanti alla TV basta chiudere il telefono: la TV è già al punto giusto.
  Se la TV chiude il player, il telefono prosegue da solo.
- **Guarda sul telefono** (tocco lungo su un solo video/audio, icona del telefono nella barra di
  selezione): il telefono parte dal punto salvato dalla TV, la TV non viene toccata.
- **Chiudi** sul telefono (X, Indietro, chiusura della finestrella) ferma solo il telefono; **Stop**
  sulla TV, o dal telecomando del player della TV, ferma solo la TV.
- **Finestrella** (Picture-in-Picture, anche uscendo con Home): la visione continua mentre si usa
  il file manager o il Telecomando, per esempio per avviare o fermare la TV.
- Interruzioni di rete: fino a 5 nuovi tentativi automatici dal punto raggiunto (anche se la TV
  cambia indirizzo), poi **Riprova**. Disco scollegato o app della TV riavviata: il file va riaperto
  dall'elenco. Codec non supportati dal telefono (es. alcuni HEVC 10 bit, DTS, TrueHD): messaggio
  esplicito, la TV continua.

Serve Manager TV ≥ 1.14 sulla TV: con una TV precedente i pulsanti non compaiono; la visione
sincronizzata richiede la TV ≥ 1.15 (con una TV 1.14 il telefono parte dal punto della TV e poi
procede da solo). I file 4K ad
alto bitrate possono superare la banda Wi-Fi verso il telefono (non c'è transcodifica), e due
letture contemporanee su un disco USB 2.0 lento possono rallentare anche la TV.

## Sincronizzazione e operazioni sui file (v1.9)

| Dove | Azione | Effetto |
|---|---|---|
| Telefono | Interruttore «Sincronizza con la TV» (attivo di default) | Attivo: la TV segue cartelle, selezione **e scorrimento** del telefono e viceversa. Spento: telefono e telecomando della TV navigano ciascuno per conto proprio |
| TV, pannello laterale | Casella «Segui lo smartphone» | Stesso interruttore, visto e comandato dalla TV |
| Telefono / TV | Riattivazione della sincronizzazione | La TV si porta sulla posizione del telefono (cartella, ricerca, selezione, scorrimento) |
| Telefono | Pressione prolungata su una voce (v1.12) | Selezione multipla: i tocchi successivi aggiungono o tolgono voci; barra con Seleziona tutto, Copia, Taglia, Rinomina (una voce), Scarica sul telefono (solo file; più file in una cartella scelta), Elimina. «Indietro» chiude la selezione |
| Telefono / TV | Apertura di un file `.apk` (v1.12) | La TV lo installa: copia nell'installer di sistema con avanzamento, conferma a schermo sulla TV (telecomando o pad del telefono), esito su TV e telefono |
| Telefono | Barra «Appunti» → «Incolla qui» | Incolla nella cartella aperta sul telefono |
| Telefono | «Carica» nella barra in basso | Copia o sposta file del telefono (più file) nella cartella aperta della TV |
| Telefono, menu ⋮ | «Nuova cartella» | Crea una cartella nella cartella aperta |
| TV | Tasto Menu, OK tenuto premuto su una voce o «Operazioni sui file» | Copia, Taglia, Incolla qui, Rinomina, Elimina, Nuova cartella, Svuota appunti, Annulla operazione |

Gli appunti sono unici e stanno sulla TV: si copia dal telefono e si incolla col telecomando, o
viceversa. Le operazioni lunghe mostrano l'avanzamento su TV e telefono e si possono annullare
(un file lasciato a metà viene eliminato). Il pad del telefono resta un telecomando della TV anche
con la sincronizzazione spenta. I trasferimenti telefono ↔ TV girano in un servizio in primo piano
del telefono con notifica e pulsante «Annulla»: continuano anche uscendo dall'app.

Operazioni su più voci: servono telefono e TV entrambi dalla v1.12 (con una TV precedente il
telefono lo segnala invece di agire sulla sola prima voce). Installazione di APK: la prima volta
la TV apre l'impostazione «Installa app sconosciute» per Manager TV (`installa-tv.sh` la concede
già via ADB); i pacchetti divisi (`.apks`, `.xapk`) non sono gestiti.

Scrittura sui dischi: da Android 11 serve «Accesso a tutti i file»; fino ad Android 10 il
permesso di archiviazione (e i dischi USB sono scrivibili solo tramite «Aggiungi cartella»). Dalla
v1.9.1 l'app chiede tutti i permessi necessari al primo avvio di ogni nuova versione installata
(Android non concede i permessi speciali durante l'installazione, se non via ADB con
`installa-tv.sh`) e ripropone subito la richiesta sulla TV se un'operazione fallisce per un
permesso mancante. I dischi montati in sola lettura (spesso NTFS) vengono segnalati come tali:
nessun permesso li rende scrivibili. Le cartelle aggiunte con «Aggiungi
cartella» (SAF) prima della v1.9 erano autorizzate in sola lettura: per scriverci vanno aggiunte
di nuovo.

## Log di diagnostica

Entrambe le app scrivono i propri log su file (rotazione, massimo ~5 MB per app) e li esportano
come ZIP:

| Dove | Come | Risultato |
|---|---|---|
| TV | Pannello › «Esporta log» › Salva in Download | `Download/ManagerTV/managertv-tv-log-<data>.zip` |
| TV | Pannello › «Esporta log» › Salva nella cartella aperta | ZIP nella cartella del disco USB aperta (se scrivibile) |
| TV | Pannello › «Esporta log» › Condividi… | Invio a un'app della TV (email, Drive, Bluetooth…) |
| Telefono | Menu ⋮ › «Esporta log (TV + telefono)» | Un unico ZIP con `tv/` e `telefono/`, salvato dove si sceglie |

Il pacchetto contiene `info.txt` (dispositivo, memoria, stato di server e player), i file di log
ruotati, `crash.log` (eccezioni fatali) e un'istantanea finale di logcat; il player registra ogni
evento (tag `PlaybackController` e `PlayerEvents`). Il telefono scarica i log della TV da
`GET /api/logs?id=<id TV>` (solo rete locale, id ricevuto nel saluto WebSocket).

## Struttura

| Modulo | Contenuto |
|---|---|
| `common` | Protocollo JSON/WebSocket, beacon UDP, ricerca condivisa, adattatore dell'elenco, dialog Info / Crediti, log su file ed esportazione ZIP, tema, icone |
| `app-tv` | Player integrato Media3 con miniatura, posizioni salvate su SQLite, server NanoHTTPD/WebSocket, annuncio NSD + beacon UDP, servizio in primo piano, accesso ai dischi (POSIX + SAF), avvio dei player, UI Leanback |
| `app-mobile` | Ricerca della TV (NSD + UDP), client OkHttp con riconnessione automatica, sessione persistente con il servizio di sistema della TV, instradamento dei comandi, UI telecomando |

## Compilazione

Requisiti: JDK 17+ (testato con 21), Android SDK con platform 36 (`local.properties` → `sdk.dir`).

```bash
./gradlew distApk                       # release di entrambe le app → build/outputs/apk/
./gradlew :common:testDebugUnitTest     # test unitari (protocolli)
./gradlew :app-mobile:testDebugUnitTest # test unitari (instradamento dei comandi)
./gradlew assembleDebug                 # APK di debug
```

`distApk` produce in `build/outputs/apk/`:

- `app-tv-release.apk`, `app-mobile-release.apk`
- `ManagerTV-app-tv-<versione>.apk`, `ManagerTV-app-mobile-<versione>.apk`

Le release sono firmate con la chiave di debug locale (app per installazione manuale).
`gradle.properties` è impostato per un PC con poche risorse: niente daemon né build parallele.

## Versione

Unica per le due app, in `version.properties` (SemVer):

- **MAJOR**: modifiche non retrocompatibili, in particolare un cambio di `Protocol.VERSION`
  (TV e telefono con MAJOR diverse non si parlano);
- **MINOR**: nuove funzionalità retrocompatibili;
- **PATCH**: correzioni e piccola manutenzione.

`versionCode` va incrementato di 1 a ogni rilascio.

## Installazione e primo avvio

```bash
./installa-tv.sh <tv>          # es. ./installa-tv.sh 192.168.1.50:5555 (ADB via rete o USB)
adb -s <telefono> install build/outputs/apk/app-mobile-release.apk
```

`installa-tv.sh` installa l'app TV, le concede i permessi (lettura, «Accesso a tutti i file»,
«Mostra sopra altre app», «Installa app sconosciute»), la esclude dall'ottimizzazione della batteria e la avvia una volta:
sulla TV non serve nessun passaggio manuale. Installando l'APK in altro modo, al primo avvio
l'app guida l'utente nella concessione dei permessi (lettura, «Accesso a tutti i file», «Mostra
sopra altre app»), una schermata di sistema alla volta. Il primo avvio è indispensabile perché Android
tiene «ferma» un'app appena installata finché non viene aperta.

Sul telefono basta aprire Manager TV Remote sulla stessa rete Wi-Fi: la TV viene trovata,
collegata e ricordata da sola.

Da allora il server della TV resta in ascolto: riparte da solo all'accensione (anche dopo aver
staccato la spina), dopo ogni aggiornamento e se il sistema lo chiude. «Apri l'app sulla TV» sul
telefono attende la TV fino a un minuto (il tempo di avvio dopo l'accensione) e la porta in primo
piano, senza codici né conferme. Non riparte se è stato spento con «Spegni server ed esci» nel
pannello (fino alla successiva apertura dell'app).

Facoltativo ma necessario per il telecomando generale: «Abbina» (scheda Telecomando o menu ⋮):
abbinamento una tantum con il servizio di controllo remoto di Android TV (la TV mostra un codice
da digitare sul telefono, generato dal sistema della TV e non leggibile dalle app). Serve a
comandare la TV con Manager TV chiusa e come ripiego per aprire l'app sui firmware che ne
bloccano l'avvio automatico.

Installazione manuale senza script: `adb install` dell'APK, poi sulla TV aprire Manager TV,
concedere lettura e «Accesso ai file» e abilitare «Avvio dal telefono»; oppure:

```bash
adb shell appops set --uid com.icarocomix.icaromanagertv.tv MANAGE_EXTERNAL_STORAGE allow
adb shell appops set com.icarocomix.icaromanagertv.tv SYSTEM_ALERT_WINDOW allow
adb shell appops set com.icarocomix.icaromanagertv.tv REQUEST_INSTALL_PACKAGES allow
```

## Rete

| Porta | Uso |
|---|---|
| TCP 47810 (o libera) | HTTP/WebSocket della TV (`/ws`, `/api/info`, `/api/logs`, `/api/upload`, `/api/download`, `/api/stream/open`, `/api/stream`) |
| UDP 47811 | Beacon della TV e sonde del telefono (broadcast) |
| mDNS | Servizio `_icaromgrtv._tcp` |
| TCP 6466 / 6467 (sistema della TV) | Servizio di controllo remoto di Android TV (`_androidtvremote2._tcp`): comandi / abbinamento, usati dal telefono come telecomando generale (sessione persistente in primo piano) e per aprire l'app |

## Grafica

La sorgente dell'icona è `art/icona.png`. Dopo averla sostituita si rigenerano icona adattiva
(primo piano e monocromo per le icone a tema, `common/src/main/res/drawable-<densità>`), logo
(`drawable-nodpi/logo_manager_tv.png`) e banner TV:

```bash
python3 -I art/genera_icone.py
python3 -I art/genera_banner.py app-tv/src/main/res/drawable-xhdpi/tv_banner.png
```

Una sorgente più grande (512 o 1024 px) rende l'icona più nitida sugli schermi ad alta densità.

## Crediti

Applicazione creata da **IcaroComix** (schermata Info / Crediti delle due app).
