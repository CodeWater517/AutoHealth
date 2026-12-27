package dev.autohealth.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Streaming
import retrofit2.http.Url
import java.io.IOException
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal fun normalizeOrigin(input: String): String {
    val url = input.trim().toHttpUrl()
    require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
        url.encodedPath == "/" && url.query == null && url.fragment == null)
    return url.toString().removeSuffix("/")
}

private interface Endpoints {
    @GET @Streaming
    suspend fun get(@Url url: String, @Header("Authorization") token: String): Response<ResponseBody>

    @POST @Streaming
    suspend fun post(@Url url: String, @Header("Authorization") token: String?, @Body body: RequestBody): Response<ResponseBody>
}

private object TokenCipher {
    private const val alias = "health-session-v1"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(alias, null) as SecretKey? ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    fun encrypt(tokens: JSONObject, origin: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(origin.toByteArray())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(tokens.toString().toByteArray()), Base64.NO_WRAP)
    }

    fun decrypt(blob: String, origin: String): JSONObject {
        val bytes = Base64.decode(blob, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(origin.toByteArray())
        return JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
    }
}

internal val Context.healthPreferences by preferencesDataStore(name = "health")
internal class ApiError(val code: Int, val historyChanged: Boolean = false) : IOException("HTTP $code")
internal data class Account(val origin: String = "", val user: String = "", val loggedIn: Boolean = false, val onboarding: Boolean = false)

internal class HealthApi(context: Context) {
    private val preferences = context.healthPreferences
    private val host = stringPreferencesKey("server")
    private val username = stringPreferencesKey("username")
    private val encrypted = stringPreferencesKey("session")
    private val lock = Mutex()
    private val onboarding = booleanPreferencesKey("onboarding")
    val account = preferences.data.map {
        Account(it[host].orEmpty(), it[username].orEmpty(), it[encrypted] != null, it[onboarding] == true)
    }
    suspend fun finishSetup() { preferences.edit { it.remove(onboarding) } }
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .readTimeout(90, TimeUnit.SECONDS).build()
    private val retrofit = Retrofit.Builder().baseUrl("https://localhost/").client(http).build().create(Endpoints::class.java)

    private fun JSONObject.body() = toString().toRequestBody("application/json".toMediaType())

    private fun Response<ResponseBody>.checked(): ResponseBody {
        if (!isSuccessful) {
            val changed = errorBody()?.use { error ->
                code() == 409 && runCatching {
                    JSONObject(error.string()).optString("detail") == "Sync history changed"
                }.getOrDefault(false)
            } ?: false
            throw ApiError(code(), changed)
        }
        if (code() == 204) return ByteArray(0).toResponseBody()
        return body() ?: throw IOException("缺少响应")
    }

    private suspend fun authorize(origin: String, user: String, action: String, credentials: JSONObject): JSONObject {
        val tokens = retrofit.post("$origin/api/v1/auth/$action", null, credentials.body()).checked().use { JSONObject(it.string()) }
        require(tokens.getString("access_token").isNotBlank() && tokens.getString("refresh_token").isNotBlank())
        val cipher = TokenCipher.encrypt(tokens, origin)
        preferences.edit {
            it[host] = origin
            it[username] = user
            it[encrypted] = cipher
            if (action == "register") it[onboarding] = true
        }
        return tokens
    }

    suspend fun login(server: String, user: String, password: String, invitation: String? = null) = withContext(Dispatchers.IO) {
        lock.withLock {
            val origin = normalizeOrigin(server)
            val old = account.first()
            // This single-user database stays bound to its original server even after logout.
            require(old.origin.isBlank() || old.origin == origin && old.user == user)
            require(invitation == null || old.origin.isBlank())
            val credentials = JSONObject().put("username", user).put("password", password)
            if (invitation != null) credentials.put("invitation", invitation)
            authorize(origin, user, if (invitation == null) "login" else "register", credentials)
            Unit
        }
    }

    private suspend fun open(path: String, data: JSONObject?): ResponseBody {
        require(path.matches(Regex("[a-zA-Z0-9_/-]+")) && !path.startsWith("/"))
        val prefs = preferences.data.first()
        val origin = prefs[host] ?: throw ApiError(401)
        val blob = prefs[encrypted] ?: throw ApiError(401)
        val tokens = try { TokenCipher.decrypt(blob, origin) } catch (_: java.security.GeneralSecurityException) {
            preferences.edit { it.remove(encrypted) }
            throw ApiError(401)
        }
        suspend fun send(session: JSONObject): Response<ResponseBody> {
            val auth = "Bearer " + session.getString("access_token")
            val url = "$origin/api/v1/$path"
            return when {
                path == "auth/logout" -> retrofit.post(url, auth, ByteArray(0).toRequestBody())
                data != null -> retrofit.post(url, auth, data.body())
                else -> retrofit.get(url, auth)
            }
        }
        val first = send(tokens)
        if (first.code() != 401) return first.checked()
        first.errorBody()?.close()
        try {
            val refreshed = authorize(origin, prefs[username].orEmpty(), "refresh",
                JSONObject().put("refresh_token", tokens.getString("refresh_token")))
            return send(refreshed).checked()
        } catch (e: ApiError) {
            if (e.code == 401) preferences.edit { it.remove(encrypted) }
            throw e
        }
    }

    suspend fun logout(): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                open("auth/logout", null).close()
                true
            } catch (_: IOException) {
                false
            } finally {
                preferences.edit { it.remove(encrypted) }
            }
        }
    }

    suspend fun request(path: String, data: JSONObject?) = withContext(Dispatchers.IO) {
        lock.withLock { open(path, data) }.use { JSONObject(it.string()) }
    }

    suspend fun stream(path: String, data: JSONObject, onDelta: (String) -> Unit): JSONObject = withContext(Dispatchers.IO) {
        lock.withLock { open(path, data) }.use { body ->
            val source = body.source()
            while (true) {
                val line = source.readUtf8Line() ?: throw IOException("回复中断")
                if (!line.startsWith("data:")) continue
                val event = JSONObject(line.removePrefix("data:").trim())
                if (event.has("error")) throw IOException("服务暂不可用")
                if (event.has("delta")) onDelta(event.getString("delta"))
                if (event.has("result")) return@withContext event.getJSONObject("result")
            }
            @Suppress("UNREACHABLE_CODE")
            throw IOException()
        }
    }
}
