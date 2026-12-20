package com.example.slipstream.ui

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.slipstream.core.config.LocalVpnConfig
import com.example.slipstream.core.config.MasterDnsCompression
import com.example.slipstream.core.config.MasterDnsConfig
import com.example.slipstream.core.config.MasterDnsConfigRules
import com.example.slipstream.core.config.MasterDnsEncryptionMethod
import com.example.slipstream.core.config.MasterDnsLogLevel
import com.example.slipstream.core.config.ProfileStore
import com.example.slipstream.core.config.ResolverBalancingStrategy
import com.example.slipstream.core.config.ResolverSpec
import com.example.slipstream.core.config.TunnelErrorCode
import com.example.slipstream.core.dns.DnsProbeResult
import com.example.slipstream.core.dns.LiveDnsProbeClient
import com.example.slipstream.core.dns.VectorSuiteSummary
import com.example.slipstream.core.dns.VectorVerifier
import com.example.slipstream.vpn.HevVpnController
import com.example.slipstream.vpn.HevVpnService
import com.example.slipstream.vpn.MasterDnsVPNProcessManager
import com.example.slipstream.vpn.ProcessStartError
import com.example.slipstream.vpn.RuntimeReadiness
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    VERIFYING_SOCKS5,
    AWAITING_VPN_PERMISSION,
    STARTING_VPN,
    CONNECTED,
    ERROR
}

