package com.gdlauncher.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.browser.customtabs.CustomTabsIntent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

object DiscordManager {

    private const val TAG = "DiscordManager"

    const val APPLICATION_ID: Long = BuildConfig.DISCORD_APPLICATION_ID

    private const val PREFS_NAME = "gd_discord_auth_prefs"
    private const val KEY_CODE_VERIFIER = "pkce_code_verifier"
    private const val KEY_ACCESS_TOKEN = "discord_access_token"
    private const val KEY_USERNAME = "discord_username"
    private const val KEY_CUSTOM_APP_ID = "custom_app_id"

    enum class AuthState {
        DISCONNECTED,
        INITIALIZING,
        AUTHENTICATING,
        CONNECTED,
        ERROR
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sdkExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()

    private val _authState = MutableStateFlow(AuthState.DISCONNECTED)
    val authState: StateFlow<AuthState> = _authState.asStateFlow()

    private val _statusMessage = MutableStateFlow("Desconectado de Discord")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private var nativeLibraryLoaded = false
    private var isInitialized = false
    private var callbackTickerStarted = false
    private var currentUsername: String? = null

    init {
        try {
            System.loadLibrary("gdlauncher_discord")
            nativeLibraryLoaded = true
            Log.d(TAG, "Librería nativa gdlauncher_discord cargada")
        } catch (t: Throwable) {
            nativeLibraryLoaded = false
            Log.e(TAG, "No se pudo cargar gdlauncher_discord", t)
        }
    }

    private external fun nativeInit(appId: Long)
    private external fun nativeUpdateTokenAndConnect(accessToken: String)
    private external fun nativeUpdateRichPresence(
        details: String,
        state: String,
        startTimestampSeconds: Long
    )
    private external fun nativeClearRichPresence()
    private external fun nativeRunCallbacks()

    @JvmStatic
    fun onNativeStatusChanged(ready: Boolean, message: String) {
        if (ready) {
            _authState.value = AuthState.CONNECTED
            val user = currentUsername
            _statusMessage.value = if (!user.isNullOrBlank()) {
                "Conectado como $user (SDK listo)"
            } else {
                message
            }
        } else {
            if (_authState.value == AuthState.CONNECTED) {
                _authState.value = AuthState.DISCONNECTED
            }
            _statusMessage.value = message
        }
    }

    @JvmStatic
    fun onNativePresenceResult(success: Boolean, message: String) {
        Log.d(TAG, "Resultado Rich Presence (success=$success): $message")
        if (!success) {
            _statusMessage.value = message
        }
    }

    fun getEffectiveApplicationId(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedCustomId = prefs.getLong(KEY_CUSTOM_APP_ID, 0L)
        return if (savedCustomId > 0L) savedCustomId else APPLICATION_ID
    }

    fun saveTemporaryApplicationId(context: Context, appId: Long) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putLong(KEY_CUSTOM_APP_ID, appId).apply()
        isInitialized = false
        initialize(context)
    }

    fun getRedirectUri(appId: Long): String = "discord-$appId:/authorize/callback"

    fun initialize(context: Context, activity: Activity? = null) {
        if (activity != null) {
            attachEngineActivity(activity)
        }

        if (!nativeLibraryLoaded) {
            _authState.value = AuthState.ERROR
            _statusMessage.value = "Error: no se pudo cargar el puente nativo de Discord"
            return
        }

        if (isInitialized) return

        val appId = getEffectiveApplicationId(context)
        if (appId == 0L) {
            _authState.value = AuthState.ERROR
            _statusMessage.value = "Falta configurar discordAppId en app/build.gradle.kts"
            return
        }

        _authState.value = AuthState.INITIALIZING
        _statusMessage.value = "Inicializando Discord SDK..."

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedToken = prefs.getString(KEY_ACCESS_TOKEN, null)
        currentUsername = prefs.getString(KEY_USERNAME, null)

        sdkExecutor.execute {
            nativeInit(appId)
            if (!savedToken.isNullOrBlank()) {
                nativeUpdateTokenAndConnect(savedToken)
            }
        }

        startCallbackTicker()
        isInitialized = true

        if (!savedToken.isNullOrBlank()) {
            _authState.value = AuthState.AUTHENTICATING
            _statusMessage.value = "Reconectando sesión de Discord..."
        } else {
            _authState.value = AuthState.DISCONNECTED
            _statusMessage.value = "Listo para iniciar sesión (App ID: $appId)"
        }
    }

