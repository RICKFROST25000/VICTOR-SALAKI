package com.example.slipstream.vpn

import android.content.Context
import android.os.Build
import com.example.slipstream.core.config.LocalVpnConfig
import com.example.slipstream.core.config.MasterDnsConfig
import com.example.slipstream.core.config.MasterDnsConfigRules
import com.example.slipstream.core.config.TunnelErrorCode
import com.example.slipstream.core.engine.EngineEvent
import com.example.slipstream.core.engine.EngineEventParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class BinaryStatus(
    val exists: Boolean,
    val executable: Boolean,
    val isElfBinary: Boolean,
    val detectedAbi: String,
    val path: String
)

data class ProcessStartError(
    val code: TunnelErrorCode,
    override val message: String
) : Exception(message)

/**
 * Manages the lifecycle of the packaged `libmasterdnsvpn-client.so` executable.
 *
 * Packaging note:
 * MasterDnsVPN is a standalone Go/native executable packaged with a `.so` filename under
 * `app/src/main/jniLibs/<abi>/` so AGP (`useLegacyPackaging = true`) extracts it to
 * `nativeLibraryDir`. It is NEVER loaded via `System.loadLibrary`; it is executed strictly
 * as a child process via `ProcessBuilder` using the upstream `-config` and `-resolvers` flags.
 */
