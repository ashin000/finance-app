package com.payvoice.ai.finance

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Native-owned state that must survive without the Flutter engine running: the daily spend
 * limit, today's running spend and the duplicate-notification window.
 *
 * It deliberately lives in its own SharedPreferences file. The `FlutterSharedPreferences`
 * file encodes doubles in a plugin-specific way, which made reads from Kotlin unreliable;
 * here the types are ours, and Flutter talks to this store over the method channel instead.
 */
object NativeStore {

    private const val FILE = "payvoice_native"

    private const val KEY_DAILY_LIMIT = "daily_limit"
    private const val KEY_SPEND_DATE = "spend_date"
    private const val KEY_SPEND_TODAY = "spend_today"
    private const val KEY_LIMIT_ALERTED = "limit_alerted"
    private const val KEY_RECENT_TXNS = "recent_txns"
    private const val KEY_TXN_NOTIFICATIONS = "txn_notifications"

    /** Same amount + direction inside this window is treated as one transaction. */
    private const val DUPLICATE_WINDOW_MS = 120_000L
    private const val RECENT_HISTORY = 24

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun todayKey(now: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now))

    // ------------------------------------------------------------ daily limit

    /** 0 means "no limit configured". */
    fun dailyLimit(context: Context): Double =
        prefs(context).getFloat(KEY_DAILY_LIMIT, 0f).toDouble()

    fun setDailyLimit(context: Context, limit: Double) {
        prefs(context).edit()
            .putFloat(KEY_DAILY_LIMIT, limit.toFloat())
            .putBoolean(KEY_LIMIT_ALERTED, false)
            .apply()
    }

    fun spentToday(context: Context): Double {
        val p = prefs(context)
        if (p.getString(KEY_SPEND_DATE, "") != todayKey()) return 0.0
        return p.getFloat(KEY_SPEND_TODAY, 0f).toDouble()
    }

    /** Adds an expense to today's running total and returns the new total. */
    fun addSpend(context: Context, amount: Double): Double {
        val p = prefs(context)
        val today = todayKey()
        val base = if (p.getString(KEY_SPEND_DATE, "") == today) p.getFloat(KEY_SPEND_TODAY, 0f).toDouble() else 0.0
        val updated = base + amount
        p.edit()
            .putString(KEY_SPEND_DATE, today)
            .putFloat(KEY_SPEND_TODAY, updated.toFloat())
            .apply()
        return updated
    }

    /** Flutter owns the full ledger, so it can overwrite the native counter on sync. */
    fun setSpend(context: Context, amount: Double, date: String) {
        val p = prefs(context)
        val editor = p.edit()
            .putString(KEY_SPEND_DATE, date)
            .putFloat(KEY_SPEND_TODAY, amount.toFloat())
        val limit = p.getFloat(KEY_DAILY_LIMIT, 0f).toDouble()
        if (limit <= 0.0 || amount <= limit) editor.putBoolean(KEY_LIMIT_ALERTED, false)
        editor.apply()
    }

    fun wasLimitAlertedToday(context: Context): Boolean {
        val p = prefs(context)
        if (p.getString(KEY_SPEND_DATE, "") != todayKey()) return false
        return p.getBoolean(KEY_LIMIT_ALERTED, false)
    }

    fun markLimitAlerted(context: Context) {
        prefs(context).edit().putBoolean(KEY_LIMIT_ALERTED, true).apply()
    }

    fun statusJson(context: Context): String {
        val p = prefs(context)
        return JSONObject().apply {
            put("limit", p.getFloat(KEY_DAILY_LIMIT, 0f).toDouble())
            put("spentToday", spentToday(context))
            put("date", todayKey())
            put("alerted", wasLimitAlertedToday(context))
        }.toString()
    }

    // ------------------------------------------------- transaction notifications

    fun transactionNotificationsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TXN_NOTIFICATIONS, true)

    fun setTransactionNotificationsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TXN_NOTIFICATIONS, enabled).apply()
    }

    // ------------------------------------------------------------- duplicates

    /**
     * Banks and UPI apps often announce the same payment twice (app push + SMS), and Android
     * re-posts a notification whenever it is updated. Both would otherwise double-count spend.
     */
    fun isDuplicate(context: Context, signature: String, now: Long = System.currentTimeMillis()): Boolean {
        val p = prefs(context)
        val history = try {
            JSONArray(p.getString(KEY_RECENT_TXNS, "[]") ?: "[]")
        } catch (e: Exception) {
            JSONArray()
        }

        val kept = JSONArray()
        var duplicate = false
        for (i in 0 until history.length()) {
            val entry = history.optJSONObject(i) ?: continue
            val at = entry.optLong("at", 0L)
            if (now - at > DUPLICATE_WINDOW_MS) continue
            if (entry.optString("sig") == signature) duplicate = true
            kept.put(entry)
        }

        if (!duplicate) {
            kept.put(JSONObject().put("sig", signature).put("at", now))
        }

        val trimmed = JSONArray()
        val from = maxOf(0, kept.length() - RECENT_HISTORY)
        for (i in from until kept.length()) trimmed.put(kept.get(i))
        p.edit().putString(KEY_RECENT_TXNS, trimmed.toString()).apply()

        return duplicate
    }

    fun signatureFor(amount: Double, type: String, counterparty: String): String =
        "$type|${String.format(Locale.US, "%.2f", amount)}|${counterparty.lowercase().take(16)}"
}
