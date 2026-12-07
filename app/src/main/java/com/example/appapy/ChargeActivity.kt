package com.example.appapy

import android.content.Intent
import android.os.Bundle
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton

class ChargeActivity : AppCompatActivity() {
    private var rawAmount: String = "0"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_charge)
        UiHelper.highlightNav(this, R.id.navCharge)

        val amountView = findViewById<TextView>(R.id.textAmount)
        val conceptInput = findViewById<EditText>(R.id.inputConcept)
        if (intent.hasExtra("amount_cents")) {
            val cents = intent.getLongExtra("amount_cents", 0L).coerceAtLeast(0L)
            rawAmount = "${cents / 100}.${(cents % 100).toString().padStart(2, '0')}"
            conceptInput.setText(intent.getStringExtra("concept").orEmpty())
        }

        fun refreshAmount() {
            amountView.text = AppData.formatAmountInput(rawAmount)
        }

        val digitKeys = mapOf(
            R.id.key1 to "1", R.id.key2 to "2", R.id.key3 to "3",
            R.id.key4 to "4", R.id.key5 to "5", R.id.key6 to "6",
            R.id.key7 to "7", R.id.key8 to "8", R.id.key9 to "9",
            R.id.key0 to "0"
        )
        digitKeys.forEach { (id, digit) ->
            findViewById<MaterialButton>(id).setOnClickListener {
                if (rawAmount.contains('.')) {
                    if (rawAmount.substringAfter('.').length < 2) rawAmount += digit
                } else if (rawAmount.trimStart('0').length < 6) {
                    rawAmount = if (rawAmount == "0") digit else rawAmount + digit
                    refreshAmount()
                }
            }
        }
        findViewById<MaterialButton>(R.id.keyDot).setOnClickListener {
            if (!rawAmount.contains('.')) rawAmount += "."
            refreshAmount()
        }
        findViewById<MaterialButton>(R.id.keyBack).setOnClickListener {
            rawAmount = rawAmount.dropLast(1).ifEmpty { "0" }
            refreshAmount()
        }

        fun goToGenerating(freeAmount: Boolean) {
            val cents = if (freeAmount) 0L else AppData.centsFromDigits(rawAmount)
            if (!freeAmount && cents <= 0L) return
            startActivity(Intent(this, GeneratingQrActivity::class.java).apply {
                putExtra("amount_cents", cents)
                putExtra("concept", conceptInput.text?.toString()?.trim().orEmpty())
                putExtra("free_amount", freeAmount)
                putExtra("expiration_seconds", 600)   // 10 minutos por defecto
            })
        }

        findViewById<MaterialButton>(R.id.buttonCharge).setOnClickListener { goToGenerating(false) }
        findViewById<MaterialButton>(R.id.buttonFreeAmount).setOnClickListener { goToGenerating(true) }

        // Navegación inferior
        findViewById<TextView>(R.id.navHome).setOnClickListener {
            startActivity(Intent(this, DashboardActivity::class.java)); finish()
        }
        findViewById<TextView>(R.id.navCharge).setOnClickListener { }
        findViewById<TextView>(R.id.navHistory).setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }
        findViewById<TextView>(R.id.navSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        refreshAmount()
    }
}
