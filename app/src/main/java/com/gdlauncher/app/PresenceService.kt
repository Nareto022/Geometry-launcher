package com.gdlauncher.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class PresenceService : Service() {

    companion object {
        const val CHANNEL_ID = "gd_launcher_presence_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_START_WATCHING = "com.gdlauncher.app.action.START_WATCHING"
        const val ACTION_UPDATE_CUSTOM_STATUS = "com.gdlauncher.app.action.UPDATE_CUSTOM_STATUS"
        const val ACTION_STOP_WATCHING = "com.gdlauncher.app.action.STOP_WATCHING"

        const val EXTRA_CUSTOM_STATUS = "extra_custom_status"
        const val PREFS_NAME = "gd_launcher_prefs"
        const val KEY_CUSTOM_STATUS = "key_custom_status"

        private const val LAUNCH_GRACE_PERIOD_MS = 20_000L

        private val _serviceStateText = MutableStateFlow("Servicio detenido")
        val serviceStateText: StateFlow<String> = _serviceStateText.asStateFlow()

        private val _isPlaying = MutableStateFlow(false)
        val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val localServer = LocalPresenceServer { payload ->
        handleModPayload(payload)
    }

    private var customStatus: String = ""
    private var latestModPayload: ModPresencePayload? = null
    private var sessionStartTimestampSeconds: Long = 0L
    private var serviceStartMillis: Long = 0L
    private var hasDetectedGameInSession: Boolean = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        DiscordManager.initialize(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_WATCHING -> {
                customStatus = intent.getStringExtra(EXTRA_CUSTOM_STATUS)
                    ?: loadSavedCustomStatus()
                latestModPayload = null
                startForeground(NOTIFICATION_ID, buildNotification("Esperando a Geometry Dash..."))
                localServer.start(serviceScope)
                beginWatchingGame()
            }

            ACTION_UPDATE_CUSTOM_STATUS -> {
                customStatus = intent.getStringExtra(EXTRA_CUSTOM_STATUS)
                    ?: loadSavedCustomStatus()
                if (_isPlaying.value) {
                    applyActivePresence()
                }
            }

            ACTION_STOP_WATCHING -> {
                stopPresenceAndService()
            }
        }
        return START_STICKY
    }

    private fun handleModPayload(payload: ModPresencePayload) {
        latestModPayload = payload
        if (!hasDetectedGameInSession) {
            hasDetectedGameInSession = true
            sessionStartTimestampSeconds = System.currentTimeMillis() / 1000L
            _isPlaying.value = true
        }
        applyActivePresence()
    }

    private fun beginWatchingGame() {
        serviceStartMillis = System.currentTimeMillis()
        sessionStartTimestampSeconds = serviceStartMillis / 1000L
        hasDetectedGameInSession = false
        _isPlaying.value = false
        _serviceStateText.value = "Esperando a que Geometry Dash entre en primer plano..."

        GameWatcher.startWatching(applicationContext, serviceScope) { isGdInForeground ->
            DiscordManager.runCallbacks()

            if (isGdInForeground) {
                if (!hasDetectedGameInSession) {
                    hasDetectedGameInSession = true
                    sessionStartTimestampSeconds = System.currentTimeMillis() / 1000L
                    _isPlaying.value = true
                    applyActivePresence()
                }
            } else {
                val elapsedSinceStart = System.currentTimeMillis() - serviceStartMillis
                if (hasDetectedGameInSession) {
                    stopPresenceAndService()
                } else if (elapsedSinceStart > LAUNCH_GRACE_PERIOD_MS) {
                    _serviceStateText.value = "No se detectó Geometry Dash en primer plano"
                    stopPresenceAndService()
                }
            }
        }
    }

    private fun applyActivePresence() {
        val manualText = customStatus.trim()
        val mod = latestModPayload

        val detailsText: String
        val stateText: String

        if (mod != null) {
            when (mod.status) {
                "playing" -> {
                    val levelName = mod.level.ifBlank { "Nivel" }
                    val percentPart = if (mod.percent >= 0) " (${mod.percent}%)" else ""
                    detailsText = "$levelName$percentPart"
                    stateText = if (mod.practice) "Modo Práctica" else "Modo Normal"
                }

                "editor" -> {
                    detailsText = if (mod.level.isNotBlank()) {
                        "Editando ${mod.level}"
                    } else {
                        "En el editor de niveles"
                    }
                    stateText = manualText.ifBlank { "Creando nivel" }
                }

                "searching" -> {
                    detailsText = "Buscando niveles"
                    stateText = manualText.ifBlank { "Explorando niveles online" }
                }

                else -> {
                    detailsText = manualText.ifBlank { "En el menú principal" }
                    stateText = "Geometry Dash"
                }
            }
        } else {
            detailsText = manualText.ifBlank { "Jugando Geometry Dash" }
            stateText = if (manualText.isNotBlank()) "Jugando Geometry Dash" else ""
        }

        DiscordManager.updateRichPresence(
            details = detailsText,
            state = stateText,
            startTimestampSeconds = sessionStartTimestampSeconds
        )

        val notifContent = if (stateText.isNotBlank() && stateText != "Geometry Dash") {
            "$detailsText • $stateText"
        } else {
            detailsText
        }

        _serviceStateText.value = notifContent
        updateNotification(notifContent)
    }

    private fun stopPresenceAndService() {
        localServer.stop()
        GameWatcher.stopWatching()
        DiscordManager.clearRichPresence()
        latestModPayload = null
        _isPlaying.value = false
        _serviceStateText.value = "Partida finalizada. Presencia limpiada."
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun loadSavedCustomStatus(): String {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_CUSTOM_STATUS, "") ?: ""
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_description)
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(contentText: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, PresenceService::class.java).apply {
            action = ACTION_STOP_WATCHING
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .addAction(0, getString(R.string.stop_presence), stopPendingIntent)
            .build()
    }

    private fun updateNotification(contentText: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    override fun onDestroy() {
        localServer.stop()
        GameWatcher.stopWatching()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
