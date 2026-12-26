import 'dart:convert';
import 'package:flutter/services.dart';
import 'package:flutter/foundation.dart';
import '../../models/transaction_model.dart';

/// Snapshot of the daily spend limit as the native listener sees it.
///
/// The limit lives natively too, because the background notification listener has to
/// decide whether to raise a "limit exceeded" alert while Flutter is not running.
class DailySpendStatus {
  final double limit;
  final double spentToday;
  final String date;
  final bool alerted;

  const DailySpendStatus({
    this.limit = 0.0,
    this.spentToday = 0.0,
    this.date = '',
    this.alerted = false,
  });

  bool get hasLimit => limit > 0;
  bool get isExceeded => hasLimit && spentToday > limit;
  double get remaining => hasLimit ? limit - spentToday : 0.0;

  factory DailySpendStatus.fromJson(Map<String, dynamic> json) {
    return DailySpendStatus(
      limit: (json['limit'] as num?)?.toDouble() ?? 0.0,
      spentToday: (json['spentToday'] as num?)?.toDouble() ?? 0.0,
      date: json['date'] as String? ?? '',
      alerted: json['alerted'] as bool? ?? false,
    );
  }
}

class MethodChannelService {
  static const MethodChannel _channel = MethodChannel('com.payvoice.ai/notifications');

  static final MethodChannelService instance = MethodChannelService._internal();
  MethodChannelService._internal();

  // Check if NotificationListenerService access is enabled
  Future<bool> isNotificationPermissionGranted() async {
    if (kIsWeb) return true;
    try {
      final bool granted = await _channel.invokeMethod('isNotificationListenerPermissionGranted');
      return granted;
    } on PlatformException catch (e) {
      debugPrint("Failed to check notification permission: ${e.message}");
      return false;
    }
  }

  // Request NotificationListenerService access
  Future<void> openNotificationPermissionSettings() async {
    if (kIsWeb) return;
    try {
      await _channel.invokeMethod('openNotificationListenerSettings');
    } on PlatformException catch (e) {
      debugPrint("Failed to open notification permission settings: ${e.message}");
    }
  }

  // Fetch and clear transactions parsed natively in background
  Future<List<TransactionModel>> getPendingTransactions() async {
    if (kIsWeb) return [];
    try {
      final String jsonString = await _channel.invokeMethod('getPendingTransactions');
      final List<dynamic> list = jsonDecode(jsonString) as List<dynamic>;

      return list.map((item) {
        final map = item as Map<String, dynamic>;
        return TransactionModel.fromNativeJson(map);
      }).toList();
    } on PlatformException catch (e) {
      debugPrint("Failed to fetch pending transactions: ${e.message}");
      return [];
    } catch (e) {
      debugPrint("Failed parsing pending transactions: $e");
      return [];
    }
  }

  // Open device biometric/security settings to register fingerprint
  Future<void> openBiometricSettings() async {
    if (kIsWeb) return;
    try {
      await _channel.invokeMethod('openBiometricSettings');
    } on PlatformException catch (e) {
      debugPrint("Failed to open biometric settings: ${e.message}");
    }
  }

  // --------------------------------------------------------- daily spend limit

  /// Hands the limit to the background listener so it can alert without the app running.
  Future<void> setDailyLimit(double limit) async {
    if (kIsWeb) return;
    try {
      await _channel.invokeMethod('setDailyLimit', {'limit': limit});
    } on PlatformException catch (e) {
      debugPrint("Failed to set daily limit: ${e.message}");
    }
  }

  Future<DailySpendStatus> getDailySpendStatus() async {
    if (kIsWeb) return const DailySpendStatus();
    try {
      final String jsonString = await _channel.invokeMethod('getDailySpendStatus');
      return DailySpendStatus.fromJson(jsonDecode(jsonString) as Map<String, dynamic>);
    } catch (e) {
      debugPrint("Failed to read daily spend status: $e");
      return const DailySpendStatus();
    }
  }

  /// The Hive ledger is the source of truth, so it overwrites the native running total
  /// (which can drift if a notification was missed or a transaction was edited/deleted).
  Future<void> syncDailySpend(double spentToday, DateTime day) async {
    if (kIsWeb) return;
    final date = "${day.year.toString().padLeft(4, '0')}-"
        "${day.month.toString().padLeft(2, '0')}-"
        "${day.day.toString().padLeft(2, '0')}";
    try {
      await _channel.invokeMethod('syncDailySpend', {
        'spentToday': spentToday,
        'date': date,
      });
    } on PlatformException catch (e) {
      debugPrint("Failed to sync daily spend: ${e.message}");
    }
  }

  Future<void> setTransactionNotifications(bool enabled) async {
    if (kIsWeb) return;
    try {
      await _channel.invokeMethod('setTransactionNotifications', {'enabled': enabled});
    } on PlatformException catch (e) {
      debugPrint("Failed to toggle transaction notifications: ${e.message}");
    }
  }

  /// Whether PayVoice itself is allowed to post the limit-exceeded alert.
  Future<bool> areAlertNotificationsEnabled() async {
    if (kIsWeb) return true;
    try {
      final bool enabled = await _channel.invokeMethod('areAlertNotificationsEnabled');
      return enabled;
    } on PlatformException catch (e) {
      debugPrint("Failed to check alert notification permission: ${e.message}");
      return false;
    }
  }

  Future<void> requestAlertNotificationsPermission() async {
    if (kIsWeb) return;
    try {
      await _channel.invokeMethod('requestAlertNotificationsPermission');
    } on PlatformException catch (e) {
      debugPrint("Failed to request alert notification permission: ${e.message}");
    }
  }
}
