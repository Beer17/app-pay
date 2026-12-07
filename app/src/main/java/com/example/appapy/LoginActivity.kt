package com.example.appapy

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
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
}
