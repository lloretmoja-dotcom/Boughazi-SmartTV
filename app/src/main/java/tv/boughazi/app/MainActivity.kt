package tv.boughazi.app

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val authRepository = AuthRepository()
    private val codeRepository = CodeRepository()
    private val channelRepository = ChannelRepository()
    private val channelCache by lazy { ChannelCache(this) }
    private val presenceRepository = PresenceRepository()
    private val pairingRepository = PairingRepository()
    private lateinit var sessionManager: SessionManager

    private var session: UserSession? = null
    private var allChannels: List<Channel> = emptyList()
    /** Enlaces de YouTube: no son canales del zapping, salen en "En vivo". */
    private var liveVideos: List<Channel> = emptyList()
    private var categories: List<String> = emptyList()
    private var currentIndex = -1

    // Qué país/categoría se está viendo AHORA MISMO en la lista de canales
    // (si está abierta). Sirve para poder refrescar esa lista sola cuando
    // llegan canales nuevos o se borran caídos, sin que la persona tenga
    // que cerrar la aplicación y volver a abrirla para verlo.
    private var currentlyViewedCategory: String? = null

    private var exoPlayer: ExoPlayer? = null
    private val numberBuffer = StringBuilder()
    private val handler = Handler(Looper.getMainLooper())
    private var osdHideRunnable: Runnable? = null
    private var numberEntryRunnable: Runnable? = null
    private var presenceRunnable: Runnable? = null
    private var channelRefreshRunnable: Runnable? = null

    // Reintentos del canal que se está viendo cuando falla. Antes se
    // reintentaba cada 3 segundos para siempre y la pantalla se quedaba
    // en negro sin explicación.
    private var playbackRetries = 0
    private var retryRunnable: Runnable? = null

    // Enlaces de repuesto del canal que se está viendo.
    private var playingUrl = ""
    private var previousChannelId: String? = null

    // Canales que no abren: se pasa solo al siguiente.
    private var zapDirection = 1
    private var autoSkips = 0
    private var autoSkipping = false
    private var hasPlayed = false
    private val openDeadline = Runnable { skipDeadChannel() }
    private var backupLinks: ArrayDeque<String>? = null
    private var backupJob: Job? = null
    /** Vigila que la emisión no se quede parada cargando sin dar error. */
    private val stallWatchdog = Runnable {
        val player = exoPlayer
        if (player != null && player.playWhenReady && player.playbackState == Player.STATE_BUFFERING) {
            onPlaybackFailed()
        }
    }
    private var countryPromptPending = false
    private val countryPrefs by lazy { getSharedPreferences("boughazi_tv_country", MODE_PRIVATE) }

    // Para salir de la app hay que pulsar "atrás" dos veces seguidas:
    // así un toque sin querer al cambiar de canal no la cierra.
    private var lastBackPressAt = 0L

    // ---- Caché del catálogo ----
    // Última versión del catálogo (y de la lista vinculada) con la que se
    // cargaron los canales. Cada minuto se pregunta solo la versión y se
    // recargan los canales únicamente si ha cambiado.
    private var knownCatalogVersion: Long? = null
    private var knownPairingUpdatedAt: String? = null
    // false si el servidor todavía no tiene la función bt_catalog_version
    // (SQL sin ejecutar): entonces se recarga todo cada 5 minutos, como antes.
    private var catalogVersionSupported = true
    private var lastFullLoadAt = 0L
    // Para no lanzar una recarga encima de otra que todavía no ha terminado.
    private var catalogRefreshInProgress = false

    // ---- Vinculación por código ----
    // La lista vinculada que se está viendo ahora (null = lista oficial).
    private var activePairing: PairedPlaylist? = null
    // La última lista vinculada que dijo el servidor, se haya podido
    // cargar o no (para no volver a "recibirla" una y otra vez).
    private var serverPairing: PairedPlaylist? = null
    private var pairingPollRunnable: Runnable? = null
    private var pairingPollInFlight = false
    // Qué lista vinculada había al abrir la pantalla del código: solo una
    // distinta cuenta como "lista nueva recibida".
    private var pairingScreenBaseline: String? = null

    companion object {
        private const val CHANNEL_REFRESH_INTERVAL_MS = 5 * 60 * 1000L // 5 minutos (si no hay versión)
        private const val VERSION_CHECK_INTERVAL_MS = 60_000L // 1 minuto
        private const val PAIRING_POLL_INTERVAL_MS = 5_000L
        private const val PRESENCE_INTERVAL_MS = 20_000L
        private const val MAX_PLAYBACK_RETRIES = 1
        private const val OPEN_TIMEOUT_MS = 5_000L
        // Al abrir la app, la conexión tarda más en arrancar.
        private const val FIRST_OPEN_TIMEOUT_MS = 12_000L
        private const val MAX_AUTO_SKIPS = 12
        private const val PLAYBACK_RETRY_DELAY_MS = 1500L
        private const val STALL_TIMEOUT_MS = 12_000L
        private const val EXIT_CONFIRM_WINDOW_MS = 2000L
    }

    private lateinit var welcomeSection: View
    private lateinit var loginPanelSection: View
    private lateinit var signUpPanelSection: View
    private lateinit var forgotPanelSection: View
    private lateinit var codeSection: View
    private lateinit var mainSection: View
    private lateinit var playerView: PlayerView
    private lateinit var categoriesColumn: View
    private lateinit var categoriesList: RecyclerView
    private lateinit var channelsList: RecyclerView
    private lateinit var osdContainer: View
    private lateinit var osdNumber: TextView
    private lateinit var osdName: TextView
    private lateinit var loadingText: TextView
    private lateinit var loadingOverlay: View
    private lateinit var favorites: FavoritesStore
    private val favCategory = "★ Favoritos"
    private val allCategory = "Todos los canales"
    /** Los directos propios: enlaces de YouTube y canales de la categoría "BH". */
    private val signalCategory = "Señal BH"
    private val pickCountry = "Elegir país"
    private val searchCategory = "Búsqueda"
    private var searchQuery = ""
    private lateinit var navBuscar: TextView
    private lateinit var navAjustes: TextView
    // true cuando el canal actual se eligió desde "★ Favoritos": entonces CH+,
    // CH− y los números se mueven solo entre los favoritos.
    private var favoritesMode = false
    private lateinit var introView: IntroView
    private var overlayShownAt = 0L
    private lateinit var debugInfoText: TextView
    private lateinit var pairingSection: View
    private lateinit var pairingCodeText: TextView
    private lateinit var pairingStatusText: TextView
    private lateinit var pairingLinkedText: TextView
    private lateinit var pairingUnlinkBtn: View
    private val updateManager by lazy { UpdateManager(this) }
    private lateinit var topNavBar: View
    private lateinit var moviesSection: View
    private lateinit var moviesList: RecyclerView
    private lateinit var moviesStatus: TextView
    private lateinit var movieAdapter: MovieAdapter
    private var moviesLoadedOnce = false
    private lateinit var navInicio: TextView
    private lateinit var navPeliculas: TextView
    private lateinit var navCanales: TextView
    private lateinit var navVivo: TextView
    private lateinit var navSeries: TextView
    private lateinit var sectionPageView: android.widget.FrameLayout
    private lateinit var sectionPage: SectionPage
    private var openSection: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sessionManager = SessionManager(this)

        welcomeSection = findViewById(R.id.welcomeSection)
        loginPanelSection = findViewById(R.id.loginPanelSection)
        signUpPanelSection = findViewById(R.id.signUpPanelSection)
        forgotPanelSection = findViewById(R.id.forgotPanelSection)
        codeSection = findViewById(R.id.codeSection)
        mainSection = findViewById(R.id.mainSection)
        playerView = findViewById(R.id.playerView)
        categoriesColumn = findViewById(R.id.categoriesColumn)
        categoriesList = findViewById(R.id.categoriesList)
        channelsList = findViewById(R.id.channelsList)
        osdContainer = findViewById(R.id.osdContainer)
        osdNumber = findViewById(R.id.osdNumber)
        osdName = findViewById(R.id.osdName)
        loadingText = findViewById(R.id.loadingText)
        loadingOverlay = findViewById(R.id.loadingOverlay)
        favorites = FavoritesStore(this)
        introView = findViewById(R.id.introView)
        debugInfoText = findViewById(R.id.debugInfoText)
        pairingSection = findViewById(R.id.pairingSection)
        pairingCodeText = findViewById(R.id.pairingCodeText)
        pairingStatusText = findViewById(R.id.pairingStatusText)
        pairingLinkedText = findViewById(R.id.pairingLinkedText)
        pairingUnlinkBtn = findViewById(R.id.pairingUnlinkBtn)
        topNavBar = findViewById(R.id.topNavBar)
        moviesSection = findViewById(R.id.moviesSection)
        moviesList = findViewById(R.id.moviesList)
        moviesStatus = findViewById(R.id.moviesStatus)
        navInicio = findViewById(R.id.navInicio)
        navPeliculas = findViewById(R.id.navPeliculas)
        navCanales = findViewById(R.id.navCanales)
        navVivo = findViewById(R.id.navVivo)
        navSeries = findViewById(R.id.navSeries)
        sectionPageView = findViewById(R.id.sectionPage)
        sectionPage = SectionPage(this, sectionPageView)
        navBuscar = findViewById(R.id.navBuscar)
        navAjustes = findViewById(R.id.navAjustes)

        setupWelcomeSection()
        setupLoginPanel()
        setupSignUpPanel()
        setupForgotPanel()
        setupCodeSection()
        setupPairingSection()
        setupTopNav()
        setupMovies()
        setupPhone()

        val saved = sessionManager.load()
        if (saved == null) {
            showOnly(welcomeSection)
        } else {
            session = saved
            if (saved.hasLinkedCode) {
                enterMainSection()
            } else {
                lifecycleScope.launch { goToCodeOrMain(saved) }
            }
        }
    }

    /**
     * La pantalla de bienvenida solo tiene botones. Cada uno abre su
     * propio panel aparte, con sus propias casillas — así nunca hay
     * dudas sobre para qué sirve cada campo.
     */
    private fun setupWelcomeSection() {
        findViewById<View>(R.id.welcomeEntrarBtn).setOnClickListener {
            showOnly(loginPanelSection)
        }
        findViewById<View>(R.id.welcomeCrearCuentaBtn).setOnClickListener {
            showOnly(signUpPanelSection)
        }
        findViewById<View>(R.id.welcomeOlvidoBtn).setOnClickListener {
            showOnly(forgotPanelSection)
        }
    }

    private fun setupLoginPanel() {
        val emailField = findViewById<EditText>(R.id.loginEmail)
        val passwordField = findViewById<EditText>(R.id.loginPassword)
        val errorText = findViewById<TextView>(R.id.loginError)

        findViewById<View>(R.id.loginSubmitBtn).setOnClickListener {
            val email = emailField.text.toString().trim()
            val password = passwordField.text.toString()
            if (email.isEmpty() || password.isEmpty()) {
                showError(errorText, "Escribe tu correo y tu contraseña.")
                return@setOnClickListener
            }
            lifecycleScope.launch {
                when (val result = authRepository.signIn(email, password)) {
                    is AuthResult.Success -> onAuthSuccess(result.session)
                    is AuthResult.Failure -> showError(errorText, result.message)
                }
            }
        }

        findViewById<View>(R.id.loginBackBtn).setOnClickListener {
            passwordField.text.clear()
            errorText.visibility = View.GONE
            showOnly(welcomeSection)
        }
    }

    private fun setupSignUpPanel() {
        val emailField = findViewById<EditText>(R.id.signUpEmail)
        val passwordField = findViewById<EditText>(R.id.signUpPassword)
        val errorText = findViewById<TextView>(R.id.signUpError)

        findViewById<View>(R.id.signUpSubmitBtn).setOnClickListener {
            val email = emailField.text.toString().trim()
            val password = passwordField.text.toString()
            if (email.isEmpty() || password.length < 6) {
                showError(errorText, "Escribe un correo y una contraseña de al menos 6 caracteres.")
                return@setOnClickListener
            }
            lifecycleScope.launch {
                when (val result = authRepository.signUp(email, password)) {
                    is AuthResult.Success -> onAuthSuccess(result.session)
                    is AuthResult.Failure -> showError(errorText, result.message)
                }
            }
        }

        findViewById<View>(R.id.signUpBackBtn).setOnClickListener {
            passwordField.text.clear()
            errorText.visibility = View.GONE
            showOnly(welcomeSection)
        }
    }

    private fun setupForgotPanel() {
        val emailField = findViewById<EditText>(R.id.forgotEmail)
        val errorText = findViewById<TextView>(R.id.forgotError)
        val statusText = findViewById<TextView>(R.id.forgotStatus)

        findViewById<View>(R.id.forgotSubmitBtn).setOnClickListener {
            val email = emailField.text.toString().trim()
            statusText.visibility = View.GONE
            if (email.isEmpty()) {
                showError(errorText, "Escribe tu correo arriba y vuelve a tocar aquí.")
                return@setOnClickListener
            }
            lifecycleScope.launch {
                val error = authRepository.sendPasswordReset(email)
                if (error != null) {
                    showError(errorText, error)
                } else {
                    errorText.visibility = View.GONE
                    statusText.text = "Si esa cuenta existe, te hemos enviado un enlace a tu correo para cambiar la contraseña."
                    statusText.visibility = View.VISIBLE
                }
            }
        }

        findViewById<View>(R.id.forgotBackBtn).setOnClickListener {
            errorText.visibility = View.GONE
            statusText.visibility = View.GONE
            showOnly(welcomeSection)
        }
    }

    private fun onAuthSuccess(newSession: UserSession) {
        session = newSession
        sessionManager.save(newSession)
        lifecycleScope.launch { goToCodeOrMain(newSession) }
    }

    /**
     * Si la cuenta ya tiene un código vinculado, entra directamente a la
     * tele; si no, pide el código. Si la sesión guardada ha caducado, la
     * renueva primero: antes se daba por hecho que "no tiene código" y se
     * pedía (y gastaba) un código nuevo a quien ya tenía uno.
     */
    private suspend fun goToCodeOrMain(start: UserSession) {
        var current = start
        var linked = codeRepository.checkAlreadyLinked(current)
        if (linked == null) {
            val refreshed = authRepository.refreshSession(current.refreshToken)
            if (refreshed is AuthResult.Success) {
                current = refreshed.session.copy(hasLinkedCode = current.hasLinkedCode)
                session = current
                sessionManager.save(current)
                linked = codeRepository.checkAlreadyLinked(current)
            }
        }
        if (linked == true) {
            current.hasLinkedCode = true
            sessionManager.markCodeLinked()
            enterMainSection()
        } else {
            showOnly(codeSection)
        }
    }

    private fun setupCodeSection() {
        val codeInput = findViewById<EditText>(R.id.codeInput)
        val errorText = findViewById<TextView>(R.id.codeError)

        findViewById<View>(R.id.codeSubmitBtn).setOnClickListener {
            val code = codeInput.text.toString().trim()
            val currentSession = session ?: return@setOnClickListener
            if (code.isEmpty()) {
                showError(errorText, "Escribe el código que te han dado.")
                return@setOnClickListener
            }
            lifecycleScope.launch {
                attemptRedeem(currentSession, code, errorText, allowRetry = true)
            }
        }
    }

    private suspend fun attemptRedeem(
        currentSession: UserSession,
        code: String,
        errorText: TextView,
        allowRetry: Boolean
    ) {
        when (val result = codeRepository.redeemCode(currentSession, code)) {
            is RedeemResult.Success -> {
                currentSession.hasLinkedCode = true
                sessionManager.markCodeLinked()
                enterMainSection()
            }
            is RedeemResult.Failure -> {
                if (allowRetry && (result.httpStatus == 401 || result.httpStatus == 403)) {
                    when (val refreshed = authRepository.refreshSession(currentSession.refreshToken)) {
                        is AuthResult.Success -> {
                            val renewed = refreshed.session.copy(hasLinkedCode = currentSession.hasLinkedCode)
                            session = renewed
                            sessionManager.save(renewed)
                            attemptRedeem(renewed, code, errorText, allowRetry = false)
                        }
                        is AuthResult.Failure -> {
                            showError(
                                errorText,
                                "Tu sesión caducó y no se pudo renovar. Cierra la app, entra otra vez con tu Gmail y prueba el código de nuevo."
                            )
                        }
                    }
                } else {
                    showError(
                        errorText,
                        "Ese código no es válido o ya se ha usado. (Detalle: HTTP ${result.httpStatus} — ${result.detail})"
                    )
                }
            }
        }
    }

    // ===================== VINCULAR POR CÓDIGO =====================

    private fun setupPairingSection() {
        findViewById<View>(R.id.pairingCloseBtn).setOnClickListener { closePairingScreen() }
        pairingUnlinkBtn.setOnClickListener { unlinkPairing() }
    }

    /**
     * Abre la pantalla con el código. Mientras está abierta, cada 5
     * segundos se pregunta si el administrador ya ha enviado una lista
     * a ese código; cuando llega, se carga y la pantalla se cierra sola.
     */
    private fun openPairingScreen() {
        val currentSession = session ?: return
        hideChannelBrowser()
        pairingScreenBaseline = serverPairing?.updatedAt
        pairingCodeText.text = "…"
        pairingStatusText.text = "Pidiendo código…"
        updatePairingLinkedInfo()
        pairingSection.visibility = View.VISIBLE
        pairingSection.post {
            val target = if (pairingUnlinkBtn.visibility == View.VISIBLE) pairingUnlinkBtn
            else findViewById<View>(R.id.pairingCloseBtn)
            target.requestFocus()
        }

        lifecycleScope.launch {
            var result = pairingRepository.startPairing(currentSession)
            if (result is PairingStartResult.Failure && isAuthError(result.httpStatus)) {
                val renewed = renewSession(currentSession)
                if (renewed != null) result = pairingRepository.startPairing(renewed)
            }
            if (pairingSection.visibility != View.VISIBLE) return@launch
            when (result) {
                is PairingStartResult.Success -> {
                    pairingCodeText.text = result.code
                    pairingStatusText.text = "Esperando la lista… La tele la recibirá sola en unos segundos."
                    startPairingPolling()
                }
                is PairingStartResult.NotAvailable -> {
                    pairingCodeText.text = "—"
                    pairingStatusText.text = "Esta función todavía no está activada en el servidor"
                }
                is PairingStartResult.Failure -> {
                    pairingCodeText.text = "—"
                    pairingStatusText.text =
                        "No se pudo pedir el código. (Detalle: HTTP ${result.httpStatus} — ${result.detail})"
                }
            }
        }
    }

    private fun closePairingScreen() {
        stopPairingPolling()
        pairingSection.visibility = View.GONE
        playerView.requestFocus()
    }

    // Muestra si ahora hay una lista vinculada y el botón para quitarla.
    private fun updatePairingLinkedInfo() {
        val active = activePairing
        val onServer = serverPairing
        when {
            active != null -> {
                val name = active.label?.let { "«$it»" } ?: "vinculada"
                pairingLinkedText.text = "Ahora estás viendo la lista $name (${allChannels.size} canales)."
                pairingLinkedText.visibility = View.VISIBLE
                pairingUnlinkBtn.visibility = View.VISIBLE
            }
            onServer != null -> {
                pairingLinkedText.text = "Hay una lista vinculada, pero no se pudo cargar. Se muestra la lista oficial."
                pairingLinkedText.visibility = View.VISIBLE
                pairingUnlinkBtn.visibility = View.VISIBLE
            }
            else -> {
                pairingLinkedText.visibility = View.GONE
                pairingUnlinkBtn.visibility = View.GONE
            }
        }
    }

    private fun startPairingPolling() {
        stopPairingPolling()
        val runnable = object : Runnable {
            override fun run() {
                if (pairingSection.visibility != View.VISIBLE) return
                if (!pairingPollInFlight) {
                    pairingPollInFlight = true
                    lifecycleScope.launch {
                        try {
                            pollPairingOnce()
                        } finally {
                            pairingPollInFlight = false
                        }
                    }
                }
                handler.postDelayed(this, PAIRING_POLL_INTERVAL_MS)
            }
        }
        pairingPollRunnable = runnable
        handler.postDelayed(runnable, PAIRING_POLL_INTERVAL_MS)
    }

    private fun stopPairingPolling() {
        pairingPollRunnable?.let { handler.removeCallbacks(it) }
        pairingPollRunnable = null
    }

    private suspend fun pollPairingOnce() {
        val currentSession = session ?: return
        var result = pairingRepository.getPairing(currentSession)
        if (result is PairingGetResult.Failure && isAuthError(result.httpStatus)) {
            val renewed = renewSession(currentSession) ?: return
            result = pairingRepository.getPairing(renewed)
        }
        if (pairingSection.visibility != View.VISIBLE) return
        when (result) {
            is PairingGetResult.Linked -> {
                // Solo cuenta como "nueva" si no es la lista que ya había al
                // abrir esta pantalla.
                if (result.playlist.updatedAt == pairingScreenBaseline) return
                stopPairingPolling()
                // Puede que la comprobación de cada minuto ya la haya cargado
                // mientras tanto; si no, se carga ahora.
                if (serverPairing?.updatedAt != result.playlist.updatedAt) {
                    pairingStatusText.text = "Lista recibida. Cargando canales…"
                    val latest = session ?: return
                    refreshChannelsQuietly(latest, allowRetry = true)
                }
                closePairingScreen()
                if (activePairing != null) {
                    Toast.makeText(this, "Lista vinculada cargada: ${allChannels.size} canales", Toast.LENGTH_LONG).show()
                }
            }
            is PairingGetResult.NotAvailable -> {
                stopPairingPolling()
                pairingStatusText.text = "Esta función todavía no está activada en el servidor"
            }
            is PairingGetResult.NotLinked, is PairingGetResult.Failure -> {
                // Todavía nada (o fallo de red): se vuelve a preguntar en 5 segundos.
            }
        }
    }

    /** "Volver a la lista oficial": quita la vinculación y recarga. */
    private fun unlinkPairing() {
        val currentSession = session ?: return
        pairingStatusText.text = "Volviendo a la lista oficial…"
        lifecycleScope.launch {
            var result = pairingRepository.unlink(currentSession)
            if (result is PairingUnlinkResult.Failure && isAuthError(result.httpStatus)) {
                val renewed = renewSession(currentSession)
                if (renewed != null) result = pairingRepository.unlink(renewed)
            }
            when (result) {
                is PairingUnlinkResult.Success -> {
                    stopPairingPolling()
                    val latest = session ?: return@launch
                    refreshChannelsQuietly(latest, allowRetry = true)
                    closePairingScreen()
                    Toast.makeText(this@MainActivity, "Has vuelto a la lista oficial", Toast.LENGTH_SHORT).show()
                }
                is PairingUnlinkResult.NotAvailable -> {
                    pairingStatusText.text = "Esta función todavía no está activada en el servidor"
                }
                is PairingUnlinkResult.Failure -> {
                    pairingStatusText.text =
                        "No se pudo quitar la lista. (Detalle: HTTP ${result.httpStatus} — ${result.detail})"
                }
            }
        }
    }

    private fun enterMainSection() {
        showOnly(mainSection)
        loadingText.visibility = View.VISIBLE
        showLoadingOverlay()
        val currentSession = session ?: return

        // Arranca antes (con medio segundo de vídeo cargado) y sigue los enlaces
        // que saltan de http a https, que si no dan error.
        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(30_000, 50_000, 500, 3_000)
            .build()
        // Empieza con una calidad ligera, que llega antes, y luego sube sola.
        val bandwidth = DefaultBandwidthMeter.Builder(this)
            .setInitialBitrateEstimate(800_000L)
            .build()
        exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(this).setDataSourceFactory(DefaultDataSource.Factory(this, http))
            )
            .setLoadControl(loadControl)
            .setBandwidthMeter(bandwidth)
            .build().also { player ->
            playerView.player = player
            // El canal va en silencio mientras suena la música de entrada.
            player.volume = 0f
            player.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    onPlaybackFailed()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    handler.removeCallbacks(stallWatchdog)
                    when (playbackState) {
                        Player.STATE_READY -> {
                            playbackRetries = 0
                            autoSkips = 0
                            hasPlayed = true
                            // El canal que de verdad se ve es el que se recuerda.
                            allChannels.getOrNull(currentIndex)?.let {
                                countryPrefs.edit().putString("last_channel", it.id).apply()
                            }
                            handler.removeCallbacks(openDeadline)
                            hideSplash()
                        }
                        Player.STATE_BUFFERING -> handler.postDelayed(stallWatchdog, STALL_TIMEOUT_MS)
                        // Un directo no "termina": si pasa, es un corte.
                        Player.STATE_ENDED -> onPlaybackFailed()
                    }
                }
            })
        }

        categoriesList.layoutManager = LinearLayoutManager(this)
        val screenDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        channelsList.layoutManager = LinearLayoutManager(this)

        lifecycleScope.launch {
            loadingText.text = "Cargando canales…"
            loadChannels(currentSession, allowRetry = true)
        }

        // Actualizador: pregunta a Supabase si hay una versión publicada
        // más nueva. Va aparte y no bloquea la carga de canales.
        lifecycleScope.launch { updateManager.checkAndPrompt() }
        startChannelAutoRefresh()
    }

    /**
     * Antes se descargaba la lista entera (miles de canales) cada 5
     * minutos. Ahora cada minuto se pregunta solo el "número de versión"
     * del catálogo (una respuesta diminuta) y los canales se vuelven a
     * descargar únicamente si algo ha cambiado. Si el servidor todavía no
     * tiene esa función, se sigue como antes: todo cada 5 minutos.
     */
    private fun startChannelAutoRefresh() {
        channelRefreshRunnable?.let { handler.removeCallbacks(it) }
        val runnable = object : Runnable {
            override fun run() {
                val currentSession = session
                if (currentSession != null && !catalogRefreshInProgress) {
                    if (catalogVersionSupported) {
                        catalogRefreshInProgress = true
                        lifecycleScope.launch {
                            try {
                                checkCatalogVersion(currentSession, allowRetry = true)
                            } finally {
                                catalogRefreshInProgress = false
                            }
                        }
                    } else if (System.currentTimeMillis() - lastFullLoadAt >= CHANNEL_REFRESH_INTERVAL_MS - 5_000L) {
                        catalogRefreshInProgress = true
                        lifecycleScope.launch {
                            try {
                                refreshChannelsQuietly(currentSession, allowRetry = true)
                            } finally {
                                catalogRefreshInProgress = false
                            }
                        }
                    }
                }
                handler.postDelayed(this, currentRefreshInterval())
            }
        }
        channelRefreshRunnable = runnable
        handler.postDelayed(runnable, currentRefreshInterval())
    }

    private fun currentRefreshInterval(): Long =
        if (catalogVersionSupported) VERSION_CHECK_INTERVAL_MS else CHANNEL_REFRESH_INTERVAL_MS

    /**
     * Pregunta la versión del catálogo y recarga los canales solo si ha
     * cambiado. Con una lista vinculada en pantalla, los cambios de la
     * lista oficial no le afectan: solo cuenta si cambia la vinculación.
     */
    private suspend fun checkCatalogVersion(currentSession: UserSession, allowRetry: Boolean) {
        when (val result = pairingRepository.fetchCatalogVersion(currentSession)) {
            is CatalogVersionResult.Success -> {
                val versionChanged = result.version != knownCatalogVersion
                val pairingChanged = result.pairingUpdatedAt != knownPairingUpdatedAt
                if (pairingChanged || (versionChanged && activePairing == null)) {
                    refreshChannelsQuietly(currentSession, allowRetry = true)
                } else if (versionChanged) {
                    knownCatalogVersion = result.version
                }
            }
            is CatalogVersionResult.NotAvailable -> {
                // El SQL nuevo aún no está en el servidor: recarga completa
                // cada 5 minutos, como siempre.
                catalogVersionSupported = false
            }
            is CatalogVersionResult.Failure -> {
                if (allowRetry && isAuthError(result.httpStatus)) {
                    val renewed = renewSession(currentSession) ?: return
                    checkCatalogVersion(renewed, allowRetry = false)
                }
                // Otros fallos: silencio, se vuelve a preguntar en un minuto.
            }
        }
    }

    /**
     * Trae los canales que tiene que ver esta tele: los de la lista
     * vinculada por código si la hay (y se puede descargar), o si no los
     * de la lista oficial. Devuelve el mismo tipo de resultado que antes
     * para que la carga y la recarga sigan funcionando igual.
     */
    private suspend fun fetchActiveChannels(currentSession: UserSession): ChannelsResult {
        // 1) La versión de ahora, para saber luego si algo ha cambiado.
        val version = pairingRepository.fetchCatalogVersion(currentSession)
        if (version is CatalogVersionResult.Failure && isAuthError(version.httpStatus)) {
            return ChannelsResult.Failure(version.httpStatus, version.detail)
        }

        // 2) ¿Tiene esta tele una lista vinculada por código?
        val pairing = pairingRepository.getPairing(currentSession)
        if (pairing is PairingGetResult.Failure) {
            if (isAuthError(pairing.httpStatus)) {
                return ChannelsResult.Failure(pairing.httpStatus, pairing.detail)
            }
            // Si ya hay canales en pantalla no cambiamos nada por un fallo
            // de red momentáneo: se volverá a intentar en el próximo ciclo.
            if (allChannels.isNotEmpty()) {
                return ChannelsResult.Failure(pairing.httpStatus, pairing.detail)
            }
        }

        var fallbackReason: String? = null
        if (pairing is PairingGetResult.Linked) {
            when (val downloaded = pairingRepository.downloadPlaylist(pairing.playlist)) {
                is PlaylistResult.Success -> {
                    rememberCatalogVersion(version)
                    serverPairing = pairing.playlist
                    activePairing = pairing.playlist
                    return ChannelsResult.Success(downloaded.channels, null)
                }
                is PlaylistResult.Failure -> fallbackReason = downloaded.message
            }
        }

        // 3) Lista oficial (sin vinculación, o la vinculada ha fallado).
        val official = channelRepository.fetchChannels(currentSession)
        if (official is ChannelsResult.Success) {
            rememberCatalogVersion(version)
            when (pairing) {
                is PairingGetResult.Linked -> serverPairing = pairing.playlist
                is PairingGetResult.NotLinked, is PairingGetResult.NotAvailable -> serverPairing = null
                is PairingGetResult.Failure -> Unit
            }
            activePairing = null
            if (fallbackReason != null) {
                Toast.makeText(
                    this,
                    "No se pudo cargar la lista vinculada: $fallbackReason Se muestra la lista oficial.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        return official
    }

    private fun rememberCatalogVersion(version: CatalogVersionResult) {
        lastFullLoadAt = System.currentTimeMillis()
        when (version) {
            is CatalogVersionResult.Success -> {
                catalogVersionSupported = true
                knownCatalogVersion = version.version
                knownPairingUpdatedAt = version.pairingUpdatedAt
            }
            is CatalogVersionResult.NotAvailable -> catalogVersionSupported = false
            is CatalogVersionResult.Failure -> {
                // Sin versión conocida: la próxima comprobación recargará.
                knownCatalogVersion = null
            }
        }
    }

    // Clave de "qué lista se está viendo", para saber si ha cambiado.
    private fun activeSourceKey(): String = activePairing?.let { "vinculada:${it.updatedAt}" } ?: "oficial"

    private fun isAuthError(status: Int): Boolean = status == 401 || status == 403

    /** Renueva la sesión caducada y la guarda. null si no se pudo. */
    private suspend fun renewSession(current: UserSession): UserSession? {
        return when (val refreshed = authRepository.refreshSession(current.refreshToken)) {
            is AuthResult.Success -> {
                val renewed = refreshed.session.copy(hasLinkedCode = current.hasLinkedCode)
                session = renewed
                sessionManager.save(renewed)
                renewed
            }
            is AuthResult.Failure -> null
        }
    }

    private fun updateDebugInfo(loaded: Int, categoriesCount: Int, totalOnServer: Int?) {
        // Aviso de pruebas ya no visible: la app está lista para usuarios
        // reales. Se deja la función (no se borra) por si hiciera falta
        // reactivar el aviso más adelante para investigar algo.
        debugInfoText.visibility = View.GONE
    }

    private suspend fun refreshChannelsQuietly(currentSession: UserSession, allowRetry: Boolean) {
        val sourceBefore = activeSourceKey()
        when (val result = fetchActiveChannels(currentSession)) {
            is ChannelsResult.Success -> {
                val hadChannelsBefore = allChannels.isNotEmpty()
                val playingId = allChannels.getOrNull(currentIndex)?.id
                // Se ha pasado de la lista oficial a una vinculada (o al revés,
                // o a otra lista vinculada): los canales son otros.
                val sourceChanged = activeSourceKey() != sourceBefore

                // Lista oficial vacía (se están volviendo a subir los canales):
                // se conservan los que ya hay, en pantalla y en la copia. Solo
                // se quitan si a esta cuenta se le ha retirado el acceso.
                if (result.channels.isEmpty() && hadChannelsBefore && !sourceChanged &&
                    activePairing == null && !channelRepository.accessRevoked(session ?: currentSession)
                ) {
                    return
                }

                allChannels = withoutLiveVideos(result.channels)
                categories = allChannels.map { it.category }.distinct()
                updateDebugInfo(allChannels.size, categories.size, result.totalReportedByServer)
                saveChannelCopy(currentSession.userId, result.channels)

                currentIndex = playingId
                    ?.let { id -> allChannels.indexOfFirst { it.id == id } }
                    ?.takeIf { it >= 0 }
                    ?: currentIndex.coerceIn(0, (allChannels.size - 1).coerceAtLeast(0))

                refreshCategoryList()

                // Si la persona tiene abierta la lista de canales de un país
                // en este momento, la volvemos a rellenar con los datos
                // recién traídos — así, si algún canal se ha borrado (por
                // estar caído) o se ha añadido uno nuevo, se ve solo, sin
                // tener que cerrar la aplicación y volver a abrirla.
                currentlyViewedCategory
                    ?.takeIf { it in displayCategories() && channelsList.visibility == View.VISIBLE }
                    ?.let { onCategorySelected(it, toWatching = false) }

                if (!hadChannelsBefore && allChannels.isNotEmpty()) {
                    loadingText.visibility = View.GONE
                    playChannel(startIndex())
                    startPresenceHeartbeat()
                } else if (sourceChanged && allChannels.isNotEmpty()) {
                    // Lista distinta: se empieza por su primer canal.
                    hideChannelBrowser()
                    playChannel(0)
                }
            }
            is ChannelsResult.Failure -> {
                if (allowRetry && (result.httpStatus == 401 || result.httpStatus == 403)) {
                    when (val refreshed = authRepository.refreshSession(currentSession.refreshToken)) {
                        is AuthResult.Success -> {
                            val renewed = refreshed.session.copy(hasLinkedCode = currentSession.hasLinkedCode)
                            session = renewed
                            sessionManager.save(renewed)
                            refreshChannelsQuietly(renewed, allowRetry = false)
                        }
                        is AuthResult.Failure -> {
                            // Fallo silencioso: lo reintentamos solos en el próximo ciclo.
                        }
                    }
                }
                // Fallo silencioso también en los demás casos: se reintenta solo
                // en el siguiente ciclo, sin mostrar ningún aviso en pantalla.
            }
        }
    }

    /** Entrada animada con música mientras se cargan los canales. */
    private fun showLoadingOverlay() {
        loadingOverlay.animate().cancel()
        loadingOverlay.alpha = 1f
        loadingOverlay.visibility = View.VISIBLE
        overlayShownAt = android.os.SystemClock.elapsedRealtime()
        introView.start()
        // Red de seguridad: si algo se queda colgado, a los 20 s se quita sola.
        loadingOverlay.postDelayed({ hideLoadingOverlay() }, 20000L)
    }

    /** Termina la entrada y devuelve el sonido al canal. */
    private fun hideLoadingOverlay() {
        if (loadingOverlay.visibility != View.VISIBLE) return
        val pending = IntroView.DURATION_MS - (android.os.SystemClock.elapsedRealtime() - overlayShownAt)
        if (pending > 0) {
            loadingOverlay.postDelayed({ hideLoadingOverlay() }, pending)
            return
        }
        loadingOverlay.animate().alpha(0f).setDuration(400L).withEndAction {
            loadingOverlay.visibility = View.GONE
            exoPlayer?.volume = 1f
            if (countryPromptPending) {
                countryPromptPending = false
                chooseCountry()
            } else if (allChannels.isNotEmpty() && !isMoviesOpen() &&
                categoriesColumn.visibility != View.VISIBLE
            ) {
                // Como en la referencia: la aplicación se abre en Inicio.
                showHome()
            }
        }.start()
    }

    /** Solo se guarda la lista oficial; una lista vinculada no deja copia. */
    private fun saveChannelCopy(userId: String, channels: List<Channel>) {
        if (activePairing != null) {
            channelCache.delete(userId)
            return
        }
        lifecycleScope.launch { channelCache.save(userId, channels) }
    }

    /**
     * Si hay copia guardada en la tele, se enseña al momento y después se
     * pregunta al servidor. Si el servidor no contesta, se queda la copia.
     */
    private suspend fun loadChannels(currentSession: UserSession, allowRetry: Boolean) {
        val saved = channelCache.load(currentSession.userId)
        if (saved.isNotEmpty()) {
            showLoadedChannels(saved)
            catalogRefreshInProgress = true
            try {
                refreshChannelsQuietly(currentSession, allowRetry = true)
            } finally {
                catalogRefreshInProgress = false
            }
            return
        }
        when (val result = fetchActiveChannels(currentSession)) {
            is ChannelsResult.Success -> {
                if (result.channels.isEmpty()) {
                    allChannels = result.channels
                    loadingText.text = "Todavía no hay canales disponibles."
                    loadingText.visibility = View.VISIBLE
                    hideLoadingOverlay()
                    return
                }
                saveChannelCopy(currentSession.userId, result.channels)
                showLoadedChannels(result.channels)
                updateDebugInfo(allChannels.size, categories.size, result.totalReportedByServer)
            }
            is ChannelsResult.Failure -> {
                if (allowRetry && (result.httpStatus == 401 || result.httpStatus == 403)) {
                    when (val refreshed = authRepository.refreshSession(currentSession.refreshToken)) {
                        is AuthResult.Success -> {
                            val renewed = refreshed.session.copy(hasLinkedCode = currentSession.hasLinkedCode)
                            session = renewed
                            sessionManager.save(renewed)
                            loadChannels(renewed, allowRetry = false)
                        }
                        is AuthResult.Failure -> {
                            loadingText.text = "Tu sesión ha caducado. Sal de la app y vuelve a entrar con tu Gmail."
                            loadingText.visibility = View.VISIBLE
                            hideLoadingOverlay()
                        }
                    }
                } else {
                    loadingText.text =
                        "No se pudieron cargar los canales. (Detalle: HTTP ${result.httpStatus} — ${result.detail})"
                    loadingText.visibility = View.VISIBLE
                    hideLoadingOverlay()
                }
            }
        }
    }

    /** Pone la lista en pantalla y empieza a ver un canal. */
    private fun showLoadedChannels(channels: List<Channel>) {
        allChannels = withoutLiveVideos(channels)
        categories = allChannels.map { it.category }.distinct()
        loadingText.visibility = View.GONE
        refreshCategoryList()

        playChannel(startIndex())
        countryPromptPending = !countryPrefs.contains("country") && categories.size > 1
        startPresenceHeartbeat()
        hideLoadingOverlay()
    }

    private fun withoutLiveVideos(channels: List<Channel>): List<Channel> {
        val (videos, normal) = channels.partition { YouTubeActivity.videoId(it.streamUrl) != null }
        liveVideos = videos
        return normal
    }

    private fun liveVideoRow() = SectionPage.Row(
        "● En directo",
        liveVideos.map { video ->
            SectionPage.Card(
                video.name,
                loadImage = { image ->
                    val cover = video.logoUrl
                        ?: "https://i.ytimg.com/vi/${YouTubeActivity.videoId(video.streamUrl)}/hqdefault.jpg"
                    ImageLoader.load(lifecycleScope, cover, image)
                }
            ) {
                startActivity(
                    Intent(this, YouTubeActivity::class.java)
                        .putExtra(YouTubeActivity.EXTRA_URL, video.streamUrl)
                )
            }
        }
    )

    /** El último canal que se vio; si ya no está, el primero del país elegido. */
    private fun startIndex(): Int {
        val lastId = countryPrefs.getString("last_channel", null)
        val last = allChannels.indexOfFirst { it.id == lastId }
        if (last >= 0) {
            favoritesMode = countryPrefs.getBoolean("last_favorites", false)
            return last
        }
        val country = savedCountry()
        return allChannels.indexOfFirst { it.category == country }.coerceAtLeast(0)
    }

    /** Países + (si hay) la carpeta "★ Favoritos" arriba del todo. */
    /** Como en la referencia: Favoritos, el país elegido y Todos los canales. */
    private fun displayCategories(): List<String> =
        listOf(signalCategory, favCategory, chosenCountry() ?: pickCountry, allCategory)

    /** El país elegido, solo si todavía tiene canales. */
    private fun chosenCountry(): String? = savedCountry()?.takeIf { it in categories }

    private fun channelsFor(category: String): List<Channel> = when (category) {
        favCategory -> {
            val favIds = favorites.ids()
            allChannels.filter { it.id in favIds }
        }
        allCategory -> allChannels
        signalCategory -> liveVideos + allChannels.filter { isOwnCategory(it.category) }
        searchCategory -> allChannels.filter { it.name.contains(searchQuery, ignoreCase = true) }
        else -> allChannels.filter { it.category == category }
    }

    private fun isOwnCategory(category: String): Boolean =
        category.equals("BH", ignoreCase = true) || category.equals(signalCategory, ignoreCase = true)

    private fun refreshCategoryList() {
        val cats = displayCategories()
        categoriesList.adapter = RowAdapter(
            cats.map {
                val count = channelsFor(it).size.toString()
                when (it) {
                    signalCategory -> RowItem(title = it, subtitle = count, icon = R.drawable.app_logo)
                    favCategory -> RowItem(title = "Favoritos", subtitle = count)
                    allCategory -> RowItem(title = it, subtitle = count)
                    pickCountry -> RowItem(title = "Elegir país  ▾")
                    else -> RowItem(title = it, subtitle = "▾")
                }
            }
        ) { position ->
            val picked = cats[position]
            when {
                // La fila del país abre las tarjetas para cambiarlo.
                picked == signalCategory && channelsFor(signalCategory).isEmpty() ->
                    Toast.makeText(this, "Añade tus directos desde Admin → Añadir canal", Toast.LENGTH_LONG).show()
                picked != signalCategory && picked != favCategory && picked != allCategory -> chooseCountry()
                picked == favCategory && channelsFor(favCategory).isEmpty() ->
                    Toast.makeText(this, "Mantén OK sobre un canal para guardarlo", Toast.LENGTH_LONG).show()
                else -> onCategorySelected(picked)
            }
        }
        highlightCategory()
    }

    /** Deja resaltado en la columna el grupo que se está viendo. */
    private fun highlightCategory() {
        val adapter = categoriesList.adapter as? RowAdapter ?: return
        val index = displayCategories().indexOf(currentlyViewedCategory)
        adapter.selectedPosition = index
        for (i in 0 until categoriesList.childCount) {
            val row = categoriesList.getChildAt(i)
            row.isSelected = categoriesList.getChildAdapterPosition(row) == index
        }
    }

    private fun rowTitle(idx: Int, channel: Channel): String =
        "${idx + 1}  ${channel.name}"

    private fun onCategorySelected(category: String, toWatching: Boolean = true) {
        currentlyViewedCategory = category
        highlightCategory()
        val channelsInCategory = channelsFor(category)
        channelsList.adapter = ChannelAdapter(
            lifecycleScope,
            channelsInCategory,
            title = { idx, channel -> rowTitle(idx, channel) },
            isWatching = { channel -> allChannels.getOrNull(currentIndex)?.id == channel.id },
            isFavorite = { channel -> favorites.isFavorite(channel.id) },
            onLongSelect = { position ->
                // OK mantenido sobre un canal: lo añade o lo quita de favoritos.
                val chosen = channelsInCategory[position]
                val nowFav = favorites.toggle(chosen.id)
                Toast.makeText(
                    this,
                    if (nowFav) "★ Añadido a favoritos" else "Quitado de favoritos",
                    Toast.LENGTH_SHORT
                ).show()
                refreshCategoryList()
                if (category == favCategory && channelsFor(favCategory).isEmpty()) {
                    channelsList.visibility = View.GONE
                    currentlyViewedCategory = null
                    categoriesList.requestFocus()
                } else if (category == favCategory) {
                    onCategorySelected(favCategory)
                } else {
                    channelsList.adapter?.notifyItemChanged(position, "fav")
                }
            }
        ) select@{ position ->
            val chosen = channelsInCategory[position]
            if (YouTubeActivity.videoId(chosen.streamUrl) != null) {
                startActivity(
                    Intent(this, YouTubeActivity::class.java)
                        .putExtra(YouTubeActivity.EXTRA_URL, chosen.streamUrl)
                )
                return@select
            }
            val flatIndex = allChannels.indexOfFirst { it.id == chosen.id }
            favoritesMode = (category == favCategory)
            if (flatIndex >= 0) playChannel(flatIndex)
            hideChannelBrowser()
        }
        channelsList.visibility = View.VISIBLE
        channelsList.requestFocus()
        // La lista se abre en el canal que se está viendo, no en el primero.
        val watchingId = allChannels.getOrNull(currentIndex)?.id
        val watching = channelsInCategory.indexOfFirst { it.id == watchingId }
        if (toWatching && watching >= 0) {
            (channelsList.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(watching, 0)
            channelsList.post {
                channelsList.findViewHolderForAdapterPosition(watching)?.itemView?.requestFocus()
            }
        }
    }

    private fun savedCountry(): String? = countryPrefs.getString("country", null)

    /** Elegir país en cuadrícula: la primera vez y desde Ajustes. */
    private fun chooseCountry() {
        if (isFinishing || categories.isEmpty()) return
        val countries = listOf("") + categories.filterNot { isOwnCategory(it) }.sorted()
        val selected = countries.indexOf(savedCountry() ?: "").coerceAtLeast(0)
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val screenDp = resources.displayMetrics.widthPixels / density
        val columns = (screenDp / 220f).toInt().coerceIn(2, 4)

        fun box(color: Int, radius: Int, stroke: Int = 0) =
            android.graphics.drawable.GradientDrawable().apply {
                setColor(color)
                cornerRadius = dp(radius).toFloat()
                if (stroke != 0) setStroke(dp(3), stroke)
            }

        val dialog = android.app.Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)

        val panel = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = box(0xF2182A55.toInt(), 18)
        }
        panel.addView(TextView(this).apply {
            text = "Elige el país de los canales"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 20f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(dp(6), 0, 0, dp(12))
        })

        val grid = RecyclerView(this)
        grid.layoutManager = GridLayoutManager(this, columns)
        grid.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = countries.size

            override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val card = TextView(parent.context).apply {
                    layoutParams = RecyclerView.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(58)
                    ).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) }
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(dp(12), 0, dp(10), 0)
                    setTextColor(0xFFFFFFFF.toInt())
                    textSize = 14f
                    maxLines = 2
                    isFocusable = true
                    isClickable = true
                }
                return object : RecyclerView.ViewHolder(card) {}
            }

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val card = holder.itemView as TextView
                val country = countries[position]
                val flag = if (country.isEmpty()) "📺" else CountryFlags.flagFor(country)
                val name = if (country.isEmpty()) "Todos los países" else country
                val count = if (country.isEmpty()) allChannels.size else channelsFor(country).size
                val mark = if (position == selected) "  ✓" else ""
                card.text = "$flag  $name$mark\n$count canales"
                val normal = if (position == selected) 0xFF1FA8E0.toInt() else 0x33FFFFFF
                card.background = box(normal, 10)
                card.setOnFocusChangeListener { view, focused ->
                    view.background = box(normal, 10, if (focused) 0xFFFFFFFF.toInt() else 0)
                }
                card.setOnClickListener {
                    dialog.dismiss()
                    applyCountry(country)
                }
            }
        }
        panel.addView(
            grid,
            android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        dialog.setContentView(panel)
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.90f).toInt(),
            (resources.displayMetrics.heightPixels * 0.86f).toInt()
        )
        // El foco empieza en el país que ya está elegido.
        grid.scrollToPosition(selected)
        grid.post { grid.findViewHolderForAdapterPosition(selected)?.itemView?.requestFocus() }
    }

    private fun applyCountry(chosen: String) {
        countryPrefs.edit().putString("country", chosen).apply()
        refreshCategoryList()
        val index = allChannels.indexOfFirst { it.category == chosen }
        if (index >= 0) {
            favoritesMode = false
            playChannel(index)
            showChannelBrowser()
            onCategorySelected(chosen)
        } else {
            showChannelBrowser()
        }
    }

    private fun openSettings() {
        val options = mutableListOf("Elegir mi país")
        // Solo aparece en las teles que ya estaban vinculadas, para poder volver.
        if (activePairing != null) options.add("Volver a la lista oficial")
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Ajustes")
            .setItems(options.toTypedArray()) { _, which ->
                if (which == 0) chooseCountry() else unlinkPairing()
            }
            .show()
    }

    private fun openSearch() {
        val favIds = favorites.ids()
        val country = savedCountry().orEmpty()
        // Sin escribir nada: los directos, los favoritos y el país elegido.
        val suggestions = (liveVideos +
            allChannels.filter { it.id in favIds } +
            allChannels.filter { country.isEmpty() || it.category == country }).distinctBy { it.id }
        SearchScreen(
            this,
            liveVideos + allChannels,
            suggestions,
            isWatching = { channel -> allChannels.getOrNull(currentIndex)?.id == channel.id },
            isFavorite = { channel -> favorites.isFavorite(channel.id) }
        ) { picked ->
            if (picked.id.startsWith(SearchScreen.MOVIE_PREFIX) &&
                YouTubeActivity.videoId(picked.streamUrl) == null
            ) {
                startActivity(
                    Intent(this, MoviePlayerActivity::class.java)
                        .putExtra(MoviePlayerActivity.EXTRA_URL, picked.streamUrl)
                )
            } else if (YouTubeActivity.videoId(picked.streamUrl) != null) {
                startActivity(
                    Intent(this, YouTubeActivity::class.java)
                        .putExtra(YouTubeActivity.EXTRA_URL, picked.streamUrl)
                )
            } else {
                val index = allChannels.indexOfFirst { it.id == picked.id }
                if (index >= 0) {
                    favoritesMode = false
                    goHome()
                    playChannel(index)
                }
            }
        }.show()
    }

    // ===================== BARRA SUPERIOR + PELÍCULAS =====================

    private fun setupTopNav() {
        navInicio.setOnClickListener { showHome() }
        navVivo.setOnClickListener { showLive() }
        navSeries.setOnClickListener { showSeries() }
        navPeliculas.setOnClickListener { showMovies() }
        navCanales.setOnClickListener { showChannelBrowser() }
        navBuscar.setOnClickListener { openSearch() }
        navAjustes.setOnClickListener { openSettings() }
        findViewById<View>(R.id.pillSearch).setOnClickListener { openSearch() }
        findViewById<View>(R.id.pillLive).setOnClickListener { showLive() }
        findViewById<View>(R.id.pillChannels).apply {
            isSelected = true
            setOnClickListener { showChannelBrowser() }
        }
        menuItems().forEach { item -> item.setOnFocusChangeListener { _, _ -> topNavBar.post { updateMenuWidth() } } }
        updateMenuWidth()
        updateTopNav()
    }

    private fun isMoviesOpen(): Boolean =
        moviesSection.visibility == View.VISIBLE || sectionPageView.visibility == View.VISIBLE

    /**
     * La barra de tres iconos se ve arriba cuando hay un menú abierto
     * (países/canales o películas) y se esconde viendo la tele a
     * pantalla completa. El icono de la zona abierta va en rojo.
     */
    private fun updateTopNav() {
        val browserOpen = categoriesColumn.visibility == View.VISIBLE ||
            channelsList.visibility == View.VISIBLE
        val moviesOpen = isMoviesOpen()
        topNavBar.visibility = if (browserOpen || moviesOpen) View.VISIBLE else View.GONE
        val overChannels = if (browserOpen && !moviesOpen) View.VISIBLE else View.GONE
        findViewById<View>(R.id.browserShade).visibility = overChannels
        findViewById<View>(R.id.topPill).visibility = overChannels
        findViewById<View>(R.id.topClock).visibility = overChannels
        val color = ContextCompat.getColor(this, R.color.white)
        menuItems().forEach { item ->
            val selected = (moviesOpen && item == openSection) ||
                (item == navCanales && browserOpen && !moviesOpen)
            item.isSelected = selected
            item.setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            item.setTextColor(color)
            item.compoundDrawablesRelative[0]?.mutate()?.setTint(color)
        }
    }

    private fun menuItems(): List<TextView> =
        listOf(navBuscar, navInicio, navVivo, navCanales, navPeliculas, navSeries, navAjustes)

    /** El menú se ensancha y enseña los nombres solo mientras el mando está en él. */
    private fun updateMenuWidth() {
        val expanded = topNavBar.hasFocus()
        val density = resources.displayMetrics.density
        // Abierto: oscurece toda la pantalla. Cerrado: franja estrecha de iconos.
        topNavBar.layoutParams = topNavBar.layoutParams.apply {
            width = if (expanded) android.view.ViewGroup.LayoutParams.MATCH_PARENT else (64 * density).toInt()
        }
        topNavBar.setBackgroundColor(if (expanded) 0xEB0C0C1E.toInt() else 0xFA101030.toInt())
        menuItems().forEach { item ->
            item.text = if (expanded) item.contentDescription else ""
            item.layoutParams = item.layoutParams.apply {
                width = if (expanded) android.view.ViewGroup.LayoutParams.WRAP_CONTENT else (48 * density).toInt()
            }
            item.nextFocusRightId = when {
                sectionPageView.visibility == View.VISIBLE -> R.id.sectionPage
                moviesSection.visibility == View.VISIBLE -> R.id.moviesList
                else -> R.id.categoriesList
            }
        }
        findViewById<View>(R.id.menuTitle).visibility = if (expanded) View.VISIBLE else View.GONE
    }

    // ===================== ZONA DE PELÍCULAS =====================

    private fun setupMovies() {
        // Cuántos carteles caben de lado a lado según el ancho de la pantalla.
        val dm = resources.displayMetrics
        val widthDp = dm.widthPixels / dm.density
        val span = ((widthDp - 48f) / 150f).toInt().coerceIn(2, 8)
        moviesList.layoutManager = GridLayoutManager(this, span)
        movieAdapter = MovieAdapter(lifecycleScope) { movie ->
            startActivity(
                Intent(this, MoviePlayerActivity::class.java)
                    .putExtra(MoviePlayerActivity.EXTRA_URL, movie.videoUrl)
            )
        }
        moviesList.adapter = movieAdapter
    }

    // ===================== PANTALLAS DE SECCIÓN =====================

    /** En Inicio el canal sigue viéndose detrás; en las demás secciones se pausa. */
    private fun isVideoPaused(): Boolean = isMoviesOpen() && openSection != navInicio

    /** Prepara una pantalla de sección. */
    private fun openPage(nav: TextView) {
        categoriesColumn.visibility = View.GONE
        channelsList.visibility = View.GONE
        currentlyViewedCategory = null
        moviesSection.visibility = View.GONE
        openSection = nav
        sectionPageView.visibility = View.VISIBLE
        if (nav == navInicio) {
            sectionPageView.setBackgroundResource(R.drawable.home_shade)
        } else {
            sectionPageView.setBackgroundColor(0xFF0B0B1C.toInt())
        }
        exoPlayer?.playWhenReady = nav == navInicio
        updateTopNav()
        nav.requestFocus()
    }

    private fun comingSoon() {
        Toast.makeText(this, "Próximamente", Toast.LENGTH_SHORT).show()
    }

    /** Fila de huecos para lo que todavía no tiene contenido. */
    private fun soonRow(title: String, names: List<String>) = SectionPage.Row(
        title,
        names.map { SectionPage.Card(it, "Próximamente") { comingSoon() } }
    )

    private fun channelRow(title: String, channels: List<Channel>) = SectionPage.Row(
        title,
        channels.take(15).map { channel ->
            SectionPage.Card(
                channel.name,
                loadImage = { image -> ImageLoader.load(lifecycleScope, channel.logoUrl, image) }
            ) {
                val index = allChannels.indexOfFirst { it.id == channel.id }
                if (index >= 0) {
                    favoritesMode = false
                    goHome()
                    playChannel(index)
                }
            }
        }
    )

    private fun showHome() {
        openPage(navInicio)
        val favIds = favorites.ids()
        val country = savedCountry().orEmpty()
        val countryChannels = allChannels.filter { country.isEmpty() || it.category == country }
        sectionPage.show(
            "● EN DIRECTO",
            allChannels.getOrNull(currentIndex)?.name ?: "BH",
            allChannels.getOrNull(currentIndex)?.category ?: "El canal de todos los canales",
            "▶  Ver",
            { goHome() },
            listOf(
                channelRow("★ Favoritos", allChannels.filter { it.id in favIds }),
                channelRow(if (country.isEmpty()) "Canales" else "Canales de $country", countryChannels),
                if (movieCatalog.isEmpty()) soonPosters("Películas") else posterRow("Películas", movieCatalog.take(15)),
                soonPosters("Series")
            ),
            overVideo = true,
            second = "Todos los canales" to { showChannelBrowser() }
        )
        sectionPageView.post { sectionPage.requestFocus() }
    }

    private fun showLive() {
        openPage(navVivo)
        sectionPage.show(
            "EN VIVO",
            "Partidos y eventos",
            "Aquí saldrán los partidos y eventos en directo. Próximamente.",
            "Ver canales",
            { showChannelBrowser() },
            listOf(
                liveVideoRow(),
                soonRow("Ahora", listOf("Partido 1", "Partido 2", "Partido 3", "Partido 4")),
                soonRow("Hoy", listOf("Fútbol", "Baloncesto", "Tenis", "Motor"))
            )
        )
    }

    /** Las últimas películas recibidas, para enseñarlas al momento. */
    private var movieCatalog: List<Movie> = emptyList()

    /** Abre Películas. El vídeo de la tele se pausa. */
    private fun showMovies() {
        openPage(navPeliculas)
        renderMovies()
        lifecycleScope.launch {
            val movies = MovieRepository.fetchAll() ?: return@launch
            if (movies == movieCatalog) return@launch
            movieCatalog = movies
            if (openSection == navPeliculas && sectionPageView.visibility == View.VISIBLE) renderMovies()
        }
    }

    private fun posterRow(title: String, movies: List<Movie>) = SectionPage.Row(
        title,
        movies.map { movie ->
            SectionPage.Card(
                movie.title,
                listOfNotNull(movie.year?.toString(), movie.category.ifBlank { null }).joinToString(" · "),
                loadImage = { image -> ImageLoader.load(lifecycleScope, movie.posterUrl, image) },
                poster = true
            ) { openMovie(movie) }
        }
    )

    /** Huecos de cartel para lo que todavía no tiene contenido. */
    private fun soonPosters(title: String) = SectionPage.Row(
        title,
        List(7) { SectionPage.Card("Próximamente", poster = true) { comingSoon() } }
    )

    private fun movieStarted(movie: Movie) =
        getSharedPreferences("boughazi_tv_movies", MODE_PRIVATE).getLong(movie.videoUrl, 0L) > 0L

    private fun openMovie(movie: Movie) {
        MovieDetail.show(this, movie, movieStarted(movie)) { playMovie(movie) }
    }

    private fun playMovie(movie: Movie) {
        val intent = if (YouTubeActivity.videoId(movie.videoUrl) != null) {
            Intent(this, YouTubeActivity::class.java).putExtra(YouTubeActivity.EXTRA_URL, movie.videoUrl)
        } else {
            Intent(this, MoviePlayerActivity::class.java).putExtra(MoviePlayerActivity.EXTRA_URL, movie.videoUrl)
        }
        startActivity(intent)
    }

    private fun sectionTabs(): List<Pair<String, () -> Unit>> = listOf(
        "🔍" to { openSearch() },
        "Películas" to { showMovies() },
        "Series" to { showSeries() }
    )

    private fun movieMeta(movie: Movie) =
        listOfNotNull(movie.year?.toString(), movie.category.ifBlank { null }).joinToString("  ·  ")

    private fun renderMovies() {
        val movies = movieCatalog
        if (movies.isEmpty()) {
            sectionPage.show(
                "PELÍCULAS",
                "Próximamente",
                "Aquí estarán las películas.",
                "Ver canales",
                { showChannelBrowser() },
                listOf(soonTop("10 películas nuevas"), soonPosters("Acción"), soonPosters("Comedia"), soonPosters("Infantil")),
                tabs = sectionTabs(),
                selectedTab = 1
            )
            return
        }
        val rows = mutableListOf(
            SectionPage.Row("10 películas nuevas", movies.take(10).mapIndexed { position, movie ->
                SectionPage.Card(
                    movie.title,
                    movieMeta(movie),
                    loadImage = { image -> ImageLoader.load(lifecycleScope, movie.posterUrl, image) },
                    poster = true,
                    rank = position + 1
                ) { openMovie(movie) }
            }),
            posterRow("Seguir viendo", movies.filter { movieStarted(it) })
        )
        movies.groupBy { it.category.ifBlank { "Otras" } }.toSortedMap().forEach { (name, list) ->
            rows.add(posterRow(name, list))
        }
        val slides = movies.take(5).map { movie ->
            SectionPage.Slide(
                "ESTRENO",
                movie.title,
                movieMeta(movie),
                movie.description,
                loadImage = { image -> ImageLoader.load(lifecycleScope, movie.posterUrl, image) },
                onPlay = { playMovie(movie) },
                onInfo = { openMovie(movie) }
            )
        }
        sectionPage.show(
            "PELÍCULAS", "", "", "", { }, rows,
            tabs = sectionTabs(),
            selectedTab = 1,
            slides = slides
        )
    }

    private fun soonTop(title: String) = SectionPage.Row(
        title,
        List(10) { SectionPage.Card("Próximamente", poster = true, rank = it + 1) { comingSoon() } }
    )

    private fun showSeries() {
        openPage(navSeries)
        sectionPage.show(
            "SERIES",
            "Próximamente",
            "Aquí estarán las series, con sus temporadas y capítulos.",
            "Ver canales",
            { showChannelBrowser() },
            listOf(soonTop("10 series nuevas"), soonPosters("Drama"), soonPosters("Comedia"), soonPosters("Infantil")),
            tabs = sectionTabs(),
            selectedTab = 2
        )
    }

    private fun hideMovies() {
        if (!isMoviesOpen()) return
        moviesSection.visibility = View.GONE
        sectionPageView.visibility = View.GONE
        openSection = null
        exoPlayer?.playWhenReady = true
        updateTopNav()
    }

    /** Icono de casa: cierra todo y vuelve a la tele a pantalla completa. */
    private fun goHome() {
        hideMovies()
        hideChannelBrowser()
    }

    private fun showChannelBrowser() {
        hideMovies()
        categoriesColumn.visibility = View.VISIBLE
        updateTopNav()
        // Se abren directamente los canales del país elegido.
        val list = chosenCountry() ?: allCategory
        if (allChannels.isEmpty()) categoriesList.requestFocus() else onCategorySelected(list)
    }

    /**
     * Al pulsar OK mientras se está viendo un canal, abrimos la lista
     * directamente en el país y canal donde se está en ese momento,
     * para que se vea de un vistazo "dónde estoy" y se pueda cambiar
     * sin tener que buscar desde el principio.
     */
    private fun openBrowserAtCurrentChannel() {
        categoriesColumn.visibility = View.VISIBLE
        updateTopNav()
        val current = allChannels.getOrNull(currentIndex)
        if (current != null) {
            // Si se está viendo desde "★ Favoritos", la lista se abre ahí.
            val inFavorites = favoritesMode && favorites.isFavorite(current.id)
            // El país elegido no cambia solo, aunque se vea un canal de otro.
            onCategorySelected(if (inFavorites) favCategory else chosenCountry() ?: current.category)
        } else {
            categoriesList.requestFocus()
        }
    }

    private fun hideChannelBrowser() {
        categoriesColumn.visibility = View.GONE
        channelsList.visibility = View.GONE
        currentlyViewedCategory = null
        updateTopNav()
        if (!isMoviesOpen()) playerView.requestFocus()
    }

    private fun playChannel(index: Int) {
        // Se apunta el canal que se deja, para volver a él con ◀.
        val leaving = allChannels.getOrNull(currentIndex)?.id
        val entering = allChannels.getOrNull(index)?.id
        // Al saltar solo un canal caído no se apunta: ◀ vuelve al último que se vio.
        if (!autoSkipping) {
            autoSkips = 0
            if (leaving != null && entering != null && leaving != entering) previousChannelId = leaving
        }
        handler.removeCallbacks(openDeadline)
        handler.postDelayed(openDeadline, if (hasPlayed) OPEN_TIMEOUT_MS else FIRST_OPEN_TIMEOUT_MS)
        allChannels.getOrNull(index)?.let { showSplash(it) }
        playbackRetries = 0
        cancelBackups()
        startPlayback(index)
    }

    private fun cancelBackups() {
        backupJob?.cancel()
        backupJob = null
        backupLinks = null
    }

    private fun startPlayback(index: Int, url: String? = null) {
        if (index !in allChannels.indices) return
        retryRunnable?.let { handler.removeCallbacks(it) }
        currentIndex = index
        val channel = allChannels[index]
        // Se recuerda para volver a este mismo canal al abrir la app otra vez.
        // Al saltar solo canales caídos no se guarda hasta que uno se vea.
        if (!autoSkipping) {
            countryPrefs.edit()
                .putString("last_channel", channel.id)
                .putBoolean("last_favorites", favoritesMode)
                .apply()
        }
        playingUrl = url ?: channel.streamUrl
        exoPlayer?.apply {
            setMediaItem(MediaItem.fromUri(playingUrl))
            prepare()
            playWhenReady = !isVideoPaused()
        }
        handler.removeCallbacks(stallWatchdog)
        handler.postDelayed(stallWatchdog, STALL_TIMEOUT_MS)
        showOsd(channel)
        updatePresenceChannel(channel.id)
    }

    /**
     * El canal no se puede reproducir: se reintenta unas pocas veces (por
     * si es un corte momentáneo) y, si sigue fallando, se avisa en
     * pantalla en lugar de dejarla en negro reintentando para siempre.
     */
    private fun onPlaybackFailed() {
        val failedIndex = currentIndex
        if (failedIndex !in allChannels.indices) return
        // Mientras se buscan repuestos no hay nada más que hacer.
        if (backupJob?.isActive == true) return
        // Un repuesto que falla no se reintenta: se pasa al siguiente.
        if (backupLinks == null && playbackRetries < MAX_PLAYBACK_RETRIES) {
            playbackRetries++
            val runnable = Runnable {
                if (currentIndex == failedIndex) startPlayback(failedIndex, playingUrl)
            }
            retryRunnable = runnable
            handler.postDelayed(runnable, PLAYBACK_RETRY_DELAY_MS)
        } else {
            tryBackup(allChannels[failedIndex])
        }
    }

    /** Prueba el siguiente enlace de repuesto; si no quedan, avisa. */
    private fun tryBackup(channel: Channel) {
        handler.removeCallbacks(stallWatchdog)
        val links = backupLinks
        if (links == null) {
            backupJob = lifecycleScope.launch {
                val found = BackupLinks.find(channel, allChannels)
                backupJob = null
                if (allChannels.getOrNull(currentIndex)?.id != channel.id) return@launch
                backupLinks = ArrayDeque(found)
                tryBackup(channel)
            }
            return
        }
        val next = links.removeFirstOrNull()
        if (next == null) {
            skipDeadChannel()
        } else {
            startPlayback(currentIndex, next)
        }
    }

    /** El canal no abre: pantalla en negro y, enseguida, el siguiente. */
    private fun skipDeadChannel() {
        handler.removeCallbacks(openDeadline)
        handler.removeCallbacks(stallWatchdog)
        retryRunnable?.let { handler.removeCallbacks(it) }
        cancelBackups()
        // Con películas u otra sección encima no se cambia nada.
        if (isVideoPaused()) return
        exoPlayer?.stop()
        hideSplash()
        osdContainer.visibility = View.GONE
        // Si fallan muchos seguidos (por ejemplo, sin internet), se para.
        if (autoSkips >= MAX_AUTO_SKIPS) return
        autoSkips++
        val next = Runnable {
            autoSkipping = true
            if (zapDirection < 0) zapPrevious() else zapNext()
            autoSkipping = false
        }
        retryRunnable = next
        handler.postDelayed(next, 800L)
    }

    private fun showSplash(channel: Channel) {
        val splash = findViewById<View>(R.id.zapSplash)
        val logo = findViewById<ImageView>(R.id.zapLogo)
        val name = findViewById<TextView>(R.id.zapName)
        val glow = findViewById<View>(R.id.zapGlow)
        ImageLoader.load(lifecycleScope, channel.logoUrl, logo)
        name.text = channel.name
        name.visibility = if (channel.logoUrl.isNullOrBlank()) View.VISIBLE else View.GONE
        // Si el logo no llega, se enseña el nombre.
        handler.postDelayed({
            if (logo.drawable == null && name.text == channel.name) name.visibility = View.VISIBLE
        }, 2500L)
        splash.animate().cancel()
        splash.alpha = 1f
        splash.visibility = View.VISIBLE
        // La luz cruza despacio por arriba y el logo se acerca un poco.
        glow.animate().cancel()
        glow.translationX = 0f
        glow.animate().translationX(splash.width * 0.6f).setDuration(4000L).start()
        logo.animate().cancel()
        logo.scaleX = 0.92f
        logo.scaleY = 0.92f
        logo.animate().scaleX(1.06f).scaleY(1.06f).setDuration(4000L).start()
    }

    private fun hideSplash() {
        val splash = findViewById<View>(R.id.zapSplash)
        if (splash.visibility != View.VISIBLE) return
        splash.animate().alpha(0f).setDuration(250L)
            .withEndAction { splash.visibility = View.GONE }.start()
    }

    // Al cambiar de canal con el mando (CH+/CH-), nos quedamos siempre
    // dentro del mismo país: al llegar al último canal del país se
    // vuelve al primero (canal 1), y al revés. NO salta solo a otro
    // país — para eso hay que abrir el buscador (OK) y elegirlo a mano.
    /**
     * Lista por la que se mueven CH+, CH− y los números: los favoritos (de
     * todos los países) si el canal se eligió desde "★ Favoritos"; si no,
     * los canales del país del canal actual.
     */
    private fun playlistFor(channel: Channel): List<Channel> {
        if (favoritesMode) {
            val favIds = favorites.ids()
            val favs = allChannels.filter { it.id in favIds }
            if (favs.any { it.id == channel.id }) return favs
        }
        return allChannels.filter { it.category == channel.category }
    }

    private fun zapNext() {
        zapDirection = 1
        val current = allChannels.getOrNull(currentIndex) ?: return
        val channelsInCategory = playlistFor(current)
        val posInCategory = channelsInCategory.indexOfFirst { it.id == current.id }
        if (posInCategory < 0 || channelsInCategory.isEmpty()) return
        val nextChannel = channelsInCategory[(posInCategory + 1) % channelsInCategory.size]
        val flatIndex = allChannels.indexOfFirst { it.id == nextChannel.id }
        if (flatIndex >= 0) playChannel(flatIndex)
    }

    private fun zapPrevious() {
        zapDirection = -1
        val current = allChannels.getOrNull(currentIndex) ?: return
        val channelsInCategory = playlistFor(current)
        val posInCategory = channelsInCategory.indexOfFirst { it.id == current.id }
        if (posInCategory < 0 || channelsInCategory.isEmpty()) return
        val prevChannel = channelsInCategory[(posInCategory - 1 + channelsInCategory.size) % channelsInCategory.size]
        val flatIndex = allChannels.indexOfFirst { it.id == prevChannel.id }
        if (flatIndex >= 0) playChannel(flatIndex)
    }

    /** Vuelve al canal que se estaba viendo antes (como el botón "canal anterior"). */
    private fun zapBack() {
        val index = allChannels.indexOfFirst { it.id == previousChannelId }
        if (index >= 0) playChannel(index)
    }

    private fun showOsd(channel: Channel) {
        // El número que se ve es la posición del canal dentro de SU país
        // (empieza en 1 en cada país), no el número global guardado en la
        // base de datos. Así, si se borra un canal, los demás se corren
        // solos y no quedan huecos.
        val posInCategory = playlistFor(channel)
            .indexOfFirst { it.id == channel.id } + 1
        osdNumber.text = posInCategory.toString()
        osdName.text = channel.name
        ImageLoader.load(lifecycleScope, channel.logoUrl, findViewById(R.id.osdLogo))
        osdContainer.visibility = View.VISIBLE
        osdHideRunnable?.let { handler.removeCallbacks(it) }
        val runnable = Runnable { osdContainer.visibility = View.GONE }
        osdHideRunnable = runnable
        handler.postDelayed(runnable, 3000)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (mainSection.visibility != View.VISIBLE) return super.onKeyDown(keyCode, event)

        // Con la pantalla "Vincular por código" abierta, el mando solo se
        // mueve por sus botones; "atrás" la cierra.
        if (pairingSection.visibility == View.VISIBLE) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                closePairingScreen()
                return true
            }
            return super.onKeyDown(keyCode, event)
        }

        // Zona de películas abierta: "atrás" y menú vuelven a la tele;
        // los botones de canal y los números no hacen nada aquí.
        if (isMoviesOpen()) {
            when (keyCode) {
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_GUIDE -> {
                    goHome()
                    return true
                }
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN -> return true
                in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> return true
            }
            return super.onKeyDown(keyCode, event)
        }

        // Cada mando manda códigos distintos para lo mismo: se unifican aquí.
        // PÁGINA ARRIBA/ABAJO solo cambian de canal con la lista cerrada,
        // para no quitarles su función dentro de la lista.
        val watching = categoriesColumn.visibility != View.VISIBLE && channelsList.visibility != View.VISIBLE
        val key = when {
            keyCode in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 ->
                KeyEvent.KEYCODE_0 + (keyCode - KeyEvent.KEYCODE_NUMPAD_0)
            keyCode == KeyEvent.KEYCODE_MEDIA_NEXT -> KeyEvent.KEYCODE_CHANNEL_UP
            keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS -> KeyEvent.KEYCODE_CHANNEL_DOWN
            watching && keyCode == KeyEvent.KEYCODE_PAGE_UP -> KeyEvent.KEYCODE_CHANNEL_UP
            watching && keyCode == KeyEvent.KEYCODE_PAGE_DOWN -> KeyEvent.KEYCODE_CHANNEL_DOWN
            watching && (keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_BUTTON_A) ->
                KeyEvent.KEYCODE_DPAD_CENTER
            else -> keyCode
        }

        when (key) {
            KeyEvent.KEYCODE_CHANNEL_UP -> { zapNext(); return true }
            KeyEvent.KEYCODE_CHANNEL_DOWN -> { zapPrevious(); return true }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_GUIDE -> {
                if (categoriesColumn.visibility == View.VISIBLE) hideChannelBrowser() else showChannelBrowser()
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                handleBackOnMainSection()
                return true
            }
            // Viendo la tele: ▲ y ▼ cambian de canal, ◀ vuelve al anterior y
            // ▶ (u OK) abre la lista. Dejar la flecha apretada no salta canales.
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (watching) {
                    if ((event?.repeatCount ?: 0) == 0) {
                        if (key == KeyEvent.KEYCODE_DPAD_UP) zapNext() else zapPrevious()
                    }
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (watching) {
                    zapBack()
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (watching) {
                    openBrowserAtCurrentChannel()
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (categoriesColumn.visibility != View.VISIBLE && channelsList.visibility != View.VISIBLE) {
                    openBrowserAtCurrentChannel()
                    return true
                }
            }
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                val digit = key - KeyEvent.KEYCODE_0
                onDigitEntered(digit)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    // Red de seguridad adicional: pase lo que pase con el botón "atrás"
    // del mando, mientras se está en la pantalla principal (viendo la
    // tele) nunca dejamos que cierre la aplicación sola.
    override fun onBackPressed() {
        if (mainSection.visibility == View.VISIBLE) {
            handleBackOnMainSection()
            return
        }
        super.onBackPressed()
    }

    /**
     * "Atrás" con la lista abierta la cierra. Viendo la tele, un solo
     * toque ya no cierra la app (se rozaba sin querer al hacer zapping):
     * hay que pulsarlo dos veces seguidas. Antes no se podía salir nunca.
     */
    private fun handleBackOnMainSection() {
        if (pairingSection.visibility == View.VISIBLE) {
            closePairingScreen()
            return
        }
        if (isMoviesOpen()) {
            goHome()
            return
        }
        if (categoriesColumn.visibility == View.VISIBLE || channelsList.visibility == View.VISIBLE) {
            hideChannelBrowser()
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastBackPressAt < EXIT_CONFIRM_WINDOW_MS) {
            finish()
        } else {
            lastBackPressAt = now
            Toast.makeText(this, "Pulsa atrás otra vez para salir", Toast.LENGTH_SHORT).show()
        }
    }

    private fun onDigitEntered(digit: Int) {
        numberBuffer.append(digit)
        osdNumber.text = numberBuffer.toString()
        osdName.text = "Número de canal… · رقم القناة… · Channel number…"
        osdContainer.visibility = View.VISIBLE

        numberEntryRunnable?.let { handler.removeCallbacks(it) }
        val runnable = Runnable { confirmNumberEntry() }
        numberEntryRunnable = runnable
        handler.postDelayed(runnable, 1500)
    }

    private fun confirmNumberEntry() {
        val typed = numberBuffer.toString().toIntOrNull()
        numberBuffer.clear()
        if (typed == null) return
        // El número tecleado es la posición dentro del país del canal que
        // se está viendo ahora mismo (cada país empieza a contar desde 1),
        // no el número global guardado en la base de datos.
        val currentChannel = allChannels.getOrNull(currentIndex)
        val channelsInCategory = if (currentChannel != null) playlistFor(currentChannel) else emptyList<Channel>()
        val chosen = channelsInCategory.getOrNull(typed - 1)
        val index = if (chosen != null) allChannels.indexOfFirst { it.id == chosen.id } else -1
        if (index >= 0) {
            playChannel(index)
        } else {
            osdName.text = "Canal $typed no encontrado\nالقناة $typed غير موجودة\nChannel $typed not found"
            handler.postDelayed({ osdContainer.visibility = View.GONE }, 1500)
        }
    }

    private fun startPresenceHeartbeat() {
        // Se quita el aviso anterior: si no, cada recarga de canales
        // arrancaba otro más y el contador "en línea" salía inflado.
        presenceRunnable?.let { handler.removeCallbacks(it) }
        val runnable = object : Runnable {
            override fun run() {
                val currentSession = session ?: return
                val channelId = allChannels.getOrNull(currentIndex)?.id
                lifecycleScope.launch { presenceRepository.ping(currentSession, channelId) }
                handler.postDelayed(this, PRESENCE_INTERVAL_MS)
            }
        }
        presenceRunnable = runnable
        handler.post(runnable)
    }

    private fun updatePresenceChannel(channelId: String) {
        val currentSession = session ?: return
        lifecycleScope.launch { presenceRepository.ping(currentSession, channelId) }
    }

    /**
     * La misma app sirve para el móvil: se toca la pantalla para abrir o
     * cerrar la lista y se desliza el dedo arriba o abajo para cambiar de
     * canal. En la tele no se activa nada de esto.
     */
    private fun setupPhone() {
        val isPhone = packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN) &&
            !packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        if (!isPhone) return

        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val minSwipe = dp(60)

        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (categoriesColumn.visibility == View.VISIBLE || channelsList.visibility == View.VISIBLE) {
                    hideChannelBrowser()
                } else {
                    openBrowserAtCurrentChannel()
                }
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (e1 == null) return false
                if (categoriesColumn.visibility == View.VISIBLE || channelsList.visibility == View.VISIBLE) return false
                val moved = e2.y - e1.y
                if (kotlin.math.abs(moved) < minSwipe || kotlin.math.abs(moved) < kotlin.math.abs(e2.x - e1.x)) return false
                if (moved < 0) zapNext() else zapPrevious()
                return true
            }
        })
        playerView.setOnTouchListener { _, event -> gestures.onTouchEvent(event) }

        // La pantalla del móvil es más baja que la de la tele: se aprietan
        // los márgenes para que quepan la lista, el menú y la entrada.
        channelsList.setPadding(channelsList.paddingLeft, dp(64), channelsList.paddingRight, dp(8))
        categoriesList.setPadding(categoriesList.paddingLeft, dp(16), categoriesList.paddingRight, categoriesList.paddingBottom)
        topNavBar.setPadding(topNavBar.paddingLeft, dp(4), topNavBar.paddingRight, dp(4))
        menuItems().forEach { item ->
            item.layoutParams = (item.layoutParams as android.view.ViewGroup.MarginLayoutParams).apply {
                height = dp(34)
                bottomMargin = dp(1)
            }
        }
        listOf(welcomeSection, loginPanelSection, signUpPanelSection, forgotPanelSection, codeSection)
            .forEach { it.setPadding(dp(12), dp(8), dp(12), dp(8)) }
    }

    private fun showOnly(view: View) {
        val allScreens = listOf(
            welcomeSection, loginPanelSection, signUpPanelSection, forgotPanelSection, codeSection, mainSection
        )
        allScreens.forEach { it.visibility = if (it == view) View.VISIBLE else View.GONE }
        view.post {
            when (view) {
                welcomeSection -> findViewById<View>(R.id.welcomeEntrarBtn)?.requestFocus()
                loginPanelSection -> findViewById<View>(R.id.loginEmail)?.requestFocus()
                signUpPanelSection -> findViewById<View>(R.id.signUpEmail)?.requestFocus()
                forgotPanelSection -> findViewById<View>(R.id.forgotEmail)?.requestFocus()
                codeSection -> findViewById<View>(R.id.codeInput)?.requestFocus()
            }
        }
    }

    private fun showError(textView: TextView, message: String) {
        textView.text = message
        textView.visibility = View.VISIBLE
    }

    // Con la app en segundo plano (botón Inicio) se para todo: el vídeo,
    // los avisos de "en línea" y la recarga de canales. Antes seguían en
    // marcha y el panel contaba como conectadas teles que no la usaban.
    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(stallWatchdog)
        exoPlayer?.stop()
        cancelBackups()
        handler.removeCallbacks(openDeadline)
        retryRunnable?.let { handler.removeCallbacks(it) }
        presenceRunnable?.let { handler.removeCallbacks(it) }
        channelRefreshRunnable?.let { handler.removeCallbacks(it) }
        stopPairingPolling()
    }

    override fun onStart() {
        super.onStart()
        if (currentIndex in allChannels.indices) {
            playChannel(currentIndex)
            if (isVideoPaused()) exoPlayer?.playWhenReady = false
            startPresenceHeartbeat()
            startChannelAutoRefresh()
        }
        // Si se salió con la pantalla del código abierta, se sigue
        // esperando la lista al volver.
        if (::pairingSection.isInitialized && pairingSection.visibility == View.VISIBLE &&
            pairingCodeText.text.length == 8
        ) {
            startPairingPolling()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        updateManager.dismiss()
        presenceRunnable?.let { handler.removeCallbacks(it) }
        retryRunnable?.let { handler.removeCallbacks(it) }
        osdHideRunnable?.let { handler.removeCallbacks(it) }
        numberEntryRunnable?.let { handler.removeCallbacks(it) }
        channelRefreshRunnable?.let { handler.removeCallbacks(it) }
        stopPairingPolling()
        exoPlayer?.release()
    }
}
