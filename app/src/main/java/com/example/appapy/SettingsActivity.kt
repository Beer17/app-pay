package com.example.appapy

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        UiHelper.highlightNav(this, R.id.navSettings)

        // --- Perfil ---
        findViewById<TextView>(R.id.textSettingsBusinessName).text = AppData.businessName(this)
        findViewById<TextView>(R.id.textSettingsBusinessEmail).text = AppData.email(this)

        // --- Preferencias ---
        val sound     = findViewById<SwitchMaterial>(R.id.switchSound)
        val vibration = findViewById<SwitchMaterial>(R.id.switchVibration)
        val screen    = findViewById<SwitchMaterial>(R.id.switchScreen)
        sound.isChecked     = AppData.isSoundEnabled(this)
        vibration.isChecked = AppData.isVibrationEnabled(this)
        screen.isChecked    = AppData.isKeepScreenOn(this)
        sound.setOnCheckedChangeListener     { _, c -> AppData.setSoundEnabled(this, c) }
        vibration.setOnCheckedChangeListener { _, c -> AppData.setVibrationEnabled(this, c) }
        screen.setOnCheckedChangeListener    { _, c -> AppData.setKeepScreenOn(this, c) }

        // --- Panel de servidor y API key ---
        val serverUrlInput     = findViewById<EditText>(R.id.inputServerUrl)
        val peyApiKeyInput     = findViewById<EditText>(R.id.inputPeyApiKey)
        val webhookSecretInput = findViewById<EditText>(R.id.inputPeyWebhookSecret)
        val apiKeyHintView     = findViewById<TextView>(R.id.textPeyApiKeyHint)
        val configStatusView   = findViewById<TextView>(R.id.textConfigStatus)
        val saveButton         = findViewById<MaterialButton>(R.id.buttonSaveConfig)

        // Prellenar URL guardada
        serverUrlInput.setText(ApiClient.currentServerUrl(this))

        // Cargar estado de config de Pey desde el backend
        loadPeyConfig(apiKeyHintView, configStatusView)

        saveButton.setOnClickListener {
            val newUrl     = serverUrlInput.text?.toString()?.trim().orEmpty()
            val apiKey     = peyApiKeyInput.text?.toString()?.trim().orEmpty()
            val webhookSec = webhookSecretInput.text?.toString()?.trim().orEmpty()

            if (newUrl.isNotBlank()) {
                ApiClient.saveServerUrl(this, newUrl)
            }

            // Si se ingresó al menos uno de los dos campos de Pey, guardarlos en el backend
            if (apiKey.isNotBlank() || webhookSec.isNotBlank()) {
                savePeyConfig(
                    apiKey     = apiKey.ifBlank { null },
                    webhookSec = webhookSec.ifBlank { null },
                    apiKeyInput = peyApiKeyInput,
                    webhookInput = webhookSecretInput,
                    hintView = apiKeyHintView,
                    statusView = configStatusView,
                    button = saveButton
                )
            } else if (newUrl.isNotBlank()) {
                Toast.makeText(this, "URL del servidor guardada", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Ingresa al menos un campo para guardar", Toast.LENGTH_SHORT).show()
            }
        }

        // --- Sesión ---
        val logoutButton = findViewById<MaterialButton>(R.id.buttonLogout)
        logoutButton.setOnClickListener {
            logoutButton.isEnabled = false
            logoutButton.text = "Cerrando sesión…"
            lifecycleScope.launch {
                withContext(Dispatchers.IO) { ApiClient.logout(this@SettingsActivity) }
                AppData.saveProfile(this@SettingsActivity, "Mi negocio", "", "")
                startActivity(Intent(this@SettingsActivity, LoginActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                })
            }
        }

        // --- Navegación ---
        findViewById<TextView>(R.id.navHome).setOnClickListener {
            startActivity(Intent(this, DashboardActivity::class.java)); finish()
        }
        findViewById<TextView>(R.id.navCharge).setOnClickListener {
            startActivity(Intent(this, ChargeActivity::class.java))
        }
        findViewById<TextView>(R.id.navHistory).setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }
        findViewById<TextView>(R.id.navSettings).setOnClickListener { }
    }

    // -----------------------------------------------------------------------

    private fun loadPeyConfig(hintView: TextView, statusView: TextView) {
        if (!ApiClient.isLoggedIn(this)) return
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { ApiClient.getPeyConfig(this@SettingsActivity) }
            }
            result.onSuccess { config ->
                val keySet    = config["peyApiKeySet"] as? Boolean ?: false
                val secretSet = config["peyWebhookSecretSet"] as? Boolean ?: false
                val hint      = config["peyApiKeyHint"] as? String ?: ""
                val updated   = config["updatedAt"] as? String

                if (keySet || secretSet) {
                    hintView.visibility = View.VISIBLE
                    hintView.text = buildString {
                        if (keySet) append("✓ API key guardada${if (hint.isNotBlank()) " ($hint)" else ""}")
                        if (secretSet) {
                            if (keySet) append("  ·  ")
                            append("✓ Webhook secret guardado")
                        }
                        if (updated != null) append("\nActualizado: ${updated.take(16).replace("T", " ")}")
                    }
                    statusView.visibility = View.VISIBLE
                    statusView.setTextColor(0xFF00E5FF.toInt())
                    statusView.text = "Integración con Pey configurada"
                } else {
                    statusView.visibility = View.VISIBLE
                    statusView.setTextColor(0xFFFF7A8A.toInt())
                    statusView.text = "Sin credenciales de Pey — solo auth disponible"
                }
            }
        }
    }

    private fun savePeyConfig(
        apiKey: String?,
        webhookSec: String?,
        apiKeyInput: EditText,
        webhookInput: EditText,
        hintView: TextView,
        statusView: TextView,
        button: MaterialButton
    ) {
        button.isEnabled = false
        button.text = "Guardando…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { ApiClient.savePeyConfig(this@SettingsActivity, apiKey, webhookSec) }
            }
            button.isEnabled = true
            button.text = "Guardar configuración"
            result.fold(
                onSuccess = {
                    apiKeyInput.text?.clear()
                    webhookInput.text?.clear()
                    Toast.makeText(this@SettingsActivity, "Configuración guardada en el servidor", Toast.LENGTH_SHORT).show()
                    loadPeyConfig(hintView, statusView)
                },
                onFailure = { e ->
                    val msg = when (e) {
                        is ApiException    -> e.message ?: "Error al guardar"
                        is NetworkException -> "Sin conexión con el servidor"
                        else               -> "No se pudo guardar la configuración"
                    }
                    Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_LONG).show()
                }
            )
        }
    }
}
