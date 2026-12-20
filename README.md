# Slipstream (Android Client)

Strictly **client-side** Kotlin + Jetpack Compose Android application integrating the patched Slipstream Rust client executable, HEV SOCKS5 Tunnel, and Android `VpnService`.

The Slipstream server and SOCKS5 server run on your remote VPS. This Android application **never** builds, packages, or runs `slipstream-server` (`libslipstream-server.so`).

## Architecture

```text
Android applications
  → Android VpnService (HevVpnService)
  → HEV SOCKS5 Tunnel (libhev-socks5-tunnel.so via JNI)
  → Local Slipstream client TCP listener (libslipstream-client.so on 127.0.0.1:10808)
  → Slipstream DNS tunnel
  → Remote VPS slipstream-server
  → Remote SOCKS5 service
  → Internet
```

## What is included

- **Client runtime & HEV VPN integration** (`app/src/main/java/hev/htproxy/TProxyService.java`, `app/src/main/java/com/example/slipstream/vpn/`):
  - `SlipstreamProcessManager`: Launches `libslipstream-client.so` from `nativeLibraryDir` via `ProcessBuilder` (`packaging.jniLibs.useLegacyPackaging = true`), writes pinned leaf PEM certs (`0600`), streams stdout/stderr logs, waits for loopback TCP readiness, and tears down cleanly on stop or unexpected exit.
  - `HevVpnService`: Android `VpnService` with `systemExempted` foreground-service type and `addDisallowedApplication(packageName)` self-UID exclusion.
  - `HevConfigWriter`: Generates `hev-socks5-tunnel.yaml` with `0600` permissions and safe credential quoting.
  - `HevVpnController`: Runtime readiness checks (`libslipstream-client.so` presence/executability, `libhev-socks5-tunnel.so` JNI load guard, loopback port probe, VPN consent, and traffic stats).
- **Separated configuration** (`app/src/main/java/com/example/slipstream/core/config/`):
  - `ClientProfile` (remote VPS DNS-tunnel settings: domain, IPv4/`[IPv6]:port@mtu` resolvers, congestion control, keep-alive, cert pinning, GSO/debug flags).
  - `LocalVpnConfig` (local Android VPN / HEV settings: loopback host/port, UDP mode, explicit VPS UDP-over-TCP confirmation flag, optional SOCKS5 auth).
  - `Sip003Parser` (client-side `SS_PLUGIN_OPTIONS` parser with backslash escaping).
  - `CertPinInspector` (strict single-leaf X.509 PEM validator and SHA-256 fingerprint display).
  - `ResolverPolicyEngine` (composite scoring, Active/Standby/Disabled thresholds, setup duplication rule, and authoritative pacing budget calculator).
- **Pure Kotlin DNS codec & diagnostics** (`app/src/main/java/com/example/slipstream/core/dns/`):
  - `Base32Codec`, `Dotifier`, `DnsNameCodec`, `DnsWireCodec`, `VectorVerifier` (bundled `app/src/main/assets/dns-vectors.json`), and `LiveDnsProbeClient` (real UDP TXT queries).

## Native binaries required (`arm64-v8a`, `armeabi-v7a`)

Only **client-side** native binaries are packaged — do not add `libslipstream-server.so`:

```text
app/src/main/jniLibs/arm64-v8a/libslipstream-client.so
app/src/main/jniLibs/arm64-v8a/libhev-socks5-tunnel.so
app/src/main/jniLibs/armeabi-v7a/libslipstream-client.so
app/src/main/jniLibs/armeabi-v7a/libhev-socks5-tunnel.so
```

- **Slipstream client executable:** `.github/workflows/android-picotls-minimal-build-fixed.yml` (client-only; preserves `Mygod/slipstream-picoquic` and `slipstream_path_mode` / `slipstream_no_ack_delay` checks). Note: when merging this `app/` module back into `RICKFROST25000/slip123`, keep/restore the Rust workspace files (`Cargo.toml`, `crates/`, `scripts/`, `fixtures/`) in the repository root so the GitHub Actions workflow can compile `libslipstream-client.so`.
- **HEV SOCKS5 Tunnel JNI library:** `.github/workflows/hev-android.yml` (`heiher/hev-socks5-tunnel` `2.21.0`).

## Remote VPS & UDP-over-TCP requirement

- Your remote VPS must run `slipstream-server` pointing `--target-address` at a reachable SOCKS5 server.
- Slipstream carries raw TCP streams only. HEV `udp: 'tcp'` mode works **only** if your remote SOCKS5 service supports HEV UDP-over-TCP relay; otherwise treat connections as TCP-only.

## Build & test

- Build debug APK: `./gradlew assembleDebug`
- Run JVM unit tests (includes golden DNS vectors, CLI builder, and config validation): `./gradlew :app:testDebugUnitTest`

## License

Apache-2.0. See `LICENSE`.
