package com.example.slipstream.ui

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.slipstream.core.config.CertPinInspector
import com.example.slipstream.core.config.ClientProfile
import com.example.slipstream.core.config.CongestionControlOption
import com.example.slipstream.core.config.LocalVpnConfig
import com.example.slipstream.core.config.PinnedCertInfo
import com.example.slipstream.core.config.ProfileStore
import com.example.slipstream.core.config.ResolverMode
import com.example.slipstream.core.config.ResolverSpec
import com.example.slipstream.core.config.Sip003Option
import com.example.slipstream.core.config.Sip003Parser
import com.example.slipstream.core.config.SlipstreamConfigRules
import com.example.slipstream.core.dns.DnsProbeResult
import com.example.slipstream.core.dns.LiveDnsProbeClient
import com.example.slipstream.core.dns.VectorSuiteSummary
import com.example.slipstream.core.dns.VectorVerifier
import com.example.slipstream.vpn.HevVpnController
import com.example.slipstream.vpn.HevVpnService
import com.example.slipstream.vpn.RuntimeReadiness
import com.example.slipstream.vpn.SlipstreamProcessManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class LogLevel { INFO, WARN, ERROR }

data class LogEntry(
    val id: String,
    val timestamp: String,
    val level: LogLevel,
    val tag: String,
    val message: String
)

enum class VpnStatus {
    DISCONNECTED,
    STARTING_CLIENT,
    STARTING_VPN,
    CONNECTED,
    ERROR
}

data class MainUiState(
    val clientProfile: ClientProfile = ClientProfile(),
    val localVpnConfig: LocalVpnConfig = LocalVpnConfig(),
    val validationErrors: List<String> = emptyList(),
    val computedClientMtu: Int? = null,
    val vpnStatus: VpnStatus = VpnStatus.DISCONNECTED,
    val vpnMessage: String = "Disconnected — client & HEV idle",
    val clientProcessRunning: Boolean = false,
    val readiness: RuntimeReadiness? = null,
    val checkingReadiness: Boolean = false,
    val pinnedCertInfo: PinnedCertInfo? = null,
    val certError: String? = null,
    val sip003Input: String = "",
    val sip003Parsed: List<Sip003Option> = emptyList(),
    val sip003Error: String? = null,
    val vectorSummary: VectorSuiteSummary? = null,
    val runningVectors: Boolean = false,
    val probeRunning: Boolean = false,
    val lastProbeResult: DnsProbeResult? = null,
    val codecInput: String = "hello",
    val codecIsHex: Boolean = false,
    val codecQueryId: String = "4660",
    val logs: List<LogEntry> = emptyList(),
    val trafficTxBytes: Long = 0L,
    val trafficRxBytes: Long = 0L,
    val connectedSinceMs: Long? = null
)

class AppStateViewModel(application: Application) : AndroidViewModel(application) {
    private val store = ProfileStore(application)
    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private var monitorJob: Job? = null

    private val processManager = SlipstreamProcessManager(
        context = application,
        onLog = { isErr, line ->
            appendLog(if (isErr) LogLevel.ERROR else LogLevel.INFO, "CLIENT", line)
        },
        onUnexpectedExit = { exitCode ->
            handleUnexpectedClientExit(exitCode)
        }
    )

