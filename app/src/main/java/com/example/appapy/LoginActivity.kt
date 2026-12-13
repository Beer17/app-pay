package com.example.appapy

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LoginActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Si ya hay sesión activa, ir al Dashboard directamente
        if (ApiClient.isLoggedIn(this)) {
            goToDashboard()
            return
        }

        setContentView(R.layout.activity_login)

        val emailInput    = findViewById<EditText>(R.id.inputEmail)
        val passwordInput = findViewById<EditText>(R.id.inputPassword)
        val loginButton   = findViewById<MaterialButton>(R.id.buttonLogin)
        val errorView     = findViewById<TextView>(R.id.textLoginError)
        val configureServer = findViewById<TextView>(R.id.textConfigureServer)

        // Pre-rellenar el último email usado
        val savedEmail = AppData.email(this)
        if (savedEmail.isNotBlank()) emailInput.setText(savedEmail)

        loginButton.setOnClickListener {
            val email    = emailInput.text?.toString()?.trim().orEmpty()
            val password = passwordInput.text?.toString().orEmpty()

            hideError(errorView)

            if (email.isBlank() || password.isBlank()) {
                showError(errorView, "Ingresa correo y contraseña")
                return@setOnClickListener
            }

            setLoading(loginButton, true)

            lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { ApiClient.login(this@LoginActivity, email, password) }
                }
                setLoading(loginButton, false)
                result.fold(
                    onSuccess = { goToDashboard() },
                    onFailure = { e ->
                        val msg = when (e) {
                            is ApiException    -> e.message ?: "Correo o contraseña incorrectos"
                            is NetworkException -> e.message ?: "Sin conexión con el servidor"
                            else               -> "No se pudo iniciar sesión"
                        }
                        showError(errorView, msg)
                    }
                )
            }
        }

        configureServer.setOnClickListener { showServerConfiguration() }

        // Limpiar error mientras el usuario escribe
        emailInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = hideError(errorView)
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        passwordInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = hideError(errorView)
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })

        findViewById<TextView>(R.id.textGoRegister).setOnClickListener {
            startActivity(Intent(this, RegisterActivity::class.java))
        }
    }

    private fun goToDashboard() {
        startActivity(Intent(this, DashboardActivity::class.java))
        finish()
    }

    private fun setLoading(button: MaterialButton, loading: Boolean) {
        button.isEnabled = !loading
        button.text = if (loading) "Entrando…" else getString(R.string.action_login)
    }

    private fun showError(view: TextView, message: String) {
        view.text = message
        view.visibility = View.VISIBLE
    }

    private fun hideError(view: TextView) {
        view.visibility = View.GONE
    }

    private fun showServerConfiguration() {
        val input = EditText(this).apply {
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            hint = "https://api.tu-dominio.com"
            setText(ApiClient.currentServerUrl(this@LoginActivity))
            setSelection(text.length)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Servidor de la aplicación")
            .setMessage("Ingresa la URL base de la API. En un teléfono, 10.0.2.2 no funciona; usa el dominio HTTPS del servidor o la IP de tu computadora en la misma red.")
            .setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                val url = input.text?.toString()?.trim().orEmpty().trimEnd('/')
                val parsed = Uri.parse(url)
                if ((parsed.scheme == "https" || parsed.scheme == "http") && !parsed.host.isNullOrBlank()
                    && parsed.userInfo == null && parsed.query == null && parsed.fragment == null) {
                    ApiClient.saveServerUrl(this, url)
                    findViewById<TextView>(R.id.textLoginError).visibility = View.GONE
                    android.widget.Toast.makeText(this, "Servidor guardado. Intenta iniciar sesión.", android.widget.Toast.LENGTH_LONG).show()
                } else {
                    android.widget.Toast.makeText(this, "Ingresa una URL válida, por ejemplo https://api.tu-dominio.com", android.widget.Toast.LENGTH_LONG).show()
                }
            }
            .show()
    }
}
