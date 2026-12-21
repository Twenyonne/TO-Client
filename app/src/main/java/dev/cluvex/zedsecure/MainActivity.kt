package dev.cluvex.zedsecure

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.core.content.IntentCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.cluvex.zedsecure.core.AndroidVpn
import dev.cluvex.zedsecure.core.StartPlanner
import dev.cluvex.zedsecure.core.VaultImportBus
import dev.cluvex.zedsecure.core.VpnManager
import dev.cluvex.zedsecure.core.platform.LocaleManager
import dev.cluvex.zedsecure.data.config.ConfigRepository
import dev.cluvex.zedsecure.data.settings.SettingsRepository
import dev.cluvex.zedsecure.domain.model.ThemeMode
import dev.cluvex.zedsecure.platform.AndroidPlatform
import dev.cluvex.zedsecure.ui.MainScaffold
import dev.cluvex.zedsecure.ui.platform.FilePick
import dev.cluvex.zedsecure.ui.platform.LocalPlatform
import dev.cluvex.zedsecure.ui.theme.ZedSecureTheme
import com.toclient.android.ui.showToClientMessage
import kotlinx.coroutines.CompletableDeferred

class MainActivity : ComponentActivity() {
    private val configRepository: ConfigRepository
        get() = (application as ZedSecureApp).container.configRepository

    private val settingsRepository: SettingsRepository
        get() = (application as ZedSecureApp).container.settingsRepository

    private var pendingStart: StartPlanner.Plan.Start? = null

    private val planner by lazy { StartPlanner(this) }

    private var planning = false
    private var requestGeneration = -1L
    private var requestSelectionVersion = -1L
    private var pendingIkev2Session = -1
    private fun requestCurrent(): Boolean =
        com.toclient.integration.ConnectionRequestOwnership.isCurrent(requestGeneration) &&
            configRepository.selectionVersion() == requestSelectionVersion

