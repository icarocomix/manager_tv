package com.icarocomix.icaromanagertv.mobile.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.activity.result.contract.ActivityResultContract
import android.text.Editable
import android.text.TextWatcher
import android.content.res.ColorStateList
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.icarocomix.icaromanagertv.common.log.AppLogs
import com.icarocomix.icaromanagertv.common.files.FileNames
import com.icarocomix.icaromanagertv.common.protocol.AppVersions
import com.icarocomix.icaromanagertv.common.protocol.ClientMessage
import com.icarocomix.icaromanagertv.common.protocol.Entry
import com.icarocomix.icaromanagertv.common.protocol.EntryKind
import com.icarocomix.icaromanagertv.common.protocol.StreamTicket
import com.icarocomix.icaromanagertv.common.protocol.FileOpKind
import com.icarocomix.icaromanagertv.common.protocol.TvStatus
import com.icarocomix.icaromanagertv.common.protocol.Listing
import com.icarocomix.icaromanagertv.common.protocol.PlaybackState
import com.icarocomix.icaromanagertv.common.protocol.PlayerAction
import com.icarocomix.icaromanagertv.common.protocol.RemoteState
import com.icarocomix.icaromanagertv.common.protocol.TvView
import com.icarocomix.icaromanagertv.common.protocol.UiCommand
import com.icarocomix.icaromanagertv.common.search.SearchText
import com.icarocomix.icaromanagertv.common.ui.CreditsDialog
import com.icarocomix.icaromanagertv.common.ui.CrumbBar
import com.icarocomix.icaromanagertv.common.ui.EntryAdapter
import com.icarocomix.icaromanagertv.common.util.TimeFormat
import com.icarocomix.icaromanagertv.mobile.R
import com.icarocomix.icaromanagertv.mobile.client.Connection
import com.icarocomix.icaromanagertv.mobile.discovery.TvEndpoint
import com.icarocomix.icaromanagertv.mobile.launch.StartState
import com.icarocomix.icaromanagertv.mobile.remote.NavKey
import com.icarocomix.icaromanagertv.mobile.remote.TvCommand
import com.icarocomix.icaromanagertv.mobile.remote.VolumeKey
import com.icarocomix.icaromanagertv.mobile.transfer.TransferCenter
import com.icarocomix.icaromanagertv.mobile.transfer.TransferJob
import com.icarocomix.icaromanagertv.mobile.transfer.TransferState
import com.icarocomix.icaromanagertv.mobile.watch.PhonePlayerActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.icarocomix.icaromanagertv.common.R as CommonR

/**
 * Telecomando: specchio dello stato della TV. Il filtro di ricerca viene applicato subito anche
 * in locale (stessa regola della TV, [SearchText]), così l'elenco reagisce a ogni lettera senza
 * attendere il giro di rete; la TV riceve la query e mostra lo stesso risultato.
 */
class MainActivity : AppCompatActivity() {

    private val viewModel: MainViewModel by viewModels()

