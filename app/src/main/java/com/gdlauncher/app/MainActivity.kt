package com.gdlauncher.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var btnLoginDiscord: Button
    private lateinit var btnPlay: Button
    private lateinit var etAppId: EditText
    private lateinit var etCustomStatus: EditText
    private lateinit var tvStatus: TextView

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                Toast.makeText(
                    this,
                    "Permiso de notificaciones denegado. La presencia seguirá funcionando.",
                    Toast.LENGTH_SHORT
                ).show()
            }
            proceedLaunchGeometryDash()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        btnLoginDiscord = findViewById(R.id.btnLoginDiscord)
        btnPlay = findViewById(R.id.btnPlay)
        etAppId = findViewById(R.id.etAppId)
        etCustomStatus = findViewById(R.id.etCustomStatus)
        tvStatus = findViewById(R.id.tvStatus)

        DiscordManager.initialize(applicationContext, this)
        DiscordManager.handleOAuthRedirect(applicationContext, intent)

        restoreInputs()
        setupListeners()
        observeStates()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        DiscordManager.handleOAuthRedirect(applicationContext, intent)
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionHint()
    }

    private fun restoreInputs() {
        val effectiveAppId = DiscordManager.getEffectiveApplicationId(this)
        if (effectiveAppId > 0L) {
            etAppId.setText(effectiveAppId.toString())
        }
        val prefs = getSharedPreferences(PresenceService.PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(PresenceService.KEY_CUSTOM_STATUS, "") ?: ""
        etCustomStatus.setText(saved)
    }

    private fun saveCustomStatus(text: String) {
        val prefs = getSharedPreferences(PresenceService.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(PresenceService.KEY_CUSTOM_STATUS, text).apply()
    }

    private fun setupListeners() {
        btnLoginDiscord.setOnClickListener {
            val typedAppId = etAppId.text?.toString()?.trim()?.toLongOrNull()
            if (typedAppId != null && typedAppId > 0L && typedAppId != DiscordManager.getEffectiveApplicationId(this)) {
                DiscordManager.saveTemporaryApplicationId(this, typedAppId)
            }
            DiscordManager.loginWithDiscord(this) {
                showMissingAppIdDialog()
            }
        }

        etAppId.doAfterTextChanged { editable ->
            val typedId = editable?.toString()?.trim()?.toLongOrNull()
            if (typedId != null && typedId > 0L && typedId != DiscordManager.getEffectiveApplicationId(this)) {
                DiscordManager.saveTemporaryApplicationId(this, typedId)
            }
        }

        etCustomStatus.doAfterTextChanged { editable ->
            val text = editable?.toString().orEmpty()
            saveCustomStatus(text)

            if (PresenceService.isPlaying.value) {
                val updateIntent = Intent(this, PresenceService::class.java).apply {
                    action = PresenceService.ACTION_UPDATE_CUSTOM_STATUS
                    putExtra(PresenceService.EXTRA_CUSTOM_STATUS, text)
                }
                startService(updateIntent)
            }
        }

        btnPlay.setOnClickListener {
            handlePlayClick()
        }
    }

    private fun showMissingAppIdDialog() {
        val input = EditText(this).apply {
            hint = "Ej. 123456789012345678"
            inputType = InputType.TYPE_CLASS_NUMBER
        }

        AlertDialog.Builder(this)
            .setTitle("Falta tu Application ID de Discord")
            .setMessage(
                "El proyecto tiene discordAppId = \"0\" en app/build.gradle.kts.\n\n" +
                    "Para que el login vuelva automáticamente a la app, pon tu ID real en " +
                    "app/build.gradle.kts y registra en Discord Developer Portal (OAuth2 -> Redirects):\n" +
                    "discord-TU_APP_ID:/authorize/callback\n\n" +
                    "También puedes escribir tu ID aquí para abrir la pantalla de Discord ahora:"
            )
            .setView(input)
            .setPositiveButton("Guardar y probar") { _, _ ->
                val enteredId = input.text?.toString()?.trim()?.toLongOrNull()
                if (enteredId == null || enteredId <= 0L) {
                    Toast.makeText(this, "Ingresa un Application ID numérico válido", Toast.LENGTH_SHORT).show()
                } else {
                    DiscordManager.saveTemporaryApplicationId(this, enteredId)
                    DiscordManager.loginWithDiscord(this) {}
                }
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun observeStates() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    DiscordManager.authState,
                    DiscordManager.statusMessage,
                    PresenceService.serviceStateText,
                    PresenceService.isPlaying
                ) { authState, discordMsg, serviceMsg, isPlaying ->
                    val usageOk = GameWatcher.hasUsageStatsPermission(this@MainActivity)
                    buildString {
                        append("Discord: ")
                        append(discordMsg)
                        append("\n")
                        append("Juego: ")
                        append(if (isPlaying) serviceMsg else "Inactivo")
                        append("\n")
                        append("Acceso al uso: ")
                        append(if (usageOk) "Concedido" else "Falta permiso")
                        if (authState == DiscordManager.AuthState.CONNECTED) {
                            append("\nSesión lista para Rich Presence")
                        }
                    }
                }.collect { fullStatus ->
                    tvStatus.text = fullStatus
                }
            }
        }
    }

    private fun refreshPermissionHint() {
        if (!GameWatcher.hasUsageStatsPermission(this)) {
            tvStatus.append("\n(Pulsa Jugar para otorgar Acceso al uso)")
        }
    }

    private fun handlePlayClick() {
        if (!GameWatcher.hasUsageStatsPermission(this)) {
            showUsageAccessDialog()
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasNotifPerm = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

            if (!hasNotifPerm) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }

        proceedLaunchGeometryDash()
    }

    private fun showUsageAccessDialog() {
        AlertDialog.Builder(this)
            .setTitle("Permiso necesario")
            .setMessage(
                "GD Launcher necesita el permiso de Acceso al uso para detectar cuando " +
                    "Geometry Dash está abierto o se cierra y actualizar tu Rich Presence en Discord."
            )
            .setPositiveButton("Ir a Ajustes") { _, _ ->
                GameWatcher.openUsageStatsSettings(this)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun proceedLaunchGeometryDash() {
        val resolved = GameWatcher.resolveLaunchIntent(packageManager)
        if (resolved == null) {
            Toast.makeText(
                this,
                "No se encontró Geode (${GameWatcher.GEODE_PACKAGE_NAME}) ni Geometry Dash (${GameWatcher.GD_PACKAGE_NAME}) instalado.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val (_, launchIntent) = resolved

        val customText = etCustomStatus.text?.toString().orEmpty()
        saveCustomStatus(customText)

        val serviceIntent = Intent(this, PresenceService::class.java).apply {
            action = PresenceService.ACTION_START_WATCHING
            putExtra(PresenceService.EXTRA_CUSTOM_STATUS, customText)
        }
        ContextCompat.startForegroundService(this, serviceIntent)

        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launchIntent)
    }
}
