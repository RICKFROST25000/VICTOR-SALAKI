# Slipstream (Android)

Native Kotlin + Jetpack Compose rewrite of the Slipstream DNS-tunnel toolkit and HEV SOCKS5 Tunnel Android integration kit.

## What is included

- **HEV SOCKS5 Tunnel VPN integration** (`app/src/main/java/hev/htproxy/TProxyService.java`, `app/src/main/java/com/example/slipstream/vpn/`):
  - `HevVpnService` (Android `VpnService` with `systemExempted` foreground-service type and self-UID exclusion for loop prevention).
  - `HevConfigWriter` (generates `hev-socks5-tunnel.yaml` with `0600` permissions and credential quoting).
  - `HevVpnController` (VPN permission preparation, start/stop intents, native library load guard, and loopback TCP listener readiness probing).
- **Slipstream DNS codec (pure Kotlin)** (`app/src/main/java/com/example/slipstream/core/dns/`):
  - `Base32Codec`, `Dotifier`, `DnsNameCodec`, `DnsWireCodec` — exact byte-for-byte parity with the Slipstream golden vectors bundled in `app/src/main/assets/dns-vectors.json`.
  - `VectorVerifier` for on-device and JVM verification of `dns-vectors.json`.
  - `LiveDnsProbeClient` for sending real UDP DNS TXT queries over `DatagramSocket`.
- **Configuration, policy, and tooling** (`app/src/main/java/com/example/slipstream/core/config/`):
  - Client & server configuration models, IPv4/`[IPv6]:port@mtu` parser, live client MTU calculator (`floor((240 - domain_len) / 1.6)`), duplicate resolver detection, and CLI command builders.
  - `Sip003Parser` (`SS_LOCAL_*`, `SS_REMOTE_*`, `SS_PLUGIN_OPTIONS` with backslash escaping).
  - `CertPinInspector` (strict single-leaf X.509 PEM validation and SHA-256 fingerprint display).
  - `ResolverPolicyEngine` (composite scoring, Active/Standby/Disabled thresholds, setup duplication rule, and authoritative pacing poll budget calculator).

## Native binaries required for full-device VPN

This repository includes `.github/workflows/hev-android.yml` to compile `libhev-socks5-tunnel.so` (HEV 2.21.0) for `arm64-v8a` and `armeabi-v7a`. Place the compiled `.so` libraries in:

```text
app/src/main/jniLibs/arm64-v8a/libhev-socks5-tunnel.so
app/src/main/jniLibs/armeabi-v7a/libhev-socks5-tunnel.so
```

Note: The app detects whether `libhev-socks5-tunnel.so` and the local Slipstream loopback listener (`127.0.0.1:10808` by default) are present before starting the VPN service.

## Build & test

- Build debug APK: `./gradlew assembleDebug`
- Run JVM unit tests (includes golden DNS vector suite): `./gradlew :app:testDebugUnitTest`

## License

Apache-2.0. See `LICENSE`.