class MasterDnsVPNProcessManager(
    private val context: Context,
    private val onLog: (isError: Boolean, line: String) -> Unit,
    private val onUnexpectedExit: (exitCode: Int, classifiedError: TunnelErrorCode) -> Unit,
    private val onEngineEvent: (EngineEvent) -> Unit = {}
) {
    @Volatile private var process: Process? = null
    @Volatile private var logThread: Thread? = null
    @Volatile private var watcherThread: Thread? = null
    private val stoppingIntentionally = AtomicBoolean(false)
    private val lastClassifiedError = AtomicReference<TunnelErrorCode?>(null)
    private val startingOrRunning = AtomicBoolean(false)

    val isRunning: Boolean
        get() = process?.isAlive == true

    suspend fun startAndWaitSocks5(
        config: MasterDnsConfig,
        vpnConfig: LocalVpnConfig,
        timeoutMs: Long = 10_000L,
        overridePacketDuplication: Int? = null,
        overrideSetupDuplication: Int? = null
    ): Result<Socks5ProbeResult> = withContext(Dispatchers.IO) {
        if (isRunning) {
            val probe = Socks5Probe.probeHandshake(
                host = vpnConfig.localSocksHost,
                port = vpnConfig.localSocksPort,
                username = if (vpnConfig.socksAuthEnabled) vpnConfig.socksUsername else "",
                password = if (vpnConfig.socksAuthEnabled) vpnConfig.socksPassword else ""
            )
            return@withContext if (probe.handshakeOk) {
                Result.success(probe)
            } else {
                Result.failure(
                    ProcessStartError(
                        TunnelErrorCode.SOCKS5_UNAVAILABLE,
                        probe.error ?: "Running MasterDnsVPN process is not responding on SOCKS5"
                    )
                )
            }
        }

        if (!startingOrRunning.compareAndSet(false, true)) {
            return@withContext Result.failure(
                ProcessStartError(
                    TunnelErrorCode.MASTERDNSVPN_PROCESS_FAILED,
                    "MasterDnsVPN startup is already in progress"
                )
            )
        }

        try {
            val status = inspectBinary(context)
            if (!status.exists) {
                return@withContext Result.failure(
                    ProcessStartError(
                        TunnelErrorCode.MASTERDNSVPN_PROCESS_FAILED,
                        "libmasterdnsvpn-client.so not found for ABI '${status.detectedAbi}' at ${status.path}."
                    )
                )
            }
            if (!status.isElfBinary) {
                return@withContext Result.failure(
                    ProcessStartError(
                        TunnelErrorCode.MASTERDNSVPN_PROCESS_FAILED,
                        "libmasterdnsvpn-client.so at ${status.path} is not a valid ELF executable."
                    )
                )
            }

            val binary = File(status.path)
            if (!binary.canExecute()) {
                binary.setExecutable(true, true)
            }
            if (!binary.canExecute()) {
                return@withContext Result.failure(
                    ProcessStartError(
                        TunnelErrorCode.MASTERDNSVPN_PROCESS_FAILED,
                        "libmasterdnsvpn-client.so is not executable (${binary.absolutePath}). Ensure jniLibs.useLegacyPackaging = true."
                    )
                )
            }

            val (configFile, resolversFile) = writeRuntimeConfigFiles(
                context = context,
                config = config,
                vpnConfig = vpnConfig,
                overridePacketDuplication = overridePacketDuplication,
                overrideSetupDuplication = overrideSetupDuplication
            )
            val args = buildClientArgs(
                configFilePath = configFile.absolutePath,
                resolversFilePath = resolversFile.absolutePath
            )

            stoppingIntentionally.set(false)
            lastClassifiedError.set(null)

            val command = listOf(binary.absolutePath) + args
            onLog(false, "exec: $CLIENT_BINARY_NAME ${args.joinToString(" ")} (ABI=${status.detectedAbi})")

            val proc = ProcessBuilder(command)
                .directory(configFile.parentFile)
                .redirectErrorStream(true)
                .start()
            process = proc

            val encKey = config.encryptionKey
            val socksPass = vpnConfig.socksPassword

            logThread = Thread({
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        while (true) {
                            val raw = reader.readLine() ?: break
                            val structured = EngineEventParser.parseLine(raw, encKey, socksPass)
                            if (structured != null) {
                                if (structured is EngineEvent.ErrorEvent) {
                                    lastClassifiedError.compareAndSet(null, structured.code)
                                    onLog(true, "[${structured.code.label}] ${structured.message}")
                                }
                                onEngineEvent(structured)
                                continue
                            }
                            val safeLine = MasterDnsConfigRules.redactSecrets(raw, encKey, socksPass)
                            val detected = MasterDnsConfigRules.classifyLogError(raw)
                            if (detected != null) {
                                lastClassifiedError.compareAndSet(null, detected)
                            }
                            val isErr = detected != null ||
                                raw.contains("ERROR", ignoreCase = true) ||
                                raw.contains("FATAL", ignoreCase = true)
                            onLog(isErr, safeLine)
                        }
                    }
                }
            }, "masterdnsvpn-log").also { it.start() }

            watcherThread = Thread({
                val code = runCatching { proc.waitFor() }.getOrDefault(-1)
                if (!stoppingIntentionally.get()) {
                    val errorCode = lastClassifiedError.get() ?: TunnelErrorCode.MASTERDNSVPN_PROCESS_FAILED
                    startingOrRunning.set(false)
                    cleanupRuntimeConfigFiles(context)
                    onLog(true, "MasterDnsVPN exited unexpectedly (code=$code, error=$errorCode)")
                    onUnexpectedExit(code, errorCode)
                }
            }, "masterdnsvpn-watch").also { it.start() }

            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                if (!proc.isAlive) {
                    val exitCode = runCatching { proc.exitValue() }.getOrDefault(-1)
                    val code = lastClassifiedError.get() ?: TunnelErrorCode.MASTERDNSVPN_PROCESS_FAILED
                    stop()
                    return@withContext Result.failure(
                        ProcessStartError(
                            code,
                            "MasterDnsVPN exited early (code=$exitCode, ${code.label})"
                        )
                    )
                }

                val probe = Socks5Probe.probeHandshake(
                    host = vpnConfig.localSocksHost,
                    port = vpnConfig.localSocksPort,
                    username = if (vpnConfig.socksAuthEnabled) vpnConfig.socksUsername else "",
                    password = if (vpnConfig.socksAuthEnabled) vpnConfig.socksPassword else "",
                    timeoutMs = 500
                )
                if (probe.handshakeOk) {
                    return@withContext Result.success(probe)
                }
                delay(200L)
            }

            val timeoutCode = lastClassifiedError.get() ?: TunnelErrorCode.SOCKS5_UNAVAILABLE
            stop()
            Result.failure(
                ProcessStartError(
                    timeoutCode,
                    "Timed out waiting for MasterDnsVPN SOCKS5 listener on ${vpnConfig.localSocksHost}:${vpnConfig.localSocksPort}"
                )
            )
        } catch (err: Exception) {
            stop()
            Result.failure(
                ProcessStartError(
                    TunnelErrorCode.MASTERDNSVPN_PROCESS_FAILED,
                    err.message ?: "Failed to start MasterDnsVPN"
                )
            )
        }
    }

    fun stop() {
        stoppingIntentionally.set(true)
        val proc = process
        process = null
        if (proc != null) {
            runCatching { proc.destroy() }
            runCatching {
                if (!proc.waitFor(600L, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly()
                    proc.waitFor(500L, TimeUnit.MILLISECONDS)
                }
            }
        }
        runCatching { logThread?.interrupt() }
        runCatching { watcherThread?.interrupt() }
        logThread = null
        watcherThread = null
        startingOrRunning.set(false)
        cleanupRuntimeConfigFiles(context)
    }

    companion object {
        const val CLIENT_BINARY_NAME = "libmasterdnsvpn-client.so"
        val SUPPORTED_ABIS = listOf("arm64-v8a", "armeabi-v7a")

        fun detectPreferredAbi(deviceAbis: Array<String> = Build.SUPPORTED_ABIS ?: emptyArray()): String =
            deviceAbis.firstOrNull { it in SUPPORTED_ABIS } ?: "arm64-v8a"

        fun locateClientBinary(context: Context): File =
            File(context.applicationInfo.nativeLibraryDir, CLIENT_BINARY_NAME)

        fun inspectBinary(context: Context): BinaryStatus {
            val file = locateClientBinary(context)
            val exists = file.exists()
            return BinaryStatus(
                exists = exists,
                executable = exists && file.canExecute(),
                isElfBinary = exists && hasElfMagic(file),
                detectedAbi = detectPreferredAbi(),
                path = file.absolutePath
            )
        }

        fun hasElfMagic(file: File): Boolean = runCatching {
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < 4) return false
                val magic = ByteArray(4)
                raf.readFully(magic)
                magic[0] == 0x7F.toByte() &&
                    magic[1] == 'E'.code.toByte() &&
                    magic[2] == 'L'.code.toByte() &&
                    magic[3] == 'F'.code.toByte()
            }
        }.getOrDefault(false)

        /**
         * Builds the exact verified upstream `masterdnsvpn-client` CLI arguments.
         * Sensitive values (`ENCRYPTION_KEY`, `SOCKS5_PASS`) stay inside the `0600` TOML file.
         */
        fun buildClientArgs(configFilePath: String, resolversFilePath: String): List<String> =
            listOf("-config", configFilePath, "-resolvers", resolversFilePath)

        fun runtimeDir(context: Context): File = File(context.filesDir, "masterdnsvpn")

        fun writeRuntimeConfigFiles(
            context: Context,
            config: MasterDnsConfig,
            vpnConfig: LocalVpnConfig,
            overridePacketDuplication: Int? = null,
            overrideSetupDuplication: Int? = null
        ): Pair<File, File> {
            val dir = runtimeDir(context).apply {
                if (!exists()) check(mkdirs()) { "Could not create MasterDnsVPN runtime directory" }
            }
            val configFile = File(dir, "client_config.toml")
            val resolversFile = File(dir, "client_resolvers.txt")

            writePrivateFile(
                configFile,
                MasterDnsConfigRules.buildClientToml(
                    config = config,
                    vpnConfig = vpnConfig,
                    redactSecrets = false,
                    overridePacketDuplication = overridePacketDuplication,
                    overrideSetupDuplication = overrideSetupDuplication
                )
            )
            writePrivateFile(resolversFile, MasterDnsConfigRules.buildResolversTxt(config))
            return configFile to resolversFile
        }

        fun cleanupRuntimeConfigFiles(context: Context) {
            val dir = runtimeDir(context)
            runCatching { File(dir, "client_config.toml").delete() }
            runCatching { File(dir, "client_resolvers.txt").delete() }
        }

        private fun writePrivateFile(file: File, content: String) {
            file.writeText(content, Charsets.UTF_8)
            file.setReadable(false, false)
            file.setWritable(false, false)
            file.setReadable(true, true)
            file.setWritable(true, true)
        }
    }
}
