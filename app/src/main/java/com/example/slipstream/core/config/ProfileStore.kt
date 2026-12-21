package com.example.slipstream.core.config

import android.content.Context
import com.example.slipstream.core.engine.ProfileTelemetrySnapshot
import com.example.slipstream.core.engine.ResolverHealthRecord
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * Pure JSON codec for the exact three independent VPN profiles
 * (`Balanced`, `High Speed`, `High Reliability`, all defaulting to `4/4`),
 * their independent telemetry snapshots, and historical resolver diagnostics.
 */
object ProfileStoreCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val telemetryMapSerializer = MapSerializer(
        String.serializer(),
        ProfileTelemetrySnapshot.serializer()
    )

    private val resolverHistorySerializer = MapSerializer(
        String.serializer(),
        ResolverHealthRecord.serializer()
    )

    fun defaultCatalog(): ProfileCatalog = ProfileCatalog(
        activeProfileId = VpnProfilePreset.DEFAULT.id,
        profiles = MasterDnsConfigRules.defaultProfilesMap()
    )

    fun defaultTelemetryMap(): Map<String, ProfileTelemetrySnapshot> =
        VpnProfilePreset.entries.associate { preset ->
            preset.id to ProfileTelemetrySnapshot(
                profileId = preset.id,
                requestedPacketDuplication = preset.defaultPacketDuplication,
                requestedSetupDuplication = preset.defaultSetupPacketDuplication,
                effectivePacketDuplication = preset.defaultPacketDuplication,
                effectiveSetupDuplication = preset.defaultSetupPacketDuplication
            )
        }

    fun encodeCatalog(catalog: ProfileCatalog): String =
        json.encodeToString(ProfileCatalog.serializer(), catalog.sanitized())

    fun decodeCatalog(raw: String?): ProfileCatalog {
        if (raw.isNullOrBlank()) return defaultCatalog()
        val parsed = runCatching { json.decodeFromString<ProfileCatalog>(raw) }.getOrNull()
            ?: return defaultCatalog()
        return parsed.sanitized()
    }

    /**
     * Safely migrates legacy single-profile (`high_speed_config_v3`) or 6-profile
     * (`masterdns_profile_catalog_v2`) payloads into the strict 3-profile catalog
     * while enforcing `4/4` initial duplication defaults on all three profiles.
     */
    fun migrateLegacySingleConfig(raw: String?): ProfileCatalog? {
        if (raw.isNullOrBlank()) return null
        val decoded = runCatching { json.decodeFromString<MasterDnsConfig>(raw) }.getOrNull() ?: return null
        val baseProfiles = VpnProfilePreset.entries.associate { preset ->
            preset.id to decoded.copy(
                profileId = preset.id,
                profileName = preset.displayName,
                packetDuplicationCount = MasterDnsConfigRules.DEFAULT_PACKET_DUPLICATION,
                setupPacketDuplicationCount = MasterDnsConfigRules.DEFAULT_SETUP_PACKET_DUPLICATION
            )
        }
        return ProfileCatalog(
            activeProfileId = VpnProfilePreset.DEFAULT.id,
            profiles = baseProfiles
        )
    }

    fun migrateLegacySixProfileCatalog(rawCatalog: String?): ProfileCatalog? {
        if (rawCatalog.isNullOrBlank()) return null
        val root = runCatching { json.parseToJsonElement(rawCatalog).jsonObject }.getOrNull() ?: return null
        val rawProfiles = runCatching { root["profiles"]?.jsonObject }.getOrNull() ?: return null
        val rawActiveId = runCatching { root["activePresetId"]?.toString()?.trim('"') }.getOrNull()
        val activePreset = VpnProfilePreset.fromIdOrDefault(rawActiveId)
        val migrated = VpnProfilePreset.entries.associate { preset ->
            val entry = rawProfiles[preset.id]
            val parsed = entry?.let {
                runCatching { json.decodeFromString<MasterDnsConfig>(it.toString()) }.getOrNull()
            }
            val cfg = (parsed ?: MasterDnsConfigRules.defaultConfigFor(preset)).copy(
                profileId = preset.id,
                profileName = preset.displayName,
                packetDuplicationCount = MasterDnsConfigRules.DEFAULT_PACKET_DUPLICATION,
                setupPacketDuplicationCount = MasterDnsConfigRules.DEFAULT_SETUP_PACKET_DUPLICATION
            )
            preset.id to cfg
        }
        return ProfileCatalog(activeProfileId = activePreset.id, profiles = migrated)
    }

    fun encodeTelemetryMap(map: Map<String, ProfileTelemetrySnapshot>): String =
        json.encodeToString(telemetryMapSerializer, sanitizeTelemetryMap(map))

    fun decodeTelemetryMap(raw: String?): Map<String, ProfileTelemetrySnapshot> {
        if (raw.isNullOrBlank()) return defaultTelemetryMap()
        val parsed = runCatching { json.decodeFromString(telemetryMapSerializer, raw) }.getOrNull()
            ?: return defaultTelemetryMap()
        return sanitizeTelemetryMap(parsed)
    }

    fun sanitizeTelemetryMap(map: Map<String, ProfileTelemetrySnapshot>): Map<String, ProfileTelemetrySnapshot> =
        VpnProfilePreset.entries.associate { preset ->
            val existing = map[preset.id]
            preset.id to (existing?.copy(profileId = preset.id) ?: ProfileTelemetrySnapshot(
                profileId = preset.id,
                requestedPacketDuplication = preset.defaultPacketDuplication,
                requestedSetupDuplication = preset.defaultSetupPacketDuplication,
                effectivePacketDuplication = preset.defaultPacketDuplication,
                effectiveSetupDuplication = preset.defaultSetupPacketDuplication
            ))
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
 * Persists the exact three independent MasterDnsVPN profiles, their independent telemetry maps,
 * historical resolver diagnostics, and separate LocalVpnConfig (HEV/VpnService).
 */
class ProfileStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun loadCatalog(): ProfileCatalog {
        val raw = prefs.getString(KEY_THREE_PROFILE_CATALOG, null)
        if (!raw.isNullOrBlank()) {
            return ProfileStoreCodec.decodeCatalog(raw)
        }
        val migrated = ProfileStoreCodec.migrateLegacySingleConfig(prefs.getString(KEY_LEGACY_HIGH_SPEED, null))
            ?: ProfileStoreCodec.migrateLegacySixProfileCatalog(prefs.getString(KEY_LEGACY_SIX_CATALOG, null))
            ?: ProfileStoreCodec.migrateLegacySingleConfig(prefs.getString(KEY_LEGACY_SINGLE_CONFIG, null))
            ?: ProfileStoreCodec.defaultCatalog()
        saveCatalog(migrated)
        return migrated
    }

    fun saveCatalog(catalog: ProfileCatalog) {
        prefs.edit().putString(KEY_THREE_PROFILE_CATALOG, ProfileStoreCodec.encodeCatalog(catalog)).apply()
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

    fun loadTelemetryMap(): Map<String, ProfileTelemetrySnapshot> =
        ProfileStoreCodec.decodeTelemetryMap(prefs.getString(KEY_THREE_PROFILE_TELEMETRY, null))

    fun saveTelemetryMap(map: Map<String, ProfileTelemetrySnapshot>) {
        prefs.edit().putString(KEY_THREE_PROFILE_TELEMETRY, ProfileStoreCodec.encodeTelemetryMap(map)).apply()
    }

    fun loadResolverHistory(): Map<String, ResolverHealthRecord> =
        ProfileStoreCodec.decodeResolverHistory(prefs.getString(KEY_RESOLVER_HISTORY, null))

    fun saveResolverHistory(map: Map<String, ResolverHealthRecord>) {
        prefs.edit().putString(KEY_RESOLVER_HISTORY, ProfileStoreCodec.encodeResolverHistory(map)).apply()
    }

    private companion object {
        const val PREFS_NAME = "masterdnsvpn_profiles"
        const val KEY_THREE_PROFILE_CATALOG = "three_profile_catalog_v4"
        const val KEY_LEGACY_HIGH_SPEED = "high_speed_config_v3"
        const val KEY_LEGACY_SIX_CATALOG = "masterdns_profile_catalog_v2"
        const val KEY_LEGACY_SINGLE_CONFIG = "masterdns_config_v1"
        const val KEY_LOCAL_VPN_CONFIG = "local_vpn_config_v2"
        const val KEY_THREE_PROFILE_TELEMETRY = "three_profile_telemetry_v4"
        const val KEY_RESOLVER_HISTORY = "resolver_history_v1"
    }
}
