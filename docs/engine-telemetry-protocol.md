# MasterDnsVPN Engine Telemetry NDJSON Contract

The Android client (`EngineEventParser`) accepts newline-delimited JSON (NDJSON) frames emitted by `masterdnsvpn-client` on stdout while continuing to treat plain-text lines as ordinary logs (with secret redaction).

Sensitive values (`ENCRYPTION_KEY`, `SOCKS5_PASS`) must **never** be included in any frame.

## Supported Event Types

1. **Error classification (`"type": "error"`):**
```json
{
  "type": "error",
  "code": "ENCRYPTION_MISMATCH",
  "severity": "CRITICAL",
  "message": "Packet authentication tag mismatch",
  "recommended_action": "Match DATA_ENCRYPTION_METHOD and ENCRYPTION_KEY with the VPS.",
  "profile_id": "high_speed",
  "timestamp_ms": 1730000000000
}
```
Supported `code` values: `DNS_FAILURE`, `ENCRYPTION_MISMATCH`, `SESSION_TIMEOUT`, `NETWORK_CHANGED`, `RESOLVER_UNAVAILABLE`, `SOCKS5_FAILURE`, `TUNNEL_PROCESS_FAILURE`.
Supported `severity` values: `INFO`, `WARNING`, `ERROR`, `CRITICAL`.

2. **Server duplication negotiation (`"type": "negotiation"`):**
```json
{
  "type": "negotiation",
  "server_max_packet_duplication": 2,
  "server_max_setup_duplication": 4,
  "upload_mtu": 130,
  "download_mtu": 220,
  "supports_live_duplication_update": false,
  "timestamp_ms": 1730000000000
}
```
Client duplication (`PACKET_DUPLICATION_COUNT` / `SETUP_PACKET_DUPLICATION_COUNT`, initial default `4` / `4` for all three profiles: `balanced`, `high_speed`, `high_reliability`) is distinct from server-side `PACKET_BLOCK_CONTROL_DUPLICATION`.

3. **Session telemetry (`"type": "stats"`):**
```json
{
  "type": "stats",
  "upload_bps": 48000,
  "download_bps": 192000,
  "total_upload_bytes": 102400,
  "total_download_bytes": 512000,
  "original_packets": 120,
  "transmitted_copies": 480,
  "retransmissions": 4,
  "avg_latency_ms": 68.4,
  "p50_latency_ms": 62.0,
  "p95_latency_ms": 118.0,
  "packet_loss_ratio": 0.03,
  "healthy_resolvers": 2,
  "total_resolvers": 2,
  "failed_resolvers": 0,
  "active_resolver": "1.1.1.1:53",
  "timestamp_ms": 1730000000000
}
```

4. **Per-resolver health (`"type": "resolver_health"`):**
```json
{
  "type": "resolver_health",
  "resolver": "1.1.1.1:53",
  "dns_available": true,
  "dns_success_rate": 1.0,
  "tunnel_init_success_rate": 1.0,
  "tunnel_session_ok": true,
  "traffic_forwarding_ok": true,
  "avg_rtt_ms": 54.2,
  "packet_loss_ratio": 0.02,
  "retransmissions": 1,
  "upload_bps": 45000,
  "download_bps": 180000,
  "upload_mtu": 130,
  "download_mtu": 220,
  "recovery_time_ms": 0,
  "timestamp_ms": 1730000000000
}
```
