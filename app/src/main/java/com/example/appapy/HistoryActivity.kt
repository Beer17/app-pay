package com.example.appapy

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class HistoryActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_history)
        UiHelper.highlightNav(this, R.id.navHistory)

        // "Cerrar día" — ahora solo es una acción visual; la fuente de verdad es el backend
        findViewById<MaterialButton>(R.id.buttonCloseDay).setOnClickListener {
            android.widget.Toast.makeText(
                this,
                "El corte de caja está disponible en la web. Los cobros del servidor no se eliminan.",
                android.widget.Toast.LENGTH_LONG
            ).show()
        }

        // Navegación inferior
        findViewById<TextView>(R.id.navHome).setOnClickListener {
            startActivity(Intent(this, DashboardActivity::class.java)); finish()
        }
        findViewById<TextView>(R.id.navCharge).setOnClickListener {
            startActivity(Intent(this, ChargeActivity::class.java))
        }
        findViewById<TextView>(R.id.navHistory).setOnClickListener { }
        findViewById<TextView>(R.id.navSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<MaterialButton>(R.id.buttonRetryHistory).setOnClickListener { loadCharges() }
    }

    override fun onResume() {
        super.onResume()
        loadCharges()
    }

    private fun loadCharges() {
        val progressBar = findViewById<ProgressBar?>(R.id.progressHistory)
        val container = findViewById<LinearLayout>(R.id.containerHistory)
        val empty = findViewById<TextView>(R.id.textHistoryEmpty)
        val retry = findViewById<MaterialButton>(R.id.buttonRetryHistory)
        val totalView = findViewById<TextView>(R.id.textHistoryTotal)
        val countView = findViewById<TextView>(R.id.textHistoryCount)

        progressBar?.visibility = View.VISIBLE
        empty.visibility = View.GONE
        retry.visibility = View.GONE
        totalView.text = "—"
        countView.text = "—"
        container.removeAllViews()

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { ApiClient.listCharges(this@HistoryActivity, limit = 100, offset = 0) }
            }

            progressBar?.visibility = View.GONE

            result.fold(
                onSuccess = { list ->
                    val zone = ZoneId.systemDefault()
                    val todayStart = java.time.LocalDate.now(zone).atStartOfDay(zone).toInstant()
                    val paidToday = list.items.filter { charge ->
                        charge.status == "PAID" && runCatching {
                            OffsetDateTime.parse(charge.createdAt).toInstant() >= todayStart
                        }.getOrDefault(false)
                    }
                    val total = paidToday.sumOf { it.totalReceived }
                    totalView.text = AppData.formatMoneyFromDouble(total)
                    countView.text = paidToday.size.toString()
                    renderRows(container, empty, list.items)
                },
                onFailure = { e ->
                    empty.text = getString(
                        if (e is NetworkException) R.string.history_offline else R.string.history_error
                    )
                    empty.visibility = View.VISIBLE
                    retry.visibility = View.VISIBLE
                }
            )
        }
    }

    private fun renderRows(container: LinearLayout, empty: TextView, charges: List<ApiCharge>) {
        if (charges.isEmpty()) {
            empty.text = getString(R.string.history_empty)
            empty.visibility = View.VISIBLE
            return
        }
        empty.visibility = View.GONE

        val fmtDate = DateTimeFormatter.ofPattern("dd/MM HH:mm", Locale.getDefault())
            .withZone(ZoneId.systemDefault())

        charges.forEach { charge ->
            val amount = when {
                charge.status == "PAID" -> AppData.formatMoneyFromDouble(charge.totalReceived)
                charge.amount != null -> AppData.formatMoneyFromDouble(charge.amount)
                else -> "Monto libre"
            }
            val statusLabel = when (charge.status) {
                "PAID" -> "✓ Recibido"
                "EXPIRED" -> "⌛ Vencido"
                "CANCELLED" -> "✕ Cancelado"
                else -> "⏳ Pendiente"
            }
            val timeStr = try {
                fmtDate.format(OffsetDateTime.parse(charge.createdAt).toInstant())
            } catch (_: Exception) { "" }

            val row = TextView(this).apply {
                text = "$amount  ·  ${charge.concept.ifBlank { "Cobro CoDi" }}  ·  $timeStr  ·  $statusLabel"
                setTextColor(ContextCompat.getColor(this@HistoryActivity, R.color.text))
                textSize = 14f
                setPadding(32, 24, 32, 24)
                setBackgroundResource(R.drawable.bg_panel)
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.bottomMargin = (8 * resources.displayMetrics.density).toInt()
            container.addView(row, lp)
        }
    }
}
