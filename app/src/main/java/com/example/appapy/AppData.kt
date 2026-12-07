package com.example.appapy

import android.content.Context
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Locale

/**
 * Preferencias locales de UI: nombre de negocio (caché), email (caché) y
 * opciones de sonido/vibración/pantalla.
 *
 * La fuente de verdad de cobros y sesión está en el backend.
 * El token de sesión se almacena en EncryptedSharedPreferences via ApiClient.
 */
object AppData {
    private const val PREFS = "appapy_prefs"
    private const val KEY_BUSINESS = "business_name"
    private const val KEY_EMAIL = "email"
    private const val KEY_OWNER = "owner_name"
    private const val KEY_SOUND = "sound_enabled"
    private const val KEY_VIBRATION = "vibration_enabled"
    private const val KEY_KEEP_SCREEN = "keep_screen_on"

    fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun saveProfile(context: Context, business: String, owner: String, email: String) {
        prefs(context).edit()
            .putString(KEY_BUSINESS, business)
            .putString(KEY_OWNER, owner)
            .putString(KEY_EMAIL, email)
            .apply()
    }

    fun businessName(context: Context): String =
        prefs(context).getString(KEY_BUSINESS, "Mi negocio").orEmpty().ifBlank { "Mi negocio" }

    fun ownerName(context: Context): String =
        prefs(context).getString(KEY_OWNER, "").orEmpty()

    fun email(context: Context): String =
        prefs(context).getString(KEY_EMAIL, "").orEmpty()

    fun isSoundEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_SOUND, true)
    fun setSoundEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SOUND, enabled).apply()
    }

    fun isVibrationEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_VIBRATION, true)
    fun setVibrationEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_VIBRATION, enabled).apply()
    }

    fun isKeepScreenOn(context: Context): Boolean = prefs(context).getBoolean(KEY_KEEP_SCREEN, false)
    fun setKeepScreenOn(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_KEEP_SCREEN, enabled).apply()
    }

    // ------------------------------------------------------------------
    // Formato de dinero
    // ------------------------------------------------------------------

    fun formatMoney(cents: Long): String {
        val amount = cents / 100.0
        val nf = NumberFormat.getCurrencyInstance(Locale("es", "MX"))
        return nf.format(amount)
    }

    fun formatMoneyFromDouble(amount: Double): String {
        val nf = NumberFormat.getCurrencyInstance(Locale("es", "MX"))
        return nf.format(amount)
    }

    fun formatAmountInput(rawAmount: String): String {
        val input = rawAmount.filter { it.isDigit() || it == '.' }
        val cents = centsFromDigits(input)
        val formatted = formatMoney(cents)
        if (input.endsWith('.')) {
            val separator = DecimalFormatSymbols.getInstance(Locale("es", "MX")).decimalSeparator.toString()
            return formatted.substringBeforeLast(separator, formatted) + separator
        }
        return formatted
    }

    fun centsFromDigits(rawAmount: String): Long {
        val input = rawAmount.filter { it.isDigit() || it == '.' }
        val parts = input.split('.', limit = 2)
        val whole = parts.firstOrNull().orEmpty().toLongOrNull() ?: 0L
        val fraction = parts.getOrNull(1).orEmpty().take(2).padEnd(2, '0').toLongOrNull() ?: 0L
        return whole * 100L + fraction
    }
}
