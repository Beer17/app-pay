package com.example.appapy

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GeneratingQrActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_generating_qr)

        val amountCents = intent.getLongExtra("amount_cents", 0L)
        val concept = intent.getStringExtra("concept").orEmpty()
        val freeAmount = intent.getBooleanExtra("free_amount", false)
        val expirationSeconds = intent.getIntExtra("expiration_seconds", 600)

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    ApiClient.createCharge(
                        context = this@GeneratingQrActivity,
                        concept = concept.ifBlank { "Cobro" },
                        amountCents = amountCents,
                        freeAmount = freeAmount,
                        expirationSeconds = expirationSeconds
                    )
                }
            }

            if (isFinishing) return@launch

            result.fold(
                onSuccess = { charge ->
                    startActivity(Intent(this@GeneratingQrActivity, QrActiveActivity::class.java).apply {
                        putExtra("charge_id", charge.id)
                        putExtra("amount_cents", ((charge.amount ?: 0.0) * 100).toLong())
                        putExtra("concept", charge.concept)
                        putExtra("free_amount", charge.freeAmount)
                        putExtra("qr_image", charge.qrImage)
                        putExtra("reference", charge.reference)
                        putExtra("expires_at", charge.expiresAt)
                        putExtra("expiration_seconds", charge.expirationSeconds)
                    })
                    finish()
                },
                onFailure = { e ->
                    val message = when (e) {
                        is ApiException -> e.message ?: "No se pudo crear el cobro"
                        is NetworkException -> e.message ?: "Sin conexión con el servidor"
                        else -> "Error al preparar el cobro"
                    }
                    startActivity(Intent(this@GeneratingQrActivity, ErrorActivity::class.java).apply {
                        putExtra("error_message", message)
                        putExtra("amount_cents", amountCents)
                        putExtra("concept", concept)
                        putExtra("free_amount", freeAmount)
                        putExtra("expiration_seconds", expirationSeconds)
                        putExtra("delivery_uncertain", e is NetworkException || (e is ApiException && e.status >= 500))
                    })
                    finish()
                }
            )
        }
    }
}
