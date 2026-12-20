package com.example.slipstream.vpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import hev.htproxy.TProxyService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class RuntimeReadiness(
    val masterDnsBinaryPresent: Boolean,
    val masterDnsBinaryExecutable: Boolean,
    val masterDnsBinaryIsElf: Boolean,
    val detectedAbi: String,
    val masterDnsBinaryPath: String,
    val masterDnsProcessRunning: Boolean,
    val hevLibraryLoaded: Boolean,
    val hevLibraryMessage: String,
    val vpnPermissionGranted: Boolean,
    val socks5Reachable: Boolean,
    val socks5HandshakeOk: Boolean,
    val socks5Host: String,
    val socks5Port: Int,
    val isHevRunning: Boolean
) {
    val canStartEndToEnd: Boolean
        get() = hevLibraryLoaded && ((masterDnsBinaryPresent && masterDnsBinaryIsElf) || socks5HandshakeOk)

    val allReady: Boolean
        get() = canStartEndToEnd && vpnPermissionGranted
}

object HevVpnController {
    /** Call from an Activity and launch the returned Intent when it is non-null. */
    fun prepare(context: Context): Intent? = VpnService.prepare(context)

    fun start(
        context: Context,
        localHost: String = "127.0.0.1",
        localPort: Int = 18000,
        username: String = "",
        password: String = "",
        udpMode: String = "tcp"
    ) {
        val intent = Intent(context, HevVpnService::class.java).apply {
            action = HevVpnService.ACTION_START
            putExtra(HevVpnService.EXTRA_LOCAL_HOST, localHost)
            putExtra(HevVpnService.EXTRA_LOCAL_PORT, localPort)
            putExtra(HevVpnService.EXTRA_USERNAME, username)
            putExtra(HevVpnService.EXTRA_PASSWORD, password)
            putExtra(HevVpnService.EXTRA_UDP_MODE, udpMode)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

    fun stop(context: Context) {
        context.startService(
            Intent(context, HevVpnService::class.java).apply {
                action = HevVpnService.ACTION_STOP
            }
        )
    }

    suspend fun probeReadiness(
        context: Context,
        localHost: String,
        localPort: Int,
        username: String,
        password: String,
        clientProcessRunning: Boolean
    ): RuntimeReadiness = withContext(Dispatchers.IO) {
        val binary = MasterDnsVPNProcessManager.inspectBinary(context)
        val loaded = TProxyService.isLibraryLoaded()
        val libMsg = if (loaded) {
            "libhev-socks5-tunnel.so loaded"
        } else {
            TProxyService.getLoadError() ?: "libhev-socks5-tunnel.so not packaged"
        }
        val running = if (loaded) {
            runCatching { TProxyService.TProxyIsRunning() }.getOrDefault(false)
        } else {
            false
        }
        val vpnGranted = runCatching { VpnService.prepare(context) == null }.getOrDefault(false)
        val probe = Socks5Probe.probeHandshake(
            host = localHost,
            port = localPort,
            username = username,
            password = password,
            timeoutMs = 600
        )

        RuntimeReadiness(
            masterDnsBinaryPresent = binary.exists,
            masterDnsBinaryExecutable = binary.executable,
            masterDnsBinaryIsElf = binary.isElfBinary,
            detectedAbi = binary.detectedAbi,
            masterDnsBinaryPath = binary.path,
            masterDnsProcessRunning = clientProcessRunning,
            hevLibraryLoaded = loaded,
            hevLibraryMessage = libMsg,
            vpnPermissionGranted = vpnGranted,
            socks5Reachable = probe.tcpReachable,
            socks5HandshakeOk = probe.handshakeOk,
            socks5Host = localHost,
            socks5Port = localPort,
            isHevRunning = running
        )
    }

    fun readStatsOrNull(): Pair<Long, Long>? {
        if (!TProxyService.isLibraryLoaded()) return null
        return runCatching {
            val stats = TProxyService.TProxyGetStats()
            if (stats != null && stats.size >= 4) stats[1] to stats[3] else null
        }.getOrNull()
    }
}
