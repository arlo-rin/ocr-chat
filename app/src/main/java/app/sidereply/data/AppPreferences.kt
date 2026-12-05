package app.sidereply.data

import android.content.Context
import app.sidereply.ai.AiConfig
import java.io.File

/**
 * User-visible settings. Only the encrypted API key is stored; screenshots are never written
 * to disk — they only pass through memory on their way to the AI endpoint.
 */
class AppPreferences(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val secretStore = SecretStore(
        File(context.applicationContext.noBackupFilesDir, API_KEY_FILE),
    )

    /** Always the DeepSeek Chat Completions endpoint. Other providers are not configurable. */
    var endpoint: String
        get() = DEFAULT_ENDPOINT
        set(@Suppress("UNUSED_PARAMETER") value) {
            prefs.edit().putString(KEY_ENDPOINT, DEFAULT_ENDPOINT).apply()
        }

    /**
     * Drops a previously saved provider. If that endpoint was not DeepSeek, the model
     * name belonged to it as well and is reset to [DEFAULT_MODEL].
     */
    fun migrateToDeepSeek() {
        val stored = prefs.getString(KEY_ENDPOINT, null).orEmpty().trim()
        val host = runCatching { java.net.URI(stored).host }.getOrNull().orEmpty()
        val alreadyDeepSeek = stored.isEmpty() || host.equals("api.deepseek.com", ignoreCase = true)
        if (stored != DEFAULT_ENDPOINT) {
            prefs.edit().putString(KEY_ENDPOINT, DEFAULT_ENDPOINT).apply()
        }
        if (!alreadyDeepSeek || model.isBlank()) {
            model = DEFAULT_MODEL
        }
    }

    var model: String
        get() = prefs.getString(KEY_MODEL, DEFAULT_MODEL).orEmpty().trim()
        set(value) = prefs.edit().putString(KEY_MODEL, value.trim()).apply()

    /** When true, the bubble is also shown outside WeChat (useful for testing). */
    var showInAllApps: Boolean
        get() = prefs.getBoolean(KEY_SHOW_ALL_APPS, false)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_ALL_APPS, value).apply()

    /**
     * When true, the service also probes the globally focused window through root, so
     * 「应用双开 / 应用分身」 copies (which run outside this app's Android user) are seen.
     * Probing only happens on devices that actually have a second Android user.
     */
    var dualAppSupport: Boolean
        get() = prefs.getBoolean(KEY_DUAL_APP_SUPPORT, true)
        set(value) = prefs.edit().putBoolean(KEY_DUAL_APP_SUPPORT, value).apply()

    enum class ThemeMode(val storageValue: Int) {
        SYSTEM(0),
        LIGHT(1),
        DARK(2),
        ;

        companion object {
            fun fromStorage(value: Int): ThemeMode =
                entries.firstOrNull { it.storageValue == value } ?: SYSTEM
        }
    }

    var bubbleY: Int
        get() = prefs.getInt(KEY_BUBBLE_Y, -1)
        set(value) = prefs.edit().putInt(KEY_BUBBLE_Y, value).apply()

    var themeMode: ThemeMode
        get() = ThemeMode.fromStorage(prefs.getInt(KEY_THEME_MODE, ThemeMode.SYSTEM.storageValue))
        set(value) = prefs.edit().putInt(KEY_THEME_MODE, value.storageValue).apply()

    var dynamicColor: Boolean
        get() = prefs.getBoolean(KEY_DYNAMIC_COLOR, true)
        set(value) = prefs.edit().putBoolean(KEY_DYNAMIC_COLOR, value).apply()

    /** When false, the edge gesture and bubble stay off while the service keeps running. */
    var overlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_OVERLAY_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_OVERLAY_ENABLED, value).commit()
        }

    fun apiKey(): String {
        val encrypted = prefs.getString(KEY_API_KEY_CIPHER, null) ?: return ""
        if (encrypted.startsWith(LEGACY_PREFIX)) {
            val legacy = LegacyKeystore.decrypt(encrypted) ?: return ""
            runCatching { saveApiKey(legacy) }
            return legacy
        }
        return secretStore.decrypt(encrypted).orEmpty()
    }

    fun hasStoredApiKey(): Boolean = apiKey().isNotBlank()

    fun saveApiKey(key: String) {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return
        val encrypted = secretStore.encrypt(trimmed)
        val written = prefs.edit().putString(KEY_API_KEY_CIPHER, encrypted).commit()
        if (!written || secretStore.decrypt(encrypted) != trimmed) {
            throw IllegalStateException("API key could not be stored")
        }
    }

    fun clearApiKey() {
        prefs.edit().remove(KEY_API_KEY_CIPHER).commit()
    }

    fun toAiConfig(apiKeyOverride: String? = null): AiConfig = AiConfig(
        endpoint = endpoint,
        model = model,
        apiKey = apiKeyOverride ?: apiKey(),
    )

    companion object {
        const val WECHAT_PACKAGE = "com.tencent.mm"
        const val DEFAULT_ENDPOINT = "https://api.deepseek.com/chat/completions"
        const val DEFAULT_MODEL = "deepseek-flash"

        private const val PREFS_NAME = "side_reply_prefs"
        private const val KEY_ENDPOINT = "endpoint"
        private const val KEY_MODEL = "model"
        private const val KEY_API_KEY_CIPHER = "api_key_cipher"
        private const val API_KEY_FILE = "api_key_aes"
        private const val LEGACY_PREFIX = "v1:"
        private const val KEY_SHOW_ALL_APPS = "show_in_all_apps"
        private const val KEY_DUAL_APP_SUPPORT = "dual_app_support"
        private const val KEY_BUBBLE_Y = "bubble_y"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_DYNAMIC_COLOR = "dynamic_color"
        private const val KEY_OVERLAY_ENABLED = "overlay_enabled"
    }
}
