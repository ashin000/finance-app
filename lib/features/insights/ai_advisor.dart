import 'dart:math' as math;

import '../../models/transaction_model.dart';

/// How loudly an insight should be shown.
enum InsightLevel { good, info, warning, critical }

class SpendInsight {
  final String title;
  final String message;
  final InsightLevel level;

  const SpendInsight({
    required this.title,
    required this.message,
    this.level = InsightLevel.info,
  });

  @override
  String toString() => '$title: $message';
}

/// A suggested daily spend limit plus the reasoning behind it.
class DailyLimitRecommendation {
  /// 0 when there is not enough history to suggest anything.
  final double limit;
  final String basis;
  final int daysObserved;
  final int transactionsObserved;

  const DailyLimitRecommendation({
    required this.limit,
    required this.basis,
    required this.daysObserved,
    required this.transactionsObserved,
  });

  bool get hasEnoughData => limit > 0 && transactionsObserved >= 3;

  static const DailyLimitRecommendation none = DailyLimitRecommendation(
    limit: 0,
    basis: 'Not enough transaction history yet. A few days of spending will unlock this.',
    daysObserved: 0,
    transactionsObserved: 0,
  );
}

/// On-device spending analysis: derives a daily limit from real cash flow and turns the
/// ledger into plain-language suggestions. Deliberately free of Flutter and plugin imports
/// so the whole engine can be unit tested.
class AiAdvisor {
  AiAdvisor._();

  static const Set<String> incomeTypes = {'Income', 'Cashback', 'Refund'};

  /// Monthly commitments. They are paid once a month, so they must not inflate the
  /// day-to-day discretionary limit.
  static const Set<String> committedCategories = {
    'Rent',
    'EMI',
    'Electricity',
    'Internet',
    'Education',
    'Subscription',
  };

  /// Share of income the recommendation tries to keep unspent.
  static const double savingsTarget = 0.20;

  /// Nudge factor applied to current habits: aim slightly below what you spend today.
  static const double habitTightening = 0.90;

  static const double _minimumSuggestedLimit = 100.0;

  // ------------------------------------------------------------------ helpers

  static DateTime _startOfDay(DateTime d) => DateTime(d.year, d.month, d.day);

  static bool isExpense(TransactionModel tx) => tx.type == 'Expense';

  static List<TransactionModel> _between(
    List<TransactionModel> txs,
    DateTime from,
    DateTime to,
  ) {
    return txs
        .where((tx) => !tx.timestamp.isBefore(from) && tx.timestamp.isBefore(to))
        .toList();
  }

  static double _sum(Iterable<TransactionModel> txs) =>
      txs.fold<double>(0.0, (total, tx) => total + tx.amount);

  /// Total spent on a given calendar day.
  static double spentOn(List<TransactionModel> txs, DateTime day) {
    final start = _startOfDay(day);
    final end = start.add(const Duration(days: 1));
    return _sum(_between(txs, start, end).where(isExpense));
  }

  static double spentToday(List<TransactionModel> txs, {DateTime? now}) =>
      spentOn(txs, now ?? DateTime.now());

  static Map<String, double> categoryTotals(Iterable<TransactionModel> txs) {
    final totals = <String, double>{};
    for (final tx in txs.where(isExpense)) {
      totals[tx.category] = (totals[tx.category] ?? 0) + tx.amount;
    }
    return totals;
  }

  static double _roundToNearest(double value, double step) =>
      (value / step).round() * step;

  // -------------------------------------------------------- daily limit model