data class MainUiState(
    val masterDnsConfig: MasterDnsConfig = MasterDnsConfig(),
    val localVpnConfig: LocalVpnConfig = LocalVpnConfig(),
    val validationErrors: List<String> = emptyList(),
    val vpnStatus: VpnStatus = VpnStatus.DISCONNECTED,
    val vpnMessage: String = "Disconnected — MasterDnsVPN & HEV idle",
    val lastErrorCode: TunnelErrorCode? = null,
    val clientProcessRunning: Boolean = false,
    val readiness: RuntimeReadiness? = null,
    val checkingReadiness: Boolean = false,
    val activeNetworkLabel: String = "Checking...",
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

    private val _vpnPermissionRequests = MutableSharedFlow<Intent>(extraBufferCapacity = 1)
    val vpnPermissionRequests: SharedFlow<Intent> = _vpnPermissionRequests.asSharedFlow()

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val connectionMutex = Mutex()
    private var monitorJob: Job? = null
    private var reconnectJob: Job? = null
    private var lastTransportType: Int? = null
    private var networkCallbackRegistered = false
    @Volatile private var suppressNextDisconnectBroadcast = false

    private val connectivityManager =
        application.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val processManager = MasterDnsVPNProcessManager(
        context = application,
        onLog = { isErr, line ->
            appendLog(if (isErr) LogLevel.ERROR else LogLevel.INFO, "MDNS", line)
        },
        onUnexpectedExit = { exitCode, errorCode ->
            handleUnexpectedClientExit(exitCode, errorCode)
        }
    )

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val nextTransport = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> return
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkCapabilities.TRANSPORT_WIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkCapabilities.TRANSPORT_CELLULAR
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkCapabilities.TRANSPORT_ETHERNET
                else -> -1
            }
            val label = transportLabel(nextTransport)
            val previous = lastTransportType
            lastTransportType = nextTransport
            _uiState.update { it.copy(activeNetworkLabel = label) }

            if (previous != null && previous != nextTransport) {
                onUnderlyingNetworkChanged(label)
            }
        }

        override fun onLost(network: Network) {
            val current = _uiState.value
            if (current.vpnStatus == VpnStatus.CONNECTED || current.clientProcessRunning) {
                appendLog(
                    LogLevel.WARN,
                    TunnelErrorCode.NETWORK_CHANGED.label,
                    "Underlying network lost — awaiting recovery"
                )
                _uiState.update {
                    it.copy(
                        activeNetworkLabel = "Offline",
                        lastErrorCode = TunnelErrorCode.NETWORK_CHANGED
                    )
                }
            }
        }
    }

    private val vpnStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val state = intent?.getStringExtra("state").orEmpty()
            val message = intent?.getStringExtra("message").orEmpty()
            val rawErrorCode = intent?.getStringExtra(HevVpnService.EXTRA_ERROR_CODE)
            val errorCode = rawErrorCode?.let { name ->
                runCatching { TunnelErrorCode.valueOf(name) }.getOrNull()
            }

            when (state) {
                "connected" -> {
                    _uiState.update {
                        it.copy(
                            vpnStatus = VpnStatus.CONNECTED,
                            vpnMessage = message.ifBlank { "Tunnel connected" },
                            lastErrorCode = null,
                            connectedSinceMs = it.connectedSinceMs ?: System.currentTimeMillis()
                        )
                    }
                    appendLog(LogLevel.INFO, "HEV", message.ifBlank { "HEV tunnel connected" })
                    startMonitoringLoop()
                }
                "error" -> {
                    stopMonitoringLoop()
                    processManager.stop()
                    val code = errorCode ?: TunnelErrorCode.HEV_START_FAILED
                    _uiState.update {
                        it.copy(
                            vpnStatus = VpnStatus.ERROR,
                            vpnMessage = message.ifBlank { "HEV tunnel failed to start" },
                            lastErrorCode = code,
                            clientProcessRunning = false,
                            connectedSinceMs = null
                        )
                    }
                    appendLog(LogLevel.ERROR, code.label, message.ifBlank { "HEV tunnel error" })
                }
                else -> {
                    stopMonitoringLoop()
                    processManager.stop()
                    if (suppressNextDisconnectBroadcast) {
                        suppressNextDisconnectBroadcast = false
                        appendLog(LogLevel.INFO, "HEV", message.ifBlank { "HEV tunnel closed after client error" })
                    } else {
                        _uiState.update {
                            it.copy(
                                vpnStatus = VpnStatus.DISCONNECTED,
                                vpnMessage = message.ifBlank { "VPN disconnected" },
                                lastErrorCode = null,
                                clientProcessRunning = false,
                                connectedSinceMs = null,
                                trafficTxBytes = 0L,
                                trafficRxBytes = 0L
                            )
                        }
                        appendLog(LogLevel.INFO, "HEV", message.ifBlank { "VPN disconnected" })
                    }
                }
            }
            refreshReadiness()
        }
    }

    init {
        val loadedConfig = store.loadMasterDnsConfig()
        val loadedVpn = store.loadLocalVpnConfig()
        val validation = MasterDnsConfigRules.validate(loadedConfig, loadedVpn)
        _uiState.update {
            it.copy(
                masterDnsConfig = loadedConfig,
                localVpnConfig = loadedVpn,
                validationErrors = validation.errors,
                activeNetworkLabel = currentTransportLabel()
            )
        }
        registerVpnReceiver()
        registerNetworkMonitor()
        appendLog(LogLevel.INFO, "APP", "MasterDnsVPN client initialized (ABI=${MasterDnsVPNProcessManager.detectPreferredAbi()})")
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

    private fun registerNetworkMonitor() {
        val cm = connectivityManager ?: return
        runCatching {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, networkCallback)
            networkCallbackRegistered = true
        }
    }

    private fun currentTransportLabel(): String {
        val cm = connectivityManager ?: return "Unknown"
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "Offline"
        val transport = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkCapabilities.TRANSPORT_WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkCapabilities.TRANSPORT_CELLULAR
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkCapabilities.TRANSPORT_ETHERNET
            else -> -1
        }
        lastTransportType = transport
        return transportLabel(transport)
    }

    private fun transportLabel(transport: Int): String = when (transport) {
        NetworkCapabilities.TRANSPORT_WIFI -> "Wi-Fi"
        NetworkCapabilities.TRANSPORT_CELLULAR -> "Mobile Data"
        NetworkCapabilities.TRANSPORT_ETHERNET -> "Ethernet"
        else -> "Other"
    }

    private fun onUnderlyingNetworkChanged(newLabel: String) {
        val current = _uiState.value
        if (current.vpnStatus != VpnStatus.CONNECTED && !current.clientProcessRunning) return

        appendLog(
            LogLevel.WARN,
            TunnelErrorCode.NETWORK_CHANGED.label,
            "Network switched to $newLabel"
        )
        _uiState.update { it.copy(lastErrorCode = TunnelErrorCode.NETWORK_CHANGED) }

        if (current.masterDnsConfig.autoReconnectOnNetworkChange) {
            reconnectJob?.cancel()
            reconnectJob = viewModelScope.launch {
                delay(1200L)
                appendLog(LogLevel.INFO, "NET", "Reconnecting MasterDnsVPN after switch to $newLabel")
                disconnect()
                delay(400L)
                initiateConnect()
            }
        }
    }

    override fun onCleared() {
        reconnectJob?.cancel()
        stopMonitoringLoop()
        processManager.stop()
        if (networkCallbackRegistered) {
            runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
            networkCallbackRegistered = false
        }
        runCatching { getApplication<Application>().unregisterReceiver(vpnStateReceiver) }
        super.onCleared()
    }

    fun appendLog(level: LogLevel, tag: String, message: String) {
        val state = _uiState.value
        val sanitized = MasterDnsConfigRules.redactSecrets(
            line = message,
            encryptionKey = state.masterDnsConfig.encryptionKey,
            socksPassword = state.localVpnConfig.socksPassword
        )
        val entry = LogEntry(
            id = UUID.randomUUID().toString(),
            timestamp = timeFormat.format(Date()),
            level = level,
            tag = tag,
            message = sanitized
        )
        _uiState.update { current ->
            current.copy(logs = (listOf(entry) + current.logs).take(250))
        }
    }

    fun clearLogs() {
        _uiState.update { it.copy(logs = emptyList()) }
    }

    fun refreshReadiness() {
        val vpn = _uiState.value.localVpnConfig
        viewModelScope.launch {
            _uiState.update { it.copy(checkingReadiness = true) }
            val result = HevVpnController.probeReadiness(
                context = getApplication(),
                localHost = vpn.localSocksHost,
                localPort = vpn.localSocksPort,
                username = if (vpn.socksAuthEnabled) vpn.socksUsername else "",
                password = if (vpn.socksAuthEnabled) vpn.socksPassword else "",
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
     * Required startup sequence:
     * 1. Validate MasterDnsVPN & local HEV config.
     * 2. Start MasterDnsVPN executable (`ProcessBuilder`).
     * 3. Verify local SOCKS5 listener via RFC 1928/1929 handshake.
     * 4. Request Android VPN permission if required.
     * 5-7. Establish TUN, start HEV, and verify forwarding inside HevVpnService.
     * 8. Update UI to CONNECTED only after service broadcasts verified success.
     */
    fun initiateConnect() {
        viewModelScope.launch {
            if (!connectionMutex.tryLock()) {
                appendLog(LogLevel.WARN, "ORCH", "Connection attempt ignored (already in progress)")
                return@launch
            }
            try {
                val state = _uiState.value
                val config = state.masterDnsConfig
                val vpn = state.localVpnConfig
                val validation = MasterDnsConfigRules.validate(config, vpn)
                if (validation.errors.isNotEmpty()) {
                    val code = validation.primaryErrorCode ?: TunnelErrorCode.DNS_FAILURE
                    val msg = validation.errors.first()
                    setError(code, msg)
                    return@launch
                }

                // Step 2 & 3: Start MasterDnsVPN and verify real SOCKS5 handshake on 127.0.0.1:18000
                _uiState.update {
                    it.copy(
                        vpnStatus = VpnStatus.STARTING_CLIENT,
                        vpnMessage = "Starting MasterDnsVPN (${MasterDnsVPNProcessManager.detectPreferredAbi()})...",
                        lastErrorCode = null
                    )
                }

                val readiness = HevVpnController.probeReadiness(
                    context = getApplication(),
                    localHost = vpn.localSocksHost,
                    localPort = vpn.localSocksPort,
                    username = if (vpn.socksAuthEnabled) vpn.socksUsername else "",
                    password = if (vpn.socksAuthEnabled) vpn.socksPassword else "",
                    clientProcessRunning = processManager.isRunning
                )
                _uiState.update { it.copy(readiness = readiness) }

                if (!readiness.socks5HandshakeOk) {
                    if (!readiness.masterDnsBinaryPresent || !readiness.masterDnsBinaryIsElf) {
                        setError(
                            TunnelErrorCode.MASTERDNSVPN_PROCESS_FAILED,
                            "libmasterdnsvpn-client.so is not packaged for ABI '${readiness.detectedAbi}'."
                        )
                        return@launch
                    }

                    _uiState.update {
                        it.copy(
                            vpnStatus = VpnStatus.VERIFYING_SOCKS5,
                            vpnMessage = "Waiting for SOCKS5 handshake on ${vpn.localSocksHost}:${vpn.localSocksPort}..."
                        )
                    }
                    val startResult = processManager.startAndWaitSocks5(config = config, vpnConfig = vpn)
                    if (startResult.isFailure) {
                        val err = startResult.exceptionOrNull()
                        val code = (err as? ProcessStartError)?.code ?: TunnelErrorCode.MASTERDNSVPN_PROCESS_FAILED
                        setError(code, err?.message ?: "Failed to start MasterDnsVPN")
                        return@launch
                    }
                    _uiState.update { it.copy(clientProcessRunning = true) }
                    appendLog(
                        LogLevel.INFO,
                        "SOCKS5",
                        "RFC 1928 handshake verified on ${vpn.localSocksHost}:${vpn.localSocksPort}"
                    )
                } else {
                    appendLog(
                        LogLevel.INFO,
                        "SOCKS5",
                        "Active SOCKS5 endpoint verified on ${vpn.localSocksHost}:${vpn.localSocksPort}"
                    )
                }

                if (!readiness.hevLibraryLoaded) {
                    setError(
                        TunnelErrorCode.HEV_START_FAILED,
                        "libhev-socks5-tunnel.so is not packaged in this build."
                    )
                    return@launch
                }

                // Step 4: Request Android VPN permission if necessary
                val prepareIntent = HevVpnController.prepare(getApplication())
                if (prepareIntent != null) {
                    _uiState.update {
                        it.copy(
                            vpnStatus = VpnStatus.AWAITING_VPN_PERMISSION,
                            vpnMessage = "Awaiting Android VPN permission..."
                        )
                    }
                    _vpnPermissionRequests.tryEmit(prepareIntent)
                    return@launch
                }

                // Steps 5-7: Establish TUN, start HEV, verify forwarding inside HevVpnService
                startHevServiceLocked(vpn)
            } finally {
                connectionMutex.unlock()
            }
        }
    }

    fun onVpnPermissionGranted() {
        viewModelScope.launch {
            connectionMutex.withLock {
                startHevServiceLocked(_uiState.value.localVpnConfig)
            }
        }
    }

    private fun startHevServiceLocked(vpn: LocalVpnConfig) {
        _uiState.update {
            it.copy(
                vpnStatus = VpnStatus.STARTING_VPN,
                vpnMessage = "Establishing TUN and starting HEV via ${vpn.localSocksHost}:${vpn.localSocksPort}..."
            )
        }
        HevVpnController.start(
            context = getApplication(),
            localHost = vpn.localSocksHost,
            localPort = vpn.localSocksPort,
            username = if (vpn.socksAuthEnabled) vpn.socksUsername else "",
            password = if (vpn.socksAuthEnabled) vpn.socksPassword else "",
            udpMode = vpn.hevUdpMode
        )
    }

    fun reportVpnPermissionDenied() {
        processManager.stop()
        _uiState.update {
            it.copy(
                clientProcessRunning = false,
                vpnStatus = VpnStatus.DISCONNECTED,
                vpnMessage = "VPN permission denied — stopped MasterDnsVPN",
                lastErrorCode = null
            )
        }
        appendLog(LogLevel.WARN, "VPN", "VPN permission was denied by the user")
        refreshReadiness()
    }

    /**
     * Required shutdown sequence:
     * 1. Stop HEV.
     * 2. Close VPN interface (handled by HevVpnService).
     * 3. Stop MasterDnsVPN process.
     * 4. Release resources (monitoring job + temp config files).
     */
    fun disconnect() {
        reconnectJob?.cancel()
        stopMonitoringLoop()
        appendLog(LogLevel.INFO, "ORCH", "Stopping HEV VPN before terminating MasterDnsVPN")
        HevVpnController.stop(getApplication())
        processManager.stop()
        _uiState.update {
            it.copy(
                clientProcessRunning = false,
                vpnStatus = VpnStatus.DISCONNECTED,
                vpnMessage = "Disconnected",
                lastErrorCode = null,
                connectedSinceMs = null,
                trafficTxBytes = 0L,
                trafficRxBytes = 0L
            )
        }
        refreshReadiness()
    }

    private fun handleUnexpectedClientExit(exitCode: Int, errorCode: TunnelErrorCode) {
        stopMonitoringLoop()
        val msg = "MasterDnsVPN exited unexpectedly (code=$exitCode, ${errorCode.label}); closing VPN."
        suppressNextDisconnectBroadcast = true
        HevVpnController.stop(getApplication())
        _uiState.update {
            it.copy(
                clientProcessRunning = false,
                vpnStatus = VpnStatus.ERROR,
                vpnMessage = msg,
                lastErrorCode = errorCode,
                connectedSinceMs = null
            )
        }
        appendLog(LogLevel.ERROR, errorCode.label, msg)
    }

    private fun setError(code: TunnelErrorCode, message: String) {
        _uiState.update {
            it.copy(
                vpnStatus = VpnStatus.ERROR,
                vpnMessage = message,
                lastErrorCode = code,
                clientProcessRunning = processManager.isRunning
            )
        }
        appendLog(LogLevel.ERROR, code.label, message)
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

    fun updateMasterDnsConfig(transform: (MasterDnsConfig) -> MasterDnsConfig) {
        _uiState.update { current ->
            val updated = transform(current.masterDnsConfig)
            store.saveMasterDnsConfig(updated)
            val validation = MasterDnsConfigRules.validate(updated, current.localVpnConfig)
            current.copy(masterDnsConfig = updated, validationErrors = validation.errors)
        }
    }

    fun updateLocalVpnConfig(transform: (LocalVpnConfig) -> LocalVpnConfig) {
        _uiState.update { current ->
            val updated = transform(current.localVpnConfig)
            store.saveLocalVpnConfig(updated)
            val validation = MasterDnsConfigRules.validate(current.masterDnsConfig, updated)
            current.copy(localVpnConfig = updated, validationErrors = validation.errors)
        }
    }

    fun addDomain(rawDomain: String): String? {
        val normalized = MasterDnsConfigRules.normalizeDomain(rawDomain)
            .getOrElse { return it.message ?: "Invalid domain" }
        val exists = _uiState.value.masterDnsConfig.domains.any { it.equals(normalized, ignoreCase = true) }
        if (exists) return "Domain already exists: $normalized"
        updateMasterDnsConfig { it.copy(domains = it.domains + normalized) }
        appendLog(LogLevel.INFO, "CFG", "Added tunnel domain $normalized")
        return null
    }

    fun removeDomain(domain: String) {
        updateMasterDnsConfig { it.copy(domains = it.domains.filterNot { d -> d == domain }) }
    }

    fun addResolver(rawInput: String): String? {
        val spec = MasterDnsConfigRules.parseResolver(
            input = rawInput,
            id = "res-${UUID.randomUUID().toString().take(8)}"
        ).getOrElse { return it.message ?: "Invalid resolver" }
        val duplicate = _uiState.value.masterDnsConfig.resolvers.any {
            it.formatAddress().equals(spec.formatAddress(), ignoreCase = true)
        }
        if (duplicate) return "Duplicate resolver address ${spec.formatAddress()}"
        updateMasterDnsConfig { it.copy(resolvers = it.resolvers + spec) }
        appendLog(LogLevel.INFO, "CFG", "Added DNS resolver ${spec.formatAddress()}")
        return null
    }

    fun removeResolver(id: String) {
        updateMasterDnsConfig { it.copy(resolvers = it.resolvers.filterNot { r -> r.id == id }) }
    }

    fun updateEncryptionMethod(method: MasterDnsEncryptionMethod) {
        updateMasterDnsConfig { it.copy(encryptionMethod = method) }
    }

    fun updateUploadCompression(compression: MasterDnsCompression) {
        updateMasterDnsConfig { it.copy(uploadCompression = compression) }
    }

    fun updateDownloadCompression(compression: MasterDnsCompression) {
        updateMasterDnsConfig { it.copy(downloadCompression = compression) }
    }

    fun updateBalancingStrategy(strategy: ResolverBalancingStrategy) {
        updateMasterDnsConfig { it.copy(resolverBalancingStrategy = strategy) }
    }

    fun updateLogLevel(level: MasterDnsLogLevel) {
        updateMasterDnsConfig { it.copy(logLevel = level) }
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
                appendLog(lvl, "DNS", "Wire vectors verified: ${summary.passed}/${summary.total} passed")
            }
        }
    }

    fun sendLiveProbe(resolver: ResolverSpec, payload: ByteArray) {
        if (_uiState.value.probeRunning) return
        val firstDomain = _uiState.value.masterDnsConfig.domains.firstOrNull().orEmpty()
        val domain = MasterDnsConfigRules.normalizeDomain(firstDomain).getOrDefault("v.example.com")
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
