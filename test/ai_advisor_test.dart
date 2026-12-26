import 'package:flutter_test/flutter_test.dart';
import 'package:finance/features/insights/ai_advisor.dart';
import 'package:finance/models/transaction_model.dart';

final DateTime _today = DateTime(2025, 12, 26, 12);

TransactionModel _tx({
  required double amount,
  String type = 'Expense',
  String category = 'Food',
  int daysAgo = 0,
  String merchant = '',
  String id = '',
}) {
  final timestamp = _today.subtract(Duration(days: daysAgo));
  return TransactionModel(
    id: id.isNotEmpty ? id : '${timestamp.millisecondsSinceEpoch}_${amount}_$category',
    amount: amount,
    type: type,
    category: category,
    sender: type == 'Income' ? merchant : '',
    receiver: type == 'Expense' ? merchant : '',
    merchant: type == 'Expense' ? merchant : '',
    bank: 'SBI',
    upiApp: 'Google Pay',
    timestamp: timestamp,
    notificationText: 'test',
  );
}

void main() {
  group('Daily limit recommendation', () {
    test('has nothing to say without history', () {
      expect(AiAdvisor.recommendDailyLimit([], now: _today).hasEnoughData, isFalse);
      expect(AiAdvisor.recommendDailyLimit([], now: _today).limit, 0);
    });

    test('takes the tighter of the income and habit estimates', () {
      final txs = <TransactionModel>[
        _tx(amount: 30000, type: 'Income', category: 'Salary', daysAgo: 29),
        _tx(amount: 10000, category: 'Rent', daysAgo: 28),
        for (var day = 0; day < 29; day++) _tx(amount: 300, daysAgo: day, id: 'food$day'),
      ];

      final recommendation = AiAdvisor.recommendDailyLimit(txs, now: _today);

      // Income allows (30000 * 0.8 - 10000) / 30 = 466/day, but the habit estimate
      // (8700 / 30) * 0.9 = 261 is tighter, rounded to the nearest 50.
      expect(recommendation.limit, 250);
      expect(recommendation.hasEnoughData, isTrue);
      expect(recommendation.daysObserved, 30);
    });

    test('falls back to the spending habit when no income is recorded', () {
      final txs = [
        for (var day = 0; day < 10; day++) _tx(amount: 500, daysAgo: day, id: 'd$day'),
      ];

      final recommendation = AiAdvisor.recommendDailyLimit(txs, now: _today);

      // (5000 / 10) * 0.9 = 450
      expect(recommendation.limit, 450);
    });

    test('never recommends below the floor', () {
      final txs = [
        for (var day = 0; day < 5; day++) _tx(amount: 10, daysAgo: day, id: 'tiny$day'),
      ];

      expect(AiAdvisor.recommendDailyLimit(txs, now: _today).limit, 100);
    });

    test('ignores fixed commitments when sizing the daily allowance', () {
      final withRent = [
        _tx(amount: 20000, type: 'Income', category: 'Salary', daysAgo: 9),
        _tx(amount: 9000, category: 'Rent', daysAgo: 9),
        for (var day = 0; day < 10; day++) _tx(amount: 200, daysAgo: day, id: 'f$day'),
      ];

      // Rent is excluded from the habit estimate: (2000 / 10) * 0.9 = 180 -> 200.
      expect(AiAdvisor.recommendDailyLimit(withRent, now: _today).limit, 200);
    });
  });

  group('Daily spend', () {
    test('counts only expenses dated today', () {
      final txs = [
        _tx(amount: 120, daysAgo: 0, id: 'a'),
        _tx(amount: 80, daysAgo: 0, id: 'b'),
        _tx(amount: 500, daysAgo: 1, id: 'c'),
        _tx(amount: 900, type: 'Income', category: 'Salary', daysAgo: 0, id: 'd'),
        _tx(amount: 60, type: 'Refund', category: 'Refund', daysAgo: 0, id: 'e'),
      ];

      expect(AiAdvisor.spentOn(txs, _today), 200);
    });
  });

  group('Insights', () {
    test('explains an empty ledger', () {
      final insights = AiAdvisor.buildInsights([], now: _today);
      expect(insights, hasLength(1));
      expect(insights.first.title, 'No transactions yet');
    });

    test('raises a critical insight once the daily limit is passed', () {
      final txs = [
        _tx(amount: 700, daysAgo: 0, id: 'a'),
        _tx(amount: 400, daysAgo: 0, id: 'b'),
      ];

      final insights = AiAdvisor.buildInsights(txs, dailyLimit: 500, now: _today);

      expect(insights.first.level, InsightLevel.critical);
      expect(insights.first.title, 'Daily limit exceeded');
      expect(insights.first.message, contains('600'));
    });

    test('warns when the day is nearly spent', () {
      final txs = [_tx(amount: 450, daysAgo: 0, id: 'a')];
      final insights = AiAdvisor.buildInsights(txs, dailyLimit: 500, now: _today);

      expect(insights.any((i) => i.title == 'Close to your daily limit'), isTrue);
    });

    test('flags a run of days over the limit', () {
      final txs = [
        for (var day = 0; day < 5; day++) _tx(amount: 900, daysAgo: day, id: 'over$day'),
      ];

      final insights = AiAdvisor.buildInsights(txs, dailyLimit: 500, now: _today);

      expect(insights.any((i) => i.title.contains('of the last 7 days went over')), isTrue);
    });

    test('surfaces the dominant category', () {
      final txs = [
        _tx(amount: 5000, category: 'Shopping', daysAgo: 1, id: 'a'),
        _tx(amount: 500, category: 'Food', daysAgo: 1, id: 'b'),
      ];

      final insights = AiAdvisor.buildInsights(txs, now: _today);

      expect(insights.any((i) => i.title == 'Shopping leads this month'), isTrue);
    });

    test('notices many small payments', () {
      final txs = [
        for (var i = 0; i < 9; i++) _tx(amount: 90, daysAgo: i % 6, id: 'small$i'),
      ];

      final insights = AiAdvisor.buildInsights(txs, now: _today);

      expect(insights.any((i) => i.title.contains('small payments this week')), isTrue);
    });
  });

  group('Per-transaction suggestions', () {
    test('reports how much of the limit is left', () {
      final history = [_tx(amount: 300, daysAgo: 0, id: 'a')];
      final suggestions = AiAdvisor.suggestionsForTransaction(
        history.first,
        history,
        dailyLimit: 500,
        now: _today,
      );

      expect(suggestions.first, contains('200 left'));
    });

    test('calls out a payment that busts the limit', () {
      final history = [_tx(amount: 800, daysAgo: 0, id: 'a')];
      final suggestions = AiAdvisor.suggestionsForTransaction(
        history.first,
        history,
        dailyLimit: 500,
        now: _today,
      );

      expect(suggestions.first, contains('over'));
    });

    test('flags an unusually large payment for its category', () {
      final history = [
        _tx(amount: 100, daysAgo: 3, id: 'a'),
        _tx(amount: 120, daysAgo: 2, id: 'b'),
        _tx(amount: 110, daysAgo: 1, id: 'c'),
      ];
      final big = _tx(amount: 900, daysAgo: 0, id: 'big');

      final suggestions = AiAdvisor.suggestionsForTransaction(big, history, now: _today);

      expect(suggestions.any((s) => s.contains('your usual')), isTrue);
    });

    test('suggests setting income aside', () {
      final salary = _tx(amount: 50000, type: 'Income', category: 'Salary', daysAgo: 0, id: 'sal');

      final suggestions = AiAdvisor.suggestionsForTransaction(salary, [salary], now: _today);

      expect(suggestions.single, contains('10000'));
    });
  });
}