    private fun startCallbackTicker() {
        if (callbackTickerStarted || !nativeLibraryLoaded) return
        callbackTickerStarted = true
        sdkExecutor.scheduleWithFixedDelay(
            {
                try {
                    nativeRunCallbacks()
                } catch (t: Throwable) {
                    Log.e(TAG, "Error en nativeRunCallbacks", t)
                }
            },
            100L,
            250L,
            TimeUnit.MILLISECONDS
        )
    }

    private fun attachEngineActivity(activity: Activity) {
        try {
            val clazz = Class.forName("com.discord.socialsdk.DiscordSocialSdkInit")
            val method = clazz.getMethod("setEngineActivity", Activity::class.java)
            method.invoke(null, activity)
            Log.d(TAG, "DiscordSocialSdkInit.setEngineActivity registrado")
        } catch (t: Throwable) {
            Log.d(TAG, "DiscordSocialSdkInit no disponible: ${t.message}")
        }
    }

    fun loginWithDiscord(activity: Activity, onMissingAppId: () -> Unit) {
        val appId = getEffectiveApplicationId(activity)
        if (appId == 0L) {
            _authState.value = AuthState.ERROR
            _statusMessage.value = "Configura tu Application ID antes de iniciar sesión"
            onMissingAppId()
            return
        }

        if (!isInitialized) {
            initialize(activity.applicationContext, activity)
        }

        _authState.value = AuthState.AUTHENTICATING
        _statusMessage.value = "Abriendo Discord para iniciar sesión..."

        val codeVerifier = generateCodeVerifier()
        val codeChallenge = generateCodeChallenge(codeVerifier)
        val redirectUri = getRedirectUri(appId)

        activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CODE_VERIFIER, codeVerifier)
            .apply()

