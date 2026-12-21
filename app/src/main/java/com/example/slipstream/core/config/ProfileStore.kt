package com.example.slipstream.core.config

import android.content.Context
import com.example.slipstream.core.engine.ProfileTelemetrySnapshot
import com.example.slipstream.core.engine.ResolverHealthRecord
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * Pure JSON codec for the single **High Speed** profile (`PACKET_DUPLICATION_COUNT = 1`,
 * `SETUP_PACKET_DUPLICATION_COUNT = 2`), its telemetry snapshot, and resolver history.
 */
object ProfileStoreCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val resolverHistorySerializer = MapSerializer(
        String.serializer(),
        ResolverHealthRecord.serializer()
    )

    fun defaultTelemetry(): ProfileTelemetrySnapshot = ProfileTelemetrySnapshot(
        profileId = MasterDnsConfigRules.HIGH_SPEED_PROFILE_ID,
        requestedPacketDuplication = MasterDnsConfigRules.HIGH_SPEED_PACKET_DUPLICATION,
        requestedSetupDuplication = MasterDnsConfigRules.HIGH_SPEED_SETUP_DUPLICATION,
        effectivePacketDuplication = MasterDnsConfigRules.HIGH_SPEED_PACKET_DUPLICATION,
        effectiveSetupDuplication = MasterDnsConfigRules.HIGH_SPEED_SETUP_DUPLICATION
    )

    fun encodeConfig(config: MasterDnsConfig): String =
        json.encodeToString(MasterDnsConfig.serializer(), enforceHighSpeedIdentity(config))

    fun decodeConfig(raw: String?): MasterDnsConfig {
        if (raw.isNullOrBlank()) return MasterDnsConfigRules.highSpeedConfig()
        val parsed = runCatching { json.decodeFromString<MasterDnsConfig>(raw) }.getOrNull()
            ?: return MasterDnsConfigRules.highSpeedConfig()
        return enforceHighSpeedIdentity(parsed)
    }

    /**
     * Migrates any legacy multi-profile `masterdns_profile_catalog_v2` payload by preserving
     * domains/resolvers/encryption from `high_speed` (or the previous active profile) while
     * locking profile identity and duplication defaults to **High Speed (1 / 2)**.
     */
    fun migrateLegacyCatalog(rawCatalog: String?): MasterDnsConfig? {
        if (rawCatalog.isNullOrBlank()) return null
        val root = runCatching { json.parseToJsonElement(rawCatalog).jsonObject }.getOrNull() ?: return null
        val profiles = runCatching { root["profiles"]?.jsonObject }.getOrNull() ?: return null
        val activeId = runCatching { root["activePresetId"]?.toString()?.trim('"') }.getOrNull()
        val chosen = profiles[MasterDnsConfigRules.HIGH_SPEED_PROFILE_ID]
            ?: activeId?.let { profiles[it] }
            ?: profiles.values.firstOrNull()
            ?: return null
        val decoded = runCatching { json.decodeFromString<MasterDnsConfig>(chosen.toString()) }.getOrNull()
            ?: return null
        return enforceHighSpeedIdentity(decoded)
    }

    fun enforceHighSpeedIdentity(config: MasterDnsConfig): MasterDnsConfig = config.copy(
        profileName = MasterDnsConfigRules.HIGH_SPEED_PROFILE_NAME,
        packetDuplicationCount = MasterDnsConfigRules.HIGH_SPEED_PACKET_DUPLICATION,
        setupPacketDuplicationCount = MasterDnsConfigRules.HIGH_SPEED_SETUP_DUPLICATION
    )

    fun encodeTelemetry(snapshot: ProfileTelemetrySnapshot): String =
        json.encodeToString(
            ProfileTelemetrySnapshot.serializer(),
            snapshot.copy(profileId = MasterDnsConfigRules.HIGH_SPEED_PROFILE_ID)
        )

    fun decodeTelemetry(raw: String?): ProfileTelemetrySnapshot {
        if (raw.isNullOrBlank()) return defaultTelemetry()
        val parsed = runCatching {
            json.decodeFromString(ProfileTelemetrySnapshot.serializer(), raw)
        }.getOrNull() ?: return defaultTelemetry()
        return parsed.copy(profileId = MasterDnsConfigRules.HIGH_SPEED_PROFILE_ID)
    }

    fun encodeResolverHistory(map: Map<String, ResolverHealthRecord>): String =
        json.encodeToString(resolverHistorySerializer, map)

    fun decodeResolverHistory(raw: String?): Map<String, ResolverHealthRecord> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString(resolverHistorySerializer, raw)
        }.getOrDefault(emptyMap())
    }
}

