package br.local.central

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

data class Paired(val endpoint: Endpoint, val token: String)
data class StoredReply(val itemId: String, val requestId: String)

class Settings(context: Context) {
    private val preferences = context.getSharedPreferences("central", Context.MODE_PRIVATE)
    // Choices about the app itself outlive a pairing.
    private val choices = context.getSharedPreferences("choices", Context.MODE_PRIVATE)

    internal var hiddenServices: Set<AppService>
        get() = choices.getStringSet("hiddenServices", null).orEmpty()
            .mapNotNullTo(mutableSetOf()) { name -> AppService.entries.find { it.name == name } }
        set(value) { choices.edit().putStringSet("hiddenServices", value.mapTo(mutableSetOf()) { it.name }).apply() }

    var lock: Boolean
        get() = choices.getBoolean("lock", false)
        set(value) { check(choices.edit().putBoolean("lock", value).commit()) }

    var enabled: Boolean
        get() = preferences.getBoolean("enabled", false)
        set(value) { check(preferences.edit().putBoolean("enabled", value).commit()) }

    val cursor: Long get() = preferences.getLong("cursor", 0L)
    val hasSynced: Boolean get() = preferences.getBoolean("hasSynced", false)

    var sourceBindings: Map<Source, String>
        get() = preferences.getString("sourceBindings", null)?.let { raw ->
            runCatching {
                val json = JSONObject(raw)
                Source.entries.mapNotNull { source -> json.stringOrNull(source.wire)?.let { source to it } }.toMap()
            }.getOrNull()
        }.orEmpty()
        set(values) {
            val json = JSONObject()
            values.forEach { (source, binding) -> json.put(source.wire, binding) }
            preferences.edit().putString("sourceBindings", json.toString()).apply()
        }

    var savedInboxViews: List<SavedInboxView>
        get() = readSecret("savedInboxViews")?.let { raw ->
            runCatching {
                val values = JSONArray(raw)
                (0 until values.length()).map { index ->
                    val view = values.getJSONObject(index)
                    SavedInboxView(view.getString("name"), InboxFilters.parse(view.getJSONObject("filters")))
                }
            }.getOrNull()
        }.orEmpty()
        set(views) {
            val edit = preferences.edit()
            if (views.isEmpty()) {
                edit.remove("savedInboxViews")
            } else {
                val values = JSONArray()
                views.forEach { view -> values.put(JSONObject().put("name", view.name).put("filters", view.filters.asJson())) }
                edit.putString("savedInboxViews", seal(values.toString()))
            }
            edit.apply()
        }

    fun saveProgress(cursor: Long) {
        preferences.edit().putLong("cursor", cursor).putBoolean("hasSynced", true).apply()
    }

    var pending: StoredReply?
        get() = readSecret("pending")?.let {
            runCatching {
                val json = JSONObject(it)
                StoredReply(json.getString("item"), json.getString("request"))
            }.getOrNull()
        }
        set(value) {
            check(preferences.edit().apply {
                if (value == null) remove("pending") else putString("pending", seal(JSONObject()
                    .put("item", value.itemId)
                    .put("request", value.requestId)
                    .toString()))
            }.commit())
        }

    fun pairing(): Paired? {
        val endpoint = preferences.getString("endpoint", null) ?: return null
        val token = readSecret("token") ?: return null
        return runCatching {
            Paired(Endpoint.parse(endpoint, preferences.getBoolean("tailscale", false)), token)
        }.getOrNull()
    }

    fun savePairing(endpoint: Endpoint, token: String) {
        check(preferences.edit().clear()
            .putString("endpoint", endpoint.url)
            .putBoolean("tailscale", endpoint.tailscale)
            .putString("token", seal(token))
            .commit())
    }

    fun erasePairing() { check(preferences.edit().clear().commit()) }

    var historyId: String?
        get() = preferences.getString("historyId", null)
        set(value) { check(preferences.edit().putString("historyId", value).commit()) }

    internal fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (store.getKey(KEY, null) as? SecretKey) ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"
        ).run {
            init(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        }
    }

    internal fun seal(raw: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return encode(cipher.iv) + "." + encode(cipher.doFinal(raw.toByteArray(Charsets.UTF_8)))
    }

    private fun readSecret(name: String): String? = preferences.getString(name, null)?.let(::unseal)

    internal fun unseal(stored: String): String? = runCatching {
        val (iv, encrypted) = stored.split(".", limit = 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)).toString(Charsets.UTF_8)
    }.getOrNull()

    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)

    companion object {
        private const val KEY = "central-local"
    }
}
