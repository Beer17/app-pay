package com.example.appapy

import android.content.Intent
import android.os.Bundle
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class RegisterActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_register)

        val businessInput = findViewById<EditText>(R.id.inputBusinessName)
        val ownerInput = findViewById<EditText>(R.id.inputOwnerName)
        val emailInput = findViewById<EditText>(R.id.inputEmail)
        val passwordInput = findViewById<EditText>(R.id.inputPassword)
        val confirmInput = findViewById<EditText>(R.id.inputConfirmPassword)
        val registerButton = findViewById<MaterialButton>(R.id.buttonRegister)

        registerButton.setOnClickListener {
            val business = businessInput.text?.toString()?.trim().orEmpty()
            val owner = ownerInput.text?.toString()?.trim().orEmpty()
            val email = emailInput.text?.toString()?.trim().orEmpty()
            val password = passwordInput.text?.toString().orEmpty()
            val confirm = confirmInput.text?.toString().orEmpty()

            if (business.isBlank() || owner.isBlank() || email.isBlank() || password.isBlank()) {
                Toast.makeText(this, "Completa todos los campos", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (password != confirm) {
                Toast.makeText(this, "Las contraseñas no coinciden", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (password.length < 8) {
                Toast.makeText(this, "La contraseña debe tener al menos 8 caracteres", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            setLoading(registerButton, true)

            lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { ApiClient.register(this@RegisterActivity, business, owner, email, password) }
                }
                setLoading(registerButton, false)
                result.fold(
                    onSuccess = {
                        startActivity(Intent(this@RegisterActivity, DashboardActivity::class.java))
                        finishAffinity()
                    },
                    onFailure = { e ->
                        Toast.makeText(this@RegisterActivity, when (e) {
                            is ApiException -> e.message ?: "Error al crear la cuenta"
                            is NetworkException -> e.message ?: "Sin conexión"
                            else -> "No se pudo crear la cuenta"
                        }, Toast.LENGTH_LONG).show()
                    }
                )
            }
        }

        findViewById<TextView>(R.id.textGoLogin).setOnClickListener { finish() }
    }

    private fun setLoading(button: MaterialButton, loading: Boolean) {
        button.isEnabled = !loading
        button.text = if (loading) "Creando cuenta…" else getString(R.string.action_register)
    }
}
