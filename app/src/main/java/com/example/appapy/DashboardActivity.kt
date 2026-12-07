package com.example.appapy

import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class DashboardActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_dashboard)
        UiHelper.highlightNav(this, R.id.navHome)

        renderProfile()

        val soundView = findViewById<TextView>(R.id.textActivateSound)
        fun refreshSound() {
            soundView.text = if (AppData.isSoundEnabled(this)) "Sonido activado" else getString(R.string.dashboard_sound_off)
        }
        refreshSound()
        soundView.setOnClickListener {
            AppData.setSoundEnabled(this, !AppData.isSoundEnabled(this))
            refreshSound()
        }

        findViewById<MaterialButton>(R.id.buttonQuickCharge).setOnClickListener {
            startActivity(Intent(this, ChargeActivity::class.java))
        }
        findViewById<MaterialButton>(R.id.buttonQuickHistory).setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }
        findViewById<TextView>(R.id.textReconnecting).setOnClickListener { loadTodaySummary() }
        findViewById<MaterialButton>(R.id.buttonQuickSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        // Navegación inferior
        findViewById<TextView>(R.id.navHome).setOnClickListener { }
        findViewById<TextView>(R.id.navCharge).setOnClickListener {
            startActivity(Intent(this, ChargeActivity::class.java))
        }
        findViewById<TextView>(R.id.navHistory).setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }
        findViewById<TextView>(R.id.navSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        renderProfile()
        loadTodaySummary()
    }

    private fun renderProfile() {
        val name = ApiClient.currentBusinessName(this).ifBlank { AppData.businessName(this) }
        findViewById<TextView>(R.id.textGreeting).text = "Hola, $name"
    }

    private fun loadTodaySummary() {
        val salesView = findViewById<TextView>(R.id.textTodaySales)
        val countView = findViewById<TextView>(R.id.textTodayCharges)
        val statusView = findViewById<TextView>(R.id.textReconnecting)

        statusView.text = getString(R.string.dashboard_loading)
        statusView.visibility = android.view.View.VISIBLE
        statusView.isEnabled = false

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { ApiClient.listCharges(this@DashboardActivity, limit = 100, offset = 0) }
            }
            result.fold(
                onSuccess = { list ->
                    statusView.visibility = android.view.View.GONE
                    val todayStart = todayStartIso()
                    val todayPaid = list.items.filter { charge ->
                        charge.status == "PAID" && charge.createdAt >= todayStart
                    }
                    val total = todayPaid.sumOf { it.totalReceived }
                    val count = todayPaid.size
                    salesView.text = AppData.formatMoneyFromDouble(total)
                    countView.text = count.toString()
                },
                onFailure = {
                    salesView.text = "—"
                    countView.text = "—"
                    statusView.text = getString(R.string.dashboard_summary_error)
                    statusView.contentDescription = getString(R.string.dashboard_retry_summary)
                    statusView.isEnabled = true
                }
            )
        }
    }

    /** Devuelve el inicio del día actual en formato ISO-8601 comparable con `createdAt` del backend. */
    private fun todayStartIso(): String {
        val start = OffsetDateTime.now(ZoneId.systemDefault())
            .toLocalDate()
            .atStartOfDay(ZoneId.systemDefault())
            .toOffsetDateTime()
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(start)
    }
}
