# Telecomando generale della TV e instradamento dei comandi (v1.10)

Categoria: controllo della TV dal telefono. Raccoglie le decisioni in vigore sul telecomando
generale (servizio di sistema Android TV Remote v2) e sulla sua convivenza con il canale companion
(Manager TV via WebSocket).

## Obiettivo

Il telefono deve comandare la TV come un telecomando qualunque (navigazione, OK, Indietro, Home,
volume, accensione dallo standby, tasti multimediali, apertura rapida di Netflix, Disney+, Prime
Video, Palinsesto) anche quando Manager TV non è in esecuzione o non è collegata; quando invece è
attiva, le funzioni proprie del manager (elenco, player integrato, file) restano sul canale
companion, con ripiego pulito tra i due canali.

## Decisioni in vigore

### Protocollo del telecomando generale
- **Servizio di sistema Android TV Remote v2** (porte 6466 comandi / 6467 abbinamento, mDNS
  `_androidtvremote2._tcp`), già usato dalla v1.7 per aprire l'app: attivo dall'accensione e
  indipendente dalle app installate. Protobuf codificato a mano in `:common` (nessuna libreria),
  esteso con pressione lunga (direzioni inizio/fine), codici dei tasti usati e lettura dello stato
  inviato dalla TV: volume di sistema (livello, massimo, muto), app in primo piano, accensione.