  /// Suggests a daily spend limit from the last [windowDays] of activity.
  ///
  /// Two independent estimates are produced and the tighter one wins:
  ///  * income based  - what is left after the savings target and fixed commitments;
  ///  * habit based   - slightly under the current discretionary run rate.
  static DailyLimitRecommendation recommendDailyLimit(
    List<TransactionModel> txs, {
    DateTime? now,
    int windowDays = 30,
  }) {
    final today = _startOfDay(now ?? DateTime.now());
    final windowStart = today.subtract(Duration(days: windowDays - 1));
    final windowEnd = today.add(const Duration(days: 1));
    final window = _between(txs, windowStart, windowEnd);
    if (window.isEmpty) return DailyLimitRecommendation.none;

    final expenses = window.where(isExpense).toList();
    if (expenses.isEmpty) return DailyLimitRecommendation.none;

    // Only count days we could actually have observed, so a user two days into using the
    // app is not told their daily average is a thirtieth of two days of spending.
    final earliest = txs.map((tx) => tx.timestamp).reduce((a, b) => a.isBefore(b) ? a : b);
    final observedFrom = earliest.isAfter(windowStart) ? _startOfDay(earliest) : windowStart;
    final daysObserved = math.max(1, today.difference(observedFrom).inDays + 1);

    final income = _sum(window.where((tx) => tx.type == 'Income'));
    final committed = _sum(expenses.where((tx) => committedCategories.contains(tx.category)));
    final discretionary = _sum(expenses) - committed;

    final estimates = <double>[];
    final reasons = <String>[];

    if (income > 0) {
      final spendable = income * (1 - savingsTarget) - committed;
      if (spendable > 0) {
        estimates.add(spendable / daysObserved);
        reasons.add(
          'keeps ${(savingsTarget * 100).round()}% of your ₹${_money(income)} income aside'
          '${committed > 0 ? ' after ₹${_money(committed)} of fixed bills' : ''}',
        );
      }
    }

    if (discretionary > 0) {
      estimates.add((discretionary / daysObserved) * habitTightening);
      reasons.add(
        'sits ${((1 - habitTightening) * 100).round()}% under your current '
        '₹${_money(discretionary / daysObserved)}/day habit',
      );
    }

    if (estimates.isEmpty) return DailyLimitRecommendation.none;

    final raw = estimates.reduce(math.min);
    final limit = math.max(_minimumSuggestedLimit, _roundToNearest(raw, 50));

    return DailyLimitRecommendation(
      limit: limit,
      basis: 'Based on the last $daysObserved day${daysObserved == 1 ? '' : 's'}: '
          '${reasons.join(', and ')}.',
      daysObserved: daysObserved,
      transactionsObserved: expenses.length,
    );
  }

  // ----------------------------------------------------------------- insights

