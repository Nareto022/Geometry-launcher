package com.gdlauncher.app

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

object GameWatcher {

    // Constante fácil de cambiar si el nombre del paquete de Geometry Dash es distinto
    const val GD_PACKAGE_NAME: String = "com.robtopx.geometryjump"

    const val POLL_INTERVAL_MS: Long = 5_000L

    private var watchJob: Job? = null
    private var lastKnownForegroundPackage: String? = null
    private var lastQueryTimestampMs: Long = 0L

    fun hasUsageStatsPermission(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun openUsageStatsSettings(context: Context) {
        val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun isGeometryDashInForeground(context: Context): Boolean {
        if (!hasUsageStatsPermission(context)) return false

        val usageStatsManager =
            context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                ?: return false

        val now = System.currentTimeMillis()
        val windowStart = if (lastQueryTimestampMs > 0L) {
            lastQueryTimestampMs - 1_000L
        } else {
            now - 120_000L
        }

        val events = usageStatsManager.queryEvents(windowStart, now)
        val event = UsageEvents.Event()
        var latestEventTime = 0L
        var detectedPackage: String? = lastKnownForegroundPackage

        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val isResumed = event.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
            val isPaused = event.eventType == UsageEvents.Event.ACTIVITY_PAUSED ||
                event.eventType == UsageEvents.Event.MOVE_TO_BACKGROUND

            if (isResumed && event.timeStamp >= latestEventTime) {
                latestEventTime = event.timeStamp
                detectedPackage = event.packageName
            } else if (isPaused && event.packageName == GD_PACKAGE_NAME && event.timeStamp >= latestEventTime) {
                if (detectedPackage == GD_PACKAGE_NAME) {
                    latestEventTime = event.timeStamp
                    detectedPackage = null
                }
            }
        }

        if (detectedPackage == null && lastQueryTimestampMs == 0L) {
            val stats = usageStatsManager.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                now - 60_000L,
                now
            )
            val mostRecent = stats?.maxByOrNull { it.lastTimeUsed }
            if (mostRecent != null && (now - mostRecent.lastTimeUsed) < 15_000L) {
                detectedPackage = mostRecent.packageName
            }
        }

        lastQueryTimestampMs = now
        lastKnownForegroundPackage = detectedPackage

        return detectedPackage == GD_PACKAGE_NAME
    }

    fun startWatching(
        context: Context,
        scope: CoroutineScope,
        onTick: (isGdInForeground: Boolean) -> Unit
    ) {
        stopWatching()
        lastKnownForegroundPackage = null
        lastQueryTimestampMs = 0L

        watchJob = scope.launch {
            while (isActive) {
                val inForeground = isGeometryDashInForeground(context)
                onTick(inForeground)
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    fun stopWatching() {
        watchJob?.cancel()
        watchJob = null
        lastKnownForegroundPackage = null
        lastQueryTimestampMs = 0L
    }
}