- Alternative scartate: *ADB in rete* (opzioni sviluppatore e autorizzazione non adatte all'uso
  domestico); *HDMI-CEC* (non raggiungibile da un telefono); *API dei produttori* (Tizen, webOS:
  una integrazione per marca, fuori dall'ambito Android TV); *iniezione di tasti dall'app TV*
  (richiede l'app in esecuzione e non raggiunge le altre app senza servizi di accessibilità).

### Sessione persistente
- Il canale dei comandi resta **aperto mentre il telefono è in primo piano** (chiuso dopo 30 s in
  background, come il companion): un tasto parte in millisecondi invece di pagare a ogni pressione
  connessione, TLS e presentazione (1–2 s), come faceva l'apertura una tantum della v1.7.
- Un solo ciclo di collegamento su thread di I/O legge i messaggi della TV, risponde ai ping e
  aggiorna lo stato; le scritture sono serializzate e hanno un timeout di 2 s: una scrittura
  bloccata fa chiudere il socket, che la sblocca e fa ripartire il ciclo. La UI non attende mai la
  rete oltre un breve margine (4 s) concesso a un tasto premuto mentre il canale si sta collegando.
- Riconnessione con attesa crescente 1 → 15 s, interrotta da eventi utili (companion appena
  collegato, nuovo abbinamento, tasto premuto); dopo una caduta di un canale già attivo si riprova
  dopo 0,5 s. Ogni tre fallimenti la TV viene cercata di nuovo in mDNS col nome salvato, perché
  dopo un riavvio può aver cambiato indirizzo (aggiornato nell'abbinamento).
- Silenzio oltre 20 s su un canale attivo (la TV invia un ping ogni pochi secondi) = canale morto.
- Errori di identità (telefono non più riconosciuto, certificato della TV cambiato) fermano i
  tentativi finché non si rifà l'abbinamento: ritentare non servirebbe.
- L'apertura di Manager TV via sistema riusa la sessione se è già attiva.

### Abbinamento solo su richiesta
- **Evoluzione**: dalla v1.7.1 l'abbinamento era un ripiego facoltativo per aprire l'app, mai
  proposto in automatico (requisito «nessun codice»). Il telecomando generale non può farne a meno
  (il codice lo genera e lo mostra il sistema della TV, nessuna app può leggerlo), ma resta **su
  richiesta**: pulsante «Abbina» nella scheda Telecomando e voce di menu, nessuna proposta
  automatica. Senza abbinamento i tasti funzionano come prima solo con Manager TV collegata; i
  controlli che dipendono dal sistema sono attenuati e al tocco spiegano cosa manca.
- Un abbinamento salvato (indirizzo, nome mDNS, impronta del certificato) è unico e condiviso tra
  apertura dell'app e telecomando generale; la chiave privata del telefono resta nell'AndroidKeyStore.

### Instradamento dei comandi
Comandi astratti (navigazione, volume, multimediali, Home di sistema, accensione, tasti di
sistema, app rapide) instradati da una regola pura con test JVM; un orchestratore prova i canali
nell'ordine indicato finché uno consegna il comando e traduce gli esiti in messaggi (diradati).

| Comando | Ordine dei canali |
|---|---|
| Pad, OK, Indietro | Companion se collegato, Manager TV è in primo piano sulla TV (o l'app in primo piano non è nota) e nessuna finestra esterna la copre, poi sistema; altrimenti solo sistema |
| Tasti multimediali | Companion solo se il player integrato è attivo, Manager TV è in primo piano e non è coperta, poi sistema; altrimenti sistema |
| Volume | Sistema (vale per ogni app e per l'audio via HDMI-CEC), poi companion |
| Home di sistema, accensione, Sorgente, Impostazioni, app rapide | Solo sistema |

- La conoscenza dell'app in primo piano viene dal servizio di sistema: così il pad non manda
  tasti all'elenco nascosto di Manager TV mentre sulla TV è aperta un'altra app.
- Alternativa scartata: tutto al sistema quando abbinato (pad identico al telecomando fisico
  anche dentro Manager TV); avrebbe cambiato la semantica dell'elenco usata finora dal pad.
- Il tasto casetta del pad del file manager resta la Home di Manager TV; quello della scheda
  Telecomando è la Home di sistema della TV.

### Finestre esterne sopra Manager TV (v1.16.0)
- Problema: con la conferma di installazione di un APK (o un'altra finestra di sistema) aperta
  sopra Manager TV, il pad del telefono non la comandava. Il servizio di sistema continua a
  indicare Manager TV come app in primo piano, quindi i tasti andavano al companion; Manager TV
  li consegna solo alle proprie finestre e l'iniezione verso altre app richiede `INJECT_EVENTS`,
  riservato al sistema (rifiutata, come confermano i log).
- Decisione: la TV pubblica nello `status` il campo `covered` (`TvStatus.uiCovered`), vero quando
  l'interfaccia è avviata ma nessuna finestra del processo ha il focus. Il controllo parte dai
  cambi di focus dell'activity e dei dialog dell'app, con un breve ritardo (250 ms) perché il
  focus si assesti sulla nuova finestra, e usa l'elenco delle finestre del processo
  (`WindowInspector`, Android 10+; su 8–9 si considera sempre non coperta). Fermata l'activity
  torna falso: decide di nuovo l'app in primo piano indicata dal sistema.
- Il telefono, con `covered`, manda pad e tasti multimediali solo al servizio di sistema; senza
  abbinamento il motivo è «abbinamento necessario». Un tasto arrivato comunque alla TV coperta
  (telefono precedente alla v1.16 o stato non ancora ricevuto) non muove l'elenco nascosto: la
  TV aggiorna lo stato e avvisa al massimo ogni 10 s di usare il telecomando della TV o di
  abbinare il telefono.
- Campo nuovo e facoltativo nel messaggio (assente = falso): retrocompatibile, versione MINOR.
- Alternative scartate: risposta per singolo tasto con nuovo invio al sistema (doppia latenza e
  nuovo tipo di messaggio); servizio di accessibilità sulla TV per iniettare i tasti
  (permesso invasivo, da abilitare a mano, rischio di rifiuto); tutto al sistema quando abbinato
  (cambierebbe la semantica del pad nell'elenco).

### App rapide
- Netflix, Disney+, Prime Video e **Palinsesto** (app IcaroComix, variante TV
  `com.icarocomix.icarotube.tv`); YouTube è stato sostituito da Palinsesto (v1.11).
- Elenco chiuso dei pacchetti in `:common` (`LaunchableApps`), condiviso da telefono e TV.
- App con link dichiarato (Netflix, Disney+, Prime Video): prima il servizio di sistema con il
  link; se dopo 4 s la TV riporta in primo piano un'altra app, ripiego sull'apertura per pacchetto
  tramite il Play Store; se anche questa non la porta in primo piano entro altri 4 s, messaggio al
  telefono. Senza abbinamento, o con il sistema irraggiungibile, apertura tramite Manager TV.
- **Palinsesto (v1.13)**: non dichiara alcun deep link (`palinsesto://open` non esiste nel suo
  manifest), quindi l'invio del link falliva sempre e il ripiego via Play Store, oltre a partire
  solo dopo 4 s e solo se la TV comunicava l'app in primo piano, viene rifiutato dal Play Store
  per un'app installata a mano (Netflix, Disney+ e Prime Video funzionano perché dichiarano i
  propri link).
- **Trampolino di Manager TV (v1.13.1)**: il servizio di sistema apre
  `icaromanagertv://launch?pkg=<pacchetto>`, dichiarato da un'activity invisibile di Manager TV
  (`AppLaunchActivity`, tema NoDisplay, task separato, fuori dai recenti). Avviata dal sistema è
  in primo piano, quindi apre l'app dal launcher della TV (`getLeanbackLaunchIntentForPackage`,
  poi launcher normale) senza il blocco degli avvii da background; funziona anche con Manager TV
  chiusa. Accetta solo i pacchetti di `LaunchableApps`. Se dopo 4 s l'app non è in primo piano
  (Manager TV assente o precedente alla 1.13.1) ripiego sullo Store e poi messaggio.
- **Evoluzione**: nella v1.13.0 Palinsesto passava prima dal messaggio companion `launch`; con
  Manager TV solo in background e senza permesso di sovrapposizione Android 10+ scarta l'avvio.
  Ora tutte le app seguono l'ordine sistema → companion; il companion resta il ripiego senza
  abbinamento.
- Messaggio companion `launch` (v1.13): la TV accetta solo i pacchetti di `LaunchableApps`
  (filtrati già dal decoder), li dichiara nelle `<queries>` del manifest (senza, da Android 11
  risulterebbero non installati) e rimanda l'esito negativo come toast, inoltrato al telefono.
  Il telefono lo usa solo con una TV ≥ 1.13 (`AppVersions.APP_LAUNCH`): una TV precedente lo
  scarterebbe in silenzio. Da Android 10 l'avvio da background richiede il permesso di
  sovrapposizione, già chiesto dalla procedura permessi della TV; senza, la TV lo segnala.
- Alternative scartate: *aggiungere il deep link a Palinsesto* (modifica a un progetto esterno,
  non risolve le versioni già installate; resta possibile in futuro, il telefono lo userebbe come
  link dichiarato); *intent URI* (`intent:#Intent;package=…`) via servizio di sistema (gestione
  non documentata e diversa tra firmware).
- Riscontro: «Apertura di …» sotto i riquadri finché la TV non comunica l'app in primo piano
  (al massimo 8 s).
- **Riquadri** a rettangolo arrotondato (non ovali) con icona sopra il nome, tre per riga.
  Icona, in ordine: logo incluso nell'app (solo Palinsesto, app dello stesso autore); icona vera
  della versione per telefono se installata (visibilità dichiarata con `<queries>` per i tre
  pacchetti, nessun permesso); altrimenti monogramma disegnato in codice nel colore del marchio.
  Alternativa scartata: includere i loghi di Netflix, Disney+ e Prime Video nell'APK (marchi di
  terzi). Il riquadro di Manager TV usa l'icona dell'app.

### Accensione
- Tasto accensione = `KEYCODE_POWER` (accende dallo standby o spegne); la TV comunica se è accesa
  e la scheda Telecomando lo mostra. L'apertura di Manager TV invia `KEYCODE_WAKEUP` (solo
  accensione) se la TV è in standby.
- Funziona solo se la TV tiene attiva la rete in standby (impostazione del produttore: «Rete in
  standby», «Accensione remota», «Avvio rapido»). Wake-on-LAN non implementato: richiederebbe il
  MAC della TV inserito a mano (non leggibile dalle app da Android 11) e funziona di rado via Wi-Fi.

### Interfaccia
- **Play/Pausa (v1.13)**: il tasto della scheda Telecomando usa la stessa fonte di verità dei
  tasti del Manager, lo stato del player pubblicato dalla TV (`PlaybackState.playing`, che è
  l'intenzione play/pausa e non lo stato istantaneo del buffer, così il tasto non lampeggia
  durante le ricariche): Pausa in riproduzione, Riproduci in pausa o a player fermo, con
  descrizione per l'accessibilità coerente. Il cambio arriva dalla TV qualunque sia l'origine
  (telefono, Manager, telecomando fisico, TV). Per le altre app lo stato non è noto al telefono
  (il servizio di sistema non lo comunica): il tasto mostra Riproduci e invia comunque play/pausa.
- **Gerarchia della scheda (v1.13)**: una sola riga di stato (telecomando di sistema e Manager TV
  insieme) con accensione a destra; riga «in riproduzione» del player di Manager TV (titolo,
  stato, tempo; il tocco apre i comandi completi); pad; trasporto con play/pausa più grande e
  bordato d'accento (distinto dall'OK pieno del pad); volume con livello tra i tasti; app con
  riscontro di apertura; Sorgente e Impostazioni, usati di rado, in fondo con etichetta. Nessuna
  funzione rimossa. Controlli di sistema attenuati senza abbinamento con opacità 0,55 (testo
  attenuato ≥ 3:1 sul fondo).
- Scheda **Telecomando** come schermata iniziale, barra in basso Telecomando / File manager (il
  player resta raggiungibile dal file manager e dalla mini-barra). All'avvio, se l'ultima scheda
  scelta era il file manager e Manager TV si collega entro 1,5 s, si torna lì, salvo scelta
  dell'utente nel frattempo.
- Barra in basso realizzata con i pulsanti già in uso nel progetto, senza introdurre Material
  Components.
- **Riquadro Manager TV (v1.17.0)**: quando l'apertura sulla TV riesce (comando arrivato
  all'app TV, anche dopo l'attesa o tramite il servizio di sistema), il telefono passa alla
  scheda File manager come con il pulsante in basso, scelta ricordata per l'avvio successivo.
  Con apertura fallita o annullata resta sul Telecomando. La voce di menu «Apri sulla TV» non
  cambia scheda. Richiesta tenuta nel ViewModel, così sopravvive a una rotazione durante l'attesa.
- Sulla scheda Telecomando i tasti volume del telefono comandano la TV; senza alcun canale
  disponibile regolano il telefono. «Indietro» del telefono chiude l'app (l'Indietro della TV è
  sul pad).