  /// Plain-language observations about spending, most urgent first.
  static List<SpendInsight> buildInsights(
    List<TransactionModel> txs, {
    double dailyLimit = 0,
    DateTime? now,
    int maxInsights = 6,
  }) {
    final today = _startOfDay(now ?? DateTime.now());
    final insights = <SpendInsight>[];

    if (txs.isEmpty) {
      return const [
        SpendInsight(
          title: 'No transactions yet',
          message: 'Grant notification access and PayVoice will record bank credits and '
              'debits automatically - no manual entry needed.',
        ),
      ];
    }

    final todaySpend = spentOn(txs, today);

    // 1. Where today stands against the limit.
    if (dailyLimit > 0) {
      final ratio = todaySpend / dailyLimit;
      if (ratio > 1) {
        insights.add(SpendInsight(
          title: 'Daily limit exceeded',
          message: 'You have spent ₹${_money(todaySpend)} today, ₹${_money(todaySpend - dailyLimit)} '
              'over your ₹${_money(dailyLimit)} limit. Hold off on non-essential payments.',
          level: InsightLevel.critical,
        ));
      } else if (ratio >= 0.8) {
        insights.add(SpendInsight(
          title: 'Close to your daily limit',
          message: 'Only ₹${_money(dailyLimit - todaySpend)} of today\'s ₹${_money(dailyLimit)} '
              'limit is left.',
          level: InsightLevel.warning,
        ));
      } else {
        insights.add(SpendInsight(
          title: 'On track today',
          message: '₹${_money(todaySpend)} spent, ₹${_money(dailyLimit - todaySpend)} still '
              'within today\'s limit.',
          level: InsightLevel.good,
        ));
      }
    }

    // 2. Days blown through in the past week.
    final overLimitDays = dailyLimit > 0
        ? List.generate(7, (i) => today.subtract(Duration(days: i)))
            .where((d) => spentOn(txs, d) > dailyLimit)
            .length
        : 0;
    if (overLimitDays >= 3) {
      insights.add(SpendInsight(
        title: '$overLimitDays of the last 7 days went over',
        message: 'Either the ₹${_money(dailyLimit)} limit is unrealistic or one category keeps '
            'breaking it. Review the breakdown below before raising it.',
        level: InsightLevel.warning,
      ));
    }

    // 3. Month-to-date concentration.
    final monthStart = DateTime(today.year, today.month, 1);
    final monthTxs = _between(txs, monthStart, today.add(const Duration(days: 1)));
    final monthExpense = _sum(monthTxs.where(isExpense));
    final totals = categoryTotals(monthTxs);
    if (totals.isNotEmpty && monthExpense > 0) {
      final top = totals.entries.reduce((a, b) => a.value > b.value ? a : b);
      final share = (top.value / monthExpense) * 100;
      insights.add(SpendInsight(
        title: '${top.key} leads this month',
        message: '₹${_money(top.value)} on ${top.key} - ${share.round()}% of your '
            '₹${_money(monthExpense)} monthly spend.',
        level: share >= 50 ? InsightLevel.warning : InsightLevel.info,
      ));
    }

    // 4. This week against last week.
    final weekStart = today.subtract(const Duration(days: 6));
    final prevWeekStart = weekStart.subtract(const Duration(days: 7));
    final thisWeek = _sum(_between(txs, weekStart, today.add(const Duration(days: 1))).where(isExpense));
    final lastWeek = _sum(_between(txs, prevWeekStart, weekStart).where(isExpense));
    if (lastWeek > 0) {
      final change = ((thisWeek - lastWeek) / lastWeek) * 100;
      if (change.abs() >= 15) {
        insights.add(SpendInsight(
          title: change > 0
              ? 'Spending up ${change.round()}% this week'
              : 'Spending down ${change.abs().round()}% this week',
          message: '₹${_money(thisWeek)} this week against ₹${_money(lastWeek)} last week.',
          level: change > 0 ? InsightLevel.warning : InsightLevel.good,
        ));
      }
    }

    // 5. Death by a thousand cuts.
    final weekExpenses = _between(txs, weekStart, today.add(const Duration(days: 1)))
        .where(isExpense)
        .toList();
    final smallSpends = weekExpenses.where((tx) => tx.amount <= 200).toList();
    if (smallSpends.length >= 8) {
      insights.add(SpendInsight(
        title: '${smallSpends.length} small payments this week',
        message: 'Payments under ₹200 added up to ₹${_money(_sum(smallSpends))}. These are the '
            'easiest to cut without feeling it.',
        level: InsightLevel.info,
      ));
    }

    // 6. Repeat merchants.
    final merchantCounts = <String, List<TransactionModel>>{};
    for (final tx in weekExpenses) {
      final name = (tx.merchant.isNotEmpty ? tx.merchant : tx.receiver).trim();
      if (name.isEmpty) continue;
      merchantCounts.putIfAbsent(name.toLowerCase(), () => []).add(tx);
    }
    final repeat = merchantCounts.entries.where((e) => e.value.length >= 3).toList()
      ..sort((a, b) => _sum(b.value).compareTo(_sum(a.value)));
    if (repeat.isNotEmpty) {
      final top = repeat.first;
      final name = top.value.first.merchant.isNotEmpty
          ? top.value.first.merchant
          : top.value.first.receiver;
      insights.add(SpendInsight(
        title: '$name ${top.value.length} times this week',
        message: '₹${_money(_sum(top.value))} went to $name in 7 days. Worth checking whether '
            'that is a habit or a subscription you forgot.',
        level: InsightLevel.info,
      ));
    }

    // 7. Projection for the rest of the month.
    if (monthExpense > 0 && today.day >= 3) {
      final daysInMonth = DateTime(today.year, today.month + 1, 0).day;
      final projected = (monthExpense / today.day) * daysInMonth;
      insights.add(SpendInsight(
        title: 'On pace for ₹${_money(projected)} this month',
        message: 'At ₹${_money(monthExpense / today.day)} a day you will finish the month around '
            '₹${_money(projected)}.',
        level: InsightLevel.info,
      ));
    }

    // 8. Savings rate.
    final monthIncome = _sum(monthTxs.where((tx) => incomeTypes.contains(tx.type)));
    if (monthIncome > 0) {
      final rate = ((monthIncome - monthExpense) / monthIncome) * 100;
      insights.add(SpendInsight(
        title: rate >= 20 ? 'Saving ${rate.round()}% of income' : 'Savings rate is ${rate.round()}%',
        message: rate >= 20
            ? 'You are keeping ₹${_money(monthIncome - monthExpense)} of ₹${_money(monthIncome)} '
                'earned this month.'
            : 'Only ₹${_money(monthIncome - monthExpense)} of ₹${_money(monthIncome)} is left over. '
                'A 20% target would mean capping spend near ₹${_money(monthIncome * 0.8)}.',
        level: rate >= 20 ? InsightLevel.good : InsightLevel.warning,
      ));
    }

    insights.sort((a, b) => b.level.index.compareTo(a.level.index));
    return insights.take(maxInsights).toList();
  }

