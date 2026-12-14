package com.example.data

import com.example.domain.ApiKeyEntry
import com.example.domain.AppConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

class ConfigStore(private val configDir: File) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    private val lock = Any()
    private val secureRandom = SecureRandom()

    private fun ensureDir(): File {
        if (!configDir.exists()) configDir.mkdirs()
        return configDir
    }

    fun getConfig(): AppConfig = synchronized(lock) {
        val dir = ensureDir()
        val file = File(dir, "config.json")
        if (file.exists()) {
            try {
                return json.decodeFromString<AppConfig>(file.readText())
            } catch (_: Exception) {
                // Fall back to defaults
            }
        }
        val defaults = AppConfig()
        saveConfig(defaults)
        defaults
    }

    fun saveConfig(config: AppConfig) = synchronized(lock) {
        val dir = ensureDir()
        val file = File(dir, "config.json")
        file.writeText(json.encodeToString(config))
    }

    fun hashApiKey(rawKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(rawKey.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun getApiKeys(): Map<String, ApiKeyEntry> = synchronized(lock) {
        val dir = ensureDir()
        val file = File(dir, "keys.json")
        if (!file.exists()) return emptyMap()
        return try {
            val content = file.readText().trim()
            if (content.isEmpty()) emptyMap()
            else json.decodeFromString<Map<String, ApiKeyEntry>>(content)
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun generateNewApiKey(): String = synchronized(lock) {
        val rawKey = "osms_${generateToken(43)}"
        val hash = hashApiKey(rawKey)
        val keys = mapOf(hash to ApiKeyEntry())
        val dir = ensureDir()
        val file = File(dir, "keys.json")
        file.writeText(json.encodeToString(keys))
        rawKey
    }

    fun isValidKey(rawKey: String): Boolean {
        if (rawKey.isBlank()) return false
        val keys = getApiKeys()
        return keys.containsKey(hashApiKey(rawKey))
    }

    fun hasAnyKey(): Boolean = getApiKeys().isNotEmpty()

    private fun generateToken(length: Int): String {
        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_"
        return buildString(length) {
            repeat(length) {
                append(chars[secureRandom.nextInt(chars.length)])
            }
        }
    }
}
