package com.example.slipstream.vpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import hev.htproxy.TProxyService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

data class RuntimeReadiness(
    val hevLibraryLoaded: Boolean,
    val hevLibraryMessage: String,
    val vpnPermissionGranted: Boolean,
    val localListenerReachable: Boolean,
    val localListenerPort: Int,
    val isHevRunning: Boolean
) {
    val allReady: Boolean
        get() = hevLibraryLoaded && vpnPermissionGranted && localListenerReachable
}

object HevVpnController {
    /** Call from an Activity and launch the returned Intent when it is non-null. */
    fun prepare(context: Context): Intent? = VpnService.prepare(context)

    fun start(
        context: Context,
        localPort: Int = 10808,
        username: String = "",
        password: String = "",
        udpMode: String = "tcp"
    ) {
        val intent = Intent(context, HevVpnService::class.java).apply {
            action = HevVpnService.ACTION_START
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

    suspend fun probeReadiness(context: Context, localPort: Int): RuntimeReadiness =
        withContext(Dispatchers.IO) {
            val loaded = TProxyService.isLibraryLoaded()
            val libMsg = if (loaded) {
                "libhev-socks5-tunnel.so loaded"
            } else {
                TProxyService.getLoadError() ?: "libhev-socks5-tunnel.so not packaged"
            }
            val running = if (loaded) runCatching { TProxyService.TProxyIsRunning() }.getOrDefault(false) else false
            val vpnGranted = runCatching { VpnService.prepare(context) == null }.getOrDefault(false)
            val reachable = runCatching {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", localPort), 500)
                }
                true
            }.getOrDefault(false)

            RuntimeReadiness(
                hevLibraryLoaded = loaded,
                hevLibraryMessage = libMsg,
                vpnPermissionGranted = vpnGranted,
                localListenerReachable = reachable,
                localListenerPort = localPort,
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