    private val vpnPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val start = pendingStart
            pendingStart = null
            if (!requestCurrent()) return@registerForActivityResult
            if (result.resultCode == RESULT_OK && start != null) {
                AndroidVpn.start(this, start.configJson, start.remark, start.socksPort, start.kind,
                    profileSnapshot = start.profileSnapshot, memberSnapshots = start.memberSnapshots)
            } else if (result.resultCode != RESULT_OK) {
                toast(getString(R.string.vpn_permission_denied))
            }
        }

    private var pendingIkev2Remark: String? = null
    private val ikev2ConsentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val remark = pendingIkev2Remark
            pendingIkev2Remark = null
            val session = pendingIkev2Session
            if (!requestCurrent() || VpnManager.status.value.sessionId != session) return@registerForActivityResult
            if (result.resultCode == RESULT_OK && remark != null) {
                lifecycleScope.launch(Dispatchers.IO) {
                    dev.cluvex.zedsecure.core.Ikev2Controller.startProvisioned(this@MainActivity, remark, session)
                }
            } else {
                dev.cluvex.zedsecure.core.Ikev2Controller.forgetProvisionedProfile(this)
                VpnManager.onDisconnected()
                if (result.resultCode != RESULT_OK) toast(getString(R.string.vpn_permission_denied))
            }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val openZsxLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            offerLockedConfig(uri)
        }

    private fun importZsx() {
        openZsxLauncher.launch(arrayOf("*/*"))
    }

    private var filePickPending: CompletableDeferred<FilePick?>? = null
    private val filePickLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val pending = filePickPending
            filePickPending = null
            if (uri == null) { pending?.complete(null); return@registerForActivityResult }
            lifecycleScope.launch {
                val bytes = readImport(uri)
                val name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
                pending?.complete(if (bytes != null) FilePick(name, bytes) else null)
            }
        }

    private var qrScanPending: ((String?) -> Unit)? = null
    private val qrScanLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val pending = qrScanPending
            qrScanPending = null
            pending?.invoke(
                result.data?.getStringExtra(dev.cluvex.zedsecure.qr.QrScanActivity.EXTRA_RESULT)
                    ?.takeIf { result.resultCode == RESULT_OK },
            )
        }

    private var imagePickPending: CompletableDeferred<ByteArray?>? = null
    private val imagePickLauncher =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            val pending = imagePickPending
            imagePickPending = null
            lifecycleScope.launch { pending?.complete(uri?.let { readImport(it) }) }
        }

    private suspend fun pickImage(): ByteArray? {
        imagePickPending?.complete(null)
        val deferred = CompletableDeferred<ByteArray?>()
        imagePickPending = deferred
        imagePickLauncher.launch(
            androidx.activity.result.PickVisualMediaRequest(
                ActivityResultContracts.PickVisualMedia.ImageOnly,
            ),
        )
        return deferred.await()
    }

    private fun scanQr(onResult: (String?) -> Unit) {
        qrScanPending?.invoke(null)
        qrScanPending = onResult
        qrScanLauncher.launch(Intent(this, dev.cluvex.zedsecure.qr.QrScanActivity::class.java))
    }

    private suspend fun pickFile(): FilePick? {
        filePickPending?.complete(null)
        val deferred = CompletableDeferred<FilePick?>()
        filePickPending = deferred
        filePickLauncher.launch(arrayOf("*/*"))
        return deferred.await()
    }

    private var certInstallPending: CompletableDeferred<dev.cluvex.zedsecure.ui.servers.CertInstallResult>? = null
    private val certInstallLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val pending = certInstallPending
            certInstallPending = null
            pending?.complete(
                if (result.resultCode == RESULT_OK) {
                    dev.cluvex.zedsecure.ui.servers.CertInstallResult.Installed
                } else {
                    dev.cluvex.zedsecure.ui.servers.CertInstallResult.Cancelled
                }
            )
        }

    private suspend fun installCredential(
        bytes: ByteArray,
        suggestedName: String,
    ): dev.cluvex.zedsecure.ui.servers.CertInstallResult {
        certInstallPending?.complete(dev.cluvex.zedsecure.ui.servers.CertInstallResult.Cancelled)
        val deferred = CompletableDeferred<dev.cluvex.zedsecure.ui.servers.CertInstallResult>()
        certInstallPending = deferred
        val intent = android.security.KeyChain.createInstallIntent().apply {
            putExtra(android.security.KeyChain.EXTRA_PKCS12, bytes)
            if (suggestedName.isNotBlank()) {
                putExtra(android.security.KeyChain.EXTRA_NAME, suggestedName)
            }
        }
        return runCatching { certInstallLauncher.launch(intent); deferred.await() }
            .getOrElse {
                certInstallPending = null
                dev.cluvex.zedsecure.ui.servers.CertInstallResult.Unsupported
            }
    }

    private val androidPlatform by lazy { AndroidPlatform(this, ::pickFile, ::scanQr, ::pickImage) }

    override fun attachBaseContext(newBase: Context) {
        val tag = SettingsRepository.readLanguageTag(newBase)
        super.attachBaseContext(LocaleManager.wrap(newBase, tag))
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        LocaleManager.reassert(SettingsRepository.readLanguageTag(this))
    }

    override fun onResume() {
        super.onResume()
        runCatching { dev.cluvex.zedsecure.core.Ikev2Controller.resync(this) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!handleDeepLink(intent)) handleIncomingZsx(intent)
        handleConnectRequest(intent)
    }

    private fun handleDeepLink(intent: Intent?): Boolean {
        if (intent?.action != Intent.ACTION_VIEW) return false
        val data = intent.data ?: return false
        val scheme = data.scheme?.lowercase() ?: return false
        if (scheme !in dev.cluvex.zedsecure.domain.config.DeepLinkParser.SCHEMES) return false
        lifecycleScope.launch {
        val request = withContext(Dispatchers.IO) {
            runCatching {
                val text = intent.dataString.orEmpty()
                com.toclient.ui.state.BoundedImportInput.requireTextSize(text)
                dev.cluvex.zedsecure.domain.config.DeepLinkParser.parse(text)
            }.getOrNull()
        }
        if (request == null) {
            toast(getString(R.string.config_invalid))
        } else {
            dev.cluvex.zedsecure.core.DeepLinkBus.request(request)
        }
        }
        return true
    }

    private fun handleConnectRequest(intent: Intent?) {
        if (intent?.action != dev.cluvex.zedsecure.core.VpnNotifications.ACTION_CONNECT) return

        intent.action = null
        if (VpnManager.status.value.state.isActive) return
        toggleConnection()
    }

    private fun handleIncomingZsx(intent: Intent?) {
        val uri = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(
                intent, Intent.EXTRA_STREAM, Uri::class.java,
            )
            else -> null
        } ?: return

        offerLockedConfig(uri)
    }

    private fun offerLockedConfig(uri: Uri) {
        lifecycleScope.launch {
        val bytes = readImport(uri)
        if (bytes == null) {
            toast(getString(R.string.zsx_invalid))
            return@launch
        }
        val peeked = withContext(Dispatchers.IO) { runCatching { configRepository.peekLocked(bytes) } }
        val meta = peeked.getOrNull()
        if (meta == null) {
            val legacy = peeked.exceptionOrNull() is dev.cluvex.zedsecure.crypto.ZsxLegacyException
            toast(getString(if (legacy) R.string.zsx_legacy else R.string.zsx_invalid))
            return@launch
        }
        if (meta.isExpired) {
            toast(getString(R.string.zsx_expired))
            return@launch
        }
        VaultImportBus.request(bytes, meta)
        }
    }

    private suspend fun readImport(uri: Uri): ByteArray? = try {
        com.toclient.ui.state.BoundedImportInput.read(
            this, uri, com.toclient.ui.state.BoundedImportInput.PROFILE_BYTES)
    } catch (cancel: kotlinx.coroutines.CancellationException) {
        throw cancel
    } catch (error: Exception) {
        toast(error.message ?: getString(R.string.config_invalid))
        null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dev.cluvex.zedsecure.core.Ikev2CertBridgeAndroid.install(this)
        dev.cluvex.zedsecure.core.CertImportAndroid.installer = ::installCredential
        dev.cluvex.zedsecure.core.CertImportAndroid.install()
        maybeRequestNotificationPermission()

        if (savedInstanceState == null) {
            if (!handleDeepLink(intent)) handleIncomingZsx(intent)
        }
        handleConnectRequest(intent)
        val repo = (application as ZedSecureApp).container.settingsRepository
        enableEdgeToEdge()
        setContent {
            val settings by repo.settings.collectAsStateWithLifecycle()
            val dark = when (settings.themeMode) {
                ThemeMode.System -> isSystemInDarkTheme()
                ThemeMode.Light -> false
                ThemeMode.Dark -> true
            }
            val langTag = settings.language.tag ?: resources.configuration.locales[0].language
            ZedSecureTheme(
                darkTheme = dark,
                dynamicColor = settings.dynamicColor,
                accentColor = settings.accentColor,
                amoledBlack = settings.amoledBlack,
                languageTag = langTag,
                fontScale = settings.uiFontScale.scale,
            ) {
                CompositionLocalProvider(LocalPlatform provides androidPlatform) {
                    val aiBridge = androidx.compose.runtime.remember {
                        dev.cluvex.zedsecure.ai.AndroidAiBridge.create(
                            repository = configRepository,
                            settings = repo,
                            toggleConnection = ::toggleConnection,
                            mtuHint = {
                                val active = configRepository.activeProfile()
                                val link = (active?.source as? dev.cluvex.zedsecure.domain.config.ProfileSource.Link)?.link
                                val parsed = link?.let {
                                    runCatching { dev.cluvex.zedsecure.domain.config.ConfigParser.parse(it) }.getOrNull()
                                }
                                val host = parsed?.address?.takeIf { it.isNotBlank() }
                                    ?: active?.address.orEmpty()
                                if (host.isBlank()) {
                                    null
                                } else {
                                    dev.cluvex.zedsecure.data.net.MtuServerHint(
                                        host = host,
                                        overhead = parsed
                                            ?.let { dev.cluvex.zedsecure.data.net.MtuOverheads.ofServer(it) }
                                            ?: dev.cluvex.zedsecure.data.net.MtuOverheads.worstCase(),
                                    )
                                }
                            },
                        )
                    }
                    MainScaffold(
                        settings = settings,
                        configRepository = configRepository,
                        onToggleConnection = ::toggleConnection,
                        onActiveServerChanged = ::switchActiveServer,
                        onImportZsx = ::importZsx,
                        onUpdateSettings = repo::update,
                        onLanguage = { lang ->
                            repo.update { it.copy(language = lang) }
                            recreate()
                        },
                        aiBridge = aiBridge,
                        appVersion = dev.cluvex.zedsecure.BuildConfig.VERSION_NAME,
                    )
                }
            }
        }
    }

    private val switchStopTimeoutMs = 8_000L

    private val switchSettleMs = 350L

    private fun switchActiveServer() {
        if (!VpnManager.status.value.state.isActive) return
        lifecycleScope.launch {
            toggleConnection()
            val stopped = withTimeoutOrNull(switchStopTimeoutMs) {
                VpnManager.status.first { !it.state.isActive && !it.state.isTransitioning }
                true
            } != null
            if (!stopped) {
                toast(getString(R.string.switch_server_timeout))
                return@launch
            }

            delay(switchSettleMs)
            toggleConnection()
        }
    }

    private fun toggleConnection() {
        val state = VpnManager.status.value.state
        if (state.isActive || state.isTransitioning) {
            com.toclient.integration.ConnectionRequestOwnership.cancel()
            pendingStart = null
            pendingIkev2Remark = null
            if (dev.cluvex.zedsecure.core.Ikev2Controller.isActive) {
                dev.cluvex.zedsecure.core.Ikev2Controller.stop(this)
                return
            }
            AndroidVpn.stop(this)
            return
        }
        if (planning) return
        val profile = configRepository.activeProfile()
        if (profile == null) {
            toast(getString(R.string.select_config_first))
            return
        }
        planning = true
        com.toclient.integration.ZedSecureCoreBridge.supersedeAutomaticRetry()
        val generation = com.toclient.integration.ConnectionRequestOwnership.begin()
        requestGeneration = generation
        val selectionVersion = configRepository.selectionVersion()
        requestSelectionVersion = selectionVersion
        lifecycleScope.launch {
            val plan = try {
                withContext(Dispatchers.IO) { planner.plan(profile) }
            } finally {
                planning = false
            }
            if (!com.toclient.integration.ConnectionRequestOwnership.isCurrent(generation) ||
                configRepository.selectionVersion() != selectionVersion) return@launch
            when (plan) {
                is StartPlanner.Plan.Ikev2 -> startIkev2(plan.remark, plan.profile, plan.profileSnapshot)
                is StartPlanner.Plan.Failure -> toast(plan.message)
                is StartPlanner.Plan.Start -> {
                    if (plan.proxyOnly) {
                        AndroidVpn.start(this@MainActivity, plan.configJson, plan.remark, plan.socksPort, plan.kind, proxyOnly = true,
                            profileSnapshot = plan.profileSnapshot, memberSnapshots = plan.memberSnapshots)
                        return@launch
                    }
                    val consent = VpnService.prepare(this@MainActivity)
                    if (consent != null) {
                        pendingStart = plan
                        vpnPermissionLauncher.launch(consent)
                    } else {
                        AndroidVpn.start(this@MainActivity, plan.configJson, plan.remark, plan.socksPort, plan.kind,
                            profileSnapshot = plan.profileSnapshot, memberSnapshots = plan.memberSnapshots)
                    }
                }
            }
        }
    }

    private fun startIkev2(remark: String, ikev2: dev.cluvex.zedsecure.domain.config.Ikev2Profile,
        profileSnapshot: dev.cluvex.zedsecure.domain.config.VpnProfile?) {
        val controller = dev.cluvex.zedsecure.core.Ikev2Controller
        if (!controller.isSupportedSdk) {
            toast(getString(R.string.ikev2_requires_android11))
            return
        }
        if (!controller.isSupported(this)) {
            toast(getString(R.string.ikev2_requires_ipsec))
            return
        }

        if (VpnManager.status.value.state.isActive) AndroidVpn.stop(this)
        val session = VpnManager.beginStartingSession(remark, profileSnapshot)

        controller.note("connect requested for $remark (server=${ikev2.server}, auth=${ikev2.effectiveAuth})")
        lifecycleScope.launch(Dispatchers.IO) {
            val consent = try {
                controller.provision(this@MainActivity, ikev2) {
                    requestCurrent() && VpnManager.status.value.sessionId == session
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (e: dev.cluvex.zedsecure.core.Ikev2Exception) {
                controller.note("provision refused", e.cause ?: e)
                withContext(Dispatchers.Main) {
                    if (requestCurrent() && VpnManager.status.value.sessionId == session)
                        VpnManager.onError(getString(e.messageRes))
                }
                return@launch
            } catch (e: Exception) {
                controller.note("provision threw", e)
                withContext(Dispatchers.Main) {
                    if (requestCurrent() && VpnManager.status.value.sessionId == session)
                        VpnManager.onError(e.message ?: getString(R.string.ikev2_failed_generic))
                }
                return@launch
            }
            if (consent != null) {
                withContext(Dispatchers.Main) {
                    if (!requestCurrent() || VpnManager.status.value.sessionId != session) return@withContext
                    pendingIkev2Remark = remark
                    pendingIkev2Session = session
                    ikev2ConsentLauncher.launch(consent)
                }
            } else {
                if (requestCurrent()) controller.startProvisioned(this@MainActivity, remark, session)
            }
        }
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun toast(message: String) {
        showToClientMessage(message)
    }

    override fun onDestroy() {
        com.toclient.integration.ConnectionRequestOwnership.cancel(requestGeneration)
        super.onDestroy()
    }
}