        val authUri = Uri.parse("https://discord.com/oauth2/authorize").buildUpon()
            .appendQueryParameter("client_id", appId.toString())
            .appendQueryParameter("redirect_uri", redirectUri)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", "identify openid sdk.social_layer_presence")
            .appendQueryParameter("code_challenge", codeChallenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("prompt", "consent")
            .build()

        try {
            val customTabsIntent = CustomTabsIntent.Builder().build()
            customTabsIntent.launchUrl(activity, authUri)
        } catch (e: Exception) {
            Log.w(TAG, "CustomTabs falló, abriendo navegador estándar", e)
            try {
                val fallbackIntent = Intent(Intent.ACTION_VIEW, authUri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.startActivity(fallbackIntent)
            } catch (e2: Exception) {
                _authState.value = AuthState.ERROR
                _statusMessage.value = "No se pudo abrir el navegador: ${e2.message}"
                Log.e(TAG, "No se pudo abrir URL OAuth", e2)
            }
        }
    }

    fun handleOAuthRedirect(context: Context, intent: Intent?) {
        val data = intent?.data ?: return
        val appId = getEffectiveApplicationId(context)
        if (appId == 0L || data.scheme != "discord-$appId") return

        val error = data.getQueryParameter("error")
        if (!error.isNullOrBlank()) {
            _authState.value = AuthState.ERROR
            _statusMessage.value = "Inicio de sesión cancelado: $error"
            return
        }

        val authCode = data.getQueryParameter("code") ?: return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val codeVerifier = prefs.getString(KEY_CODE_VERIFIER, null)

        if (codeVerifier.isNullOrBlank()) {
            _authState.value = AuthState.ERROR
            _statusMessage.value = "Error PKCE: falta code_verifier"
            return
        }

        _authState.value = AuthState.AUTHENTICATING
        _statusMessage.value = "Completando autenticación con Discord..."

        scope.launch {
            exchangeCodeForToken(context.applicationContext, appId, authCode, codeVerifier)
        }
    }

    private fun exchangeCodeForToken(
        context: Context,
        appId: Long,
        code: String,
        codeVerifier: String
    ) {
        try {
            val body = listOf(
                "client_id" to appId.toString(),
                "grant_type" to "authorization_code",
                "code" to code,
                "redirect_uri" to getRedirectUri(appId),
                "code_verifier" to codeVerifier
            ).joinToString("&") { (k, v) ->
                "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
            }

            val conn = (URL("https://discord.com/api/oauth2/token").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 15_000
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }

            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

            val responseCode = conn.responseCode
            val responseText = (if (responseCode in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()
                ?.use { it.readText() }
                .orEmpty()

            if (responseCode !in 200..299) {
                _authState.value = AuthState.ERROR
                _statusMessage.value = "Error OAuth ($responseCode) al obtener token"
                Log.e(TAG, "Error token Discord: $responseCode -> $responseText")
                return
            }

            val json = JSONObject(responseText)
            val accessToken = json.optString("access_token")
            if (accessToken.isBlank()) {
                _authState.value = AuthState.ERROR
                _statusMessage.value = "Respuesta inválida de Discord OAuth"
                return
            }

            val username = fetchDiscordUsername(accessToken)
            currentUsername = username

            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ACCESS_TOKEN, accessToken)
                .putString(KEY_USERNAME, username)
                .remove(KEY_CODE_VERIFIER)
                .apply()

            if (nativeLibraryLoaded) {
                _statusMessage.value = "Conectando token con Discord SDK..."
                sdkExecutor.execute {
                    nativeInit(appId)
                    nativeUpdateTokenAndConnect(accessToken)
                }
                startCallbackTicker()
            } else {
                _authState.value = AuthState.ERROR
                _statusMessage.value = "Token obtenido, pero falta librería nativa"
            }
        } catch (e: Exception) {
            _authState.value = AuthState.ERROR
            _statusMessage.value = "Error de red en OAuth: ${e.message}"
            Log.e(TAG, "Error intercambiando código OAuth", e)
        }
    }

    private fun fetchDiscordUsername(accessToken: String): String? {
        return try {
            val conn = (URL("https://discord.com/api/users/@me").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Authorization", "Bearer $accessToken")
            }
            if (conn.responseCode !in 200..299) return null
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(text)
            json.optString("global_name").ifBlank { json.optString("username") }.ifBlank { null }
        } catch (_: Exception) {
            null
        }
    }

    fun updateRichPresence(
        details: String,
        state: String,
        startTimestampSeconds: Long
    ) {
        if (!nativeLibraryLoaded) {
            Log.e(TAG, "Librería nativa no cargada; no se puede actualizar presencia")
            return
        }

        sdkExecutor.execute {
            nativeUpdateRichPresence(details, state, startTimestampSeconds)
        }

        _statusMessage.value = buildString {
            append("Rich Presence activa: ")
            append(details)
            if (state.isNotBlank()) {
                append(" — ")
                append(state)
            }
        }
    }

    fun clearRichPresence() {
        if (!nativeLibraryLoaded) return

        sdkExecutor.execute {
            nativeClearRichPresence()
        }

        if (_authState.value == AuthState.CONNECTED) {
            _statusMessage.value = "Conectado como ${currentUsername ?: "usuario"} (sin partida activa)"
        } else {
            _statusMessage.value = "Presencia limpiada"
        }
    }

    fun runCallbacks() {
        if (!nativeLibraryLoaded) return
        sdkExecutor.execute {
            nativeRunCallbacks()
        }
    }

    private fun generateCodeVerifier(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(
            bytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }

    private fun generateCodeChallenge(codeVerifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(codeVerifier.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(
            digest,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }
}