- Lato TV nessuna modifica; nessun permesso nuovo nel manifest del telefono.

## Scoperte

- La TV invia lo stato del volume e l'app in primo piano subito dopo l'attivazione della sessione
  e a ogni cambio, nello stesso canale dei comandi: non servono richieste esplicite.
- **Chiusura dei canali TLS fuori dal main thread (v1.10.1)**: con TLS 1.3 chiudere il socket
  invia alla TV il messaggio di fine sessione, quindi è un'operazione di rete; sul main thread
  Android la blocca con NetworkOnMainThreadException. Il difetto (presente dalla v1.7) faceva
  segnalare come fallito un abbinamento che la TV aveva accettato, senza salvarlo sul telefono;
  nella sessione persistente avrebbe causato un crash alla chiusura. Ogni chiusura dei canali
  verso la TV avviene ora su un thread di I/O, qualunque sia il thread che la richiede.
- Un massimo del volume assente o nullo indica volume non gestito dalla TV (uscita fissa): in quel
  caso non viene mostrato nessun livello.

## Punti aperti

- Verifica su hardware reale: latenza dei tasti, ripresa dopo standby e cambio di rete, link delle
  app rapide sui firmware disponibili, accensione dallo standby con le diverse impostazioni.
- Pressione lunga dal telefono (OK tenuto premuto per i menu contestuali): supportata dal
  protocollo, non ancora esposta nella UI.
