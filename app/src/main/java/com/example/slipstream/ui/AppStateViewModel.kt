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
import com.example.slipstream.core.config.PinnedCertInfo
import com.example.slipstream.core.config.ProfileStore
import com.example.slipstream.core.config.ResolverMode
import com.example.slipstream.core.config.ResolverSpec
import com.example.slipstream.core.config.ServerProfile
import com.example.slipstream.core.config.Sip003Option
import com.example.slipstream.core.config.Sip003Parser
import com.example.slipstream.core.config.SlipstreamConfigRules
import com.example.slipstream.core.dns.DnsProbeResult
import com.example.slipstream.core.dns.LiveDnsProbeClient
import com.example.slipstream.core.dns.VectorSuiteSummary
import com.example.slipstream.core.dns.VectorVerifier
import com.example.slipstream.core.dns.toHexUpper
import com.example.slipstream.vpn.HevVpnController
import com.example.slipstream.vpn.HevVpnService
import com.example.slipstream.vpn.RuntimeReadiness
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.SecureRandom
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
    CONNECTING,
    CONNECTED,
    ERROR
}

data class MainUiState(
    val clientProfile: ClientProfile = ClientProfile(),
    val serverProfile: ServerProfile = ServerProfile(),
    val validationErrors: List<String> = emptyList(),
    val computedClientMtu: Int? = null,
    val vpnStatus: VpnStatus = VpnStatus.DISCONNECTED,
    val vpnMessage: String = "Idle — ready to configure or probe",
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
    val trafficRxBytes: Long = 0L
)

class AppStateViewModel(application: Application) : AndroidViewModel(application) {
    private val store = ProfileStore(application)
    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val vpnStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val state = intent?.getStringExtra("state").orEmpty()
            val message = intent?.getStringExtra("message").orEmpty()
            val mapped = when (state) {
                "connected" -> VpnStatus.CONNECTED
                "connecting" -> VpnStatus.CONNECTING
                "error" -> VpnStatus.ERROR
                else -> VpnStatus.DISCONNECTED
            }
            val level = when (mapped) {
                VpnStatus.ERROR -> LogLevel.ERROR
                VpnStatus.CONNECTED -> LogLevel.INFO
                else -> LogLevel.INFO
            }
            appendLog(level, "HEV", message.ifBlank { state })
            _uiState.update { it.copy(vpnStatus = mapped, vpnMessage = message.ifBlank { state }) }
            refreshReadiness()
        }
    }

    init {
        val loadedClient = store.loadClientProfile()
        val loadedServer = store.loadServerProfile()
        val sipBundle = Sip003Parser.fromClientProfile(loadedClient)
        _uiState.update {
            it.copy(
                clientProfile = loadedClient,
                serverProfile = loadedServer,
                validationErrors = SlipstreamConfigRules.validateClientProfile(loadedClient),
                computedClientMtu = SlipstreamConfigRules.computeClientMtu(loadedClient.domain).getOrNull(),
                sip003Input = sipBundle.pluginOptions
            )
        }
        if (loadedClient.certPemContent.isNotBlank()) {
            inspectCertPem(loadedClient.certPemContent)
        }
        parseSip003(sipBundle.pluginOptions)
        registerVpnReceiver()
        appendLog(LogLevel.INFO, "APP", "Slipstream Android initialized")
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
        val port = _uiState.value.clientProfile.tcpListenPort
        viewModelScope.launch {
            _uiState.update { it.copy(checkingReadiness = true) }
            val result = HevVpnController.probeReadiness(getApplication(), port)
            val stats = HevVpnController.readStatsOrNull()
            _uiState.update {
                it.copy(
                    readiness = result,
                    checkingReadiness = false,
                    trafficTxBytes = stats?.first ?: it.trafficTxBytes,
                    trafficRxBytes = stats?.second ?: it.trafficRxBytes,
                    vpnStatus = if (result.isHevRunning) VpnStatus.CONNECTED else it.vpnStatus
                )
            }
            if (!result.hevLibraryLoaded) {
                appendLog(LogLevel.WARN, "JNI", "libhev-socks5-tunnel.so not found in build")
            }
        }
    }

    fun startVpnAfterPermission() {
        val state = _uiState.value
        val errors = SlipstreamConfigRules.validateClientProfile(state.clientProfile)
        if (errors.isNotEmpty()) {
            val msg = errors.first()
            _uiState.update { it.copy(vpnStatus = VpnStatus.ERROR, vpnMessage = msg) }
            appendLog(LogLevel.ERROR, "CFG", msg)
            return
        }
        val readiness = state.readiness
        if (readiness != null && !readiness.hevLibraryLoaded) {
            val msg = "libhev-socks5-tunnel.so is not bundled yet; build it via HEV GitHub Actions."
            _uiState.update { it.copy(vpnStatus = VpnStatus.ERROR, vpnMessage = msg) }
            appendLog(LogLevel.WARN, "HEV", msg)
            return
        }
        _uiState.update {
            it.copy(
                vpnStatus = VpnStatus.CONNECTING,
                vpnMessage = "Starting HEV on 127.0.0.1:${state.clientProfile.tcpListenPort}..."
            )
        }
        appendLog(LogLevel.INFO, "HEV", "Requesting VpnService start on port ${state.clientProfile.tcpListenPort}")
        HevVpnController.start(
            context = getApplication(),
            localPort = state.clientProfile.tcpListenPort,
            username = state.clientProfile.socksUsername,
            password = state.clientProfile.socksPassword,
            udpMode = state.clientProfile.hevUdpMode
        )
    }

    fun stopVpn() {
        appendLog(LogLevel.INFO, "HEV", "Stopping HEV VPN service")
        HevVpnController.stop(getApplication())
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
            val errors = SlipstreamConfigRules.validateClientProfile(updated)
            val mtu = SlipstreamConfigRules.computeClientMtu(updated.domain).getOrNull()
            current.copy(
                clientProfile = updated,
                validationErrors = errors,
                computedClientMtu = mtu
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

    fun updateServerProfile(transform: (ServerProfile) -> ServerProfile) {
        _uiState.update { current ->
            val updated = transform(current.serverProfile)
            store.saveServerProfile(updated)
            current.copy(serverProfile = updated)
        }
    }

    fun addServerDomain(rawDomain: String): String? {
        val norm = SlipstreamConfigRules.normalizeDomain(rawDomain).getOrElse {
            return it.message ?: "Invalid domain"
        }
        if (_uiState.value.serverProfile.domains.any { it.equals(norm, ignoreCase = true) }) {
            return "Domain already listed"
        }
        updateServerProfile { it.copy(domains = it.domains + norm) }
        return null
    }

    fun removeServerDomain(domain: String) {
        updateServerProfile { it.copy(domains = it.domains.filterNot { d -> d == domain }) }
    }

    fun generateResetSeedHex() {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val hex = bytes.toHexUpper().lowercase(Locale.US)
        updateServerProfile { it.copy(resetSeedHex = hex) }
        appendLog(LogLevel.INFO, "SRV", "Generated 32-hex stateless reset seed")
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
        val opts = Sip003Parser.fromClientProfile(_uiState.value.clientProfile).pluginOptions
        parseSip003(opts)
    }

    fun syncSip003FromServer() {
        val opts = Sip003Parser.fromServerProfile(_uiState.value.serverProfile).pluginOptions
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
