package com.extra.han.astradrives

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class Login(val user: String, val password: String)

internal data class Place(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val path: SharePath,
    val guest: Boolean = true,
    val legacy: Boolean = false,
    val writable: Boolean = false,
    val sealedLogin: String = "",
) {
    init {
        require(name.isNotBlank() && name.length <= 64 && name.none { it.isISOControl() })
        require(!legacy || guest && !writable)
        require(!guest || sealedLogin.isEmpty())
    }
    val access get() = if (legacy) "SMB 1, guest, read only" else
        (if (guest) "Guest" else "Sign-in") + if (writable) ", read and write" else ", read only"
}

internal class Places(context: Context) {
    private val prefs = context.getSharedPreferences("network_places", Context.MODE_PRIVATE)
    private val alias = "astradrives.place.v1"
    fun servers(): List<String> = prefs.getStringSet("servers", emptySet()).orEmpty()
        .filter { SharePath.validHost(it) }.sorted()
    fun setServers(names: List<String>) {
        require(names.size<=24 && names.all { SharePath.validHost(it) })
        check(prefs.edit().putStringSet("servers",names.toSet()).commit())
    }
    private fun key(generate: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        check(generate)
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").run { init(spec); generateKey() }
    }
    private fun aad(place: Place) = (place.id + "\u0000" + place.path.toString() + "\u0000" + place.writable).toByteArray()
    fun remember(place: Place, login: Login): Place {
        require(!place.guest && !place.legacy)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(true))
        c.updateAAD(aad(place))
        val bytes = JSONArray().put(login.user).put(login.password).toString().toByteArray()
        try {
            check(c.iv.size == 12)
            return place.copy(sealedLogin = Base64.encodeToString(c.iv + c.doFinal(bytes), Base64.NO_WRAP))
        } finally { bytes.fill(0) }
    }
    fun unlock(place: Place): Login {
        require(!place.guest && !place.legacy)
        val blob = Base64.decode(place.sealedLogin, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, blob, 0, 12))
        c.updateAAD(aad(place))
        val raw = c.doFinal(blob, 12, blob.size - 12)
        return try {
            val array = JSONArray(String(raw, Charsets.UTF_8))
            Login(array.getString(0), array.getString(1))
        } finally { raw.fill(0) }
    }
    fun all(): List<Place> {
        val array = JSONArray(prefs.getString("items", "[]") ?: "[]")
        return (0 until array.length()).map { i ->
            val json = array.getJSONObject(i)
            Place(json.getString("id"), json.getString("name"), SharePath.parse(json.getString("path")),
                json.getBoolean("guest"), json.optBoolean("legacy"), json.optBoolean("write"), json.optString("secret", ""))
        }
    }
    fun save(places: List<Place>) {
        val array = JSONArray()
        for (p in places) array.put(JSONObject().put("id", p.id).put("name", p.name).put("path", p.path.toString())
            .put("guest", p.guest).put("legacy", p.legacy).put("write", p.writable).put("secret", p.sealedLogin))
        check(prefs.edit().putString("items", array.toString()).commit())
    }
}
