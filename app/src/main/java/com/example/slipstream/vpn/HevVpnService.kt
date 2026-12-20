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
import hev.htproxy.TProxyService
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

/**
 * HEV TUN-to-SOCKS5 VpnService preserved from hev-socks5-tunnel-slipstream-android-integration.
 * Start the Slipstream client first so its loopback TCP listener is available before starting.
 */
class HevVpnService : VpnService() {
    companion object {
        const val ACTION_START = "com.example.slipstream.vpn.START"
        const val ACTION_STOP = "com.example.slipstream.vpn.STOP"
        const val ACTION_STATE = "com.example.slipstream.vpn.STATE"
        const val EXTRA_LOCAL_PORT = "local_port"
        const val EXTRA_USERNAME = "socks_username"
        const val EXTRA_PASSWORD = "socks_password"
        const val EXTRA_UDP_MODE = "udp_mode"

        private const val CHANNEL_ID = "slipstream_vpn"
        private const val NOTIFICATION_ID = 2401
    }

    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var tun: ParcelFileDescriptor? = null
    @Volatile private var configFile: File? = null
    @Volatile private var nativeStartThread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = super.onBind(intent)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val config = HevVpnConfig(
                    localSocksPort = intent.getIntExtra(EXTRA_LOCAL_PORT, 10808),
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
                stopTunnel()
                stopSelf()
            }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startTunnel(config: HevVpnConfig) {
        if (tun != null) return
        try {
            check(TProxyService.isLibraryLoaded()) {
                "libhev-socks5-tunnel.so is not bundled in this build. " +
                    (TProxyService.getLoadError() ?: "Build it via the HEV GitHub Actions workflow.")
            }
            check(VpnService.prepare(this) == null) {
                "VPN permission has not been granted. Request it from the Activity first."
            }
            checkLocalListener(config.localSocksPort)

            val descriptor = Builder()
                .setSession(getString(R.string.vpn_service_label))
                .setMtu(1500)
                .addAddress("198.18.0.1", 15)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("1.1.1.1")
                .addAddress("fc00::1", 126)
                .addRoute("::", 0)
                // Exclude this app's UID to prevent routing loops for Slipstream DNS traffic.
                .addDisallowedApplication(packageName)
                .establish()
                ?: error("Android could not establish the VPN interface")

            tun = descriptor
            val file = HevConfigWriter.write(this, config)
            configFile = file

            nativeStartThread = Thread({
                val result = runCatching {
                    TProxyService.TProxyStartService(file.absolutePath, descriptor.fd)
                }
                if (result.isFailure || result.getOrDefault(false).not()) {
                    sendState(
                        "error",
                        "HEV could not start. Check the local SOCKS5 listener and configuration."
                    )
                }
            }, "hev-native-start").also { it.start() }

            val deadline = SystemClock.elapsedRealtime() + 5000L
            while (SystemClock.elapsedRealtime() < deadline && !TProxyService.TProxyIsRunning()) {
                Thread.sleep(100L)
            }
            check(TProxyService.TProxyIsRunning()) {
                "HEV did not report a running tunnel. Check the native library and SOCKS5 endpoint."
            }
            sendState("connected", "HEV tunnel connected on 127.0.0.1:${config.localSocksPort}")
        } catch (error: Exception) {
            sendState("error", error.message ?: "VPN start failed")
            stopTunnel()
            stopSelf()
        }
    }

    private fun checkLocalListener(port: Int) {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 1200)
        }
    }

    private fun stopTunnel() {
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
        stopForeground(STOP_FOREGROUND_REMOVE)
        sendState("disconnected", "VPN disconnected")
    }

    override fun onRevoke() {
        stopTunnel()
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnel()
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

    private fun sendState(state: String, message: String) {
        sendBroadcast(
            Intent(ACTION_STATE)
                .setPackage(packageName)
                .putExtra("state", state)
                .putExtra("message", message)
        )
    }
}
