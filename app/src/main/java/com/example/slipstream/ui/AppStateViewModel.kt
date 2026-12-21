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
import com.example.slipstream.core.config.DuplicationNegotiation
import com.example.slipstream.core.config.ErrorSeverity
import com.example.slipstream.core.config.LocalVpnConfig
import com.example.slipstream.core.config.MasterDnsCompression
import com.example.slipstream.core.config.MasterDnsConfig
import com.example.slipstream.core.config.MasterDnsConfigRules
import com.example.slipstream.core.config.MasterDnsEncryptionMethod
import com.example.slipstream.core.config.MasterDnsLogLevel
import com.example.slipstream.core.config.ProfileCatalog
import com.example.slipstream.core.config.ProfileStore
import com.example.slipstream.core.config.ProfileStoreCodec
import com.example.slipstream.core.config.ResolverBalancingStrategy
import com.example.slipstream.core.config.ResolverSpec
import com.example.slipstream.core.config.TunnelErrorCode
import com.example.slipstream.core.config.VpnProfilePreset
import com.example.slipstream.core.dns.DnsProbeResult
import com.example.slipstream.core.dns.LiveDnsProbeClient
import com.example.slipstream.core.dns.VectorSuiteSummary
import com.example.slipstream.core.dns.VectorVerifier
import com.example.slipstream.core.engine.AdaptiveDuplicationController
import com.example.slipstream.core.engine.DuplicationAdjustmentEvent
import com.example.slipstream.core.engine.EngineEvent
import com.example.slipstream.core.engine.NetworkRecoveryPolicy
import com.example.slipstream.core.engine.ProfileTelemetrySnapshot
import com.example.slipstream.core.engine.RecoveryState
import com.example.slipstream.core.engine.ResolverDiagnostics
import com.example.slipstream.core.engine.ResolverHealthRecord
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
    val message: String,
    val severity: ErrorSeverity? = null,
    val recommendedAction: String? = null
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
    val profileCatalog: ProfileCatalog = ProfileStoreCodec.defaultCatalog(),
    val localVpnConfig: LocalVpnConfig = LocalVpnConfig(),
    val validationErrors: List<String> = emptyList(),
    val vpnStatus: VpnStatus = VpnStatus.DISCONNECTED,
    val vpnMessage: String = "Disconnected — MasterDnsVPN & HEV idle",
    val lastErrorCode: TunnelErrorCode? = null,
    val clientProcessRunning: Boolean = false,
    val readiness: RuntimeReadiness? = null,
    val checkingReadiness: Boolean = false,
    val activeNetworkLabel: String = "Checking...",
    val activeNetworkValidated: Boolean = false,
    val recoveryState: RecoveryState = RecoveryState.IDLE,
    val recoveryStatusLabel: String? = null,
    val telemetryByProfile: Map<String, ProfileTelemetrySnapshot> = ProfileStoreCodec.defaultTelemetryMap(),
    val resolverHistory: Map<String, ResolverHealthRecord> = emptyMap(),
    val duplicationAdjustments: List<DuplicationAdjustmentEvent> = emptyList(),
    val serverMaxPacketDuplication: Int? = null,
    val serverMaxSetupDuplication: Int? = null,
    val supportsLiveDuplicationUpdate: Boolean = false,
    val activeRuntimeNormalDuplication: Int? = null,
    val activeRuntimeSetupDuplication: Int? = null,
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
) {
    val activePreset: VpnProfilePreset get() = profileCatalog.activePreset
    val masterDnsConfig: MasterDnsConfig get() = profileCatalog.activeConfig
    val activeTelemetry: ProfileTelemetrySnapshot
        get() = telemetryByProfile[activePreset.id] ?: ProfileTelemetrySnapshot(profileId = activePreset.id)
    val duplicationNegotiation: DuplicationNegotiation
        get() = DuplicationNegotiation(
            requestedNormal = activeRuntimeNormalDuplication ?: masterDnsConfig.packetDuplicationCount,
            requestedSetup = activeRuntimeSetupDuplication ?: masterDnsConfig.setupPacketDuplicationCount,
            serverMaxNormal = serverMaxPacketDuplication,
            serverMaxSetup = serverMaxSetupDuplication
        )
}