/**
 * Persists the single **High Speed** MasterDnsVPN profile, its telemetry snapshot,
 * historical resolver diagnostics, and separate LocalVpnConfig (HEV/VpnService).
 */
class ProfileStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun loadMasterDnsConfig(): MasterDnsConfig {
        val singleRaw = prefs.getString(KEY_HIGH_SPEED_CONFIG, null)
        if (!singleRaw.isNullOrBlank()) {
            return ProfileStoreCodec.decodeConfig(singleRaw)
        }
        val migrated = ProfileStoreCodec.migrateLegacyCatalog(prefs.getString(KEY_LEGACY_CATALOG, null))
            ?: prefs.getString(KEY_LEGACY_SINGLE_CONFIG, null)?.let { ProfileStoreCodec.decodeConfig(it) }
            ?: MasterDnsConfigRules.highSpeedConfig()
        saveMasterDnsConfig(migrated)
        return migrated
    }

    fun saveMasterDnsConfig(config: MasterDnsConfig) {
        prefs.edit().putString(KEY_HIGH_SPEED_CONFIG, ProfileStoreCodec.encodeConfig(config)).apply()
    }

    fun loadLocalVpnConfig(): LocalVpnConfig {
        val raw = prefs.getString(KEY_LOCAL_VPN_CONFIG, null) ?: return LocalVpnConfig()
        return runCatching { json.decodeFromString<LocalVpnConfig>(raw) }
            .getOrDefault(LocalVpnConfig())
    }

    fun saveLocalVpnConfig(config: LocalVpnConfig) {
        val encoded = json.encodeToString(LocalVpnConfig.serializer(), config)
        prefs.edit().putString(KEY_LOCAL_VPN_CONFIG, encoded).apply()
    }

    fun loadTelemetry(): ProfileTelemetrySnapshot =
        ProfileStoreCodec.decodeTelemetry(prefs.getString(KEY_HIGH_SPEED_TELEMETRY, null))

    fun saveTelemetry(snapshot: ProfileTelemetrySnapshot) {
        prefs.edit().putString(KEY_HIGH_SPEED_TELEMETRY, ProfileStoreCodec.encodeTelemetry(snapshot)).apply()
    }

    fun loadResolverHistory(): Map<String, ResolverHealthRecord> =
        ProfileStoreCodec.decodeResolverHistory(prefs.getString(KEY_RESOLVER_HISTORY, null))

    fun saveResolverHistory(map: Map<String, ResolverHealthRecord>) {
        prefs.edit().putString(KEY_RESOLVER_HISTORY, ProfileStoreCodec.encodeResolverHistory(map)).apply()
    }

    private companion object {
        const val PREFS_NAME = "masterdnsvpn_profiles"
        const val KEY_HIGH_SPEED_CONFIG = "high_speed_config_v3"
        const val KEY_LEGACY_CATALOG = "masterdns_profile_catalog_v2"
        const val KEY_LEGACY_SINGLE_CONFIG = "masterdns_config_v1"
        const val KEY_LOCAL_VPN_CONFIG = "local_vpn_config_v2"
        const val KEY_HIGH_SPEED_TELEMETRY = "high_speed_telemetry_v2"
        const val KEY_RESOLVER_HISTORY = "resolver_history_v1"
    }
}