    private val vpnStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val state = intent?.getStringExtra("state").orEmpty()
            val message = intent?.getStringExtra("message").orEmpty()
            when (state) {
                "connected" -> {
                    _uiState.update {
                        it.copy(
                            vpnStatus = VpnStatus.CONNECTED,
                            vpnMessage = message.ifBlank { "Tunnel connected" },
                            connectedSinceMs = it.connectedSinceMs ?: System.currentTimeMillis()
                        )
                    }
                    appendLog(LogLevel.INFO, "HEV", message.ifBlank { "HEV tunnel connected" })
                    startMonitoringLoop()
                }
                "error" -> {
                    stopMonitoringLoop()
                    processManager.stop()
                    _uiState.update {
                        it.copy(
                            vpnStatus = VpnStatus.ERROR,
                            vpnMessage = message.ifBlank { "HEV error" },
                            clientProcessRunning = false,
                            connectedSinceMs = null
                        )
                    }
                    appendLog(LogLevel.ERROR, "HEV", message.ifBlank { "HEV tunnel error" })
                }
                else -> {
                    stopMonitoringLoop()
                    processManager.stop()
                    _uiState.update {
                        it.copy(
                            vpnStatus = VpnStatus.DISCONNECTED,
                            vpnMessage = message.ifBlank { "VPN disconnected" },
                            clientProcessRunning = false,
                            connectedSinceMs = null,
                            trafficTxBytes = 0L,
                            trafficRxBytes = 0L
                        )
                    }
                    appendLog(LogLevel.INFO, "HEV", message.ifBlank { "VPN disconnected" })
                }
            }
            refreshReadiness()
        }
    }

    init {
        val loadedClient = store.loadClientProfile()
        val loadedVpn = store.loadLocalVpnConfig()
        val sipBundle = Sip003Parser.fromClientProfile(loadedClient, loadedVpn)
        _uiState.update {
            it.copy(
                clientProfile = loadedClient,
                localVpnConfig = loadedVpn,
                validationErrors = SlipstreamConfigRules.validate(loadedClient, loadedVpn),
                computedClientMtu = SlipstreamConfigRules.computeClientMtu(loadedClient.domain).getOrNull(),
                sip003Input = sipBundle.pluginOptions
            )
        }
        if (loadedClient.certPemContent.isNotBlank()) {
            inspectCertPem(loadedClient.certPemContent)
        }
        parseSip003(sipBundle.pluginOptions)
        registerVpnReceiver()
        appendLog(LogLevel.INFO, "APP", "Slipstream client initialized")
        refreshReadiness()
        runGoldenVectors()
    }

    private fun registerVpnReceiver() {
        val filter = IntentFilter(HevVpnService.ACTION_STATE)
        val app = getApplication<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.registerReceiver(vpnStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            app.registerReceiver(vpnStateReceiver, filter)
        }
    }

    override fun onCleared() {
        stopMonitoringLoop()
        processManager.stop()
        runCatching { getApplication<Application>().unregisterReceiver(vpnStateReceiver) }
        super.onCleared()
    }

    fun appendLog(level: LogLevel, tag: String, message: String) {
        val entry = LogEntry(
            id = UUID.randomUUID().toString(),
            timestamp = timeFormat.format(Date()),
            level = level,
            tag = tag,
            message = message
        )
        _uiState.update { current ->
            current.copy(logs = (listOf(entry) + current.logs).take(200))
        }
    }

    fun clearLogs() {
        _uiState.update { it.copy(logs = emptyList()) }
    }

    fun refreshReadiness() {
        val port = _uiState.value.localVpnConfig.localTcpPort
        viewModelScope.launch {
            _uiState.update { it.copy(checkingReadiness = true) }
            val result = HevVpnController.probeReadiness(
                context = getApplication(),
                localPort = port,
                clientProcessRunning = processManager.isRunning
            )
            val stats = HevVpnController.readStatsOrNull()
            _uiState.update {
                it.copy(
                    readiness = result,
                    clientProcessRunning = processManager.isRunning,
                    checkingReadiness = false,
                    trafficTxBytes = stats?.first ?: it.trafficTxBytes,
                    trafficRxBytes = stats?.second ?: it.trafficRxBytes,
                    vpnStatus = if (result.isHevRunning) VpnStatus.CONNECTED else it.vpnStatus
                )
            }
        }
    }

    /**
     * Full client-side connect sequence:
     * 1. Validate client + local VPN config.
     * 2. Verify native libraries (`libhev-socks5-tunnel.so` and `libslipstream-client.so` or existing listener).
     * 3. Launch `libslipstream-client.so` via ProcessBuilder if not already listening on 127.0.0.1:<port>.
     * 4. Start HEV VpnService connected to 127.0.0.1:<port>.
     */
    fun connectAfterVpnPermission() {
        val state = _uiState.value
        val errors = SlipstreamConfigRules.validate(state.clientProfile, state.localVpnConfig)
        if (errors.isNotEmpty()) {
            val msg = errors.first()
            _uiState.update { it.copy(vpnStatus = VpnStatus.ERROR, vpnMessage = msg) }
            appendLog(LogLevel.ERROR, "CFG", msg)
            return
        }

        viewModelScope.launch {
            val port = state.localVpnConfig.localTcpPort
            val readiness = HevVpnController.probeReadiness(
                context = getApplication(),
                localPort = port,
                clientProcessRunning = processManager.isRunning
            )
            _uiState.update { it.copy(readiness = readiness) }

            if (!readiness.localListenerReachable) {
                if (!readiness.slipstreamBinaryPresent) {
                    val msg = "libslipstream-client.so is not packaged in jniLibs and no listener is active on 127.0.0.1:$port."
                    _uiState.update { it.copy(vpnStatus = VpnStatus.ERROR, vpnMessage = msg) }
                    appendLog(LogLevel.WARN, "CLIENT", msg)
                    return@launch
                }

                _uiState.update {
                    it.copy(
                        vpnStatus = VpnStatus.STARTING_CLIENT,
                        vpnMessage = "Starting slipstream-client on 127.0.0.1:$port..."
                    )
                }
                val startResult = processManager.startAndWaitReady(
                    profile = state.clientProfile,
                    localPort = port
                )
                if (startResult.isFailure) {
                    val msg = startResult.exceptionOrNull()?.message ?: "Failed to start slipstream-client"
                    _uiState.update {
                        it.copy(
                            vpnStatus = VpnStatus.ERROR,
                            vpnMessage = msg,
                            clientProcessRunning = false
                        )
                    }
                    appendLog(LogLevel.ERROR, "CLIENT", msg)
                    return@launch
                }
                _uiState.update { it.copy(clientProcessRunning = true) }
                appendLog(LogLevel.INFO, "CLIENT", "Loopback TCP listener ready on 127.0.0.1:$port")
            } else {
                appendLog(LogLevel.INFO, "CLIENT", "Using active loopback listener on 127.0.0.1:$port")
            }

            if (!readiness.hevLibraryLoaded) {
                val msg = "libhev-socks5-tunnel.so is not packaged yet; build it via .github/workflows/hev-android.yml."
                _uiState.update { it.copy(vpnStatus = VpnStatus.ERROR, vpnMessage = msg) }
                appendLog(LogLevel.WARN, "HEV", msg)
                return@launch
            }

            _uiState.update {
                it.copy(
                    vpnStatus = VpnStatus.STARTING_VPN,
                    vpnMessage = "Starting HEV VpnService on 127.0.0.1:$port..."
                )
            }
            HevVpnController.start(
                context = getApplication(),
                localPort = port,
                username = state.localVpnConfig.socksUsername,
                password = state.localVpnConfig.socksPassword,
                udpMode = state.localVpnConfig.hevUdpMode
            )
        }
    }

    /** Disconnects HEV VpnService first, then terminates `libslipstream-client.so`. */
    fun disconnect() {
        stopMonitoringLoop()
        appendLog(LogLevel.INFO, "HEV", "Stopping HEV VPN service before slipstream-client")
        HevVpnController.stop(getApplication())
        processManager.stop()
        _uiState.update {
            it.copy(
                clientProcessRunning = false,
                vpnStatus = VpnStatus.DISCONNECTED,
                vpnMessage = "Disconnected",
                connectedSinceMs = null,
                trafficTxBytes = 0L,
                trafficRxBytes = 0L
            )
        }
        refreshReadiness()
    }

    private fun handleUnexpectedClientExit(exitCode: Int) {
        stopMonitoringLoop()
        val msg = "slipstream-client stopped unexpectedly (exit code $exitCode); stopping VPN to avoid blackhole."
        HevVpnController.stop(getApplication())
        _uiState.update {
            it.copy(
                clientProcessRunning = false,
                vpnStatus = VpnStatus.ERROR,
                vpnMessage = msg,
                connectedSinceMs = null
            )
        }
    }

    private fun startMonitoringLoop() {
        stopMonitoringLoop()
        monitorJob = viewModelScope.launch {
            while (isActive) {
                delay(1500L)
                val stats = HevVpnController.readStatsOrNull()
                if (stats != null) {
                    _uiState.update {
                        it.copy(trafficTxBytes = stats.first, trafficRxBytes = stats.second)
                    }
                }
            }
        }
    }

    private fun stopMonitoringLoop() {
        monitorJob?.cancel()
        monitorJob = null
    }

    fun reportVpnPermissionDenied() {
        val msg = "VPN permission was denied by the user"
        _uiState.update { it.copy(vpnStatus = VpnStatus.DISCONNECTED, vpnMessage = msg) }
        appendLog(LogLevel.WARN, "VPN", msg)
    }

    fun updateClientProfile(transform: (ClientProfile) -> ClientProfile) {
        _uiState.update { current ->
            val updated = transform(current.clientProfile)
            store.saveClientProfile(updated)
            val errors = SlipstreamConfigRules.validate(updated, current.localVpnConfig)
            val mtu = SlipstreamConfigRules.computeClientMtu(updated.domain).getOrNull()
            current.copy(
                clientProfile = updated,
                validationErrors = errors,
                computedClientMtu = mtu
            )
        }
    }

    fun updateLocalVpnConfig(transform: (LocalVpnConfig) -> LocalVpnConfig) {
        _uiState.update { current ->
            val updated = transform(current.localVpnConfig)
            store.saveLocalVpnConfig(updated)
            val errors = SlipstreamConfigRules.validate(current.clientProfile, updated)
            current.copy(
                localVpnConfig = updated,
                validationErrors = errors
            )
        }
    }

    fun addResolver(rawInput: String, mode: ResolverMode): String? {
        val parsed = SlipstreamConfigRules.parseResolverWithMtu(
            input = rawInput,
            mode = mode,
            id = "res-${UUID.randomUUID().toString().take(8)}"
        )
        val spec = parsed.getOrElse { return it.message ?: "Invalid resolver" }
        val duplicate = _uiState.value.clientProfile.resolvers.any {
            it.formatAddress().equals(spec.formatAddress(), ignoreCase = true)
        }
        if (duplicate) return "Duplicate resolver address ${spec.formatAddress()}"
        updateClientProfile { it.copy(resolvers = it.resolvers + spec) }
        appendLog(LogLevel.INFO, "CFG", "Added ${mode.name.lowercase()} resolver ${spec.formatCliArg()}")
        return null
    }

    fun removeResolver(id: String) {
        updateClientProfile { it.copy(resolvers = it.resolvers.filterNot { r -> r.id == id }) }
    }

    fun toggleResolverMode(id: String) {
        updateClientProfile { profile ->
            profile.copy(
                resolvers = profile.resolvers.map { r ->
                    if (r.id == id) {
                        val next = if (r.mode == ResolverMode.RECURSIVE) {
                            ResolverMode.AUTHORITATIVE
                        } else {
                            ResolverMode.RECURSIVE
                        }
                        r.copy(mode = next)
                    } else {
                        r
                    }
                }
            )
        }
    }

    fun moveResolverUp(id: String) {
        updateClientProfile { profile ->
            val list = profile.resolvers.toMutableList()
            val idx = list.indexOfFirst { it.id == id }
            if (idx > 0) {
                val item = list.removeAt(idx)
                list.add(idx - 1, item)
            }
            profile.copy(resolvers = list)
        }
    }

    fun updateCongestionControl(option: CongestionControlOption) {
        updateClientProfile { it.copy(congestionControl = option) }
    }

    fun inspectCertPem(pem: String) {
        updateClientProfile { it.copy(certPemContent = pem) }
        if (pem.isBlank()) {
            _uiState.update { it.copy(pinnedCertInfo = null, certError = null) }
            return
        }
        CertPinInspector.inspectPem(pem)
            .onSuccess { info ->
                _uiState.update { it.copy(pinnedCertInfo = info, certError = null) }
                appendLog(LogLevel.INFO, "TLS", "Pinned leaf cert verified: ${info.sha256Fingerprint.take(23)}...")
            }
            .onFailure { err ->
                _uiState.update { it.copy(pinnedCertInfo = null, certError = err.message) }
                appendLog(LogLevel.ERROR, "TLS", err.message ?: "Invalid PEM")
            }
    }

    fun importCertFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                getApplication<Application>().contentResolver.openInputStream(uri)?.use { stream ->
                    stream.bufferedReader().readText()
                } ?: error("Could not open selected file")
            }
            withContext(Dispatchers.Main) {
                result.onSuccess { text ->
                    inspectCertPem(text)
                    updateClientProfile { it.copy(certPath = uri.lastPathSegment ?: "pinned-cert.pem") }
                }.onFailure { err ->
                    _uiState.update { it.copy(certError = err.message) }
                    appendLog(LogLevel.ERROR, "TLS", "Cert import failed: ${err.message}")
                }
            }
        }
    }

    fun parseSip003(raw: String) {
        val parsed = Sip003Parser.parsePluginOptions(raw)
        parsed.onSuccess { options ->
            _uiState.update { it.copy(sip003Input = raw, sip003Parsed = options, sip003Error = null) }
        }.onFailure { err ->
            _uiState.update { it.copy(sip003Input = raw, sip003Parsed = emptyList(), sip003Error = err.message) }
        }
    }

    fun syncSip003FromClient() {
        val opts = Sip003Parser.fromClientProfile(
            _uiState.value.clientProfile,
            _uiState.value.localVpnConfig
        ).pluginOptions
        parseSip003(opts)
    }

    fun updateCodecInput(input: String, isHex: Boolean, queryId: String) {
        _uiState.update { it.copy(codecInput = input, codecIsHex = isHex, codecQueryId = queryId) }
    }

    fun runGoldenVectors() {
        if (_uiState.value.runningVectors) return
        viewModelScope.launch {
            _uiState.update { it.copy(runningVectors = true) }
            val summary = withContext(Dispatchers.Default) {
                runCatching { VectorVerifier.runFromAssets(getApplication()) }.getOrNull()
            }
            _uiState.update { it.copy(vectorSummary = summary, runningVectors = false) }
            if (summary != null) {
                val lvl = if (summary.failed == 0) LogLevel.INFO else LogLevel.ERROR
                appendLog(lvl, "DNS", "Golden vectors verified: ${summary.passed}/${summary.total} passed")
            } else {
                appendLog(LogLevel.ERROR, "DNS", "Could not load assets/dns-vectors.json")
            }
        }
    }

    fun sendLiveProbe(resolver: ResolverSpec, payload: ByteArray) {
        if (_uiState.value.probeRunning) return
        val domain = SlipstreamConfigRules.normalizeDomain(_uiState.value.clientProfile.domain)
            .getOrDefault("tunnel.example.com")
        viewModelScope.launch {
            _uiState.update { it.copy(probeRunning = true) }
            appendLog(LogLevel.INFO, "PROBE", "Sending TXT query to ${resolver.formatAddress()} for $domain")
            val result = LiveDnsProbeClient.sendProbe(
                host = resolver.host,
                port = resolver.port,
                domain = domain,
                payload = payload
            )
            _uiState.update { it.copy(probeRunning = false, lastProbeResult = result) }
            val lvl = if (result.error == null) LogLevel.INFO else LogLevel.WARN
            val summary = result.error
                ?: "RCODE=${result.rcodeLabel} ${result.responseBytes}B in %.1fms".format(result.rttMs)
            appendLog(lvl, "PROBE", "${result.resolverDisplay}: $summary")
        }
    }
}
