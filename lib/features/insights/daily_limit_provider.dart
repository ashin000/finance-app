import 'package:flutter/foundation.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../../models/transaction_model.dart';
import '../../services/native/method_channel_service.dart';
import '../transactions/transactions_provider.dart';
import 'ai_advisor.dart';

class DailyLimitState {
  final double limit;
  final double spentToday;

  /// When true the limit tracks the AI recommendation instead of a manual value.
  final bool isAuto;
  final DailyLimitRecommendation recommendation;
  final List<SpendInsight> insights;
  final bool isLoading;

  const DailyLimitState({
    this.limit = 0.0,
    this.spentToday = 0.0,
    this.isAuto = true,
    this.recommendation = DailyLimitRecommendation.none,
    this.insights = const [],
    this.isLoading = true,
  });

  bool get hasLimit => limit > 0;
  bool get isExceeded => hasLimit && spentToday > limit;
  bool get isNearLimit => hasLimit && !isExceeded && spentToday >= limit * 0.8;
  double get remaining => limit - spentToday;
  double get overBy => spentToday - limit;
  double get progress => hasLimit ? (spentToday / limit).clamp(0.0, 1.0) : 0.0;

  DailyLimitState copyWith({
    double? limit,
    double? spentToday,
    bool? isAuto,
    DailyLimitRecommendation? recommendation,
    List<SpendInsight>? insights,
    bool? isLoading,
  }) {
    return DailyLimitState(
      limit: limit ?? this.limit,
      spentToday: spentToday ?? this.spentToday,
      isAuto: isAuto ?? this.isAuto,
      recommendation: recommendation ?? this.recommendation,
      insights: insights ?? this.insights,
      isLoading: isLoading ?? this.isLoading,
    );
  }
}

class DailyLimitNotifier extends StateNotifier<DailyLimitState> {
  static const String _limitKey = 'daily_spend_limit';
  static const String _autoKey = 'daily_limit_auto';

  final MethodChannelService _native = MethodChannelService.instance;

  SharedPreferences? _prefs;
  List<TransactionModel> _transactions = const [];
  double _limitPushedToNative = -1;
  double _spendPushedToNative = -1;
  String _spendDatePushedToNative = '';

  DailyLimitNotifier() : super(const DailyLimitState()) {
    _load();
  }

  Future<void> _load() async {
    _prefs = await SharedPreferences.getInstance();
    state = state.copyWith(
      limit: _prefs!.getDouble(_limitKey) ?? 0.0,
      isAuto: _prefs!.getBool(_autoKey) ?? true,
      isLoading: false,
    );
    _recompute();
  }

  /// Called whenever the ledger changes so the limit, today's spend and the insights all
  /// stay derived from real transactions.
  void updateFromTransactions(List<TransactionModel> transactions) {
    _transactions = transactions;
    if (_prefs == null) return; // _load() will recompute once preferences are ready.
    _recompute();
  }

  void _recompute() {
    final recommendation = AiAdvisor.recommendDailyLimit(_transactions);
    final spentToday = AiAdvisor.spentToday(_transactions);

    var limit = state.limit;
    if (state.isAuto && recommendation.hasEnoughData) {
      limit = recommendation.limit;
    }

    final insights = AiAdvisor.buildInsights(_transactions, dailyLimit: limit);

    state = state.copyWith(
      limit: limit,
      spentToday: spentToday,
      recommendation: recommendation,
      insights: insights,
      isLoading: false,
    );

    if (state.isAuto && limit != (_prefs?.getDouble(_limitKey) ?? 0.0)) {
      _prefs?.setDouble(_limitKey, limit);
    }
    _pushToNative(limit, spentToday);
  }

  /// The background listener needs both numbers to raise an alert on its own. The ledger is
  /// re-read on every poll, so only genuine changes are pushed across the channel.
  Future<void> _pushToNative(double limit, double spentToday) async {
    if (limit != _limitPushedToNative) {
      _limitPushedToNative = limit;
      await _native.setDailyLimit(limit);
    }

    final today = DateTime.now();
    final dateKey = '${today.year}-${today.month}-${today.day}';
    if (spentToday != _spendPushedToNative || dateKey != _spendDatePushedToNative) {
      _spendPushedToNative = spentToday;
      _spendDatePushedToNative = dateKey;
      await _native.syncDailySpend(spentToday, today);
    }
  }

  Future<void> setLimit(double limit) async {
    if (limit < 0) return;
    await _prefs?.setDouble(_limitKey, limit);
    await _prefs?.setBool(_autoKey, false);
    state = state.copyWith(limit: limit, isAuto: false);
    _recompute();
  }

  Future<void> setAutoLimit(bool isAuto) async {
    await _prefs?.setBool(_autoKey, isAuto);
    state = state.copyWith(isAuto: isAuto);
    _recompute();
  }

  /// Adopt the current recommendation as a fixed limit.
  Future<void> acceptRecommendation() async {
    final recommended = state.recommendation;
    if (!recommended.hasEnoughData) return;
    await setLimit(recommended.limit);
  }

  Future<void> refreshFromNative() async {
    final status = await _native.getDailySpendStatus();
    debugPrint('Native daily spend status: ${status.spentToday}/${status.limit}');
    _recompute();
  }
}

final dailyLimitProvider =
    StateNotifierProvider<DailyLimitNotifier, DailyLimitState>((ref) {
  final notifier = DailyLimitNotifier();
  notifier.updateFromTransactions(ref.read(transactionsProvider));
  ref.listen<List<TransactionModel>>(transactionsProvider, (previous, next) {
    notifier.updateFromTransactions(next);
  });
  return notifier;
});

/// Convenience view of the AI suggestions, so widgets can watch only what they render.
final spendInsightsProvider = Provider<List<SpendInsight>>((ref) {
  return ref.watch(dailyLimitProvider).insights;
});
