package com.payvoice.ai.finance

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class NotificationService : NotificationListenerService(), TextToSpeech.OnInitListener {

    private val TAG = "PayVoiceNotification"
    private var tts: TextToSpeech? = null
    private var isTtsReady = false

    companion object {
        const val CHANNEL_ALERTS = "payvoice_alerts"
        const val CHANNEL_TRANSACTIONS = "payvoice_transactions"
        private const val ALERT_NOTIFICATION_ID = 7101
        private const val TRANSACTION_NOTIFICATION_ID = 7102
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        initializeTTS()
        Log.d(TAG, "Notification Service Created")
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
        Log.d(TAG, "Notification Service Destroyed")
    }

    private fun initializeTTS() {
        tts = TextToSpeech(applicationContext, this)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isTtsReady = true
            updateTTSLanguage()
            Log.d(TAG, "TTS Initialized Successfully")
        } else {
            Log.e(TAG, "TTS Initialization Failed")
        }
    }

    private fun updateTTSLanguage() {
        if (!isTtsReady || tts == null) return
        val prefs = flutterPrefs()
        val langCode = prefs.getString("flutter.language", "en") ?: "en"
        val locale = when (langCode) {
            "hi" -> Locale("hi", "IN")
            "kn" -> Locale("kn", "IN")
            "ta" -> Locale("ta", "IN")
            else -> Locale.US
        }
        val result = tts?.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            Log.e(TAG, "Language $langCode is not supported or missing data")
            tts?.setLanguage(Locale.US)
        }
    }

    private fun flutterPrefs(): SharedPreferences =
        getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null) return

        val sourcePackage = sbn.packageName
        // Never react to our own alerts - that would feed spend back into itself.
        if (sourcePackage == packageName) return

        val extras = sbn.notification.extras
        val title = extras.getCharSequence("android.title")?.toString()
        val text = (extras.getCharSequence("android.bigText")
            ?: extras.getCharSequence("android.text")
            ?: extras.getCharSequence("android.infoText")
            ?: extras.getCharSequence("android.subText")
            ?: title)?.toString()

        if (text.isNullOrEmpty()) return

        if (!isPackageEnabled(sourcePackage)) {
            Log.d(TAG, "Package $sourcePackage is not a supported/enabled money source. Skipping.")
            return
        }

        val parsed = TransactionParser.parse(title, text, sourcePackage)
        if (parsed == null) {
            Log.d(TAG, "Not a bank credit/debit notification. Skipping: $title | $text")
            return
        }

        val counterparty = if (parsed.sender.isNotEmpty()) parsed.sender else parsed.receiver
        val signature = NativeStore.signatureFor(parsed.amount, parsed.type, counterparty)
        if (NativeStore.isDuplicate(applicationContext, signature)) {
            Log.d(TAG, "Duplicate announcement for $signature within the dedupe window. Skipping.")
            return
        }

        Log.d(TAG, "Parsed transaction: ${parsed.type} ${parsed.amount} (confidence ${parsed.confidence})")

        saveTransactionToSharedPrefs(parsed)
        speakTransaction(parsed)
        showTransactionNotification(parsed)
        checkDailyLimit(parsed)

        sendBroadcast(Intent("com.payvoice.ai.NEW_TRANSACTION"))
    }

    /**
     * Supported money apps only, minus anything the user switched off in Settings.
     */
    private fun isPackageEnabled(packageName: String): Boolean {
        if (!TransactionParser.isSupportedPackage(packageName)) return false
        return flutterPrefs().getBoolean("flutter.app_enabled_$packageName", true)
    }

    // ------------------------------------------------------------ daily limit

    private fun checkDailyLimit(tx: TransactionParser.Result) {
        if (tx.type != "Expense") return

        val limit = NativeStore.dailyLimit(applicationContext)
        val spent = NativeStore.addSpend(applicationContext, tx.amount)
        if (limit <= 0.0) return
        if (spent <= limit) return
        if (NativeStore.wasLimitAlertedToday(applicationContext)) return

        NativeStore.markLimitAlerted(applicationContext)
        val over = spent - limit
        showLimitExceededNotification(limit, spent, over)
        speakLimitExceeded(limit, spent)
    }

    private fun showLimitExceededNotification(limit: Double, spent: Double, over: Double) {
        val body = "Today's spend ₹${money(spent)} crossed your ₹${money(limit)} daily limit by ₹${money(over)}."
        val notification = NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_payvoice)
            .setContentTitle("Daily spend limit exceeded")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$body\n\nPause non-essential payments for the rest of the day, or raise the limit in Budgets if this was planned."))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(appIntent())
            .build()
        notify(ALERT_NOTIFICATION_ID, notification)
    }

    private fun showTransactionNotification(tx: TransactionParser.Result) {
        if (!NativeStore.transactionNotificationsEnabled(applicationContext)) return

        val counterparty = when {
            tx.sender.isNotEmpty() -> tx.sender
            tx.receiver.isNotEmpty() -> tx.receiver
            else -> tx.upiApp
        }
        val isCredit = tx.type != "Expense"
        val title = if (isCredit) "₹${money(tx.amount)} received" else "₹${money(tx.amount)} paid"
        val detail = buildString {
            append(if (isCredit) "From $counterparty" else "To $counterparty")
            if (tx.bank.isNotEmpty()) append(" · ${tx.bank}")
            append(" · tracked by PayVoice")
        }

        val notification = NotificationCompat.Builder(this, CHANNEL_TRANSACTIONS)
            .setSmallIcon(R.drawable.ic_stat_payvoice)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$detail\n${dailyLimitHint()}"))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .setContentIntent(appIntent())
            .build()
        notify(TRANSACTION_NOTIFICATION_ID, notification)
    }

    /** A one-line "how much room is left today" tip shown under each detected payment. */
    private fun dailyLimitHint(): String {
        val limit = NativeStore.dailyLimit(applicationContext)
        if (limit <= 0.0) return "Set a daily limit in Budgets to get spend alerts."
        val spent = NativeStore.spentToday(applicationContext)
        val left = limit - spent
        return if (left >= 0) {
            "₹${money(left)} left of today's ₹${money(limit)} limit."
        } else {
            "₹${money(-left)} over today's ₹${money(limit)} limit."
        }
    }

    private fun appIntent(): PendingIntent? {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return null
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun notify(id: Int, notification: android.app.Notification) {
        try {
            NotificationManagerCompat.from(this).notify(id, notification)
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS not granted (Android 13+); the in-app alert still shows.
            Log.w(TAG, "Cannot post notification: ${e.message}")
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val alerts = NotificationChannel(
            CHANNEL_ALERTS,
            "Spend limit alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply { description = "Warns you when a payment pushes you past your daily spend limit." }

        val transactions = NotificationChannel(
            CHANNEL_TRANSACTIONS,
            "Detected transactions",
            NotificationManager.IMPORTANCE_LOW
        ).apply { description = "Confirms each bank credit/debit PayVoice has recorded." }

        manager.createNotificationChannel(alerts)
        manager.createNotificationChannel(transactions)
    }

    private fun money(value: Double): String =
        if (value % 1.0 == 0.0) value.toLong().toString() else String.format(Locale.US, "%.2f", value)

    // ------------------------------------------------------------- persistence

    private fun saveTransactionToSharedPrefs(tx: TransactionParser.Result) {
        val prefs = flutterPrefs()
        val jsonArrayStr = prefs.getString("flutter.pending_transactions", "[]") ?: "[]"

        try {
            val jsonArray = JSONArray(jsonArrayStr)
            val txJson = JSONObject().apply {
                put("amount", tx.amount)
                put("type", tx.type)
                put("sender", tx.sender)
                put("receiver", tx.receiver)
                put("merchant", tx.merchant)
                put("bank", tx.bank)
                put("upiApp", tx.upiApp)
                put("timestamp", System.currentTimeMillis())
                put("notificationText", tx.notificationText)
                put("confidence", tx.confidence)
            }
            jsonArray.put(txJson)
            prefs.edit().putString("flutter.pending_transactions", jsonArray.toString()).apply()
            Log.d(TAG, "Transaction cached for the Flutter ledger")
        } catch (e: Exception) {
            Log.e(TAG, "Error saving transaction to SharedPreferences: ${e.message}")
        }
    }

    private fun getSafeFloat(prefs: SharedPreferences, key: String, defaultVal: Float): Float {
        try {
            return prefs.getFloat(key, defaultVal)
        } catch (e: Exception) {
            try {
                // If stored as double (long bits representation), try reading as Long
                val longBits = prefs.getLong(key, 0L)
                if (longBits != 0L) {
                    return java.lang.Double.longBitsToDouble(longBits).toFloat()
                }
            } catch (ex: Exception) {
                // Ignore
            }
            try {
                // If stored as string representation of double
                val strVal = prefs.getString(key, null)
                if (strVal != null) {
                    return java.lang.Float.parseFloat(strVal)
                }
            } catch (ex: Exception) {
                // Ignore
            }
        }
        return defaultVal
    }

    // --------------------------------------------------------------- speaking

    private fun ttsAllowed(): Boolean {
        val prefs = flutterPrefs()
        if (!prefs.getBoolean("flutter.enable_voice_alerts", true)) {
            Log.d(TAG, "TTS announcements are disabled. Silence.")
            return false
        }
        if (prefs.getBoolean("flutter.silent_hours_enabled", false)) {
            val startStr = prefs.getString("flutter.silent_hours_start", "22:00") ?: "22:00"
            val endStr = prefs.getString("flutter.silent_hours_end", "06:00") ?: "06:00"
            if (isCurrentTimeInSilentHours(startStr, endStr)) {
                Log.d(TAG, "Currently in silent hours. Silence.")
                return false
            }
        }
        return true
    }

    private fun speak(text: String, utteranceId: String) {
        val speechRate = getSafeFloat(flutterPrefs(), "flutter.tts_speed", 1.0f)
        tts?.setSpeechRate(speechRate)
        val params = Bundle()
        params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        tts?.speak(text, TextToSpeech.QUEUE_ADD, params, utteranceId)
        Log.d(TAG, "Announced: $text")
    }

    private fun speakTransaction(tx: TransactionParser.Result) {
        if (!ttsAllowed()) return
        updateTTSLanguage()
        val langCode = flutterPrefs().getString("flutter.language", "en") ?: "en"
        speak(generateAnnouncement(tx, langCode), "transaction_speech_id")
    }

    private fun speakLimitExceeded(limit: Double, spent: Double) {
        if (!ttsAllowed()) return
        updateTTSLanguage()
        val langCode = flutterPrefs().getString("flutter.language", "en") ?: "en"
        val limitText = money(limit)
        val spentText = money(spent)
        val message = when (langCode) {
            "hi" -> "Saavdhaan. Aaj ka kharch $spentText rupaye ho gaya hai. Aapki daily limit $limitText rupaye se zyada hai."
            "kn" -> "ಎಚ್ಚರಿಕೆ. ಇಂದಿನ ಖರ್ಚು $spentText ರೂಪಾಯಿ ಆಗಿದೆ. ನಿಮ್ಮ ದೈನಂದಿನ ಮಿತಿ $limitText ರೂಪಾಯಿ ಮೀರಿದೆ."
            "ta" -> "எச்சரிக்கை. இன்றைய செலவு $spentText ரூபாய் ஆகிவிட்டது. உங்கள் தினசரி வரம்பு $limitText ரூபாயை தாண்டிவிட்டது."
            else -> "Alert. Today's spending is $spentText rupees. You have exceeded your daily limit of $limitText rupees."
        }
        speak(message, "limit_exceeded_speech_id")
    }

    private fun isCurrentTimeInSilentHours(start: String, end: String): Boolean {
        try {
            val sdf = java.text.SimpleDateFormat("HH:mm", Locale.US)
            val nowStr = sdf.format(java.util.Date())
            val nowTime = sdf.parse(nowStr)
            val startTime = sdf.parse(start)
            val endTime = sdf.parse(end)

            if (nowTime == null || startTime == null || endTime == null) return false

            return if (startTime.before(endTime)) {
                nowTime.after(startTime) && nowTime.before(endTime)
            } else {
                // Over midnight silent hours (e.g. 22:00 to 06:00)
                nowTime.after(startTime) || nowTime.before(endTime)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error calculating silent hours: ${e.message}")
            return false
        }
    }

    private fun generateAnnouncement(tx: TransactionParser.Result, lang: String): String {
        val amountText = money(tx.amount)

        return when (lang) {
            "hi" -> { // Hindi
                when (tx.type) {
                    "Income" -> {
                        val senderName = if (tx.sender.isNotEmpty()) tx.sender else "अज्ञात"
                        "$senderName se $amountText rupaye praapt hue."
                    }
                    "Expense" -> {
                        val recName = if (tx.receiver.isNotEmpty()) tx.receiver else "व्यापारी"
                        "$recName ko $amountText rupaye ka bhugtan kiya gaya."
                    }
                    "Refund" -> "Rupaye $amountText ka refund mila."
                    "Cashback" -> "Rupaye $amountText ka cashback mila."
                    else -> "Rupaye $amountText ki transaction hui."
                }
            }
            "kn" -> { // Kannada
                when (tx.type) {
                    "Income" -> {
                        val senderName = if (tx.sender.isNotEmpty()) tx.sender else "ಯಾರೋ"
                        "$senderName ಇಂದ $amountText ರೂಪಾಯಿ ಸ್ವೀಕರಿಸಲಾಗಿದೆ."
                    }
                    "Expense" -> {
                        val recName = if (tx.receiver.isNotEmpty()) tx.receiver else "ವ್ಯಾಪಾರಿ"
                        "$recName ಗೆ $amountText ರೂಪಾಯಿ ಪಾವತಿಸಲಾಗಿದೆ."
                    }
                    "Refund" -> "$amountText ರೂಪಾಯಿ ಮರುಪಾವತಿ ಪಡೆಯಲಾಗಿದೆ."
                    "Cashback" -> "$amountText ರೂಪಾಯಿ ಕ್ಯಾಶ್‌ಬ್ಯಾಕ್ ಪಡೆಯಲಾಗಿದೆ."
                    else -> "$amountText ರೂಪಾಯಿ ವಹಿವಾಟು ಪತ್ತೆಯಾಗಿದೆ."
                }
            }
            "ta" -> { // Tamil
                when (tx.type) {
                    "Income" -> {
                        val senderName = if (tx.sender.isNotEmpty()) tx.sender else "யாரோ"
                        "$senderName இடமிருந்து $amountText ரூபாய் பெறப்பட்டது."
                    }
                    "Expense" -> {
                        val recName = if (tx.receiver.isNotEmpty()) tx.receiver else "வணிகர்"
                        "$recName க்கு $amountText ரூபாய் செலுத்தப்பட்டது."
                    }
                    "Refund" -> "ரூபாய் $amountText திரும்பப் பெறப்பட்டது."
                    "Cashback" -> "ரூபாய் $amountText கேஷ்பேக் பெறப்பட்டது."
                    else -> "ரூபாய் $amountText பரிவர்த்தனை செய்யப்பட்டது."
                }
            }
            else -> { // English (default)
                when (tx.type) {
                    "Income" -> {
                        val senderName = if (tx.sender.isNotEmpty()) tx.sender else "someone"
                        "Rupees $amountText received from $senderName."
                    }
                    "Expense" -> {
                        val recName = if (tx.receiver.isNotEmpty()) tx.receiver else "merchant"
                        "Rupees $amountText paid to $recName."
                    }
                    "Refund" -> "Refund of Rupees $amountText received."
                    "Cashback" -> "Cashback of Rupees $amountText received."
                    else -> "Transaction of Rupees $amountText detected."
                }
            }
        }
    }
}
