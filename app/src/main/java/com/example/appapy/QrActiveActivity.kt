package com.example.appapy

import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.CountDownTimer
import android.util.Base64
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import java.util.Locale

class QrActiveActivity : AppCompatActivity() {

    private var timer: CountDownTimer? = null
    private var pollingJob: Job? = null
    private var isPolling = false

    private companion object {
        // Intervalo de consulta del estado del cobro (#79): con 2 s el aviso
        // de pago llega en menos de 3 segundos desde que el servidor lo confirma.
        const val POLL_INTERVAL_MS = 2_000L
    }

    // Datos del cobro recibidos desde GeneratingQrActivity
    private lateinit var chargeId: String
    private var amountCents: Long = 0L
    private var concept: String = ""
    private var freeAmount: Boolean = false
    private var expiresAt: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_qr_active)
        if (AppData.isKeepScreenOn(this)) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        chargeId = intent.getStringExtra("charge_id") ?: run {
            finish()
            return
        }
        amountCents = intent.getLongExtra("amount_cents", 0L)
        concept = intent.getStringExtra("concept").orEmpty()
        freeAmount = intent.getBooleanExtra("free_amount", false)
        expiresAt = intent.getStringExtra("expires_at")
        val qrImageBase64 = intent.getStringExtra("qr_image")
        val reference = intent.getStringExtra("reference").orEmpty()
        val expirationSeconds = intent.getIntExtra("expiration_seconds", 600)
        val chargeExpired = intent.getBooleanExtra("charge_expired", false)

        // Monto
        val amountView = findViewById<TextView>(R.id.textQrAmount)
        amountView.text = if (freeAmount && amountCents <= 0L) {
            getString(R.string.charge_free_amount)
        } else {
            AppData.formatMoney(amountCents)
        }

        // Concepto
        val conceptView = findViewById<TextView>(R.id.textQrConcept)
        conceptView.text = concept.ifBlank { getString(R.string.qr_concept_value) }

        // Referencia (campo opcional en el layout — se muestra si existe)
        val referenceView = findViewById<TextView?>(R.id.textQrReference)
        referenceView?.apply {
            if (reference.isNotBlank()) {
                text = "Ref. $reference"
                visibility = View.VISIBLE
            } else {
                visibility = View.GONE
            }
        }

        // Imagen QR
        val qrImageView = findViewById<ImageView?>(R.id.imageQrCode)
        val qrPlaceholder = findViewById<TextView?>(R.id.textQrPlaceholder)
        if (chargeExpired) {
            qrImageView?.visibility = View.GONE
            qrPlaceholder?.apply {
                text = getString(R.string.qr_expired_verifying)
                visibility = View.VISIBLE
            }
        } else if (qrImageView != null && !qrImageBase64.isNullOrBlank()) {
            try {
                val bytes = Base64.decode(qrImageBase64, Base64.DEFAULT)
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bitmap != null) {
                    qrImageView.setImageBitmap(bitmap)
                    qrImageView.visibility = View.VISIBLE
                    qrPlaceholder?.visibility = View.GONE
                } else {
                    qrImageView.visibility = View.GONE
                    qrPlaceholder?.visibility = View.VISIBLE
                }
            } catch (_: Exception) {
                qrImageView.visibility = View.GONE
                qrPlaceholder?.visibility = View.VISIBLE
            }
        } else {
            qrImageView?.visibility = View.GONE
            qrPlaceholder?.visibility = View.VISIBLE
        }

        // Countdown
        val countdownView = findViewById<TextView>(R.id.textQrCountdown)
        if (chargeExpired) countdownView.text = getString(R.string.qr_expired_verifying)
        else startCountdown(countdownView, expiresAt, expirationSeconds)

        // Cancelar
        findViewById<MaterialButton>(R.id.buttonCancelQr).setOnClickListener { finish() }
        val retryStatusButton = findViewById<MaterialButton>(R.id.buttonRetryStatus)
        retryStatusButton.setOnClickListener {
            if (isPolling) return@setOnClickListener
            retryStatusButton.isEnabled = false
            retryStatusButton.text = getString(R.string.qr_checking)
            lifecycleScope.launch {
                isPolling = true
                try {
                    checkChargeStatus()
                } finally {
                    isPolling = false
                    if (!isFinishing) {
                        retryStatusButton.isEnabled = true
                        retryStatusButton.text = getString(R.string.qr_retry_status)
                    }
                }
            }
        }

        // Polling del estado: primera consulta inmediata y luego cada
        // POLL_INTERVAL_MS, para avisar el pago en menos de 3 segundos (#79).
        startPolling()
    }

    // ------------------------------------------------------------------
    // Countdown
    // ------------------------------------------------------------------

    private fun startCountdown(view: TextView, expiresAt: String?, expirationSeconds: Int) {
        val remainingMs: Long = when {
            expiresAt != null -> {
                try {
                    val expiry = OffsetDateTime.parse(expiresAt).toInstant().toEpochMilli()
                    maxOf(0L, expiry - System.currentTimeMillis())
                } catch (_: Exception) {
                    expirationSeconds * 1000L
                }
            }
            expirationSeconds > 0 -> expirationSeconds * 1000L
            else -> 0L
        }

        if (remainingMs <= 0L) {
            view.text = "Sin vencimiento"
            return
        }

        timer = object : CountDownTimer(remainingMs, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                val totalSec = millisUntilFinished / 1000L
                val min = totalSec / 60
                val sec = totalSec % 60
                view.text = String.format(Locale.getDefault(), "Expira en %02d:%02d", min, sec)
            }

            override fun onFinish() {
                view.text = getString(R.string.qr_expired_verifying)
            }
        }.start()
    }

    // ------------------------------------------------------------------
    // Polling
    // ------------------------------------------------------------------

    private fun startPolling() {
        pollingJob?.cancel()
        pollingJob = lifecycleScope.launch {
            while (isActive) {
                if (!isPolling) {
                    isPolling = true
                    try {
                        checkChargeStatus()
                    } finally {
                        isPolling = false
                    }
                }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private suspend fun checkChargeStatus() {
        val result = withContext(Dispatchers.IO) {
            runCatching { ApiClient.getCharge(this@QrActiveActivity, chargeId) }
        }
        if (isFinishing) return

        result.fold(
            onSuccess = { charge ->
                findViewById<TextView>(R.id.textQrNetworkStatus).visibility = View.GONE
                findViewById<MaterialButton>(R.id.buttonRetryStatus).visibility = View.GONE
                when (charge.status) {
                    "PAID" -> {
                        pollingJob?.cancel()
                        timer?.cancel()
                        startActivity(Intent(this, PaidActivity::class.java).apply {
                            putExtra("charge_id", charge.id)
                            putExtra("amount_cents", ((charge.totalReceived) * 100).toLong())
                            putExtra("concept", charge.concept)
                            putExtra("free_amount", charge.freeAmount)
                            putExtra("total_received", charge.totalReceived)
                            putExtra("payment_count", charge.paymentCount)
                            putExtra("reference", charge.reference)
                        })
                        finish()
                    }
                    "EXPIRED" -> {
                        pollingJob?.cancel()
                        timer?.cancel()
                        startActivity(Intent(this, ExpiredQrActivity::class.java).apply {
                            putExtra("charge_id", charge.id)
                            putExtra("amount_cents", amountCents)
                            putExtra("concept", concept)
                            putExtra("free_amount", freeAmount)
                            putExtra("expiration_seconds", charge.expirationSeconds)
                            putExtra("charge_expired", true)
                            putExtra("reference", charge.reference)
                        })
                        finish()
                    }
                    else -> { /* PENDING — seguir esperando */ }
                }
            },
            onFailure = {
                findViewById<TextView>(R.id.textQrNetworkStatus).visibility = View.VISIBLE
                findViewById<MaterialButton>(R.id.buttonRetryStatus).visibility = View.VISIBLE
            }
        )
    }

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    override fun onDestroy() {
        timer?.cancel()
        pollingJob?.cancel()
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDestroy()
    }
}
