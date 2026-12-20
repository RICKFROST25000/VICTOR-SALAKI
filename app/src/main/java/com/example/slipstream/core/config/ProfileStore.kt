package com.example.slipstream.core.config

import android.content.Context
import kotlinx.serialization.json.Json

/**
 * Lightweight local persistence for client & server profiles using SharedPreferences.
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

    fun loadServerProfile(): ServerProfile {
        val raw = prefs.getString(KEY_SERVER_PROFILE, null) ?: return ServerProfile()
        return runCatching { json.decodeFromString<ServerProfile>(raw) }
            .getOrDefault(ServerProfile())
    }

    fun saveServerProfile(profile: ServerProfile) {
        val encoded = json.encodeToString(ServerProfile.serializer(), profile)
        prefs.edit().putString(KEY_SERVER_PROFILE, encoded).apply()
    }

    private companion object {
        const val PREFS_NAME = "slipstream_profiles"
        const val KEY_CLIENT_PROFILE = "client_profile_v1"
        const val KEY_SERVER_PROFILE = "server_profile_v1"
    }
}
