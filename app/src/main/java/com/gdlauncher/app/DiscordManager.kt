package com.gdlauncher.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// TODO: Revisa el paquete y los nombres exactos de las clases dentro de tu app/libs/discord_partner_sdk.aar
// En Discord Social SDK para Android suelen encontrarse bajo com.discord.socialsdk.*
// Descomenta y ajusta los imports según las clases reales de tu .aar:
// import com.discord.socialsdk.Activity as DiscordActivity
// import com.discord.socialsdk.ActivityTimestamps
// import com.discord.socialsdk.ActivityTypes
// import com.discord.socialsdk.AuthorizationCodeVerifier
// import com.discord.socialsdk.Client
// import com.discord.socialsdk.ClientResult

object DiscordManager {

    private const val TAG = "DiscordManager"

    // TODO: Reemplaza este valor con el Application ID de tu aplicación en Discord Developer Portal
    const val APPLICATION_ID: Long = 0L

    // TODO: Ajusta el Redirect URI si tu aplicación en Discord Developer Portal usa otro esquema
    const val OAUTH_REDIRECT_URI: String = "discord-gdlauncher://authorize"

    enum class AuthState {
        DISCONNECTED,
        INITIALIZING,
        AUTHENTICATING,
        CONNECTED,
        ERROR
    }

    private val _authState = MutableStateFlow(AuthState.DISCONNECTED)
    val authState: StateFlow<AuthState> = _authState.asStateFlow()

    private val _statusMessage = MutableStateFlow("Desconectado de Discord")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private var isInitialized = false

    // TODO: Reemplaza Any? con el tipo real del cliente del Discord Social SDK (por ejemplo, Client?)
    private var discordClient: Any? = null

    // TODO: Reemplaza Any? con AuthorizationCodeVerifier? si el SDK usa PKCE manual en Android
    private var pendingCodeVerifier: Any? = null

    fun initialize(context: Context) {
        if (isInitialized) return

        if (APPLICATION_ID == 0L) {
            _authState.value = AuthState.ERROR
            _statusMessage.value = "Error: Configura APPLICATION_ID en DiscordManager.kt"
            Log.e(TAG, "APPLICATION_ID no configurado (actualmente es 0L)")
            return
        }

        _authState.value = AuthState.INITIALIZING
        _statusMessage.value = "Inicializando Discord SDK..."

        try {
            // TODO: Reemplaza este bloque con la inicialización real de tu discord_partner_sdk.aar.
            // Ejemplo orientativo del Discord Social SDK:
            //
            // val client = Client()
            // client.setApplicationId(APPLICATION_ID)
            // client.setStatusChangedCallback { status, error, errorDetail ->
            //     if (status == Client.Status.Ready) {
            //         _authState.value = AuthState.CONNECTED
            //         _statusMessage.value = "Conectado a Discord"
            //     } else if (error != Client.Error.None) {
            //         _authState.value = AuthState.ERROR
            //         _statusMessage.value = "Error de conexión: $errorDetail"
            //     }
            // }
            // discordClient = client

            isInitialized = true
            _authState.value = AuthState.DISCONNECTED
            _statusMessage.value = "SDK inicializado. Listo para iniciar sesión."
            Log.d(TAG, "Discord SDK inicializado con APPLICATION_ID=$APPLICATION_ID (app=${context.packageName})")
        } catch (e: Exception) {
            _authState.value = AuthState.ERROR
            _statusMessage.value = "Error al inicializar SDK: ${e.message}"
            Log.e(TAG, "Error inicializando Discord SDK", e)
        }
    }

