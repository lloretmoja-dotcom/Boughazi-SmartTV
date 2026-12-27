package tv.boughazi.app

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.MobileAds
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val authRepository = AuthRepository()
    private val codeRepository = CodeRepository()
    private val channelRepository = ChannelRepository()
    private val presenceRepository = PresenceRepository()
    private val pairingRepository = PairingRepository()
    private lateinit var sessionManager: SessionManager

    private var session: UserSession? = null
    private var allChannels: List<Channel> = emptyList()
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
        private const val MAX_PLAYBACK_RETRIES = 3
        private const val PLAYBACK_RETRY_DELAY_MS = 3000L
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
    private val searchCategory = "Búsqueda"
    private var searchQuery = ""
    private lateinit var navBuscar: TextView
    private lateinit var navAjustes: TextView
    // true cuando el canal actual se eligió desde "★ Favoritos": entonces CH+,
    // CH− y los números se mueven solo entre los favoritos.
    private var favoritesMode = false
    private lateinit var loadingBall: View
    private var overlayShownAt = 0L
    private var ballSpinner: ObjectAnimator? = null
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sessionManager = SessionManager(this)
        MobileAds.initialize(this)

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
        loadingBall = findViewById(R.id.loadingBall)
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
        setupAdBanner()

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

        exoPlayer = ExoPlayer.Builder(this).build().also { player ->
            playerView.player = player
            player.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    onPlaybackFailed()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) playbackRetries = 0
                }
            })
        }

        categoriesList.layoutManager = LinearLayoutManager(this)
        val screenDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        channelsList.layoutManager = GridLayoutManager(this, ((screenDp - 318f) / 170f).toInt().coerceIn(2, 6))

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

                allChannels = result.channels
                categories = allChannels.map { it.category }.distinct()
                updateDebugInfo(allChannels.size, categories.size, result.totalReportedByServer)

                refreshCategoryList()

                // Si la persona tiene abierta la lista de canales de un país
                // en este momento, la volvemos a rellenar con los datos
                // recién traídos — así, si algún canal se ha borrado (por
                // estar caído) o se ha añadido uno nuevo, se ve solo, sin
                // tener que cerrar la aplicación y volver a abrirla.
                currentlyViewedCategory
                    ?.takeIf { it in displayCategories() && channelsList.visibility == View.VISIBLE }
                    ?.let { onCategorySelected(it) }

                currentIndex = playingId
                    ?.let { id -> allChannels.indexOfFirst { it.id == id } }
                    ?.takeIf { it >= 0 }
                    ?: currentIndex.coerceIn(0, (allChannels.size - 1).coerceAtLeast(0))

                if (!hadChannelsBefore && allChannels.isNotEmpty()) {
                    loadingText.visibility = View.GONE
                    playChannel(0)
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

    /** Pelota BH girando mientras se cargan los canales. */
    private fun showLoadingOverlay() {
        ballSpinner?.cancel()
        loadingOverlay.animate().cancel()
        loadingOverlay.alpha = 1f
        loadingOverlay.visibility = View.VISIBLE
        loadingBall.rotation = 0f
        overlayShownAt = android.os.SystemClock.elapsedRealtime()
        runLettersIn()
        ballSpinner = ObjectAnimator.ofFloat(loadingBall, View.ROTATION, 0f, 360f).apply {
            duration = 1600L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            start()
        }
        // Red de seguridad: si algo se queda colgado, a los 20 s se quita sola.
        loadingOverlay.postDelayed({ hideLoadingOverlay() }, 20000L)
    }

    /** "BH" llega corriendo desde la izquierda, debajo de la pelota, y se agranda. */
    private fun runLettersIn() {
        val letters = findViewById<View>(R.id.loadingLetters)
        letters.animate().cancel()
        letters.translationX = -resources.displayMetrics.widthPixels.toFloat()
        letters.scaleX = 0.6f
        letters.scaleY = 0.6f
        letters.visibility = View.VISIBLE
        letters.animate()
            .translationX(0f).scaleX(1.3f).scaleY(1.3f)
            .setStartDelay(300L).setDuration(1100L)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.4f))
            .start()
    }

    /** Al abrirse los canales, la pelota desaparece con un fundido suave. */
    private fun hideLoadingOverlay() {
        if (loadingOverlay.visibility != View.VISIBLE) return
        // Se deja un mínimo en pantalla para que se vea entrar "BH".
        val pending = 3000L - (android.os.SystemClock.elapsedRealtime() - overlayShownAt)
        if (pending > 0) {
            loadingOverlay.postDelayed({ hideLoadingOverlay() }, pending)
            return
        }
        loadingOverlay.animate().alpha(0f).setDuration(400L).withEndAction {
            loadingOverlay.visibility = View.GONE
            ballSpinner?.cancel()
            ballSpinner = null
        }.start()
    }

    private suspend fun loadChannels(currentSession: UserSession, allowRetry: Boolean) {
        when (val result = fetchActiveChannels(currentSession)) {
            is ChannelsResult.Success -> {
                allChannels = result.channels
                categories = allChannels.map { it.category }.distinct()
                loadingText.visibility = View.GONE

                if (allChannels.isEmpty()) {
                    loadingText.text = "Todavía no hay canales disponibles."
                    loadingText.visibility = View.VISIBLE
                    hideLoadingOverlay()
                    return
                }

                refreshCategoryList()

                updateDebugInfo(allChannels.size, categories.size, result.totalReportedByServer)

                playChannel(0)
                startPresenceHeartbeat()
                hideLoadingOverlay()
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

    /** Países + (si hay) la carpeta "★ Favoritos" arriba del todo. */
    private fun displayCategories(): List<String> {
        val favIds = favorites.ids()
        val hasFavs = favIds.isNotEmpty() && allChannels.any { it.id in favIds }
        val all = categories + allCategory
        return if (hasFavs) listOf(favCategory) + all else all
    }

    private fun channelsFor(category: String): List<Channel> = when (category) {
        favCategory -> {
            val favIds = favorites.ids()
            allChannels.filter { it.id in favIds }
        }
        allCategory -> allChannels
        searchCategory -> allChannels.filter { it.name.contains(searchQuery, ignoreCase = true) }
        else -> allChannels.filter { it.category == category }
    }

    private fun refreshCategoryList() {
        val cats = displayCategories()
        categoriesList.adapter = RowAdapter(
            cats.map {
                val count = channelsFor(it).size.toString()
                when (it) {
                    favCategory -> RowItem(flag = "⭐", title = "Favoritos", subtitle = count)
                    allCategory -> RowItem(flag = "📺", title = it, subtitle = count)
                    else -> RowItem(flag = CountryFlags.flagFor(it), title = it, subtitle = count)
                }
            }
        ) { position -> onCategorySelected(cats[position]) }
    }

    private fun rowTitle(idx: Int, channel: Channel): String =
        "${idx + 1}  ${if (favorites.isFavorite(channel.id)) "★ " else ""}${channel.name}"

    private fun onCategorySelected(category: String) {
        currentlyViewedCategory = category
        val channelsInCategory = channelsFor(category)
        channelsList.adapter = ChannelAdapter(
            lifecycleScope,
            channelsInCategory,
            title = { idx, channel -> rowTitle(idx, channel) },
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
        ) { position ->
            val chosen = channelsInCategory[position]
            val flatIndex = allChannels.indexOfFirst { it.id == chosen.id }
            favoritesMode = (category == favCategory)
            if (flatIndex >= 0) playChannel(flatIndex)
            hideChannelBrowser()
        }
        channelsList.visibility = View.VISIBLE
        channelsList.requestFocus()
    }

    private fun openSearch() {
        val input = EditText(this)
        input.hint = "Nombre del canal"
        input.setSingleLine()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Buscar canal")
            .setView(input)
            .setPositiveButton("Buscar") { _, _ ->
                searchQuery = input.text.toString().trim()
                if (searchQuery.isEmpty()) return@setPositiveButton
                showChannelBrowser()
                if (channelsFor(searchCategory).isEmpty()) {
                    Toast.makeText(this, "No hay canales con ese nombre", Toast.LENGTH_SHORT).show()
                } else {
                    onCategorySelected(searchCategory)
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ===================== BARRA SUPERIOR + PELÍCULAS =====================

    private fun setupTopNav() {
        navInicio.setOnClickListener { goHome() }
        navPeliculas.setOnClickListener { showMovies() }
        navCanales.setOnClickListener { showChannelBrowser() }
        navBuscar.setOnClickListener { openSearch() }
        navAjustes.setOnClickListener {
            hideMovies()
            openPairingScreen()
        }
        menuItems().forEach { item -> item.setOnFocusChangeListener { _, _ -> topNavBar.post { updateMenuWidth() } } }
        updateMenuWidth()
        updateTopNav()
    }

    private fun isMoviesOpen(): Boolean = moviesSection.visibility == View.VISIBLE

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
        val color = ContextCompat.getColor(this, R.color.white)
        menuItems().forEach { item ->
            val selected = (item == navPeliculas && moviesOpen) ||
                (item == navCanales && browserOpen && !moviesOpen)
            item.isSelected = selected
            item.setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            item.setTextColor(color)
            item.compoundDrawablesRelative[0]?.mutate()?.setTint(color)
        }
    }

    private fun menuItems(): List<TextView> =
        listOf(navBuscar, navInicio, navCanales, navPeliculas, navAjustes)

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
            item.nextFocusRightId = if (isMoviesOpen()) R.id.moviesList else R.id.categoriesList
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

    /** Pide las películas a Supabase y las enseña. */
    private fun loadMovies() {
        moviesStatus.visibility = View.VISIBLE
        moviesStatus.text = if (moviesLoadedOnce) "" else "Cargando películas…"
        lifecycleScope.launch {
            val movies = MovieRepository.fetchAll()
            if (!isMoviesOpen()) return@launch
            when {
                movies == null -> {
                    moviesStatus.text = "No se pudieron cargar las películas.\nComprueba la conexión."
                }
                movies.isEmpty() -> {
                    movieAdapter.submit(emptyList())
                    moviesStatus.text = "Todavía no hay películas.\nPróximamente."
                }
                else -> {
                    moviesLoadedOnce = true
                    movieAdapter.submit(movies)
                    moviesStatus.visibility = View.GONE
                    // Si el foco sigue en la barra de arriba, se queda ahí;
                    // la persona baja con el mando hasta los carteles.
                }
            }
        }
    }

    /** Abre la zona de películas. El vídeo de la tele se pausa. */
    private fun showMovies() {
        categoriesColumn.visibility = View.GONE
        channelsList.visibility = View.GONE
        currentlyViewedCategory = null
        moviesSection.visibility = View.VISIBLE
        exoPlayer?.playWhenReady = false
        updateTopNav()
        navPeliculas.requestFocus()
        loadMovies()
    }

    private fun hideMovies() {
        if (!isMoviesOpen()) return
        moviesSection.visibility = View.GONE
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
        categoriesList.requestFocus()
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
            onCategorySelected(if (inFavorites) favCategory else current.category)
            channelsList.requestFocus()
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
        playbackRetries = 0
        startPlayback(index)
    }

    private fun startPlayback(index: Int) {
        if (index !in allChannels.indices) return
        retryRunnable?.let { handler.removeCallbacks(it) }
        currentIndex = index
        val channel = allChannels[index]
        exoPlayer?.apply {
            setMediaItem(MediaItem.fromUri(channel.streamUrl))
            prepare()
            playWhenReady = !isMoviesOpen()
        }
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
        if (playbackRetries < MAX_PLAYBACK_RETRIES) {
            playbackRetries++
            val runnable = Runnable {
                if (currentIndex == failedIndex) startPlayback(failedIndex)
            }
            retryRunnable = runnable
            handler.postDelayed(runnable, PLAYBACK_RETRY_DELAY_MS)
        } else {
            showChannelUnavailable(allChannels[failedIndex])
        }
    }

    private fun showChannelUnavailable(channel: Channel) {
        osdHideRunnable?.let { handler.removeCallbacks(it) }
        osdNumber.text = ""
        osdName.text = "${channel.name}: canal no disponible ahora. Prueba otro con CH+ / CH−."
        osdContainer.visibility = View.VISIBLE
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
        val current = allChannels.getOrNull(currentIndex) ?: return
        val channelsInCategory = playlistFor(current)
        val posInCategory = channelsInCategory.indexOfFirst { it.id == current.id }
        if (posInCategory < 0 || channelsInCategory.isEmpty()) return
        val nextChannel = channelsInCategory[(posInCategory + 1) % channelsInCategory.size]
        val flatIndex = allChannels.indexOfFirst { it.id == nextChannel.id }
        if (flatIndex >= 0) playChannel(flatIndex)
    }

    private fun zapPrevious() {
        val current = allChannels.getOrNull(currentIndex) ?: return
        val channelsInCategory = playlistFor(current)
        val posInCategory = channelsInCategory.indexOfFirst { it.id == current.id }
        if (posInCategory < 0 || channelsInCategory.isEmpty()) return
        val prevChannel = channelsInCategory[(posInCategory - 1 + channelsInCategory.size) % channelsInCategory.size]
        val flatIndex = allChannels.indexOfFirst { it.id == prevChannel.id }
        if (flatIndex >= 0) playChannel(flatIndex)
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

        when (keyCode) {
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
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (categoriesColumn.visibility != View.VISIBLE && channelsList.visibility != View.VISIBLE) {
                    showChannelBrowser()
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
                val digit = keyCode - KeyEvent.KEYCODE_0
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
        osdName.text = "Introduce el número de canal…"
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
            osdName.text = "Canal $typed no encontrado"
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

    private fun setupAdBanner() {
        val testAdUnitId = "ca-app-pub-3940256099942544/6300978111"
        val adView = AdView(this)
        adView.adUnitId = testAdUnitId
        adView.setAdSize(AdSize.BANNER)
        findViewById<android.widget.FrameLayout>(R.id.adContainer).addView(adView)
        adView.loadAd(AdRequest.Builder().build())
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
        exoPlayer?.stop()
        retryRunnable?.let { handler.removeCallbacks(it) }
        presenceRunnable?.let { handler.removeCallbacks(it) }
        channelRefreshRunnable?.let { handler.removeCallbacks(it) }
        stopPairingPolling()
    }

    override fun onStart() {
        super.onStart()
        if (currentIndex in allChannels.indices) {
            playChannel(currentIndex)
            if (isMoviesOpen()) exoPlayer?.playWhenReady = false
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
        ballSpinner?.cancel()
        presenceRunnable?.let { handler.removeCallbacks(it) }
        retryRunnable?.let { handler.removeCallbacks(it) }
        osdHideRunnable?.let { handler.removeCallbacks(it) }
        numberEntryRunnable?.let { handler.removeCallbacks(it) }
        channelRefreshRunnable?.let { handler.removeCallbacks(it) }
        stopPairingPolling()
        exoPlayer?.release()
    }
}