    /** Scelta del file di destinazione dei log (Download, Drive, …) con il selettore di sistema. */
    private val createLogsDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            toast(getString(R.string.logs_working))
            viewModel.exportLogs(uri)
        }
    }

    /** Scelta dei file del telefono da caricare sulla TV (selettore di sistema, più file). */
    private val pickUploads = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val request = pendingUpload
        pendingUpload = null
        if (request == null || uris.isNullOrEmpty()) return@registerForActivityResult
        // Permesso persistente finché il servizio lavora: l'activity può chiudersi nel frattempo.
        // Lo rilascia il servizio a trasferimento concluso. La scrittura serve a "sposta".
        uris.forEach { uri ->
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }.onFailure {
                runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
        }
        startTransfer(TransferJob.Upload(request.tv, request.seq, uris, request.move))
    }

    /** Scelta del file di destinazione sul telefono per uno scaricamento dalla TV. */
    private val createDownload = registerForActivityResult(CreateDocumentWithType()) { uri ->
        val request = pendingDownload
        pendingDownload = null
        if (request == null || uri == null) return@registerForActivityResult
        startTransfer(TransferJob.Download(request.tv, request.seq, request.index, request.name, request.size, uri))
    }

    /** Notifiche (Android 13+): servono solo a vedere l'avanzamento, i trasferimenti partono comunque. */
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private class UploadRequest(val tv: TvEndpoint, val seq: Int, val move: Boolean)
    private class DownloadRequest(val tv: TvEndpoint, val seq: Int, val index: Int, val name: String, val size: Long)

    private class FolderDownloadRequest(val tv: TvEndpoint, val seq: Int, val files: List<Pair<Int, Entry>>, val skippedFolders: Int)

    /** Cartella del telefono in cui scaricare più file (v1.12). */
    private val pickDownloadFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val request = pendingFolderDownload
        pendingFolderDownload = null
        if (request == null || tree == null) return@registerForActivityResult
        selection.clear()
        startFolderDownload(request, tree)
    }

    private var pendingUpload: UploadRequest? = null
    private var pendingDownload: DownloadRequest? = null
    private var pendingFolderDownload: FolderDownloadRequest? = null

    /** Selezione multipla del file manager (v1.12). */
    private lateinit var selection: FileSelection

    private lateinit var toolbar: Toolbar
    private lateinit var banner: View
    private lateinit var bannerText: TextView
    private lateinit var bannerProgress: ProgressBar
    private lateinit var search: EditText
    private lateinit var searchClear: ImageButton
    private lateinit var recursive: CheckBox
    private lateinit var searching: ProgressBar
    private lateinit var count: TextView
    private lateinit var message: TextView
    private lateinit var nowPlaying: TextView
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var pad: View
    private lateinit var adapter: EntryAdapter
    private lateinit var crumbBar: CrumbBar
    private lateinit var syncSwitch: SwitchCompat
    private lateinit var opBar: View
    private lateinit var opText: TextView
    private lateinit var opProgress: ProgressBar
    private lateinit var opCancel: ImageButton
    private lateinit var transferBar: View
    private lateinit var transferText: TextView
    private lateinit var transferProgress: ProgressBar
    private lateinit var clipBar: View
    private lateinit var clipText: TextView
    private lateinit var clipPaste: Button

    // Scroll dell'elenco fatto dall'utente: lo invio alla TV (diradato) e, mentre dura, non
    // riporto l'elenco sulla selezione che arriva dalla TV (combatterebbe con il dito).
    private var userScrolling = false
    private var lastUserScrollAt = 0L
    private var lastScrollSentAt = 0L
    private var lastScrollSent = -1

    // Schermate e controlli del player.
    private lateinit var browserScreen: View
    private lateinit var playerScreen: View
    private lateinit var nowBar: View
    private lateinit var nowBarIcon: ImageView
    private lateinit var nowBarTitle: TextView
    private lateinit var nowBarProgress: ProgressBar
    private lateinit var nowBarPlayPause: ImageButton
    private lateinit var playerIcon: ImageView
    private lateinit var playerTitle: TextView
    private lateinit var playerIndex: TextView
    private lateinit var playerBuffering: ProgressBar
    private lateinit var playerSeek: SeekBar
    private lateinit var playerElapsed: TextView
    private lateinit var playerDuration: TextView
    private lateinit var playerPlayPause: ImageButton
    private lateinit var playerPrevious: ImageButton
    private lateinit var playerNext: ImageButton
    private lateinit var playerAutoplay: SwitchCompat
    private lateinit var playerTvLayout: Button
    private lateinit var playerSubtitles: Button
    private lateinit var playerWatchPhone: Button

    /** Richiesta di visione sul telefono in corso: ignoro i tocchi ripetuti. */
    private var watchOpening = false
    private lateinit var playerPad: View
    private lateinit var playerVolumeSeek: SeekBar
    private lateinit var playerVolumeSpacer: View
    private lateinit var playerVolumeValue: TextView
    private lateinit var playerVolumeMute: ImageButton

    // Navigazione principale (v1.10): telecomando generale / file manager.
    private enum class Tab { REMOTE, FILES }

    private lateinit var remoteScreen: View
    private lateinit var remotePanel: RemoteScreen
    private lateinit var navRemote: Button
    private lateinit var navFiles: Button
    private var currentTab = Tab.REMOTE

    /** L'utente ha già scelto una scheda: l'avvio non deve più cambiarla da solo. */
    private var userChoseTab = false

    /** Schermata mostrata: solo locale, cambiarla non tocca la riproduzione sulla TV. */
    private var showingPlayer = false
    private var wasPlaybackActive = false
    private var userSeeking = false

    // Cursore del volume: durante il trascinamento (e per un attimo dopo) ignoro il livello
    // pubblicato dalla TV, che arriva in ritardo e farebbe saltare indietro il cursore.
    private var userDraggingVolume = false
    private var volumeHoldUntil = 0L
    private var lastVolumeSentAt = 0L
    private var lastVolumeKeyAt = 0L
    private var resumeDialog: AlertDialog? = null

    /** Dialog dell'apertura dell'app sulla TV (vedi [renderStart]). */
    private var startDialog: AlertDialog? = null
    private var resumeDialogKey: String? = null

    // Echo della query: vedi syncSearchField.
    private var applyingRemote = false
    private var lastSentQuery: String? = null
    private var lastSentAt = 0L
    private var lastSelected = -1
    private var lastSeq = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Log del telefono su file (idempotente): servono nel pacchetto esportato insieme a quelli della TV.
        AppLogs.start(this)
        setContentView(R.layout.activity_main)
        applyWindowInsets()
        bindViews()
        bindPlayerViews()
        bindNavigation()
        showingPlayer = savedInstanceState?.getBoolean(KEY_SHOWING_PLAYER) ?: false
        val savedTab = savedInstanceState?.getString(STATE_TAB)?.let { name -> Tab.entries.firstOrNull { it.name == name } }
        currentTab = savedTab ?: Tab.REMOTE
        // Dopo una rotazione non devo trattare la riproduzione già in corso come "appena iniziata".
        wasPlaybackActive = viewModel.client.playback.value.active
        applyScreen()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.client.connection.collect(::renderConnection) }
                launch {
                    combine(viewModel.client.listing, viewModel.client.state, ::Pair).collect { (l, s) ->
                        if (l != null && s != null) render(l, s)
                    }
                }
                // L'adattatore usa l'avanzamento solo se riferito all'elenco mostrato (stessa seq).
                launch { viewModel.client.progress.collect { adapter.submitProgress(it) } }
                launch { viewModel.client.toasts.collect { toast(it) } }
                launch { viewModel.messages.collect { toast(it) } }
                launch {
                    viewModel.exportingLogs.collect { busy -> toolbar.menu.findItem(R.id.action_export_logs)?.isEnabled = !busy }
                }
                launch { viewModel.client.playback.collect(::renderPlayback) }
                launch { viewModel.starter.state.collect(::renderStart) }
                launch { viewModel.client.status.collect(::renderFileStatus) }
                launch { TransferCenter.state.collect(::renderTransfer) }
                launch { TransferCenter.events.collect { toast(it) } }
                launch {
                    combine(viewModel.client.connection, viewModel.systemRemote.state, viewModel.systemRemote.status, ::Triple)
                        .collect { (connection, state, tv) -> remotePanel.render(connection, state, tv) }
                }
                // Play/pausa e riga «in riproduzione» del Telecomando: stessa fonte di verità dei
                // tasti del Manager (stato pubblicato dalla TV), qualunque sia l'origine del comando.
                launch {
                    combine(viewModel.client.connection, viewModel.client.playback, ::Pair)
                        .collect { (connection, playback) -> remotePanel.renderPlayback(connection, playback) }
                }
                launch { viewModel.launching.collect(remotePanel::renderLaunching) }
            }
        }

        // Avvio: il telecomando generale è la schermata iniziale, perché funziona anche senza
        // Manager TV sulla TV. Se l'ultima schermata usata era il file manager e l'app TV si
        // collega subito, torno lì (solo se nel frattempo l'utente non ha scelto da sé).
        if (savedTab == null && lastTabPreference() == Tab.FILES) {
            lifecycleScope.launch {
                val connected = withTimeoutOrNull(STARTUP_COMPANION_WAIT_MS) {
                    viewModel.client.connection.first { it is Connection.Connected }
                } != null
                if (connected && !userChoseTab) selectTab(Tab.FILES, byUser = false)
            }
        }

        onBackPressedDispatcher.addCallback(this) {
            // Dal telecomando generale "Indietro" del telefono esce dall'app: l'Indietro della
            // TV è il tasto del pad.
            if (currentTab == Tab.REMOTE) {
                finish()
                return@addCallback
            }
            // In selezione multipla "Indietro" chiude la selezione, come nei file manager di sistema.
            if (selection.active) {
                selection.clear()
                return@addCallback
            }
            // Dalla schermata del player "Indietro" torna al file manager: la TV continua.
            if (showingPlayer) {
                showBrowser()
                return@addCallback
            }
            // Indietro risale le cartelle della TV; alla radice (senza ricerca) esce dall'app.
            val listing = viewModel.client.listing.value
            val state = viewModel.client.state.value
            val canGoBack = viewModel.client.connection.value is Connection.Connected &&
                (listing?.crumbs?.isNotEmpty() == true || state?.query?.isNotEmpty() == true)
            // Comandi di navigazione del telefono, non tasti del telecomando: con la
            // sincronizzazione spenta devono muovere il telefono, non la TV.
            when {
                !canGoBack -> finish()
                state?.query?.isNotEmpty() == true -> search.setText("")
                else -> send(ClientMessage.Up)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_SHOWING_PLAYER, showingPlayer)
        outState.putString(STATE_TAB, currentTab.name)
    }

    override fun onDestroy() {
        resumeDialog?.dismiss()
        resumeDialog = null
        // Lo stato resta nel ViewModel: la nuova activity ricostruisce il dialog.
        startDialog?.dismiss()
        startDialog = null
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        viewModel.onForeground()
    }

    override fun onStop() {
        viewModel.onBackground()
        super.onStop()
    }

    /** Da Android 15 la finestra è sempre edge-to-edge: lascio spazio a barre di sistema e tastiera. */
    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun bindViews() {
        toolbar = findViewById(R.id.toolbar)
        toolbar.title = getString(R.string.toolbar_title)
        toolbar.inflateMenu(R.menu.main)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_choose_tv -> showTvChooser()
                R.id.action_open_on_tv -> viewModel.starter.openOnTv()
                R.id.action_pair_tv -> viewModel.starter.pairNow()
                R.id.action_mkdir -> showMkdirDialog()
                R.id.action_refresh -> send(ClientMessage.Refresh)
                R.id.action_export_logs -> createLogsDocument.launch(AppLogs.suggestedFileName("tv-telefono"))
                R.id.action_credits -> CreditsDialog.show(this, R.string.credits_description_mobile, R.string.credits_libraries_mobile)
            }
            true
        }
        banner = findViewById(R.id.banner)
        bannerText = findViewById(R.id.banner_text)
        bannerProgress = findViewById(R.id.banner_progress)
        banner.setOnClickListener { showTvChooser() }
        search = findViewById(R.id.search)
        searchClear = findViewById(R.id.search_clear)
        recursive = findViewById(R.id.recursive)
        searching = findViewById(R.id.searching)
        count = findViewById(R.id.count)
        message = findViewById(R.id.message)
        nowPlaying = findViewById(R.id.now_playing)
        list = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        pad = findViewById(R.id.pad)

        adapter = EntryAdapter(
            focusable = false,
            onOpen = { index ->
                // In selezione il tocco spunta la voce invece di aprirla.
                if (selection.onTap(index)) return@EntryAdapter
                val seq = viewModel.client.listing.value?.seq ?: return@EntryAdapter
                send(ClientMessage.Open(seq, index))
            },
            onSelect = { index ->
                val seq = viewModel.client.listing.value?.seq ?: return@EntryAdapter
                list.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                send(ClientMessage.Select(seq, index))
            },
            // Pressione prolungata (v1.12): entra nella selezione multipla (o spunta la voce),
            // evidenziandola anche sulla TV; le operazioni sono nella barra di selezione.
            onLongPress = { index ->
                val seq = viewModel.client.listing.value?.seq ?: return@EntryAdapter
                if (viewModel.client.status.value == null) {
                    toast(getString(R.string.fileops_unsupported))
                    return@EntryAdapter
                }
                if (!selection.active) send(ClientMessage.Select(seq, index), silent = true)
                selection.onLongPress(index)
            },
        )
        selection = FileSelection(findViewById(R.id.sel_bar), adapter, { viewModel.client.listing.value }, selectionActions)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.itemAnimator = null
        list.addOnScrollListener(scrollSender)

        crumbBar = CrumbBar(findViewById<HorizontalScrollView>(R.id.crumbs_scroll), findViewById<LinearLayout>(R.id.crumbs)) { depth ->
            send(if (depth == 0) ClientMessage.Root else ClientMessage.Crumb(depth))
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val text = s?.toString().orEmpty()
                searchClear.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
                if (applyingRemote) return
                lastSentQuery = text
                lastSentAt = SystemClock.elapsedRealtime()
                send(ClientMessage.Query(text), silent = true)
                // Filtro subito in locale, senza attendere l'eco della TV.
                renderCurrent()
            }
        })
        search.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(search.windowToken, 0)
                true
            } else {
                false
            }
        }
        searchClear.setOnClickListener { search.setText("") }
        recursive.setOnCheckedChangeListener { _, checked ->
            if (!applyingRemote) send(ClientMessage.Recursive(checked))
        }

        findViewById<Button>(R.id.cmd_root).setOnClickListener { send(ClientMessage.Root) }
        findViewById<Button>(R.id.cmd_up).setOnClickListener { send(ClientMessage.Up) }
        findViewById<Button>(R.id.cmd_refresh).setOnClickListener { send(ClientMessage.Refresh) }
        findViewById<Button>(R.id.cmd_upload).setOnClickListener { chooseUpload() }
        bindFileViews()
        findViewById<Button>(R.id.cmd_pad).setOnClickListener {
            pad.visibility = if (pad.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        bindPad(pad)
    }

    private fun bindNavigation() {
        remoteScreen = findViewById(R.id.remote_screen)
        remotePanel = RemoteScreen(remoteScreen, viewModel) {
            // Dal Telecomando ai comandi completi del player, che vivono nella scheda File manager.
            selectTab(Tab.FILES, byUser = false)
            showPlayer()
        }
        navRemote = findViewById(R.id.nav_remote)
        navFiles = findViewById(R.id.nav_files)
        navRemote.setOnClickListener { selectTab(Tab.REMOTE, byUser = true) }
        navFiles.setOnClickListener { selectTab(Tab.FILES, byUser = true) }
    }

    private fun selectTab(tab: Tab, byUser: Boolean) {
        if (byUser) {
            userChoseTab = true
            // Ricordo la scelta: decide la schermata del prossimo avvio (vedi onCreate).
            getSharedPreferences(UI_PREFS, MODE_PRIVATE).edit().putString(PREF_LAST_TAB, tab.name).apply()
        }
        if (tab == currentTab) return
        currentTab = tab
        applyScreen()
    }

    private fun lastTabPreference(): Tab? =
        getSharedPreferences(UI_PREFS, MODE_PRIVATE).getString(PREF_LAST_TAB, null)
            ?.let { name -> Tab.entries.firstOrNull { it.name == name } }

    private fun bindPlayerViews() {
        browserScreen = findViewById(R.id.browser_screen)
        playerScreen = findViewById(R.id.player_screen)
        nowBar = findViewById(R.id.now_bar)
        nowBarIcon = findViewById(R.id.now_bar_icon)
        nowBarTitle = findViewById(R.id.now_bar_title)
        nowBarProgress = findViewById(R.id.now_bar_progress)
        nowBarPlayPause = findViewById(R.id.now_bar_play_pause)
        playerIcon = findViewById(R.id.player_icon)
        playerTitle = findViewById(R.id.player_title)
        playerIndex = findViewById(R.id.player_index)
        playerBuffering = findViewById(R.id.player_buffering)
        playerSeek = findViewById(R.id.player_seek)
        playerElapsed = findViewById(R.id.player_elapsed)
        playerDuration = findViewById(R.id.player_duration)
        playerPlayPause = findViewById(R.id.player_play_pause)
        playerPrevious = findViewById(R.id.player_previous)
        playerNext = findViewById(R.id.player_next)
        playerAutoplay = findViewById(R.id.player_autoplay)
        playerTvLayout = findViewById(R.id.player_tv_layout)
        playerVolumeSeek = findViewById(R.id.player_volume_seek)
        playerVolumeSpacer = findViewById(R.id.player_volume_spacer)
        playerVolumeValue = findViewById(R.id.player_volume_value)
        playerVolumeMute = findViewById(R.id.player_volume_mute)

        // Navigazione tra le schermate del telefono: nessun messaggio alla TV.
        nowBar.setOnClickListener { showPlayer() }
        findViewById<ImageButton>(R.id.now_bar_open).setOnClickListener { showPlayer() }
        findViewById<Button>(R.id.player_back).setOnClickListener { showBrowser() }

        // Pad anche sulla schermata del player: sulla TV a schermo intero i tasti muovono il
        // focus tra i controlli del player, come il telecomando della TV.
        playerPad = findViewById(R.id.player_pad)
        bindPad(playerPad)
        findViewById<Button>(R.id.player_pad_toggle).setOnClickListener {
            playerPad.visibility = if (playerPad.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        nowBarPlayPause.setOnClickListener { playerCommand(it, PlayerAction.PLAY_PAUSE) }
        playerPlayPause.setOnClickListener { playerCommand(it, PlayerAction.PLAY_PAUSE) }
        playerPrevious.setOnClickListener { playerCommand(it, PlayerAction.PREVIOUS) }
        playerNext.setOnClickListener { playerCommand(it, PlayerAction.NEXT) }
        findViewById<ImageButton>(R.id.player_rewind).setOnClickListener { playerCommand(it, PlayerAction.REWIND) }
        findViewById<ImageButton>(R.id.player_forward).setOnClickListener { playerCommand(it, PlayerAction.FORWARD) }
        findViewById<Button>(R.id.player_start).setOnClickListener { playerCommand(it, PlayerAction.SEEK_START) }
        findViewById<Button>(R.id.player_end).setOnClickListener { playerCommand(it, PlayerAction.SEEK_END) }
        findViewById<Button>(R.id.player_stop).setOnClickListener { playerCommand(it, PlayerAction.STOP) }
        findViewById<ImageButton>(R.id.player_volume_up).setOnClickListener { playerCommand(it, PlayerAction.VOLUME_UP) }
        findViewById<ImageButton>(R.id.player_volume_down).setOnClickListener { playerCommand(it, PlayerAction.VOLUME_DOWN) }
        playerVolumeMute.setOnClickListener { playerCommand(it, PlayerAction.MUTE) }
        playerSubtitles = findViewById(R.id.player_subtitles)
        playerWatchPhone = findViewById(R.id.player_watch_phone)
        // Aggancio: il telefono riceve il file della TV dalla posizione attuale della TV.
        playerWatchPhone.setOnClickListener { watchOnPhone(fromTv = true) }
        playerSubtitles.setOnClickListener { openTvPlayerPanel(it, UiCommand.PLAYER_SUBTITLES) }
        findViewById<Button>(R.id.player_settings).setOnClickListener { openTvPlayerPanel(it, UiCommand.PLAYER_SETTINGS) }
        bindVolumeSeek()

        playerAutoplay.setOnCheckedChangeListener { _, checked ->
            if (!applyingRemote) send(ClientMessage.Autoplay(checked))
        }
        playerTvLayout.setOnClickListener {
            val current = viewModel.client.playback.value.view
            send(ClientMessage.Layout(if (current == TvView.FULLSCREEN) TvView.MINI else TvView.FULLSCREEN))
        }

        playerSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                // Durante il trascinamento mostro il punto di arrivo, non la posizione della TV.
                if (fromUser) playerElapsed.text = TimeFormat.format(progress * 1000L)
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                userSeeking = true
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                userSeeking = false
                // Un solo comando al rilascio: niente raffica di salti mentre il dito scorre.
                send(ClientMessage.SeekTo(bar.progress * 1000L))
            }
        })
    }

    private fun bindVolumeSeek() {
        playerVolumeSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                showVolumeValue(progress, bar.max, muted = false)
                // Invio anche durante il trascinamento, ma diradato: la TV segue il dito senza
                // ricevere una raffica di comandi a ogni pixel.
                val now = SystemClock.elapsedRealtime()
                if (now - lastVolumeSentAt >= VOLUME_SEND_INTERVAL_MS) {
                    lastVolumeSentAt = now
                    send(ClientMessage.Volume(progress), silent = true)
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                userDraggingVolume = true
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                userDraggingVolume = false
                volumeHoldUntil = SystemClock.elapsedRealtime() + VOLUME_HOLD_MS
                // Livello finale sempre inviato: l'ultimo passo potrebbe essere stato diradato.
                send(ClientMessage.Volume(bar.progress))
            }
        })
    }

    private fun renderVolume(state: PlaybackState) {
        // Stato del muto evidenziato nel colore del tasto: l'icona resta quella dell'azione.
        val tint = ContextCompat.getColor(this, if (state.muted) CommonR.color.accent else CommonR.color.text_primary)
        playerVolumeMute.imageTintList = ColorStateList.valueOf(tint)
        playerVolumeMute.isActivated = state.muted

        val adjustable = state.volumeAdjustable
        playerVolumeSeek.visibility = if (adjustable) View.VISIBLE else View.GONE
        playerVolumeSpacer.visibility = if (adjustable) View.GONE else View.VISIBLE
        if (!adjustable) {
            // Volume fisso o TV precedente alla v1.4: solo tasti, nessun livello da mostrare.
            playerVolumeValue.text = if (state.muted) getString(CommonR.string.player_volume_muted) else ""
            return
        }
        if (userDraggingVolume || SystemClock.elapsedRealtime() < volumeHoldUntil) return
        playerVolumeSeek.max = state.volumeMax
        playerVolumeSeek.progress = state.volume
        showVolumeValue(state.volume, state.volumeMax, state.muted)
    }

    private fun showVolumeValue(level: Int, max: Int, muted: Boolean) {
        playerVolumeValue.text = when {
            muted -> getString(CommonR.string.player_volume_muted)
            max > 0 -> getString(CommonR.string.player_volume_level, level * 100 / max)
            else -> ""
        }
    }

    /**
     * Con la schermata del player aperta i tasti volume del telefono comandano la TV: è il
     * comportamento atteso da un telecomando. Se il comando non parte (non collegato) lascio
     * l'evento al sistema, che regola il volume del telefono come sempre.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (currentTab == Tab.REMOTE) return dispatchRemoteVolumeKey(event) || super.dispatchKeyEvent(event)
        val action = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> PlayerAction.VOLUME_UP
            KeyEvent.KEYCODE_VOLUME_DOWN -> PlayerAction.VOLUME_DOWN
            KeyEvent.KEYCODE_VOLUME_MUTE -> PlayerAction.MUTE
            else -> null
        }
        if (action == null || !showingPlayer || viewModel.client.connection.value !is Connection.Connected) {
            return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            // Tasto tenuto premuto: l'autorepeat del sistema è troppo rapido per la TV (ogni
            // evento è un passo), lo dirado. Il muto non si ripete.
            val now = SystemClock.elapsedRealtime()
            val repeatAllowed = action != PlayerAction.MUTE && now - lastVolumeKeyAt >= VOLUME_KEY_REPEAT_MS
            if (event.repeatCount == 0 || repeatAllowed) {
                lastVolumeKeyAt = now
                if (!viewModel.send(ClientMessage.Player(action))) return super.dispatchKeyEvent(event)
            }
        }
        return true
    }

    /**
     * Sul telecomando generale i tasti volume del telefono regolano la TV (servizio di sistema,
     * con il companion come ripiego), con lo stesso diradamento della schermata del player. Se
     * nessun canale è disponibile li lascio al sistema: regolano il volume del telefono.
     */
    private fun dispatchRemoteVolumeKey(event: KeyEvent): Boolean {
        val volumeKey = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> VolumeKey.UP
            KeyEvent.KEYCODE_VOLUME_DOWN -> VolumeKey.DOWN
            KeyEvent.KEYCODE_VOLUME_MUTE -> VolumeKey.MUTE
            else -> return false
        }
        val command = TvCommand.Volume(volumeKey)
        if (!viewModel.canRoute(command)) return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            val now = SystemClock.elapsedRealtime()
            val repeatAllowed = volumeKey != VolumeKey.MUTE && now - lastVolumeKeyAt >= VOLUME_KEY_REPEAT_MS
            if (event.repeatCount == 0 || repeatAllowed) {
                lastVolumeKeyAt = now
                viewModel.command(command)
            }
        }
        return true
    }

    /**
     * Apre sulla TV il selettore dei sottotitoli o il pannello impostazioni del player. Il
     * pannello vive sulla TV (stato unico, nessuna copia da sincronizzare): per sceglierne le voci
     * mostro il pad, i cui tasti arrivano al pannello come quelli del telecomando.
     */
    private fun openTvPlayerPanel(view: View, command: UiCommand) {
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (!viewModel.send(ClientMessage.Ui(command))) {
            toast(getString(R.string.not_connected))
            return
        }
        playerPad.visibility = View.VISIBLE
    }

    // ------------------------------------------------------------------ apertura dell'app sulla TV

    /**
     * Mostra lo stato del percorso "apri l'app sulla TV" ([TvStarter]): un solo dialog alla
     * volta, ricostruito a ogni cambio di stato (anche dopo una rotazione, dato che lo stato vive
     * nel ViewModel). I pulsanti agiscono sul TvStarter, che produce lo stato successivo.
     */
    private fun renderStart(state: StartState) {
        startDialog?.dismiss()
        startDialog = null
        val starter = viewModel.starter
        when (state) {
            StartState.Idle -> Unit
            is StartState.Working -> startDialog = AlertDialog.Builder(this)
                .setTitle(R.string.pair_title)
                .setView(progressView(state.text))
                .setCancelable(false)
                .setNegativeButton(R.string.cancel) { _, _ ->
                    viewModel.consumeFilesAfterOpen(success = false)
                    starter.cancel()
                }
                .show()
            is StartState.OfferPairing -> showPairingOffer(state)
            is StartState.AwaitingCode -> showCodeEntry(state)
            is StartState.Finished -> if (state.success) {
                toast(state.text)
                starter.acknowledge()
                // Manager TV aperta dal riquadro del Telecomando: come il pulsante «File manager»
                // in basso (scelta dell'utente, ricordata per il prossimo avvio).
                if (viewModel.consumeFilesAfterOpen(success = true)) selectTab(Tab.FILES, byUser = true)
            } else {
                viewModel.consumeFilesAfterOpen(success = false)
                startDialog = AlertDialog.Builder(this)
                    .setTitle(R.string.pair_title)
                    .setMessage(state.text)
                    .setCancelable(false)
                    .setPositiveButton(android.R.string.ok) { _, _ -> starter.acknowledge() }
                    .show()
            }
        }
    }

    private fun showPairingOffer(state: StartState.OfferPairing) {
        val starter = viewModel.starter
        var chosen = 0
        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.pair_title)
            .setCancelable(false)
            .setPositiveButton(R.string.pair_start) { _, _ -> starter.startPairing(state.targets[chosen]) }
            .setNegativeButton(R.string.pair_not_now) { _, _ -> starter.acknowledge() }
        val explanation = state.reason + "\n\n" + getString(R.string.pair_how)
        if (state.targets.size == 1) {
            builder.setMessage(explanation + "\n\n" + getString(R.string.tv_item, state.targets[0].name, state.targets[0].host))
        } else {
            // Più TV in rete: il messaggio non può convivere con l'elenco, lo metto nel titolo
            // personalizzato e lascio scegliere la TV.
            builder.setCustomTitle(messageTitle(explanation))
            val labels = state.targets.map { getString(R.string.tv_item, it.name, it.host) }.toTypedArray()
            builder.setSingleChoiceItems(labels, 0) { _, which -> chosen = which }
        }
        startDialog = builder.show()
    }

    private fun showCodeEntry(state: StartState.AwaitingCode) {
        val starter = viewModel.starter
        val input = EditText(this).apply {
            hint = getString(R.string.pair_code_hint)
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(android.text.InputFilter.AllCaps(), android.text.InputFilter.LengthFilter(6))
        }
        val message = getString(R.string.pair_code_message, state.tvName) + (state.error?.let { "\n\n$it" } ?: "")
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(TextView(this@MainActivity).apply { text = message })
            addView(input)
        }
        startDialog = AlertDialog.Builder(this)
            .setTitle(R.string.pair_title)
            .setView(container)
            .setCancelable(false)
            .setPositiveButton(R.string.pair_confirm) { _, _ -> starter.submitCode(input.text.toString()) }
            .setNegativeButton(R.string.cancel) { _, _ -> starter.cancel() }
            .show()
        input.requestFocus()
        startDialog?.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    private fun progressView(text: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        val pad = (20 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad / 2, pad, 0)
        addView(ProgressBar(this@MainActivity))
        addView(TextView(this@MainActivity).apply {
            this.text = text
            setPadding(pad / 2, 0, 0, 0)
        })
    }

    private fun messageTitle(text: String): View = TextView(this).apply {
        val pad = (20 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad, pad, pad / 2)
        this.text = text
    }

    private fun playerCommand(view: View, action: PlayerAction) {
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        send(ClientMessage.Player(action))
    }

    private fun showPlayer() {
        if (!viewModel.client.playback.value.active) return
        showingPlayer = true
        applyScreen()
    }

    private fun showBrowser() {
        showingPlayer = false
        applyScreen()
    }

    private fun applyScreen() {
        val active = viewModel.client.playback.value.active
        if (!active) showingPlayer = false
        val remote = currentTab == Tab.REMOTE
        remoteScreen.visibility = if (remote) View.VISIBLE else View.GONE
        playerScreen.visibility = if (!remote && showingPlayer) View.VISIBLE else View.GONE
        browserScreen.visibility = if (!remote && !showingPlayer) View.VISIBLE else View.GONE
        nowBar.visibility = if (active && !showingPlayer) View.VISIBLE else View.GONE
        toolbar.title = getString(
            when {
                remote -> R.string.nav_remote
                showingPlayer -> CommonR.string.now_playing_short
                else -> R.string.toolbar_title
            },
        )
        renderNavigation()
        // La fascia "ricerca della TV" riguarda il companion: sul telecomando c'è già lo stato.
        renderConnection(viewModel.client.connection.value)
        if (remote || showingPlayer) {
            // La tastiera della ricerca non serve sulla schermata del player.
            getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(search.windowToken, 0)
        }
    }

    private fun renderNavigation() {
        val accent = ContextCompat.getColor(this, CommonR.color.accent)
        val normalText = ContextCompat.getColor(this, CommonR.color.text_secondary)
        val normalIcon = ContextCompat.getColor(this, CommonR.color.text_primary)
        for ((button, tab) in listOf(navRemote to Tab.REMOTE, navFiles to Tab.FILES)) {
            val selected = tab == currentTab
            button.setTextColor(if (selected) accent else normalText)
            button.compoundDrawableTintList = ColorStateList.valueOf(if (selected) accent else normalIcon)
            button.isSelected = selected
        }
    }

    // ------------------------------------------------------------------ player

    private fun renderPlayback(state: PlaybackState) {
        // Riproduzione appena partita (da qui o dalla TV): porto in primo piano il telecomando
        // del player. Il passaggio automatico al file successivo non cambia schermata.
        if (state.active && !wasPlaybackActive) showingPlayer = true
        wasPlaybackActive = state.active
        applyScreen()
        renderResumeDialog(state)
        if (!state.active) return

        val icon = if (state.kind == EntryKind.AUDIO) CommonR.drawable.ic_music else CommonR.drawable.ic_movie
        nowBarIcon.setImageResource(icon)
        playerIcon.setImageResource(icon)
        val title = state.title.orEmpty()
        nowBarTitle.text = title
        playerTitle.text = title
        playerIndex.text = if (state.count > 1) getString(CommonR.string.playlist_position, state.index + 1, state.count) else ""
        playerBuffering.visibility = if (state.buffering) View.VISIBLE else View.GONE

        val playPauseIcon = if (state.playing) CommonR.drawable.ic_pause else CommonR.drawable.ic_play
        nowBarPlayPause.setImageResource(playPauseIcon)
        playerPlayPause.setImageResource(playPauseIcon)
        setEnabledLook(playerPrevious, state.hasPrevious)
        setEnabledLook(playerNext, state.hasNext)
        setEnabledLook(playerSubtitles, state.subtitles)
        playerWatchPhone.visibility =
            if (StreamTicket.isPlayable(state.kind) && tvSupportsPhoneViewing()) View.VISIBLE else View.GONE

        val duration = state.durationMs
        nowBarProgress.progress = if (duration > 0) ((state.positionMs * 1000) / duration).toInt() else 0
        playerSeek.isEnabled = duration > 0
        if (!userSeeking) {
            playerSeek.max = if (duration > 0) (duration / 1000).toInt() else 0
            playerSeek.progress = (state.positionMs / 1000).toInt()
            playerElapsed.text = TimeFormat.format(state.positionMs)
        }
        playerDuration.text = TimeFormat.format(duration)

        if (playerAutoplay.isChecked != state.autoplay) {
            applyingRemote = true
            playerAutoplay.isChecked = state.autoplay
            applyingRemote = false
        }
        val full = state.view == TvView.FULLSCREEN
        renderVolume(state)
        playerTvLayout.setText(if (full) R.string.tv_layout_mini else R.string.tv_layout_full)
        playerTvLayout.setCompoundDrawablesRelativeWithIntrinsicBounds(
            if (full) CommonR.drawable.ic_pip else CommonR.drawable.ic_fullscreen, 0, 0, 0,
        )
    }

    private fun setEnabledLook(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        view.alpha = if (enabled) 1f else 0.35f
    }

    /**
     * Domanda di ripresa: la mostro finché la TV la tiene aperta. Chi risponde per primo (TV o
     * telefono) la chiude per entrambi; chiuderla senza scegliere lascia decidere la TV (che
     * riprende da sola dopo qualche secondo).
     */
    private fun renderResumeDialog(state: PlaybackState) {
        val key = if (state.resumePending) "${state.title}|${state.resumeFromMs}" else null
        if (key == resumeDialogKey) return
        resumeDialog?.dismiss()
        resumeDialog = null
        resumeDialogKey = key
        if (key == null) return
        val at = TimeFormat.format(state.resumeFromMs)
        resumeDialog = AlertDialog.Builder(this)
            .setTitle(CommonR.string.resume_title)
            .setMessage(getString(CommonR.string.resume_message, state.title.orEmpty(), at))
            .setPositiveButton(getString(CommonR.string.resume_from, at)) { _, _ -> send(ClientMessage.Resume(fromSaved = true)) }
            .setNegativeButton(CommonR.string.resume_restart) { _, _ -> send(ClientMessage.Resume(fromSaved = false)) }
            .show()
    }

    /**
     * Collega i tasti di un pad (layout view_pad). Il pad compare in più schermate con gli stessi
     * id, quindi cerco i tasti dentro il contenitore e non nell'intera activity.
     */
    private fun bindPad(container: View) {
        bindPadKey(container, R.id.pad_up, NavKey.UP)
        bindPadKey(container, R.id.pad_down, NavKey.DOWN)
        bindPadKey(container, R.id.pad_left, NavKey.LEFT)
        bindPadKey(container, R.id.pad_right, NavKey.RIGHT)
        bindPadKey(container, R.id.pad_ok, NavKey.OK)
        bindPadKey(container, R.id.pad_back, NavKey.BACK)
        // Home del pad: schermata principale dell'app sulla TV (in primo piano, video in
        // miniatura, archivi), non la sola radice dell'elenco, che con il video a schermo intero
        // cambiava sotto il player senza effetti visibili.
        container.findViewById<ImageButton>(R.id.pad_home).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            send(ClientMessage.Ui(UiCommand.HOME))
        }
    }

    /**
     * Tasti del pad del file manager e del player: passano dal router, che li consegna al
     * companion quando Manager TV è in primo piano (semantica dell'elenco invariata) e al servizio
     * di sistema della TV altrimenti o se il companion è caduto.
     */
    private fun bindPadKey(container: View, id: Int, key: NavKey) {
        container.findViewById<ImageButton>(id).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            viewModel.command(TvCommand.Nav(key))
        }
    }

    private fun send(message: ClientMessage, silent: Boolean = false) {
        if (!viewModel.send(message) && !silent) toast(getString(R.string.not_connected))
    }

    // ------------------------------------------------------------------ rendering

    private fun renderConnection(connection: Connection) {
        val connected = connection is Connection.Connected
        banner.visibility = if (connected || currentTab == Tab.REMOTE) View.GONE else View.VISIBLE
        bannerProgress.visibility = if (connection is Connection.Failed) View.GONE else View.VISIBLE
        bannerText.text = when (connection) {
            Connection.Searching -> getString(R.string.conn_searching)
            is Connection.Connecting -> getString(R.string.conn_connecting, connection.tv.name)
            is Connection.Retrying -> getString(R.string.conn_retrying, connection.tv.name, ((connection.delayMs + 999) / 1000).toInt())
            is Connection.Failed -> getString(R.string.conn_failed, connection.reason)
            is Connection.Connected -> ""
        }
        toolbar.subtitle = if (connection is Connection.Connected) getString(R.string.conn_connected, connection.serverName) else null
        // Elenco attenuato mentre non è collegato: mostra l'ultimo stato noto ma non è interattivo.
        list.alpha = if (connected) 1f else 0.45f
        list.isEnabled = connected
    }

    private fun renderCurrent() {
        val l = viewModel.client.listing.value ?: return
        val s = viewModel.client.state.value ?: return
        render(l, s)
    }

    private fun render(listing: Listing, state: RemoteState) {
        syncSearchField(state)
        // Filtro con il testo del campo (immediato), non con la query della TV (in ritardo di un giro).
        val query = search.text.toString()
        val visible = SearchText.visibleIndices(listing.entries, query)
        val structural = listing.seq != lastSeq
        selection.onListing(listing.seq)
        adapter.submit(listing, visible, state.selected)
        lastSeq = listing.seq

        crumbBar.render(listing.crumbs, if (listing.searchResults) "🔍 ${state.query}" else null)
        if (recursive.isChecked != state.recursive) {
            applyingRemote = true
            recursive.isChecked = state.recursive
            applyingRemote = false
        }
        searching.visibility = if (state.searching) View.VISIBLE else View.GONE
        count.text = if (query.isNotBlank() || listing.searchResults) getString(CommonR.string.results_count, visible.size) else ""
        message.text = state.message
        message.visibility = if (state.message.isNullOrBlank()) View.GONE else View.VISIBLE
        nowPlaying.text = state.nowPlaying?.let { getString(CommonR.string.now_playing, it) }
        // Con il player integrato attivo la mini-barra mostra già il titolo: evito il doppione.
        val internal = viewModel.client.playback.value.active
        nowPlaying.visibility = if (state.nowPlaying == null || internal) View.GONE else View.VISIBLE
        empty.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
        empty.text = when {
            state.searching -> getString(CommonR.string.searching)
            query.isNotBlank() -> getString(CommonR.string.no_results, query)
            else -> getString(CommonR.string.empty_folder)
        }

        // Selezione mossa dalla TV o dal pad: la porto in vista se è fuori schermo.
        if (structural) {
            list.scrollToPosition(maxOf(0, adapter.positionOf(state.selected)))
        } else if (state.selected != lastSelected && !isUserScrolling()) {
            val pos = adapter.positionOf(state.selected)
            val lm = list.layoutManager as LinearLayoutManager
            if (pos >= 0 && (pos < lm.findFirstCompletelyVisibleItemPosition() || pos > lm.findLastCompletelyVisibleItemPosition())) {
                list.scrollToPosition(pos)
            }
        }
        lastSelected = state.selected
    }

    /**
     * Allinea il campo di ricerca alla query della TV (es. digitata con la tastiera della TV),
     * ignorando le eco intermedie di ciò che si sta digitando qui: altrimenti una risposta
     * a "ma" arrivata dopo aver digitato "mat" riporterebbe il testo indietro.
     */
    private fun syncSearchField(state: RemoteState) {
        val current = search.text.toString()
        if (current == state.query) {
            lastSentQuery = null
            return
        }
        val pending = lastSentQuery
        val recentlyTyped = SystemClock.elapsedRealtime() - lastSentAt < ECHO_WINDOW_MS
        if (pending != null && pending != state.query && recentlyTyped) return
        applyingRemote = true
        search.setText(state.query)
        search.setSelection(search.text.length)
        applyingRemote = false
        lastSentQuery = null
    }

    // ------------------------------------------------------------------ scroll verso la TV

    private fun isUserScrolling(): Boolean =
        userScrolling || SystemClock.elapsedRealtime() - lastUserScrollAt < USER_SCROLL_GRACE_MS

    /**
     * Scorrimento fatto con il dito: comunico alla TV la prima riga visibile per intero, così
     * la TV mostra lo stesso punto dell'elenco. Gli scroll programmatici (selezione arrivata
     * dalla TV, cambio di cartella) non partono: comincio solo da un trascinamento.
     */
    private val scrollSender = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            when (newState) {
                RecyclerView.SCROLL_STATE_DRAGGING -> userScrolling = true
                RecyclerView.SCROLL_STATE_IDLE -> if (userScrolling) {
                    userScrolling = false
                    lastUserScrollAt = SystemClock.elapsedRealtime()
                    // Posizione finale sempre inviata: l'ultimo passo potrebbe essere stato diradato.
                    sendScroll(force = true)
                }
            }
        }

        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (!userScrolling) return
            lastUserScrollAt = SystemClock.elapsedRealtime()
            sendScroll(force = false)
        }
    }

    private fun sendScroll(force: Boolean) {
        val seq = viewModel.client.listing.value?.seq ?: return
        val index = firstVisibleIndex() ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force && (now - lastScrollSentAt < SCROLL_SEND_INTERVAL_MS || index == lastScrollSent)) return
        lastScrollSentAt = now
        lastScrollSent = index
        send(ClientMessage.Scroll(seq, index), silent = true)
    }

    /** Indice (nell'elenco completo) della prima riga visibile per intero, o della prima visibile. */
    private fun firstVisibleIndex(): Int? {
        val lm = list.layoutManager as LinearLayoutManager
        val position = lm.findFirstCompletelyVisibleItemPosition().takeIf { it != RecyclerView.NO_POSITION }
            ?: lm.findFirstVisibleItemPosition().takeIf { it != RecyclerView.NO_POSITION }
            ?: return null
        return adapter.indexAt(position).takeIf { it >= 0 }
    }

    // ------------------------------------------------------------------ operazioni sui file

    private fun bindFileViews() {
        syncSwitch = findViewById(R.id.sync_switch)
        opBar = findViewById(R.id.op_bar)
        opText = findViewById(R.id.op_text)
        opProgress = findViewById(R.id.op_progress)
        opCancel = findViewById(R.id.op_cancel)
        transferBar = findViewById(R.id.transfer_bar)
        transferText = findViewById(R.id.transfer_text)
        transferProgress = findViewById(R.id.transfer_progress)
        clipBar = findViewById(R.id.clip_bar)
        clipText = findViewById(R.id.clip_text)
        clipPaste = findViewById(R.id.clip_paste)

        syncSwitch.setOnCheckedChangeListener { _, checked ->
            if (applyingRemote) return@setOnCheckedChangeListener
            // Riattivando, la TV adotta la posizione del telefono: le mando prima lo scroll
            // attuale, così si porta esattamente sul punto che sto guardando.
            if (checked) {
                val seq = viewModel.client.listing.value?.seq
                val index = firstVisibleIndex()
                if (seq != null && index != null) send(ClientMessage.Scroll(seq, index), silent = true)
            }
            send(ClientMessage.Sync(checked))
        }
        opCancel.setOnClickListener { send(ClientMessage.FileOp(FileOpKind.CANCEL)) }
        findViewById<ImageButton>(R.id.transfer_cancel).setOnClickListener { TransferCenter.cancelAll() }
        clipPaste.setOnClickListener {
            if (viewModel.client.listing.value?.crumbs.isNullOrEmpty()) {
                toast(getString(R.string.upload_need_folder))
            } else {
                send(ClientMessage.FileOp(FileOpKind.PASTE))
            }
        }
        findViewById<ImageButton>(R.id.clip_clear).setOnClickListener { send(ClientMessage.FileOp(FileOpKind.CLEAR)) }
    }

    /** Stato comune della TV (v1.9): con una TV precedente queste funzioni restano nascoste. */
    private fun renderFileStatus(status: TvStatus?) {
        syncSwitch.visibility = if (status != null) View.VISIBLE else View.GONE
        if (status == null) {
            opBar.visibility = View.GONE
            clipBar.visibility = View.GONE
            return
        }
        if (syncSwitch.isChecked != status.synced) {
            applyingRemote = true
            syncSwitch.isChecked = status.synced
            applyingRemote = false
        }
        opBar.visibility = if (status.busy) View.VISIBLE else View.GONE
        if (status.busy) {
            val percent = if (status.opPermille >= 0) " — ${status.opPermille / 10}%" else ""
            opText.text = status.opText.orEmpty() + percent
            opProgress.isIndeterminate = status.opPermille < 0
            if (status.opPermille >= 0) opProgress.progress = status.opPermille
            opCancel.visibility = if (status.opCancelable) View.VISIBLE else View.GONE
        }
        clipBar.visibility = if (status.hasClip) View.VISIBLE else View.GONE
        if (status.hasClip) {
            clipText.text = if (status.clipCount > 1) {
                getString(if (status.clipMove) R.string.clip_move_many else R.string.clip_copy_many, status.clipCount)
            } else {
                getString(if (status.clipMove) R.string.clip_move else R.string.clip_copy, status.clipName.orEmpty())
            }
            setEnabledLook(clipPaste, !status.busy)
        }
    }

    private fun renderTransfer(state: TransferState?) {
        transferBar.visibility = if (state != null) View.VISIBLE else View.GONE
        if (state == null) return
        val percent = if (state.permille >= 0) " — ${state.permille / 10}%" else ""
        transferText.text = state.text + percent
        transferProgress.isIndeterminate = state.permille < 0
        if (state.permille >= 0) transferProgress.progress = state.permille
    }

    /**
     * Azioni della barra di selezione multipla (v1.12). Con una voce sola il comportamento è
     * quello di sempre; con più voci serve una TV che le gestisca ([AppVersions.MULTI_FILE_OPS]),
     * altrimenti avviso invece di lasciare che una TV precedente agisca sulla sola prima voce.
     */
    private val selectionActions = object : FileSelection.Actions {
        override fun copy(seq: Int, indices: List<Int>, move: Boolean) {
            sendFileOp(if (move) FileOpKind.CUT else FileOpKind.COPY, seq, indices)
        }

        override fun rename(seq: Int, index: Int) {
            val entry = viewModel.client.listing.value?.takeIf { it.seq == seq }?.entries?.getOrNull(index) ?: return
            showRenameDialog(seq, index, entry)
        }

        override fun delete(seq: Int, indices: List<Int>) {
            if (indices.size > 1 && !tvSupportsMultiOps()) return toast(getString(R.string.multi_needs_tv_update))
            val listing = viewModel.client.listing.value?.takeIf { it.seq == seq } ?: return
            if (indices.size == 1) {
                val entry = listing.entries.getOrNull(indices.first()) ?: return
                confirmDelete(seq, indices.first(), entry)
            } else {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(getString(R.string.delete_many_title, indices.size))
                    .setMessage(R.string.delete_many_message)
                    .setPositiveButton(R.string.action_delete) { _, _ ->
                        sendFileOp(FileOpKind.DELETE, seq, indices)
                        selection.clear()
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }

        override fun download(seq: Int, indices: List<Int>) {
            val listing = viewModel.client.listing.value?.takeIf { it.seq == seq } ?: return
            val files = indices.mapNotNull { i -> listing.entries.getOrNull(i)?.takeIf { !it.kind.isContainer }?.let { i to it } }
            when {
                files.isEmpty() -> toast(getString(R.string.download_only_files))
                files.size == 1 -> {
                    if (indices.size > 1) toast(getString(R.string.download_folders_skipped, 1))
                    chooseDownload(seq, files.first().first, files.first().second)
                    selection.clear()
                }
                else -> chooseDownloadFolder(seq, files, skippedFolders = indices.size - files.size)
            }
        }

        override fun watch(seq: Int, index: Int) {
            val entry = viewModel.client.listing.value?.takeIf { it.seq == seq }?.entries?.getOrNull(index)
            if (entry == null || !StreamTicket.isPlayable(entry.kind)) return toast(getString(R.string.watch_only_media))
            watchOnPhone(fromTv = false, seq = seq, index = index)
        }

        override fun canWatch(): Boolean = tvSupportsPhoneViewing()

        override fun visibleIndices(): IntArray {
            val listing = viewModel.client.listing.value ?: return IntArray(0)
            return SearchText.visibleIndices(listing.entries, search.text.toString())
        }

        override fun message(text: String) = toast(text)
    }

    /** Operazione su una o più voci: con una sola voce il messaggio resta quello di sempre. */
    private fun sendFileOp(op: FileOpKind, seq: Int, indices: List<Int>) {
        if (indices.isEmpty()) return
        if (indices.size == 1) {
            send(ClientMessage.FileOp(op, seq, indices.first()))
            return
        }
        if (!tvSupportsMultiOps()) return toast(getString(R.string.multi_needs_tv_update))
        send(ClientMessage.FileOp(op, seq, indices.first(), indices = indices))
    }

    private fun tvSupportsPhoneViewing(): Boolean {
        val connected = viewModel.client.connection.value as? Connection.Connected ?: return false
        return AppVersions.atLeast(connected.serverVersion, AppVersions.PHONE_VIEWING)
    }

    /** TV che espone stato e comandi per la visione sincronizzata (v1.15). */
    private fun tvSupportsPhoneSync(): Boolean {
        val connected = viewModel.client.connection.value as? Connection.Connected ?: return false
        return AppVersions.atLeast(connected.serverVersion, AppVersions.PHONE_SYNC)
    }

    /**
     * Visione sul telefono (v1.14): chiedo alla TV il gettone del file (voce dell'elenco o file
     * in riproduzione sulla TV) e apro il player del telefono. Aprirla non invia comandi al
     * player della TV: la TV continua esattamente come prima.
     *
     * Dal player della TV ([fromTv]) e con una TV ≥ 1.15 la visione è sincronizzata: il telefono
     * prosegue dal punto della TV e la segue (v1.15); da elenco resta indipendente.
     */
    private fun watchOnPhone(fromTv: Boolean, seq: Int = -1, index: Int = -1) {
        if (!tvSupportsPhoneViewing()) return toast(getString(R.string.watch_needs_tv_update))
        if (watchOpening) return
        watchOpening = true
        val synced = fromTv && tvSupportsPhoneSync()
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { runCatching { viewModel.client.openStream(fromTv, seq, index) } }
                result
                    .onSuccess { (ticket, tv) -> startActivity(PhonePlayerActivity.intent(this@MainActivity, ticket, tv, synced)) }
                    .onFailure { e ->
                        Log.w(TAG, "Visione sul telefono non aperta", e)
                        toast(getString(R.string.watch_open_failed, e.message ?: e.javaClass.simpleName))
                    }
            } finally {
                watchOpening = false
            }
        }
    }

    private fun tvSupportsMultiOps(): Boolean {
        val connected = viewModel.client.connection.value as? Connection.Connected ?: return false
        return AppVersions.atLeast(connected.serverVersion, AppVersions.MULTI_FILE_OPS)
    }

    private fun showRenameDialog(seq: Int, index: Int, entry: Entry) {
        showNameDialog(getString(R.string.rename_title, entry.name), entry.name, selectBaseOnly = !entry.kind.isContainer) { name ->
            send(ClientMessage.FileOp(FileOpKind.RENAME, seq, index, name))
        }
    }

    private fun showMkdirDialog() {
        val listing = viewModel.client.listing.value
        when {
            viewModel.client.status.value == null -> toast(getString(R.string.fileops_unsupported))
            listing == null || listing.crumbs.isEmpty() -> toast(getString(R.string.upload_need_folder))
            else -> showNameDialog(getString(R.string.mkdir_title), "") { name -> send(ClientMessage.FileOp(FileOpKind.MKDIR, name = name)) }
        }
    }

    /**
     * Dialog per un nome, validato qui con le stesse regole della TV: un nome non valido mostra
     * l'errore nel campo e lascia il dialog aperto invece di partire e fallire sulla TV.
     */
    private fun showNameDialog(title: String, initial: String, selectBaseOnly: Boolean = false, onValid: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(initial)
            hint = getString(R.string.name_hint)
            isSingleLine = true
            val end = if (selectBaseOnly) FileNames.split(initial).first.length else initial.length
            setSelection(0, end.coerceIn(0, initial.length))
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(container)
            .setPositiveButton(R.string.confirm, null)
            .setNegativeButton(R.string.cancel, null)
            .show()
        // Listener sostituito dopo show(): così un nome non valido non chiude il dialog.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            when (val check = FileNames.check(input.text.toString())) {
                is FileNames.Check.Valid -> {
                    onValid(check.name)
                    dialog.dismiss()
                }
                is FileNames.Check.Invalid -> input.error = getString(
                    when (check.error) {
                        FileNames.Problem.EMPTY -> R.string.name_err_empty
                        FileNames.Problem.RESERVED -> R.string.name_err_reserved
                        FileNames.Problem.FORBIDDEN_CHAR -> R.string.name_err_chars
                        FileNames.Problem.TOO_LONG -> R.string.name_err_long
                    },
                )
            }
        }
        input.requestFocus()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    private fun confirmDelete(seq: Int, index: Int, entry: Entry) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.delete_title, entry.name))
            .setMessage(if (entry.kind.isContainer) R.string.delete_message_folder else R.string.delete_message_file)
            .setPositiveButton(R.string.action_delete) { _, _ -> send(ClientMessage.FileOp(FileOpKind.DELETE, seq, index)) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ trasferimenti

    /**
     * Caricamento dal telefono nella cartella aperta: prima la scelta copia/sposta, poi il
     * selettore di sistema (più file). La destinazione è fissata ora (sequenza dell'elenco), così
     * spostarsi in un'altra cartella durante l'invio non cambia dove finiscono i file.
     */
    private fun chooseUpload() {
        val tv = viewModel.client.connectedTv() ?: return toast(getString(R.string.transfer_no_tv))
        if (viewModel.client.status.value == null) return toast(getString(R.string.transfer_unsupported))
        val listing = viewModel.client.listing.value
        if (listing == null || listing.crumbs.isEmpty()) return toast(getString(R.string.upload_need_folder))
        val seq = listing.seq
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.upload_title, listing.crumbs.last()))
            .setItems(arrayOf(getString(R.string.upload_copy), getString(R.string.upload_move))) { _, which ->
                pendingUpload = UploadRequest(tv, seq, move = which == 1)
                try {
                    pickUploads.launch(arrayOf("*/*"))
                } catch (e: android.content.ActivityNotFoundException) {
                    pendingUpload = null
                    toast(e.message ?: "ActivityNotFoundException")
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Scaricamento di più file (v1.12): una sola scelta della cartella di destinazione, poi un
     * documento per file e un lavoro per file nella coda dei trasferimenti (stesso servizio,
     * stessa notifica). La TV risolve ogni file dall'elenco [seq] anche se intanto si naviga.
     */
    private fun chooseDownloadFolder(seq: Int, files: List<Pair<Int, Entry>>, skippedFolders: Int) {
        val tv = viewModel.client.connectedTv() ?: return toast(getString(R.string.transfer_no_tv))
        pendingFolderDownload = FolderDownloadRequest(tv, seq, files, skippedFolders)
        try {
            pickDownloadFolder.launch(null)
        } catch (e: android.content.ActivityNotFoundException) {
            pendingFolderDownload = null
            toast(e.message ?: "ActivityNotFoundException")
        }
    }

    private fun startFolderDownload(request: FolderDownloadRequest, tree: Uri) {
        // Permesso persistente: i lavori in coda possono partire dopo la chiusura dell'activity.
        runCatching {
            contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        lifecycleScope.launch {
            val failed = ArrayList<String>()
            // createDocument è una chiamata al provider (anche remoto, es. Drive): fuori dal main thread.
            val jobs = withContext(Dispatchers.IO) {
                request.files.mapNotNull { (index, entry) ->
                    val dest = createInTree(tree, entry.name)
                    if (dest == null) failed += entry.name
                    dest?.let { TransferJob.Download(request.tv, request.seq, index, entry.name, entry.size, it) }
                }
            }
            jobs.forEach(::startTransfer)
            when {
                failed.isNotEmpty() -> toast(getString(R.string.download_failed_create, failed.first()))
                request.skippedFolders > 0 -> toast(getString(R.string.download_folders_skipped, jobs.size))
                else -> toast(getString(R.string.download_queued, jobs.size))
            }
        }
    }

    /** Nuovo documento [name] nella cartella [tree] scelta dall'utente, o null se il provider rifiuta. */
    private fun createInTree(tree: Uri, name: String): Uri? = try {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        DocumentsContract.createDocument(contentResolver, parent, mimeFor(name), name)
    } catch (e: Exception) {
        // FileNotFoundException, SecurityException o IllegalArgumentException a seconda del provider.
        Log.w(TAG, "Documento $name non creato in $tree", e)
        null
    }

    private fun mimeFor(name: String): String {
        val extension = FileNames.split(name).second.removePrefix(".").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
    }

    private fun chooseDownload(seq: Int, index: Int, entry: Entry) {
        val tv = viewModel.client.connectedTv() ?: return toast(getString(R.string.transfer_no_tv))
        pendingDownload = DownloadRequest(tv, seq, index, entry.name, entry.size)
        val mime = mimeFor(entry.name)
        try {
            createDownload.launch(entry.name to mime)
        } catch (e: android.content.ActivityNotFoundException) {
            pendingDownload = null
            toast(e.message ?: "ActivityNotFoundException")
        }
    }

    private fun startTransfer(job: TransferJob) {
        // Le notifiche servono solo a vedere l'avanzamento fuori dall'app: chiedo il permesso
        // ma il trasferimento parte comunque.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        TransferCenter.enqueue(this, job)
    }

    /** Come ActivityResultContracts.CreateDocument ma con il tipo MIME scelto a ogni lancio (nome, tipo). */
    private class CreateDocumentWithType : ActivityResultContract<Pair<String, String>, Uri?>() {
        override fun createIntent(context: Context, input: Pair<String, String>): Intent =
            Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(input.second)
                .putExtra(Intent.EXTRA_TITLE, input.first)

        override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
            if (resultCode == Activity.RESULT_OK) intent?.data else null
    }

    // ------------------------------------------------------------------ scelta della TV

    private fun showTvChooser() {
        val tvs = viewModel.client.discovery.endpoints.value.values.sortedBy { it.name.lowercase() }
        if (tvs.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(R.string.choose_tv_title)
                .setMessage(R.string.choose_tv_empty)
                .setPositiveButton(CommonR.string.credits_close, null)
                .show()
            viewModel.client.discovery.probeNow()
            return
        }
        val currentId = (viewModel.client.connection.value as? Connection.Connected)?.tv?.id
        val labels = tvs.map { tv ->
            val base = getString(R.string.tv_item, tv.name, tv.host)
            if (tv.id == currentId) getString(R.string.tv_current, base) else base
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.choose_tv_title)
            .setItems(labels) { _, which -> viewModel.client.choose(tvs[which]) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val TAG = "MainActivity"
        const val ECHO_WINDOW_MS = 1_500L
        const val KEY_SHOWING_PLAYER = "showing_player"
        const val STATE_TAB = "tab"
        const val UI_PREFS = "ui"
        const val PREF_LAST_TAB = "last_tab"

        /** Attesa del companion all'avvio prima di decidere se tornare al file manager. */
        const val STARTUP_COMPANION_WAIT_MS = 1_500L
        const val VOLUME_SEND_INTERVAL_MS = 150L
        const val VOLUME_HOLD_MS = 1_200L
        const val VOLUME_KEY_REPEAT_MS = 180L

        /** Diradamento degli scroll inviati alla TV durante il trascinamento. */
        const val SCROLL_SEND_INTERVAL_MS = 120L

        /** Dopo lo scroll col dito, per un attimo non riporto l'elenco sulla selezione della TV. */
        const val USER_SCROLL_GRACE_MS = 1_000L
    }
}