  /// Suggestions tied to one freshly detected payment.
  static List<String> suggestionsForTransaction(
    TransactionModel tx,
    List<TransactionModel> history, {
    double dailyLimit = 0,
    DateTime? now,
  }) {
    final today = _startOfDay(now ?? DateTime.now());
    final suggestions = <String>[];
    if (!isExpense(tx)) {
      if (incomeTypes.contains(tx.type) && tx.amount > 0) {
        suggestions.add('₹${_money(tx.amount * savingsTarget)} of this ₹${_money(tx.amount)} '
            'would keep you on a ${(savingsTarget * 100).round()}% savings target.');
      }
      return suggestions;
    }

    if (dailyLimit > 0) {
      final spent = spentOn(history, today);
      final left = dailyLimit - spent;
      suggestions.add(left >= 0
          ? '₹${_money(left)} left of today\'s ₹${_money(dailyLimit)} limit.'
          : 'This payment puts you ₹${_money(-left)} over today\'s ₹${_money(dailyLimit)} limit.');
    }

    // Unusually large for its category.
    final sameCategory = history
        .where((h) => isExpense(h) && h.category == tx.category && h.id != tx.id)
        .toList();
    if (sameCategory.length >= 3) {
      final average = _sum(sameCategory) / sameCategory.length;
      if (average > 0 && tx.amount >= average * 2) {
        suggestions.add('That is ${(tx.amount / average).toStringAsFixed(1)}x your usual '
            '₹${_money(average)} ${tx.category} payment.');
      }
    }

    // Repeat payee in the last week.
    final name = (tx.merchant.isNotEmpty ? tx.merchant : tx.receiver).trim().toLowerCase();
    if (name.isNotEmpty) {
      final weekStart = today.subtract(const Duration(days: 6));
      final repeats = history.where((h) =>
          isExpense(h) &&
          !h.timestamp.isBefore(weekStart) &&
          (h.merchant.isNotEmpty ? h.merchant : h.receiver).trim().toLowerCase() == name);
      if (repeats.length >= 3) {
        suggestions.add('${repeats.length} payments here this week, ₹${_money(_sum(repeats))} total.');
      }
    }

    return suggestions;
  }

  static String _money(double value) {
    if (value.isNaN || value.isInfinite) return '0';
    if (value.abs() >= 1000) return value.round().toString();
    return value % 1 == 0 ? value.toStringAsFixed(0) : value.toStringAsFixed(2);
  }
}
