package com.payvoice.ai.finance

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.annotation.NonNull
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import io.flutter.embedding.android.FlutterFragmentActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterFragmentActivity() {
    private val CHANNEL = "com.payvoice.ai/notifications"
    private val POST_NOTIFICATIONS_REQUEST = 9021

    override fun configureFlutterEngine(@NonNull flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, CHANNEL).setMethodCallHandler { call, result ->
            when (call.method) {
                "isNotificationListenerPermissionGranted" -> {
                    result.success(isNotificationListenerPermissionGranted())
                }
                "openNotificationListenerSettings" -> {
                    openNotificationListenerSettings()
                    result.success(true)
                }
                "getPendingTransactions" -> {
                    result.success(getPendingTransactions())
                }
                "openBiometricSettings" -> {
                    openBiometricSettings()
                    result.success(true)
                }
                "setDailyLimit" -> {
                    val limit = (call.argument<Double>("limit")) ?: 0.0
                    NativeStore.setDailyLimit(applicationContext, limit)
                    result.success(true)
                }
                "getDailySpendStatus" -> {
                    result.success(NativeStore.statusJson(applicationContext))
                }
                "syncDailySpend" -> {
                    val spent = (call.argument<Double>("spentToday")) ?: 0.0
                    val date = call.argument<String>("date") ?: NativeStore.todayKey()
                    NativeStore.setSpend(applicationContext, spent, date)
                    result.success(true)
                }
                "setTransactionNotifications" -> {
                    val enabled = call.argument<Boolean>("enabled") ?: true
                    NativeStore.setTransactionNotificationsEnabled(applicationContext, enabled)
                    result.success(true)
                }
                "areAlertNotificationsEnabled" -> {
                    result.success(areAlertNotificationsEnabled())
                }
                "requestAlertNotificationsPermission" -> {
                    requestAlertNotificationsPermission()
                    result.success(true)
                }
                else -> {
                    result.notImplemented()
                }
            }
        }
    }

    private fun isNotificationListenerPermissionGranted(): Boolean {
        val cn = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
        val packageName = packageName
        return cn != null && cn.contains(packageName)
    }

    private fun openNotificationListenerSettings() {
        val intent = Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    private fun getPendingTransactions(): String {
        val prefs = getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        val listStr = prefs.getString("flutter.pending_transactions", "[]") ?: "[]"

        // Clear the cache after retrieval
        prefs.edit().putString("flutter.pending_transactions", "[]").apply()
        return listStr
    }

    /** Whether PayVoice may post its own limit/transaction alerts. */
    private fun areAlertNotificationsEnabled(): Boolean =
        NotificationManagerCompat.from(this).areNotificationsEnabled()

    private fun requestAlertNotificationsPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    POST_NOTIFICATIONS_REQUEST
                )
                return
            }
        }
        // Already granted, or pre-Android 13: send the user to the app's notification settings
        // so they can re-enable a channel they turned off.
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
        } catch (e: Exception) {
            val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(android.net.Uri.parse("package:$packageName"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(fallback)
        }
    }

    private fun openBiometricSettings() {
        val intent = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_BIOMETRIC_ENROLL).apply {
                putExtra(Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED,
                    android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG)
            }
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
        } catch (e: Exception) {
            val fallbackIntent = Intent(Settings.ACTION_SECURITY_SETTINGS)
            fallbackIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(fallbackIntent)
        }
    }
}
