package br.local.central

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.UUID
import org.json.JSONObject

/** Signs with a P-256 key and returns the ASN.1 signature produced by the platform. */
internal interface WorkSigner {
    val public: ECPublicKey
    fun sign(bytes: ByteArray): ByteArray
}

private fun ByteArray.url() = Base64.getUrlEncoder().withoutPadding().encodeToString(this)
private fun String.sha256() = MessageDigest.getInstance("SHA-256").digest(toByteArray())

private fun BigInteger.fixed(size: Int): ByteArray {
    val bytes = toByteArray().dropWhile { it == 0.toByte() }
    require(bytes.size <= size)
    return ByteArray(size - bytes.size) + bytes
}

/** JOSE uses the two fixed-width integers instead of the ASN.1 sequence. */
internal fun rawSignature(der: ByteArray): ByteArray {
    require(der.size > 8 && der[0] == 0x30.toByte() && der[1] >= 0)
    var at = 2
    fun next(): ByteArray {
        require(der[at] == 0x02.toByte())
        val size = der[at + 1].toInt()
        val value = BigInteger(1, der.copyOfRange(at + 2, at + 2 + size))
        at += 2 + size
        return value.fixed(32)
    }
    return next() + next()
}

/** DPoP proof (RFC 9449). It ties a token to the key that stays inside this phone. */
internal fun WorkSigner.proof(method: String, url: String, token: String? = null,
    now: Long = System.currentTimeMillis()): String {
    val point = public.w
    val header = JSONObject().put("typ", "dpop+jwt").put("alg", "ES256").put("jwk", JSONObject()
        .put("kty", "EC").put("crv", "P-256")
        .put("x", point.affineX.fixed(32).url()).put("y", point.affineY.fixed(32).url()))
    val body = JSONObject().put("htm", method).put("htu", url.substringBefore('?').substringBefore('#'))
        .put("jti", UUID.randomUUID().toString()).put("iat", now / 1000)
    if (token != null) body.put("ath", token.sha256().url())
    val content = "${header.toString().toByteArray().url()}.${body.toString().toByteArray().url()}"
    return "$content.${rawSignature(sign(content.toByteArray())).url()}"
}

/** The private key is not exportable. Disconnecting deletes it, so a copied token is useless. */
internal class WorkKey : WorkSigner {
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    init {
        if (!store.containsAlias(ALIAS)) KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
            initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256).build())
            generateKeyPair()
        }
    }

    override val public = store.getCertificate(ALIAS).publicKey as ECPublicKey
    private val private = store.getKey(ALIAS, null) as PrivateKey

    override fun sign(bytes: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(private)
        update(bytes)
        sign()
    }

    fun delete() = store.deleteEntry(ALIAS)

    private companion object { const val ALIAS = "central-t3" }
}

internal data class WorkLink(val origin: String, val name: String)
internal class WorkToken(val value: String, val expiresAt: Long)

/** Kept apart from the bridge pairing so neither connection erases the other. */
internal class WorkStore(context: Context, private val settings: Settings) {
    private val preferences = context.getSharedPreferences("work_t3", Context.MODE_PRIVATE)

    val link: WorkLink? get() {
        val origin = preferences.getString("origin", null) ?: return null
        if (!preferences.contains("token")) return null
        return WorkLink(origin, preferences.getString("name", null) ?: origin.substringAfter("://"))
    }

    var token: WorkToken?
        get() = preferences.getString("token", null)?.let(settings::unseal)
            ?.let { WorkToken(it, preferences.getLong("expires", 0L)) }
        set(value) = preferences.edit(commit = true) {
            if (value == null) remove("token").remove("expires")
            else putString("token", settings.seal(value.value)).putLong("expires", value.expiresAt)
        }

    fun save(link: WorkLink, token: WorkToken) {
        preferences.edit(commit = true) { clear().putString("origin", link.origin).putString("name", link.name) }
        this.token = token
    }

    fun clear() = preferences.edit(commit = true) { clear() }
}
