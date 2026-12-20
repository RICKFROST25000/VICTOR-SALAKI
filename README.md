# MasterDnsVPN (Android Client)

Strictly **client-side** Kotlin + Jetpack Compose Android application integrating the **MasterDnsVPN** client executable, **HEV SOCKS5 Tunnel**, and Android `VpnService`.

The MasterDnsVPN server and SOCKS5 exit run on your remote VPS. This application does **not** package or run any server binary.

## Client Connection Architecture

```text
Android applications
  → Android VpnService (tun0, loop protection via addDisallowedApplication)
  → HEV SOCKS5 Tunnel (libhev-socks5-tunnel.so via official JNI contract)
  → Local MasterDnsVPN SOCKS5 listener (libmasterdnsvpn-client.so on 127.0.0.1:18000)
  → DNS tunnel (configured DOMAINS + client_resolvers.txt)
  → Remote VPS MasterDnsVPN server
  → Internet
```

## Key Components

- **Native process orchestration (`app/src/main/java/com/example/slipstream/vpn/`):**
  - `MasterDnsVPNProcessManager`: Detects device ABI (`arm64-v8a` / `armeabi-v7a`), validates ELF magic and executable permissions, writes `0600` `client_config.toml` and `client_resolvers.txt` (removed on stop/crash), launches `libmasterdnsvpn-client.so -config <path> -resolvers <path>` via `ProcessBuilder` (`jniLibs.useLegacyPackaging = true`, **never** `System.loadLibrary`), redacts secrets from all logs, and classifies runtime errors.
  - `Socks5Probe`: Performs real RFC 1928 + RFC 1929 SOCKS5 loopback handshake/auth verification before and after TUN activation.
  - `HevConfigWriter`: Generates `hev-socks5-tunnel.yaml` targeting loopback `127.0.0.1:18000`.
  - `HevVpnService` & `HevVpnController`: Orchestrates `VpnService`, loop prevention (`addDisallowedApplication(packageName)`), HEV `TProxyStartService` / `TProxyStopService` JNI calls, duplicate-session guard, and verified startup/shutdown transitions.
- **Configuration & diagnostics (`app/src/main/java/com/example/slipstream/core/`):**
  - `MasterDnsConfigRules` & `ProfileStore`: Separate MasterDnsVPN client config (`DOMAINS`, `DATA_ENCRYPTION_METHOD`, `ENCRYPTION_KEY`, `UPLOAD_COMPRESSION_TYPE`, `DOWNLOAD_COMPRESSION_TYPE`, `RESOLVER_BALANCING_STRATEGY`, `LOG_LEVEL`, resolvers) from local Android VPN settings (`127.0.0.1:18000`, `SOCKS5_AUTH`, HEV UDP mode).
  - `TunnelErrorCode`: Distinct error codes (`DNS_FAILURE`, `ENCRYPTION_MISMATCH`, `SESSION_TIMEOUT`, `NETWORK_CHANGED`, `SOCKS5_UNAVAILABLE`, `HEV_START_FAILED`, `MASTERDNSVPN_PROCESS_FAILED`).
  - `core/dns/`: Golden DNS wire codec, Base32/dotifier tools, and live UDP DNS probe lab.

## Native Binaries & Packaging

Place compiled native binaries in:

```text
app/src/main/jniLibs/arm64-v8a/libmasterdnsvpn-client.so
app/src/main/jniLibs/arm64-v8a/libhev-socks5-tunnel.so
app/src/main/jniLibs/armeabi-v7a/libmasterdnsvpn-client.so
app/src/main/jniLibs/armeabi-v7a/libhev-socks5-tunnel.so
```

- `app/build.gradle.kts` keeps `packaging.jniLibs.useLegacyPackaging = true` so `libmasterdnsvpn-client.so` is extracted with execute permission in `nativeLibraryDir`.
- `.github/workflows/masterdnsvpn-android.yml` builds/stages both `MasterDnsVPN` (`RICKFROST25000/MasterDnsVPN`) and `heiher/hev-socks5-tunnel` (`2.21.0`, NDK `r27c`), verifies ELF headers + ABIs + SHA-256 checksums, runs unit tests, and builds `app/build/outputs/apk/debug/app-debug.apk`. If `RICKFROST25000/MasterDnsVPN` is private, configure a repository secret named `MASTERDNSVPN_REPO_TOKEN`.
- `.github/workflows/hev-android.yml` remains available for standalone HEV library builds.

## Build & Test Commands

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

## Important Limitations & Testing Boundaries

- **UDP Relay:** HEV `udp: 'tcp'` mode works **only** if your remote VPS MasterDnsVPN server supports UDP-over-TCP relay. Do not assume UDP traffic works until tested against your VPS.
- **On-device verification required:** Automated JVM unit tests cover config/TOML generation, CLI arguments, secret redaction, error classification, ABI/ELF checks, DNS golden vectors, and real loopback SOCKS5 handshakes/forwarding. Actual Android `VpnService` consent, `tun0` forwarding, HEV JNI runtime behavior, Wi-Fi ↔ mobile data switching, and remote VPS end-to-end connectivity must be verified on a physical Android device with both native `.so` binaries packaged.
- **Privacy & Security:** `android:allowBackup="false"`, encryption keys and SOCKS5 passwords are never passed on the CLI, redacted in logs and UI previews, and temporary `client_config.toml` / `client_resolvers.txt` files are written with `0600` permissions and deleted when the process stops.