class AppStateViewModel(application: Application) : AndroidViewModel(application) {
    private val store = ProfileStore(application)
    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val _vpnPermissionRequests = MutableSharedFlow<Intent>(extraBufferCapacity = 1)
    val vpnPermissionRequests: SharedFlow<Intent> = _vpnPermissionRequests.asSharedFlow()

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val connectionMutex = Mutex()
    private val recoveryMutex = Mutex()
    private val recoveryPolicy = NetworkRecoveryPolicy()
    private val adaptiveController = AdaptiveDuplicationController()

    private var monitorJob: Job? = null
    private var reconnectJob: Job? = null
    private var lastTransportType: Int? = null
    private var networkCallbackRegistered = false
    @Volatile private var suppressNextDisconnectBroadcast = false
    @Volatile private var pendingNetworkRecoveryReason: String? = null

    private val connectivityManager =
        application.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val processManager = MasterDnsVPNProcessManager(
        context = application,
        onLog = { isErr, line ->
            appendLog(if (isErr) LogLevel.ERROR else LogLevel.INFO, "MDNS", line)
        },
        onUnexpectedExit = { exitCode, errorCode ->
            handleUnexpectedClientExit(exitCode, errorCode)
        },
        onEngineEvent = { event ->
            handleEngineEvent(event)
        }
    )

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
            val nextTransport = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkCapabilities.TRANSPORT_WIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkCapabilities.TRANSPORT_CELLULAR
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkCapabilities.TRANSPORT_ETHERNET
                else -> -1
            }
            val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val label = transportLabel(nextTransport)
            val previous = lastTransportType
            lastTransportType = nextTransport
            _uiState.update {
                it.copy(
                    activeNetworkLabel = label,
                    activeNetworkValidated = validated
                )
            }

            if (previous != null && previous != nextTransport) {
                onUnderlyingNetworkChanged(label, validated)
            } else if (validated && pendingNetworkRecoveryReason != null) {
                scheduleValidatedRecovery(pendingNetworkRecoveryReason!!)
            }
        }

        override fun onLost(network: Network) {
            val current = _uiState.value
            if (current.vpnStatus == VpnStatus.CONNECTED || current.clientProcessRunning) {
                recoveryPolicy.updateState(RecoveryState.WAITING_FOR_NETWORK)
                appendLog(
                    LogLevel.WARN,
                    TunnelErrorCode.NETWORK_CHANGED.label,
                    "Underlying network lost — waiting for validated network",
                    severity = TunnelErrorCode.NETWORK_CHANGED.severity,
                    recommendedAction = TunnelErrorCode.NETWORK_CHANGED.recommendedAction
                )
                pendingNetworkRecoveryReason = "Network lost"
                _uiState.update {
                    it.copy(
                        activeNetworkLabel = "Offline",
                        activeNetworkValidated = false,
                        lastErrorCode = TunnelErrorCode.NETWORK_CHANGED,
                        recoveryState = RecoveryState.WAITING_FOR_NETWORK,
                        recoveryStatusLabel = RecoveryState.WAITING_FOR_NETWORK.label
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
            val errorCode = rawErrorCode?.let { TunnelErrorCode.fromWireCode(it) }

            when (state) {
                "connected" -> {
                    val now = System.currentTimeMillis()
                    recoveryPolicy.reset()
                    pendingNetworkRecoveryReason = null
                    _uiState.update {
                        it.copy(
                            vpnStatus = VpnStatus.CONNECTED,
                            vpnMessage = message.ifBlank { "Tunnel connected" },
                            lastErrorCode = null,
                            recoveryState = RecoveryState.IDLE,
                            recoveryStatusLabel = null,
                            connectedSinceMs = it.connectedSinceMs ?: now
                        )
                    }
                    updateActiveTelemetry { snap ->
                        snap.copy(
                            connectionStatus = "CONNECTED",
                            connectionStartTimeMs = snap.connectionStartTimeMs ?: now,
                            lastSuccessfulConnectionMs = now
                        )
                    }
                    appendLog(LogLevel.INFO, "HEV", message.ifBlank { "HEV tunnel connected" })
                    startMonitoringLoop()
                }
                "error" -> {
                    stopMonitoringLoop()
                    processManager.stop()
                    val code = errorCode ?: TunnelErrorCode.HEV_START_FAILED
                    val sessionSec = currentSessionDurationSeconds()
                    _uiState.update {
                        it.copy(
                            vpnStatus = VpnStatus.ERROR,
                            vpnMessage = message.ifBlank { code.explanation },
                            lastErrorCode = code,
                            clientProcessRunning = false,
                            connectedSinceMs = null
                        )
                    }
                    updateActiveTelemetry { snap ->
                        snap.copy(
                            connectionStatus = code.label,
                            connectionStartTimeMs = null,
                            totalConnectionDurationSeconds = snap.totalConnectionDurationSeconds + sessionSec
                        )
                    }
                    appendLog(
                        LogLevel.ERROR,
                        code.label,
                        message.ifBlank { code.explanation },
                        severity = code.severity,
                        recommendedAction = code.recommendedAction
                    )
                }
                else -> {
                    stopMonitoringLoop()
                    processManager.stop()
                    if (suppressNextDisconnectBroadcast) {
                        suppressNextDisconnectBroadcast = false
                        appendLog(LogLevel.INFO, "HEV", message.ifBlank { "HEV tunnel closed after client error" })
                    } else {
                        val sessionSec = currentSessionDurationSeconds()
                        _uiState.update {
                            it.copy(
                                vpnStatus = VpnStatus.DISCONNECTED,
                                vpnMessage = message.ifBlank { "VPN disconnected" },
                                lastErrorCode = null,
                                clientProcessRunning = false,
                                connectedSinceMs = null,
                                trafficTxBytes = 0L,
                                trafficRxBytes = 0L,
                                activeRuntimeNormalDuplication = null,
                                activeRuntimeSetupDuplication = null
                            )
                        }
                        updateActiveTelemetry { snap ->
                            snap.copy(
                                connectionStatus = "DISCONNECTED",
                                connectionStartTimeMs = null,
                                totalConnectionDurationSeconds = snap.totalConnectionDurationSeconds + sessionSec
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
        val loadedCatalog = store.loadCatalog()
        val loadedVpn = store.loadLocalVpnConfig()
        val loadedTelemetry = store.loadTelemetryMap()
        val loadedHistory = store.loadResolverHistory()
        val validation = MasterDnsConfigRules.validate(loadedCatalog.activeConfig, loadedVpn)
        _uiState.update {
            it.copy(
                profileCatalog = loadedCatalog,
                localVpnConfig = loadedVpn,
                telemetryByProfile = loadedTelemetry,
                resolverHistory = loadedHistory,
                validationErrors = validation.errors,
                activeNetworkLabel = currentTransportLabel()
            )
        }
        registerVpnReceiver()
        registerNetworkMonitor()
        appendLog(
            LogLevel.INFO,
            "APP",
            "MasterDnsVPN initialized (active=${loadedCatalog.activePreset.displayName}, dup=${loadedCatalog.activeConfig.packetDuplicationCount}/${loadedCatalog.activeConfig.setupPacketDuplicationCount}, ABI=${MasterDnsVPNProcessManager.detectPreferredAbi()})"
        )
        refreshReadiness()
        runGoldenVectors()
    }

    private fun currentSessionDurationSeconds(): Long {
        val start = _uiState.value.connectedSinceMs ?: return 0L
        return ((System.currentTimeMillis() - start).coerceAtLeast(0L)) / 1000L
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
        _uiState.update { it.copy(activeNetworkValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) }
        return transportLabel(transport)
    }

    private fun transportLabel(transport: Int): String = when (transport) {
        NetworkCapabilities.TRANSPORT_WIFI -> "Wi-Fi"
        NetworkCapabilities.TRANSPORT_CELLULAR -> "Mobile Data"
        NetworkCapabilities.TRANSPORT_ETHERNET -> "Ethernet"
        else -> "Other"
    }

    private fun onUnderlyingNetworkChanged(newLabel: String, validated: Boolean) {
        val current = _uiState.value
        if (current.vpnStatus != VpnStatus.CONNECTED && !current.clientProcessRunning) return

        val reason = "Switched to $newLabel"
        val nextRecoveryState = if (validated) RecoveryState.NETWORK_CHANGED else RecoveryState.WAITING_FOR_NETWORK
        recoveryPolicy.updateState(nextRecoveryState)
        appendLog(
            LogLevel.WARN,
            TunnelErrorCode.NETWORK_CHANGED.label,
            reason,
            severity = TunnelErrorCode.NETWORK_CHANGED.severity,
            recommendedAction = TunnelErrorCode.NETWORK_CHANGED.recommendedAction
        )
        _uiState.update {
            it.copy(
                lastErrorCode = TunnelErrorCode.NETWORK_CHANGED,
                recoveryState = nextRecoveryState,
                recoveryStatusLabel = if (validated) "Network changed ($newLabel)" else "Waiting for $newLabel validation..."
            )
        }

        if (!current.masterDnsConfig.autoReconnectOnNetworkChange) return
        pendingNetworkRecoveryReason = reason
        if (validated) {
            scheduleValidatedRecovery(reason)
        }
    }

    private fun setRecoveryPhase(phase: RecoveryState, detail: String? = null) {
        recoveryPolicy.updateState(phase)
        _uiState.update {
            it.copy(
                recoveryState = phase,
                recoveryStatusLabel = detail ?: phase.label
            )
        }
    }

    private fun scheduleValidatedRecovery(reason: String) {
        if (recoveryPolicy.recoveryInFlight) return
        val delayMs = recoveryPolicy.beginAttempt() ?: run {
            setRecoveryPhase(RecoveryState.RECOVERY_FAILED, "Recovery failed — max backoff attempts reached")
            appendLog(
                LogLevel.ERROR,
                TunnelErrorCode.NETWORK_CHANGED.label,
                "Auto-recovery stopped after max backoff attempts",
                severity = TunnelErrorCode.NETWORK_CHANGED.severity,
                recommendedAction = TunnelErrorCode.NETWORK_CHANGED.recommendedAction
            )
            return
        }
        reconnectJob?.cancel()
        reconnectJob = viewModelScope.launch {
            recoveryMutex.withLock {
                val startMs = System.currentTimeMillis()
                setRecoveryPhase(
                    RecoveryState.WAITING_FOR_NETWORK,
                    "Recovering in ${delayMs / 1000}s (attempt ${recoveryPolicy.attemptCount})..."
                )
                delay(delayMs)
                appendLog(LogLevel.INFO, "NET", "Recovery attempt ${recoveryPolicy.attemptCount}: $reason")
                setRecoveryPhase(RecoveryState.RECONNECTING_RESOLVER, "Reconnecting resolver pool...")
                // Stop HEV -> stop old process -> single fresh connect sequence
                disconnect(clearRecovery = false)
                delay(350L)
                val succeeded = initiateConnectInternal(isRecovery = true)
                val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                recoveryPolicy.onAttemptFinished(succeeded)
                updateActiveTelemetry { snap ->
                    snap.withRecoveryOutcome(
                        succeeded = succeeded,
                        durationMs = durationMs,
                        reason = reason,
                        timestampMs = System.currentTimeMillis()
                    )
                }
                if (succeeded) {
                    pendingNetworkRecoveryReason = null
                    setRecoveryPhase(RecoveryState.TUNNEL_RECOVERED, "Tunnel recovered ($reason)")
                } else {
                    setRecoveryPhase(
                        RecoveryState.RECOVERY_FAILED,
                        "Recovery failed (attempt ${recoveryPolicy.attemptCount})"
                    )
                }
            }
        }
    }

    private fun handleEngineEvent(event: EngineEvent) {
        val now = System.currentTimeMillis()
        when (event) {
            is EngineEvent.ErrorEvent -> {
                appendLog(
                    LogLevel.ERROR,
                    event.code.label,
                    event.message,
                    severity = event.severity,
                    recommendedAction = event.recommendedAction
                )
                _uiState.update { it.copy(lastErrorCode = event.code) }
            }
            is EngineEvent.NegotiationEvent -> {
                _uiState.update {
                    it.copy(
                        serverMaxPacketDuplication = event.serverMaxPacketDuplication,
                        serverMaxSetupDuplication = event.serverMaxSetupDuplication,
                        supportsLiveDuplicationUpdate = event.supportsLiveDuplicationUpdate
                    )
                }
                val neg = _uiState.value.duplicationNegotiation
                updateActiveTelemetry { snap ->
                    snap.copy(
                        requestedPacketDuplication = neg.requestedNormal,
                        requestedSetupDuplication = neg.requestedSetup,
                        effectivePacketDuplication = neg.effectiveNormal,
                        effectiveSetupDuplication = neg.effectiveSetup,
                        serverMaxPacketDuplication = event.serverMaxPacketDuplication,
                        serverMaxSetupDuplication = event.serverMaxSetupDuplication,
                        structuredTelemetrySeen = true
                    )
                }
                val suffix = if (neg.wasCapped) " (capped by VPS limits)" else ""
                appendLog(
                    LogLevel.INFO,
                    "DUP",
                    "Negotiated duplication: req=${neg.requestedNormal}/${neg.requestedSetup} eff=${neg.effectiveNormal}/${neg.effectiveSetup}$suffix"
                )
            }
            is EngineEvent.StatsEvent -> {
                val uptimeSec = _uiState.value.connectedSinceMs?.let { ((now - it).coerceAtLeast(0L)) / 1000L } ?: 0L
                val neg = _uiState.value.duplicationNegotiation
                updateActiveTelemetry { snap ->
                    snap.withSpeedSample(event.uploadBps, event.downloadBps).copy(
                        uptimeSeconds = uptimeSec,
                        activeResolver = event.activeResolver ?: snap.activeResolver,
                        resolverHealthLabel = when {
                            event.healthyResolvers > 0 -> "Healthy"
                            event.totalResolvers > 0 -> "Unavailable"
                            else -> snap.resolverHealthLabel
                        },
                        avgLatencyMs = event.avgLatencyMs,
                        p50LatencyMs = event.p50LatencyMs,
                        p95LatencyMs = event.p95LatencyMs,
                        successfulResolverCount = event.healthyResolvers,
                        totalResolverCount = event.totalResolvers,
                        resolverFailureCount = event.failedResolvers,
                        resolverPacketLossRatio = event.packetLossRatio,
                        totalUploadBytes = event.totalUploadBytes,
                        totalDownloadBytes = event.totalDownloadBytes,
                        originalPackets = event.originalPackets,
                        transmittedCopies = event.transmittedCopies,
                        retransmissions = event.retransmissions,
                        requestedPacketDuplication = neg.requestedNormal,
                        requestedSetupDuplication = neg.requestedSetup,
                        effectivePacketDuplication = neg.effectiveNormal,
                        effectiveSetupDuplication = neg.effectiveSetup,
                        structuredTelemetrySeen = true
                    )
                }
                maybeEvaluateAdaptiveDuplication(event, now)
            }
            is EngineEvent.ResolverHealthEvent -> {
                _uiState.update { current ->
                    val updated = ResolverDiagnostics.recordEngineHealth(
                        existing = current.resolverHistory[event.resolverAddress],
                        event = event,
                        fallbackNowMs = now
                    )
                    val nextHistory = current.resolverHistory + (event.resolverAddress to updated)
                    store.saveResolverHistory(nextHistory)
                    current.copy(resolverHistory = nextHistory)
                }
                updateActiveTelemetry { snap ->
                    if (snap.activeResolver == null || snap.activeResolver == event.resolverAddress) {
                        val rec = _uiState.value.resolverHistory[event.resolverAddress]
                        snap.copy(
                            activeResolver = event.resolverAddress,
                            resolverHealthLabel = rec?.healthState?.label ?: snap.resolverHealthLabel,
                            resolverRecoveryTimeMs = rec?.recoveryTimeMs ?: snap.resolverRecoveryTimeMs
                        )
                    } else {
                        snap
                    }
                }
            }
            is EngineEvent.SessionStateEvent -> {
                appendLog(LogLevel.INFO, "IPC", "${event.state}: ${event.message}")
            }
        }
    }

    private fun maybeEvaluateAdaptiveDuplication(stats: EngineEvent.StatsEvent, nowMs: Long) {
        val state = _uiState.value
        val cfg = state.masterDnsConfig
        if (!cfg.adaptiveDuplicationEnabled) return
        val loss = stats.packetLossRatio ?: 0.0
        val retransRatio = if (stats.originalPackets > 0L) {
            stats.retransmissions.toDouble() / stats.originalPackets.toDouble()
        } else {
            0.0
        }
        val currentNormal = state.activeRuntimeNormalDuplication ?: cfg.packetDuplicationCount
        val currentSetup = state.activeRuntimeSetupDuplication ?: cfg.setupPacketDuplicationCount
        val event = adaptiveController.evaluate(
            currentNormal = currentNormal,
            currentSetup = currentSetup,
            profileMaxNormal = cfg.packetDuplicationCount,
            profileMaxSetup = cfg.setupPacketDuplicationCount,
            serverMaxNormal = state.serverMaxPacketDuplication,
            serverMaxSetup = state.serverMaxSetupDuplication,
            lossRatio = loss,
            retransmissionRatio = retransRatio,
            rttMs = stats.avgLatencyMs ?: 0.0,
            nowMs = nowMs,
            supportsLiveUpdate = state.supportsLiveDuplicationUpdate,
            profileId = state.activePreset.id
        ) ?: return

        // Adaptive monitoring never mutates persisted profile configuration.
        _uiState.update { current ->
            current.copy(
                activeRuntimeNormalDuplication = event.newNormal,
                activeRuntimeSetupDuplication = event.newSetup,
                duplicationAdjustments = (listOf(event) + current.duplicationAdjustments).take(40)
            )
        }
        appendLog(
            LogLevel.WARN,
            "ADAPT",
            "Duplication ${event.previousNormal}/${event.previousSetup} -> ${event.newNormal}/${event.newSetup}: ${event.reason}" +
                if (event.appliedViaRestart) " (controlled restart)" else " (live)"
        )
        if (event.appliedViaRestart && state.vpnStatus == VpnStatus.CONNECTED) {
            viewModelScope.launch {
                disconnect(clearRecovery = false)
                delay(250L)
                initiateConnectInternal(
                    overrideNormal = event.newNormal,
                    overrideSetup = event.newSetup
                )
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

    fun appendLog(
        level: LogLevel,
        tag: String,
        message: String,
        severity: ErrorSeverity? = null,
        recommendedAction: String? = null
    ) {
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
            message = sanitized,
            severity = severity,
            recommendedAction = recommendedAction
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

    fun initiateConnect() {
        viewModelScope.launch {
            initiateConnectInternal()
        }
    }

    private suspend fun initiateConnectInternal(
        overrideNormal: Int? = null,
        overrideSetup: Int? = null,
        isRecovery: Boolean = false
    ): Boolean {
        if (!connectionMutex.tryLock()) {
            appendLog(LogLevel.WARN, "ORCH", "Connection attempt ignored (already in progress)")
            return false
        }
        try {
            val state = _uiState.value
            val config = state.masterDnsConfig
            val vpn = state.localVpnConfig
            val validation = MasterDnsConfigRules.validate(config, vpn)
            if (validation.errors.isNotEmpty()) {
                val code = validation.primaryErrorCode ?: TunnelErrorCode.DNS_FAILURE
                setError(code, validation.errors.first())
                return false
            }

            if (isRecovery) setRecoveryPhase(RecoveryState.STARTING_MASTERDNSVPN)
            _uiState.update {
                it.copy(
                    vpnStatus = VpnStatus.STARTING_CLIENT,
                    vpnMessage = "Starting ${config.profileName} (${MasterDnsVPNProcessManager.detectPreferredAbi()})...",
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
                    return false
                }

                val effNormal = overrideNormal ?: config.packetDuplicationCount
                val effSetup = overrideSetup ?: config.setupPacketDuplicationCount
                if (isRecovery) setRecoveryPhase(RecoveryState.CHECKING_SOCKS5)
                _uiState.update {
                    it.copy(
                        vpnStatus = VpnStatus.VERIFYING_SOCKS5,
                        vpnMessage = "Waiting for SOCKS5 on ${vpn.localSocksHost}:${vpn.localSocksPort} (dup=$effNormal/$effSetup)...",
                        activeRuntimeNormalDuplication = effNormal,
                        activeRuntimeSetupDuplication = effSetup
                    )
                }
                val startResult = processManager.startAndWaitSocks5(
                    config = config,
                    vpnConfig = vpn,
                    overridePacketDuplication = effNormal,
                    overrideSetupDuplication = effSetup
                )
                if (startResult.isFailure) {
                    val err = startResult.exceptionOrNull()
                    val code = (err as? ProcessStartError)?.code ?: TunnelErrorCode.TUNNEL_PROCESS_FAILURE
                    setError(code, err?.message ?: "Failed to start MasterDnsVPN")
                    return false
                }
                _uiState.update { it.copy(clientProcessRunning = true) }
                appendLog(LogLevel.INFO, "SOCKS5", "RFC 1928 handshake verified on ${vpn.localSocksHost}:${vpn.localSocksPort}")
            } else {
                appendLog(LogLevel.INFO, "SOCKS5", "Active SOCKS5 endpoint verified on ${vpn.localSocksHost}:${vpn.localSocksPort}")
            }

            if (!readiness.hevLibraryLoaded) {
                setError(TunnelErrorCode.HEV_START_FAILED, "libhev-socks5-tunnel.so is not packaged in this build.")
                return false
            }

            val prepareIntent = HevVpnController.prepare(getApplication())
            if (prepareIntent != null) {
                _uiState.update {
                    it.copy(
                        vpnStatus = VpnStatus.AWAITING_VPN_PERMISSION,
                        vpnMessage = "Awaiting Android VPN permission..."
                    )
                }
                _vpnPermissionRequests.tryEmit(prepareIntent)
                return false
            }

            if (isRecovery) setRecoveryPhase(RecoveryState.RESTORING_HEV)
            startHevServiceLocked(vpn)
            return true
        } finally {
            connectionMutex.unlock()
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

    fun disconnect(clearRecovery: Boolean = true) {
        if (clearRecovery) {
            reconnectJob?.cancel()
            recoveryPolicy.reset()
            pendingNetworkRecoveryReason = null
            _uiState.update {
                it.copy(
                    recoveryState = RecoveryState.IDLE,
                    recoveryStatusLabel = null
                )
            }
        }
        val sessionSec = currentSessionDurationSeconds()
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
                trafficRxBytes = 0L,
                activeRuntimeNormalDuplication = null,
                activeRuntimeSetupDuplication = null
            )
        }
        if (sessionSec > 0L) {
            updateActiveTelemetry { snap ->
                snap.copy(
                    connectionStatus = "DISCONNECTED",
                    connectionStartTimeMs = null,
                    totalConnectionDurationSeconds = snap.totalConnectionDurationSeconds + sessionSec
                )
            }
        }
        refreshReadiness()
    }

    private fun handleUnexpectedClientExit(exitCode: Int, errorCode: TunnelErrorCode) {
        val sessionSec = currentSessionDurationSeconds()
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
        updateActiveTelemetry { snap ->
            snap.copy(
                connectionStatus = errorCode.label,
                connectionStartTimeMs = null,
                totalConnectionDurationSeconds = snap.totalConnectionDurationSeconds + sessionSec
            )
        }
        appendLog(
            LogLevel.ERROR,
            errorCode.label,
            msg,
            severity = errorCode.severity,
            recommendedAction = errorCode.recommendedAction
        )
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
        updateActiveTelemetry { it.copy(connectionStatus = code.label) }
        appendLog(
            LogLevel.ERROR,
            code.label,
            message,
            severity = code.severity,
            recommendedAction = code.recommendedAction
        )
    }

    private fun updateActiveTelemetry(transform: (ProfileTelemetrySnapshot) -> ProfileTelemetrySnapshot) {
        _uiState.update { current ->
            val id = current.activePreset.id
            val existing = current.telemetryByProfile[id] ?: ProfileTelemetrySnapshot(
                profileId = id,
                requestedPacketDuplication = current.masterDnsConfig.packetDuplicationCount,
                requestedSetupDuplication = current.masterDnsConfig.setupPacketDuplicationCount,
                effectivePacketDuplication = current.masterDnsConfig.packetDuplicationCount,
                effectiveSetupDuplication = current.masterDnsConfig.setupPacketDuplicationCount
            )
            val updated = transform(existing).copy(profileId = id)
            val nextMap = current.telemetryByProfile + (id to updated)
            store.saveTelemetryMap(nextMap)
            current.copy(telemetryByProfile = nextMap)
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
                    updateActiveTelemetry { snap ->
                        if (snap.structuredTelemetrySeen) snap else snap.copy(
                            totalUploadBytes = stats.first,
                            totalDownloadBytes = stats.second
                        )
                    }
                }
            }
        }
    }

    private fun stopMonitoringLoop() {
        monitorJob?.cancel()
        monitorJob = null
    }

    fun selectPreset(preset: VpnProfilePreset) {
        adaptiveController.reset()
        _uiState.update { current ->
            val nextCatalog = current.profileCatalog.withActivePreset(preset)
            store.saveCatalog(nextCatalog)
            val validation = MasterDnsConfigRules.validate(nextCatalog.activeConfig, current.localVpnConfig)
            current.copy(
                profileCatalog = nextCatalog,
                validationErrors = validation.errors,
                serverMaxPacketDuplication = null,
                serverMaxSetupDuplication = null,
                activeRuntimeNormalDuplication = null,
                activeRuntimeSetupDuplication = null
            )
        }
        val active = _uiState.value.masterDnsConfig
        appendLog(
            LogLevel.INFO,
            "PROFILE",
            "Switched to ${preset.displayName} (dup=${active.packetDuplicationCount}/${active.setupPacketDuplicationCount})"
        )
    }

    fun updateMasterDnsConfig(transform: (MasterDnsConfig) -> MasterDnsConfig) {
        _uiState.update { current ->
            val preset = current.activePreset
            val updated = transform(current.masterDnsConfig).copy(
                profileId = preset.id,
                profileName = preset.displayName
            )
            val nextCatalog = current.profileCatalog.withUpdatedProfile(preset, updated)
            store.saveCatalog(nextCatalog)
            val validation = MasterDnsConfigRules.validate(updated, current.localVpnConfig)
            current.copy(profileCatalog = nextCatalog, validationErrors = validation.errors)
        }
    }

    fun updatePacketDuplication(packetCount: Int, setupCount: Int) {
        val safeNormal = packetCount.coerceIn(
            MasterDnsConfigRules.MIN_PACKET_DUPLICATION,
            MasterDnsConfigRules.MAX_PACKET_DUPLICATION
        )
        val safeSetup = setupCount.coerceIn(safeNormal, MasterDnsConfigRules.MAX_SETUP_PACKET_DUPLICATION)
        updateMasterDnsConfig {
            it.copy(
                packetDuplicationCount = safeNormal,
                setupPacketDuplicationCount = safeSetup
            )
        }
        updateActiveTelemetry { snap ->
            snap.copy(
                requestedPacketDuplication = safeNormal,
                requestedSetupDuplication = safeSetup,
                effectivePacketDuplication = _uiState.value.serverMaxPacketDuplication?.let { minOf(safeNormal, it) } ?: safeNormal,
                effectiveSetupDuplication = _uiState.value.serverMaxSetupDuplication?.let { minOf(safeSetup, it) } ?: safeSetup
            )
        }
    }

    fun updateAdaptiveDuplication(enabled: Boolean) {
        adaptiveController.reset()
        updateMasterDnsConfig { it.copy(adaptiveDuplicationEnabled = enabled) }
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
            appendLog(LogLevel.INFO, "PROBE", "Sending DNS TXT query to ${resolver.formatAddress()} for $domain")
            val result = LiveDnsProbeClient.sendProbe(
                host = resolver.host,
                port = resolver.port,
                domain = domain,
                payload = payload
            )
            val now = System.currentTimeMillis()
            val addr = resolver.formatAddress()
            val dnsOk = result.error == null && result.rcodeLabel == "OK"
            _uiState.update { current ->
                val updated = ResolverDiagnostics.recordDnsProbe(
                    existing = current.resolverHistory[addr],
                    resolverAddress = addr,
                    dnsOk = dnsOk,
                    rttMs = result.rttMs,
                    nowMs = now
                )
                val nextHistory = current.resolverHistory + (addr to updated)
                store.saveResolverHistory(nextHistory)
                current.copy(
                    probeRunning = false,
                    lastProbeResult = result,
                    resolverHistory = nextHistory
                )
            }
            val lvl = if (result.error == null) LogLevel.INFO else LogLevel.WARN
            val summary = result.error
                ?: "RCODE=${result.rcodeLabel} ${result.responseBytes}B in %.1fms (DNS_ONLY until tunnel session verified)".format(result.rttMs)
            appendLog(lvl, "PROBE", "${result.resolverDisplay}: $summary")
        }
    }
}
