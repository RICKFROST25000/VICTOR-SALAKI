package com.example.slipstream.core.config

import android.content.Context
import kotlinx.serialization.json.Json

/**
 * Persists MasterDnsConfig separately from LocalVpnConfig (HEV/VpnService).
 * Sensitive encryption keys are kept only inside app-private storage (allowBackup=false).
 */
class ProfileStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun loadMasterDnsConfig(): MasterDnsConfig {
        val raw = prefs.getString(KEY_MASTERDNS_CONFIG, null) ?: return MasterDnsConfig()
        return runCatching { json.decodeFromString<MasterDnsConfig>(raw) }
            .getOrDefault(MasterDnsConfig())
    }

    fun saveMasterDnsConfig(config: MasterDnsConfig) {
        val encoded = json.encodeToString(MasterDnsConfig.serializer(), config)
        prefs.edit().putString(KEY_MASTERDNS_CONFIG, encoded).apply()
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

    private companion object {
        const val PREFS_NAME = "masterdnsvpn_profiles"
        const val KEY_MASTERDNS_CONFIG = "masterdns_config_v1"
        const val KEY_LOCAL_VPN_CONFIG = "local_vpn_config_v2"
    }
}
