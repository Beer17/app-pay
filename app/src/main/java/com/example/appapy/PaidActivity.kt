package com.example.appapy

import android.content.Intent
import android.animation.ValueAnimator
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton

class PaidActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_paid)

        val totalReceived = intent.getDoubleExtra("total_received", 0.0)
        val amountCents = intent.getLongExtra("amount_cents", 0L)
        val concept = intent.getStringExtra("concept").orEmpty()
        val paymentCount = intent.getIntExtra("payment_count", 1)
        val reference = intent.getStringExtra("reference").orEmpty()

        // Monto confirmado por el servidor
        val displayAmount = if (totalReceived > 0.0) {
            AppData.formatMoneyFromDouble(totalReceived)
        } else {
            AppData.formatMoney(amountCents)
        }

        findViewById<TextView>(R.id.textPaidAmount).text = displayAmount
        findViewById<TextView>(R.id.textPaidDetail).text =
            if (concept.isBlank()) "Pago recibido y confirmado por el servidor" else "Concepto: $concept"
        findViewById<TextView>(R.id.textPaidTotal).text =
            "Total: $displayAmount · Pago $paymentCount/${paymentCount}" +
                if (reference.isNotBlank()) " · Ref. $reference" else ""

        if (!intent.getBooleanExtra("payment_feedback_played", false)) {
            intent.putExtra("payment_feedback_played", true)
            playPaymentFeedback(findViewById(R.id.imagePaidMark))
        }
        val paidTitle = findViewById<TextView>(R.id.textPaidTitle)
        paidTitle.post {
            paidTitle.announceForAccessibility(
                getString(R.string.paid_accessibility_announcement, displayAmount)
            )
        }

        // Crear otro cobro
        findViewById<MaterialButton>(R.id.buttonShowQrAgain).setOnClickListener {
            startActivity(Intent(this, ChargeActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            })
            finish()
        }

        // Volver al Dashboard
        findViewById<MaterialButton>(R.id.buttonPaidHome).setOnClickListener {
            startActivity(Intent(this, DashboardActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
            finish()
        }
    }

    private fun playPaymentFeedback(mark: View) {
        if (AppData.isSoundEnabled(this)) {
            runCatching {
                val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80)
                tone.startTone(ToneGenerator.TONE_PROP_ACK, 250)
                Handler(Looper.getMainLooper()).postDelayed({ tone.release() }, 400L)
            }
        }

        if (AppData.isVibrationEnabled(this)) {
            runCatching {
                val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    getSystemService(VibratorManager::class.java)?.defaultVibrator
                } else {
                    getSystemService(Vibrator::class.java)
                }
                if (vibrator?.hasVibrator() == true) {
                    val pattern = longArrayOf(0L, 100L, 60L, 130L)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
                    } else {
                        @Suppress("DEPRECATION")
                        vibrator.vibrate(pattern, -1)
                    }
                }
            }
        }

        val animationsEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ValueAnimator.areAnimatorsEnabled()
        } else {
            Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        }
        if (animationsEnabled) {
            mark.alpha = 0f
            mark.scaleX = 0.75f
            mark.scaleY = 0.75f
            mark.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(320L).start()
        }
    }
}