- Più TV abbinate contemporaneamente: oggi l'abbinamento è unico.
- Conferma di installazione chiesta dal telefono che non risponde nemmeno al telecomando fisico
  (dalla TV invece risponde): causa non ancora individuata, i due percorsi nel codice coincidono
  salvo l'avvio da background tramite la finestra overlay. Dalla v1.16 il log della TV indica
  quale percorso è stato usato e i cambi di focus; per chiudere serve anche il logcat di sistema
  (`adb logcat` completo) durante la riproduzione del problema.
- Tastiera del telefono verso i campi di testo delle altre app (IME del protocollo) non gestita.
- Wake-on-LAN facoltativo per lo standby profondo, con MAC inserito a mano.
- Verifica sulla TV dell'apertura di Palinsesto tramite il trampolino, con Manager TV in primo
  piano, in background e chiusa, e del messaggio con una TV senza Manager TV 1.13.1.
- Stato play/pausa delle altre app (Netflix, Palinsesto…): non esposto dal servizio di sistema;
  servirebbe un `MediaSessionManager` lato TV con accesso alle notifiche, non previsto.
- La documentazione di `docs/` è ancora organizzata per singolo lavoro: da accorpare per
  categoria (questo file è la categoria «controllo della TV dal telefono», in cui far confluire
  pad, volume, apertura remota).
