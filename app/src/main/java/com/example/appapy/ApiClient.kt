package com.example.appapy

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

// ---------------------------------------------------------------------------
// Data classes — reflejan la forma de los JSON que devuelve el backend
// ---------------------------------------------------------------------------

@JsonClass(generateAdapter = true)
data class ApiUser(
    val id: String,
    val businessName: String,
    val fullName: String,
    val email: String
)

@JsonClass(generateAdapter = true)
data class ApiSession(
    val accessToken: String,
    val tokenType: String,
    val expiresAt: String,
    val user: ApiUser
)

@JsonClass(generateAdapter = true)
data class ApiCharge(
    val id: String,
    val concept: String,
    val amount: Double?,
    val freeAmount: Boolean,
    val status: String,
    val createdAt: String,
    val expirationSeconds: Int,
    val expiresAt: String?,
    val reference: String,
    val peyQrId: String?,
    val qrString: String?,
    val qrImage: String?,
    val paymentCount: Int,
    val totalReceived: Double
)

@JsonClass(generateAdapter = true)
data class ApiChargeList(
    val items: List<ApiCharge>,
    val total: Long,
    val limit: Int,
    val offset: Int
)

@JsonClass(generateAdapter = true)
data class ApiError(val code: String, val message: String)

@JsonClass(generateAdapter = true)
data class ApiErrorEnvelope(val error: ApiError)

/** Excepción lanzada cuando el servidor devuelve un código de error HTTP. */
class ApiException(val status: Int, val code: String, message: String) : Exception(message)

/** Excepción lanzada cuando no hay red o el servidor no responde. */
class NetworkException(message: String, cause: Throwable? = null) : Exception(message, cause)

// ---------------------------------------------------------------------------
// Cliente HTTP singleton
// ---------------------------------------------------------------------------

object ApiClient {

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    // ------------------------------------------------------------------
    // Almacenamiento seguro del token
    // ------------------------------------------------------------------

