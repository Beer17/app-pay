package com.example.appapy

import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton

class ErrorActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_error)

        val deliveryUncertain = intent.getBooleanExtra("delivery_uncertain", false)
        val errorMessage = intent.getStringExtra("error_message") ?: getString(R.string.error_subtitle)
        findViewById<TextView>(R.id.textErrorMessage).text = if (deliveryUncertain) {
            getString(R.string.error_uncertain_message, errorMessage)
        } else {
            errorMessage
        }

        val retryButton = findViewById<MaterialButton>(R.id.buttonRetry)
        retryButton.text = getString(if (deliveryUncertain) R.string.error_review_history else R.string.error_retry)
        retryButton.setOnClickListener {
            val retryIntent = if (deliveryUncertain) {
                Intent(this, HistoryActivity::class.java)
            } else if (intent.hasExtra("amount_cents")) {
                Intent(this, GeneratingQrActivity::class.java).apply {
                    intent.extras?.let { putExtras(it) }
                }
            } else {
                Intent(this, ChargeActivity::class.java)
            }
            startActivity(retryIntent)
            finish()
        }

        val backButton = findViewById<MaterialButton>(R.id.buttonErrorHome)
        if (deliveryUncertain) backButton.text = getString(R.string.error_back_charge)
        backButton.setOnClickListener {
            val destination = if (deliveryUncertain) {
                Intent(this, ChargeActivity::class.java).apply {
                    putExtra("amount_cents", intent.getLongExtra("amount_cents", 0L))
                    putExtra("concept", intent.getStringExtra("concept"))
                }
            } else {
                Intent(this, DashboardActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
            }
            startActivity(destination)
            finish()
        }
    }
}
