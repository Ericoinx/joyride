package inc.`fun`.joyride

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Provider credentials are encrypted with a non-exportable Android Keystore key. */
internal data class ProviderConfig(
    val provider: String = "OpenAI",
    val baseUrl: String = "https://api.openai.com/v1",
    val model: String = "gpt-4.1-mini",
    val apiKey: String = ""
)

internal object ProviderConfigStore {
    private const val PREFS = "ai_provider"
    private const val ENTRY = "config"
    private const val ALIAS = "joyride.provider"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
            generateKey()
        }
    }

    fun load(context: Context): ProviderConfig {
        val encoded = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(ENTRY, null)
            ?: return ProviderConfig()
        return runCatching {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            val json = JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
            ProviderConfig(json.getString("provider"), json.getString("baseUrl"),
                json.getString("model"), json.getString("apiKey"))
        }.getOrElse { ProviderConfig() }
    }

    fun loadWithStatus(context: Context): Pair<ProviderConfig, String?> {
        val encoded = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(ENTRY, null)
            ?: return ProviderConfig() to null
        return runCatching {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            val json = JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
            ProviderConfig(
                json.getString("provider"),
                json.getString("baseUrl"),
                json.getString("model"),
                json.getString("apiKey")
            ) to null
        }.getOrElse { err ->
            ProviderConfig() to (err.message ?: "Saved provider settings could not be decrypted.")
        }
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(ENTRY).apply()
        runCatching {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS)
        }
    }

    fun save(context: Context, config: ProviderConfig) {
        val json = JSONObject().put("provider", config.provider).put("baseUrl", config.baseUrl)
            .put("model", config.model).put("apiKey", config.apiKey)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.iv + cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(ENTRY, Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit())
    }
}

/** Small provider-specific model discovery adapter. It never logs or returns credentials. */
internal object ProviderModels {
    fun discover(config: ProviderConfig): List<String> {
        require(config.apiKey.isNotBlank()) { "Enter an API key first." }
        val root = config.baseUrl.trim().trimEnd('/')
        require(isAllowedBaseUrl(root)) { "Provider URL must use HTTPS (or HTTP only for localhost/LAN)." }
        val provider = config.provider
        val url = "$root/models"
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 10000
            connection.readTimeout = 15000
            connection.setRequestProperty("Accept", "application/json")
            when (provider) {
                "Gemini" -> connection.setRequestProperty("x-goog-api-key", config.apiKey)
                "Anthropic" -> {
                    connection.setRequestProperty("x-api-key", config.apiKey)
                    connection.setRequestProperty("anthropic-version", "2023-06-01")
                }
                else -> connection.setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            }
            val status = connection.responseCode
            if (status !in 200..299) throw IllegalStateException("Provider returned HTTP $status.")
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val values = when (provider) {
                "Gemini" -> json.optJSONArray("models")
                else -> json.optJSONArray("data")
            } ?: return emptyList()
            return buildList {
                for (i in 0 until values.length()) {
                    val item = values.optJSONObject(i) ?: continue
                    val name = if (provider == "Gemini") item.optString("name")
                        .removePrefix("models/") else item.optString("id")
                    if (name.isNotBlank()) add(name)
                }
            }.distinct().sorted()
        } finally {
            connection.disconnect()
        }
    }

    fun isAllowedBaseUrl(url: String): Boolean {
        val clean = url.trim().trimEnd('/')
        if (clean.startsWith("https://")) return true
        if (!clean.startsWith("http://")) return false
        val host = runCatching { URL(clean).host.lowercase() }.getOrElse { return false }
        if (host == "localhost" || host == "127.0.0.1" || host == "::1") return true
        if (host.startsWith("10.") || host.startsWith("192.168.")) return true
        val parts = host.split('.')
        if (parts.size == 4 && parts[0] == "172") {
            val second = parts[1].toIntOrNull() ?: return false
            return second in 16..31
        }
        return false
    }

    @Suppress("unused")
    private fun enc(value: String) = URLEncoder.encode(value, Charsets.UTF_8.name())
}