    private fun securePrefs(context: Context) = EncryptedSharedPreferences.create(
        context,
        "appapy_secure",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun saveToken(context: Context, token: String, userId: String, businessName: String, fullName: String, email: String) {
        securePrefs(context).edit()
            .putString("token", token)
            .putString("user_id", userId)
            .putString("business_name", businessName)
            .putString("full_name", fullName)
            .putString("email", email)
            .apply()
        // Mantener AppData sincronizado para las Activities que leen businessName / email
        AppData.saveProfile(context, businessName, fullName, email)
    }

    fun token(context: Context): String? = securePrefs(context).getString("token", null)

    fun clearToken(context: Context) {
        securePrefs(context).edit()
            .remove("token")
            .remove("user_id")
            .remove("business_name")
            .remove("full_name")
            .remove("email")
            .apply()
    }

    fun isLoggedIn(context: Context): Boolean = !token(context).isNullOrBlank()

    fun currentBusinessName(context: Context): String =
        securePrefs(context).getString("business_name", null)
            ?: AppData.businessName(context)

    // ------------------------------------------------------------------
    // URL base — dinámica (guardada en prefs) o BuildConfig como fallback
    // ------------------------------------------------------------------

    fun baseUrl(): String {
        // La URL guardada por el usuario tiene prioridad sobre el valor compilado
        val saved = try {
            // Leemos desde prefs normales (no cifradas) porque la URL no es un secreto
            android.preference.PreferenceManager.getDefaultSharedPreferences(null)
            null // placeholder — se llena con contexto en saveServerUrl
        } catch (_: Exception) { null }
        return (saved ?: BuildConfig.PAGO_FACIL_API_BASE_URL).trimEnd('/')
    }

    fun baseUrl(context: Context): String {
        val saved = context.getSharedPreferences("appapy_prefs", android.content.Context.MODE_PRIVATE)
            .getString("server_url", null)
        return (if (!saved.isNullOrBlank()) saved else BuildConfig.PAGO_FACIL_API_BASE_URL).trimEnd('/')
    }

    fun saveServerUrl(context: Context, url: String) {
        val clean = url.trim().trimEnd('/')
        context.getSharedPreferences("appapy_prefs", android.content.Context.MODE_PRIVATE)
            .edit().putString("server_url", clean).apply()
    }

    fun currentServerUrl(context: Context): String = baseUrl(context)

    // ------------------------------------------------------------------
    // Configuración de Pey (API key + webhook secret)
    // ------------------------------------------------------------------

    fun getPeyConfig(context: Context): Map<String, Any?> {
        val response = get("${baseUrl(context)}/api/config/pey", token = requireToken(context))
        return try {
            @Suppress("UNCHECKED_CAST")
            moshi.adapter(Map::class.java).fromJson(response) as Map<String, Any?>
        } catch (_: Exception) { emptyMap() }
    }

    fun savePeyConfig(context: Context, peyApiKey: String?, peyWebhookSecret: String?): Map<String, Any?> {
        val body = mapOf<String, Any?>("peyApiKey" to peyApiKey, "peyWebhookSecret" to peyWebhookSecret)
        val response = put("${baseUrl(context)}/api/config/pey", body, token = requireToken(context))
        return try {
            @Suppress("UNCHECKED_CAST")
            moshi.adapter(Map::class.java).fromJson(response) as Map<String, Any?>
        } catch (_: Exception) { emptyMap() }
    }

    // ------------------------------------------------------------------
    // Autenticación
    // ------------------------------------------------------------------

    fun register(
        context: Context,
        businessName: String,
        fullName: String,
        email: String,
        password: String
    ): ApiSession {
        val body = mapOf(
            "businessName" to businessName,
            "fullName" to fullName,
            "email" to email,
            "password" to password
        )
        val response = post("${baseUrl(context)}/api/auth/register", body, token = null)
        val session = parse<ApiSession>(response)
        saveToken(context, session.accessToken, session.user.id, session.user.businessName, session.user.fullName, session.user.email)
        return session
    }

    fun login(context: Context, email: String, password: String): ApiSession {
        val body = mapOf("email" to email, "password" to password)
        val response = post("${baseUrl(context)}/api/auth/login", body, token = null)
        val session = parse<ApiSession>(response)
        saveToken(context, session.accessToken, session.user.id, session.user.businessName, session.user.fullName, session.user.email)
        return session
    }

    fun logout(context: Context) {
        val t = token(context)
        if (!t.isNullOrBlank()) {
            try {
                post("${baseUrl(context)}/api/auth/logout", emptyMap<String, String>(), token = t)
            } catch (_: Exception) { }
        }
        clearToken(context)
    }

    // ------------------------------------------------------------------
    // Cobros
    // ------------------------------------------------------------------

    fun createCharge(context: Context, concept: String, amountCents: Long, freeAmount: Boolean, expirationSeconds: Int): ApiCharge {
        val body: Map<String, Any?> = if (freeAmount) {
            mapOf("concept" to concept, "amount" to null, "expiration" to expirationSeconds)
        } else {
            mapOf("concept" to concept, "amount" to amountCents / 100.0, "expiration" to expirationSeconds)
        }
        val response = post("${baseUrl(context)}/api/charges", body, token = requireToken(context))
        return parseWrapped(response, "charge")
    }

    fun getCharge(context: Context, chargeId: String): ApiCharge {
        val response = get("${baseUrl(context)}/api/charges/$chargeId", token = requireToken(context))
        return parseWrapped(response, "charge")
    }

    fun listCharges(context: Context, limit: Int = 100, offset: Int = 0): ApiChargeList {
        val response = get("${baseUrl(context)}/api/charges?limit=$limit&offset=$offset", token = requireToken(context))
        return parse(response)
    }

    // ------------------------------------------------------------------
    // HTTP helpers
    // ------------------------------------------------------------------

    private fun requireToken(context: Context): String =
        token(context) ?: throw ApiException(401, "UNAUTHENTICATED", "Sesión no encontrada. Inicia sesión nuevamente.")

    /** Extrae un objeto anidado bajo [key] del JSON y lo deserializa como [T]. */
    private inline fun <reified T> parseWrapped(json: String, key: String): T {
        return try {
            val root = org.json.JSONObject(json)
            val nested = if (root.has(key)) root.getJSONObject(key).toString() else json
            moshi.adapter(T::class.java).fromJson(nested)!!
        } catch (e: Exception) {
            throw NetworkException("La respuesta del servidor no tiene el formato esperado.", e)
        }
    }

    private fun post(url: String, body: Map<String, Any?>, token: String?): String {
        // Usar org.json para serializar correctamente valores null (Moshi los omite)
        val jsonObj = org.json.JSONObject()
        body.forEach { (k, v) -> if (v == null) jsonObj.put(k, org.json.JSONObject.NULL) else jsonObj.put(k, v) }
        val request = Request.Builder()
            .url(url)
            .post(jsonObj.toString().toRequestBody(JSON_MEDIA))
            .apply { if (token != null) header("Authorization", "Bearer $token") }
            .build()
        return execute(request)
    }

    private fun get(url: String, token: String?): String {
        val request = Request.Builder()
            .url(url)
            .get()
            .apply { if (token != null) header("Authorization", "Bearer $token") }
            .build()
        return execute(request)
    }

    private fun put(url: String, body: Map<String, Any?>, token: String?): String {
        val jsonObj = org.json.JSONObject()
        body.forEach { (k, v) -> if (v == null) jsonObj.put(k, org.json.JSONObject.NULL) else jsonObj.put(k, v) }
        val request = Request.Builder()
            .url(url)
            .put(jsonObj.toString().toRequestBody(JSON_MEDIA))
            .apply { if (token != null) header("Authorization", "Bearer $token") }
            .build()
        return execute(request)
    }

    private fun execute(request: Request): String {
        val response = try {
            http.newCall(request).execute()
        } catch (e: IOException) {
            throw NetworkException("No se pudo conectar al servidor. Verifica tu conexión.", e)
        }
        val bodyStr = response.use { it.body?.string() ?: "" }
        if (!response.isSuccessful) {
            val errorEnv = try {
                moshi.adapter(ApiErrorEnvelope::class.java).fromJson(bodyStr)
            } catch (_: Exception) { null }
            val code = errorEnv?.error?.code ?: "ERROR_${response.code}"
            val message = errorEnv?.error?.message ?: "Error del servidor (${response.code})."
            throw ApiException(response.code, code, message)
        }
        return bodyStr
    }

    private inline fun <reified T> parse(json: String): T {
        return try {
            moshi.adapter(T::class.java).lenient().fromJson(json)!!
        } catch (e: Exception) {
            throw NetworkException("La respuesta del servidor no tiene el formato esperado.", e)
        }
    }
}
