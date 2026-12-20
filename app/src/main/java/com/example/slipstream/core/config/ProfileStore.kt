package com.example.slipstream.core.config

import android.content.Context
import kotlinx.serialization.json.Json

/**
 * Persists remote VPS ClientProfile separately from LocalVpnConfig (HEV/VpnService).
 */
class ProfileStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun loadClientProfile(): ClientProfile {
        val raw = prefs.getString(KEY_CLIENT_PROFILE, null) ?: return ClientProfile()
        return runCatching { json.decodeFromString<ClientProfile>(raw) }
            .getOrDefault(ClientProfile())
    }

    fun saveClientProfile(profile: ClientProfile) {
        val encoded = json.encodeToString(ClientProfile.serializer(), profile)
        prefs.edit().putString(KEY_CLIENT_PROFILE, encoded).apply()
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
        const val PREFS_NAME = "slipstream_client_profiles"
        const val KEY_CLIENT_PROFILE = "client_profile_v2"
        const val KEY_LOCAL_VPN_CONFIG = "local_vpn_config_v1"
    }
}