    fun loginWithDiscord(activity: Activity) {
        if (!isInitialized) {
            initialize(activity.applicationContext)
        }
        if (APPLICATION_ID == 0L) {
            return
        }

        _authState.value = AuthState.AUTHENTICATING
        _statusMessage.value = "Iniciando sesión con Discord..."

        try {
            // TODO: Reemplaza este bloque con el flujo OAuth2 del Discord Social SDK en Android.
            // Ejemplo orientativo (PKCE + Authorize):
            //
            // val client = discordClient as Client
            // val codeVerifier = client.createAuthorizationCodeVerifier()
            // pendingCodeVerifier = codeVerifier
            //
            // val args = Client.AuthorizationArgs().apply {
            //     clientId = APPLICATION_ID
            //     scopes = Client.getDefaultPresenceScopes()
            //     codeChallenge = codeVerifier.challenge()
            // }
            //
            // client.authorize(args) { result, code, redirectUri ->
            //     if (result.successful()) {
            //         client.getToken(
            //             APPLICATION_ID,
            //             code,
            //             codeVerifier.verifier(),
            //             redirectUri
            //         ) { tokenResult, accessToken, refreshToken, tokenType, expiresIn, scope ->
            //             if (tokenResult.successful()) {
            //                 client.updateToken(tokenType, accessToken) { updateResult ->
            //                     if (updateResult.successful()) {
            //                         client.connect()
            //                     }
            //                 }
            //             } else {
            //                 _authState.value = AuthState.ERROR
            //                 _statusMessage.value = "Error obteniendo token OAuth"
            //             }
            //         }
            //     } else {
            //         _authState.value = AuthState.ERROR
            //         _statusMessage.value = "Inicio de sesión cancelado o fallido"
            //     }
            // }

            Log.d(TAG, "Flujo OAuth iniciado para activity=${activity.localClassName}")

            // TODO: Elimina esta asignación simulada cuando conectes el callback real de client.connect()
            _authState.value = AuthState.CONNECTED
            _statusMessage.value = "Conectado a Discord (pendiente enlazar callback real del SDK)"
        } catch (e: Exception) {
            _authState.value = AuthState.ERROR
            _statusMessage.value = "Error en OAuth: ${e.message}"
            Log.e(TAG, "Error durante el login OAuth", e)
        }
    }

    fun handleOAuthRedirect(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "discord-gdlauncher") return

        val authCode = data.getQueryParameter("code")
        Log.d(TAG, "Redirect OAuth recibido: codePresent=${authCode != null}")

        // TODO: Si tu versión del Discord Social SDK requiere pasar manualmente el redirect/code al cliente,
        // procesa aquí `authCode` con `pendingCodeVerifier` y llama a `client.getToken(...)`.
    }

    fun updateRichPresence(
        details: String,
        state: String,
        startTimestampSeconds: Long
    ) {
        if (!isInitialized) {
            Log.w(TAG, "updateRichPresence llamado antes de inicializar el SDK")
            return
        }

        try {
            // TODO: Reemplaza este bloque con la construcción y envío real de Rich Presence en tu .aar.
            // Ejemplo orientativo del Discord Social SDK:
            //
            // val client = discordClient as Client
            // val timestamps = ActivityTimestamps().apply {
            //     start = startTimestampSeconds
            // }
            // val activity = DiscordActivity().apply {
            //     type = ActivityTypes.Playing
            //     name = "Geometry Dash"
            //     this.details = details
            //     if (state.isNotBlank()) {
            //         this.state = state
            //     }
            //     this.timestamps = timestamps
            // }
            // client.updateRichPresence(activity) { result ->
            //     if (result.successful()) {
            //         Log.d(TAG, "Rich Presence actualizada correctamente")
            //     } else {
            //         Log.e(TAG, "Error actualizando Rich Presence: ${result.error()}")
            //     }
            // }

            _statusMessage.value = buildString {
                append("Rich Presence activa: ")
                append(details)
                if (state.isNotBlank()) {
                    append(" — ")
                    append(state)
                }
            }
            Log.d(
                TAG,
                "Rich Presence -> details='$details', state='$state', start=$startTimestampSeconds"
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error actualizando Rich Presence", e)
        }
    }

    fun clearRichPresence() {
        if (!isInitialized) return

        try {
            // TODO: Reemplaza este bloque con el método real de limpieza de presencia de tu .aar.
            // Ejemplo orientativo:
            //
            // val client = discordClient as Client
            // client.clearRichPresence()

            if (_authState.value == AuthState.CONNECTED) {
                _statusMessage.value = "Conectado a Discord (sin partida activa)"
            } else {
                _statusMessage.value = "Presencia limpiada"
            }
            Log.d(TAG, "Rich Presence limpiada")
        } catch (e: Exception) {
            Log.e(TAG, "Error limpiando Rich Presence", e)
        }
    }

    fun runCallbacks() {
        // TODO: Si tu versión del Discord Social SDK requiere tick/callbacks periódicos en Android
        // (por ejemplo NativeMethods / RunCallbacks), invócalo aquí desde PresenceService o un loop.
    }
}
