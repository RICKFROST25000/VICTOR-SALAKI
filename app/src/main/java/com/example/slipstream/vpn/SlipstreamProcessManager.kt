package com.example.slipstream.vpn

import android.content.Context
import com.example.slipstream.core.config.ClientProfile
import com.example.slipstream.core.config.ResolverMode
import com.example.slipstream.core.config.SlipstreamConfigRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class BinaryStatus(
    val exists: Boolean,
    val executable: Boolean,
    val path: String
)

/**
 * Manages the lifecycle of the packaged `libslipstream-client.so` executable.
 *
 * Slipstream is a standalone Rust binary packaged with a `.so` filename in `jniLibs/<abi>/`
 * and MUST be launched as a child process via ProcessBuilder (never System.loadLibrary).
 * This app is strictly client-side and never packages or runs `slipstream-server`.
 */
class SlipstreamProcessManager(
    private val context: Context,
    private val onLog: (isError: Boolean, line: String) -> Unit,
    private val onUnexpectedExit: (exitCode: Int) -> Unit
) {
    @Volatile private var process: Process? = null
    @Volatile private var logThread: Thread? = null
    @Volatile private var watcherThread: Thread? = null
    private val stoppingIntentionally = AtomicBoolean(false)

    val isRunning: Boolean
        get() = process?.isAlive == true

    suspend fun startAndWaitReady(
        profile: ClientProfile,
        localPort: Int,
        timeoutMs: Long = 6000L
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (isRunning) return@withContext Result.success(Unit)

        val binary = locateClientBinary(context)
        if (!binary.exists()) {
            return@withContext Result.failure(
                IllegalStateException(
                    "libslipstream-client.so not found at ${binary.absolutePath}. " +
                        "Build it with .github/workflows/android-picotls-minimal-build-fixed.yml."
                )
            )
        }
        if (!binary.canExecute()) {
            binary.setExecutable(true, true)
        }
        if (!binary.canExecute()) {
            return@withContext Result.failure(
                IllegalStateException(
                    "libslipstream-client.so is not executable (${binary.absolutePath}). " +
                        "Ensure jniLibs.useLegacyPackaging = true."
                )
            )
        }

        val certFile = materializePinnedCert(context, profile.certPemContent)
        val args = buildClientArgs(
            profile = profile,
            localPort = localPort,
            certFilePath = certFile?.absolutePath
        )

        return@withContext try {
            stoppingIntentionally.set(false)
            val command = listOf(binary.absolutePath) + args
            onLog(false, "exec: libslipstream-client.so ${args.joinToString(" ")}")

            val proc = ProcessBuilder(command)
                .directory(context.filesDir)
                .redirectErrorStream(true)
                .start()
            process = proc

            logThread = Thread({
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            onLog(false, line)
                        }
                    }
                }
            }, "slipstream-client-log").also { it.start() }

            watcherThread = Thread({
                val code = runCatching { proc.waitFor() }.getOrDefault(-1)
                if (!stoppingIntentionally.get()) {
                    onLog(true, "slipstream-client exited unexpectedly (code=$code)")
                    onUnexpectedExit(code)
                }
            }, "slipstream-client-watch").also { it.start() }

            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                if (!proc.isAlive) {
                    val code = runCatching { proc.exitValue() }.getOrDefault(-1)
                    stop()
                    return@withContext Result.failure(
                        IllegalStateException("slipstream-client exited early with code $code")
                    )
                }
                if (isPortListening(localPort)) {
                    return@withContext Result.success(Unit)
                }
                delay(150L)
            }

            stop()
            Result.failure(
                IllegalStateException(
                    "Timed out waiting for slipstream-client listener on 127.0.0.1:$localPort"
                )
            )
        } catch (err: Exception) {
            stop()
            Result.failure(err)
        }
    }

    fun stop() {
        stoppingIntentionally.set(true)
        val proc = process
        process = null
        if (proc != null) {
            runCatching { proc.destroy() }
            runCatching {
                if (!proc.waitFor(500L, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly()
                    proc.waitFor(500L, TimeUnit.MILLISECONDS)
                }
            }
        }
        runCatching { logThread?.interrupt() }
        runCatching { watcherThread?.interrupt() }
        logThread = null
        watcherThread = null
    }

    companion object {
        const val CLIENT_BINARY_NAME = "libslipstream-client.so"

        fun locateClientBinary(context: Context): File =
            File(context.applicationInfo.nativeLibraryDir, CLIENT_BINARY_NAME)

        fun inspectBinary(context: Context): BinaryStatus {
            val file = locateClientBinary(context)
            return BinaryStatus(
                exists = file.exists(),
                executable = file.exists() && file.canExecute(),
                path = file.absolutePath
            )
        }

        fun isPortListening(port: Int, timeoutMs: Int = 400): Boolean =
            runCatching {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
                }
                true
            }.getOrDefault(false)

        fun materializePinnedCert(context: Context, pemContent: String): File? {
            val dir = File(context.filesDir, "certs")
            val file = File(dir, "pinned.pem")
            val trimmed = pemContent.trim()
            if (trimmed.isEmpty()) {
                runCatching { if (file.exists()) file.delete() }
                return null
            }
            if (!dir.exists()) dir.mkdirs()
            file.writeText(trimmed, Charsets.UTF_8)
            file.setReadable(false, false)
            file.setWritable(false, false)
            file.setReadable(true, true)
            file.setWritable(true, true)
            return file
        }

        /**
         * Builds the exact verified CLI argument list for `slipstream-client`
         * matching crates/slipstream-client/src/main.rs.
         */
        fun buildClientArgs(
            profile: ClientProfile,
            localPort: Int,
            certFilePath: String?
        ): List<String> {
            val args = mutableListOf<String>()
            args.add("--tcp-listen-host")
            args.add("127.0.0.1")
            args.add("--tcp-listen-port")
            args.add(localPort.toString())

            val normalizedDomain = SlipstreamConfigRules.normalizeDomain(profile.domain)
                .getOrDefault(profile.domain.trim())
            args.add("--domain")
            args.add(normalizedDomain)

            for (resolver in profile.resolvers) {
                args.add(
                    if (resolver.mode == ResolverMode.AUTHORITATIVE) "--authoritative" else "--resolver"
                )
                args.add(resolver.formatCliArg())
            }

            profile.congestionControl.cliValue?.let { cc ->
                args.add("--congestion-control")
                args.add(cc)
            }

            if (profile.keepAliveIntervalMs != SlipstreamConfigRules.DEFAULT_KEEP_ALIVE_MS) {
                args.add("--keep-alive-interval")
                args.add(profile.keepAliveIntervalMs.toString())
            }

            if (!certFilePath.isNullOrBlank()) {
                args.add("--cert")
                args.add(certFilePath)
            }

            if (profile.gsoEnabled) args.add("--gso")
            if (profile.debugPoll) args.add("--debug-poll")
            if (profile.debugStreams) args.add("--debug-streams")
            return args
        }
    }
}
