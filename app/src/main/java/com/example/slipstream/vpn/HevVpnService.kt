package com.example.slipstream.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.example.slipstream.R
import com.example.slipstream.core.config.TunnelErrorCode
import hev.htproxy.TProxyService
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * HEV TUN-to-SOCKS5 VpnService configured for MasterDnsVPN (`127.0.0.1:18000` by default).
 *
 * Loop prevention:
 * `addDisallowedApplication(packageName)` excludes this app's Linux UID from the VPN route.
 * Because `MasterDnsVPNProcessManager` spawns `libmasterdnsvpn-client.so` as a child process
 * inheriting the same UID, all upstream DNS sockets opened by MasterDnsVPN bypass `tun0`
 * automatically without requiring fd-passing over Unix sockets.
 */
class HevVpnService : VpnService() {
    companion object {
        const val ACTION_START = "com.example.slipstream.vpn.START"
        const val ACTION_STOP = "com.example.slipstream.vpn.STOP"
        const val ACTION_STATE = "com.example.slipstream.vpn.STATE"
        const val EXTRA_LOCAL_HOST = "local_host"
        const val EXTRA_LOCAL_PORT = "local_port"
        const val EXTRA_USERNAME = "socks_username"
        const val EXTRA_PASSWORD = "socks_password"
        const val EXTRA_UDP_MODE = "udp_mode"
        const val EXTRA_ERROR_CODE = "error_code"

        private const val CHANNEL_ID = "masterdnsvpn_tunnel"
        private const val NOTIFICATION_ID = 2401
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val startingOrActive = AtomicBoolean(false)
    @Volatile private var tun: ParcelFileDescriptor? = null
    @Volatile private var configFile: File? = null
    @Volatile private var nativeStartThread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = super.onBind(intent)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val config = HevVpnConfig(
                    localSocksHost = intent.getStringExtra(EXTRA_LOCAL_HOST).orEmpty().ifBlank { "127.0.0.1" },
                    localSocksPort = intent.getIntExtra(EXTRA_LOCAL_PORT, 18000),
                    username = intent.getStringExtra(EXTRA_USERNAME).orEmpty(),
                    password = intent.getStringExtra(EXTRA_PASSWORD).orEmpty(),
                    udpMode = intent.getStringExtra(EXTRA_UDP_MODE) ?: "tcp"
                )
                createNotificationChannel()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startForeground(
                        NOTIFICATION_ID,
                        buildNotification(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
                    )
                } else {
                    startForeground(NOTIFICATION_ID, buildNotification())
                }
                worker.execute { startTunnel(config) }
            }
            ACTION_STOP -> worker.execute {
                stopTunnel(emitDisconnected = true)
                stopSelf()
            }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startTunnel(config: HevVpnConfig) {
        if (tun != null || !startingOrActive.compareAndSet(false, true)) {
            return
        }
        var currentErrorCode = TunnelErrorCode.HEV_START_FAILED
        try {
            check(TProxyService.isLibraryLoaded()) {
                "libhev-socks5-tunnel.so is not bundled in this build. " +
                    (TProxyService.getLoadError() ?: "Build it via the HEV GitHub Actions workflow.")
            }
            check(VpnService.prepare(this) == null) {
                "VPN permission has not been granted. Request it from the Activity first."
            }

            // Confirm MasterDnsVPN local SOCKS5 listener is actually answering RFC 1928 handshake.
            currentErrorCode = TunnelErrorCode.SOCKS5_UNAVAILABLE
            val socksProbe = Socks5Probe.probeHandshake(
                host = config.localSocksHost,
                port = config.localSocksPort,
                username = config.username,
                password = config.password,
                timeoutMs = 1500
            )
            check(socksProbe.handshakeOk) {
                socksProbe.error
                    ?: "MasterDnsVPN SOCKS5 listener unavailable on ${config.localSocksHost}:${config.localSocksPort}"
            }

            currentErrorCode = TunnelErrorCode.HEV_START_FAILED
            val descriptor = Builder()
                .setSession(getString(R.string.vpn_service_label))
                .setMtu(1500)
                .addAddress("198.18.0.1", 15)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("1.1.1.1")
                .addAddress("fc00::1", 126)
                .addRoute("::", 0)
                // Protect this app + MasterDnsVPN child process UID from routing loops.
                .addDisallowedApplication(packageName)
                .establish()
                ?: error("Android could not establish the VPN TUN interface")

            tun = descriptor
            val file = HevConfigWriter.write(this, config)
            configFile = file

            nativeStartThread = Thread({
                val result = runCatching {
                    TProxyService.TProxyStartService(file.absolutePath, descriptor.fd)
                }
                if (result.isFailure || result.getOrDefault(false).not()) {
                    sendState(
                        state = "error",
                        message = "HEV native tunnel failed to start.",
                        errorCode = TunnelErrorCode.HEV_START_FAILED
                    )
                }
            }, "hev-native-start").also { it.start() }

            val deadline = SystemClock.elapsedRealtime() + 5000L
            while (SystemClock.elapsedRealtime() < deadline && !TProxyService.TProxyIsRunning()) {
                Thread.sleep(100L)
            }
            check(TProxyService.TProxyIsRunning()) {
                "HEV did not report a running tunnel. Check libhev-socks5-tunnel.so and SOCKS5 endpoint."
            }

            // Re-verify traffic-forwarding readiness (SOCKS5 responsive + HEV running) before signaling connected.
            val postProbe = Socks5Probe.probeHandshake(
                host = config.localSocksHost,
                port = config.localSocksPort,
                username = config.username,
                password = config.password,
                timeoutMs = 1000
            )
            check(postProbe.handshakeOk && TProxyService.TProxyIsRunning()) {
                "Traffic forwarding verification failed after starting HEV."
            }

            sendState(
                state = "connected",
                message = "Tunnel active via ${config.localSocksHost}:${config.localSocksPort}",
                errorCode = null
            )
        } catch (error: Exception) {
            // Do not let stopTunnel overwrite this error state with a "disconnected" broadcast.
            sendState(
                state = "error",
                message = error.message ?: "VPN start failed",
                errorCode = currentErrorCode
            )
            stopTunnel(emitDisconnected = false)
            stopSelf()
        }
    }

    private fun stopTunnel(emitDisconnected: Boolean) {
        runCatching {
            if (TProxyService.isLibraryLoaded() && TProxyService.TProxyIsRunning()) {
                TProxyService.TProxyStopService()
            }
        }
        runCatching { nativeStartThread?.join(1000L) }
        nativeStartThread = null
        runCatching { tun?.close() }
        tun = null
        runCatching { configFile?.delete() }
        configFile = null
        startingOrActive.set(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (emitDisconnected) {
            sendState(state = "disconnected", message = "VPN disconnected", errorCode = null)
        }
    }

    override fun onRevoke() {
        stopTunnel(emitDisconnected = true)
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnel(emitDisconnected = false)
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.vpn_service_label),
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle(getString(R.string.vpn_notification_title))
            .setContentText(getString(R.string.vpn_notification_text))
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setOngoing(true)
            .build()
    }

    private fun sendState(state: String, message: String, errorCode: TunnelErrorCode?) {
        sendBroadcast(
            Intent(ACTION_STATE)
                .setPackage(packageName)
                .putExtra("state", state)
                .putExtra("message", message)
                .putExtra(EXTRA_ERROR_CODE, errorCode?.name)
        )
    }
}
