import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/theme/theme.dart';
import 'ai_advisor.dart';
import 'daily_limit_provider.dart';

/// Today's spend against the daily limit, with the AI recommendation underneath.
class DailyLimitCard extends StatelessWidget {
  final DailyLimitState state;
  final VoidCallback onEdit;

  const DailyLimitCard({
    super.key,
    required this.state,
    required this.onEdit,
  });

  @override
  Widget build(BuildContext context) {
    final isDark = Theme.of(context).brightness == Brightness.dark;
    final cardBg = isDark ? const Color(0xFF1E293B) : Colors.white;
    final borderCol = state.isExceeded
        ? Colors.redAccent
        : (isDark ? const Color(0xFF334155) : const Color(0xFFE2E8F0));
    final textSecondary = isDark ? AppTheme.textSecondaryDark : AppTheme.textSecondaryLight;
    final barColor = state.isExceeded
        ? Colors.redAccent
        : (state.isNearLimit ? Colors.orange : AppTheme.primaryLight);

    return Container(
      width: double.infinity,
      padding: const EdgeInsets.all(20),
      decoration: BoxDecoration(
        color: cardBg,
        borderRadius: BorderRadius.circular(16),
        border: Border.all(color: borderCol, width: state.isExceeded ? 1.5 : 1),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              Row(
                children: [
                  const Icon(Icons.speed_rounded, size: 18),
                  const SizedBox(width: 8),
                  const Text(
                    "Daily Spend Limit",
                    style: TextStyle(fontWeight: FontWeight.bold, fontSize: 16),
                  ),
                  if (state.isAuto) ...[
                    const SizedBox(width: 8),
                    Container(
                      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
                      decoration: BoxDecoration(
                        color: AppTheme.primaryLight.withValues(alpha: 0.12),
                        borderRadius: BorderRadius.circular(10),
                      ),
                      child: const Text(
                        "AI",
                        style: TextStyle(
                          fontSize: 10,
                          fontWeight: FontWeight.w800,
                          color: AppTheme.primaryLight,
                        ),
                      ),
                    ),
                  ],
                ],
              ),
              IconButton(
                icon: const Icon(Icons.tune_rounded, size: 18),
                onPressed: onEdit,
                tooltip: "Adjust daily limit",
              ),
            ],
          ),
          const SizedBox(height: 4),
          if (!state.hasLimit) ...[
            Text(
              state.recommendation.hasEnoughData
                  ? "Suggested limit: ₹${state.recommendation.limit.toStringAsFixed(0)} a day."
                  : state.recommendation.basis,
              style: TextStyle(fontSize: 13, color: textSecondary),
            ),
            const SizedBox(height: 12),
            SizedBox(
              width: double.infinity,
              child: OutlinedButton.icon(
                onPressed: onEdit,
                icon: const Icon(Icons.add_task_rounded, size: 18),
                label: const Text("Set a daily limit"),
              ),
            ),
          ] else ...[
            Row(
              mainAxisAlignment: MainAxisAlignment.spaceBetween,
              crossAxisAlignment: CrossAxisAlignment.end,
              children: [
                Text(
                  "₹${state.spentToday.toStringAsFixed(0)}",
                  style: TextStyle(
                    fontSize: 26,
                    fontWeight: FontWeight.w900,
                    color: state.isExceeded ? Colors.red.shade700 : null,
                  ),
                ),
                Text(
                  "of ₹${state.limit.toStringAsFixed(0)} today",
                  style: TextStyle(fontSize: 13, color: textSecondary),
                ),
              ],
            ),
            const SizedBox(height: 10),
            ClipRRect(
              borderRadius: BorderRadius.circular(8),
              child: LinearProgressIndicator(
                value: state.progress,
                minHeight: 12,
                backgroundColor: Colors.grey.shade200,
                valueColor: AlwaysStoppedAnimation<Color>(barColor),
              ),
            ),
            const SizedBox(height: 10),
            if (state.isExceeded)
              _Note(
                icon: Icons.error_rounded,
                color: Colors.red.shade700,
                text: "Limit exceeded by ₹${state.overBy.toStringAsFixed(0)}. "
                    "Hold off on non-essential payments today.",
              )
            else if (state.isNearLimit)
              _Note(
                icon: Icons.warning_amber_rounded,
                color: Colors.orange.shade800,
                text: "Only ₹${state.remaining.toStringAsFixed(0)} left for today.",
              )
            else
              _Note(
                icon: Icons.check_circle_rounded,
                color: Colors.green.shade700,
                text: "₹${state.remaining.toStringAsFixed(0)} still available today.",
              ),
            if (state.recommendation.hasEnoughData) ...[
              const SizedBox(height: 10),
              Text(
                state.recommendation.basis,
                style: TextStyle(fontSize: 11, color: textSecondary, height: 1.4),
              ),
            ],
          ],
        ],
      ),
    );
  }
}

class _Note extends StatelessWidget {
  final IconData icon;
  final Color color;
  final String text;

  const _Note({required this.icon, required this.color, required this.text});

  @override
  Widget build(BuildContext context) {
    return Row(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Icon(icon, size: 15, color: color),
        const SizedBox(width: 6),
        Expanded(
          child: Text(
            text,
            style: TextStyle(fontSize: 12, color: color, fontWeight: FontWeight.w500),
          ),
        ),
      ],
    );
  }
}

/// Lets the user keep the AI limit or pin their own number.
Future<void> showDailyLimitDialog(BuildContext context, WidgetRef ref) async {
  final state = ref.read(dailyLimitProvider);
  final controller = TextEditingController(
    text: state.hasLimit ? state.limit.toStringAsFixed(0) : '',
  );
  var useAuto = state.isAuto;

  await showDialog<void>(
    context: context,
    builder: (context) {
      return StatefulBuilder(
        builder: (context, setDialogState) {
          final recommendation = state.recommendation;
          return AlertDialog(
            backgroundColor: Theme.of(context).cardTheme.color,
            shape: Theme.of(context).cardTheme.shape,
            title: const Text("Daily Spend Limit", style: TextStyle(fontWeight: FontWeight.bold)),
            content: SingleChildScrollView(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  SwitchListTile(
                    contentPadding: EdgeInsets.zero,
                    value: useAuto,
                    title: const Text("Let AI set it"),
                    subtitle: Text(
                      recommendation.hasEnoughData
                          ? "Recommended: ₹${recommendation.limit.toStringAsFixed(0)} a day"
                          : "Needs a few more transactions",
                      style: const TextStyle(fontSize: 12),
                    ),
                    onChanged: recommendation.hasEnoughData
                        ? (value) {
                            setDialogState(() {
                              useAuto = value;
                              if (value) {
                                controller.text = recommendation.limit.toStringAsFixed(0);
                              }
                            });
                          }
                        : null,
                  ),
                  if (recommendation.hasEnoughData) ...[
                    const SizedBox(height: 4),
                    Text(
                      recommendation.basis,
                      style: const TextStyle(fontSize: 11, height: 1.4),
                    ),
                  ],
                  const SizedBox(height: 12),
                  TextField(
                    controller: controller,
                    enabled: !useAuto,
                    keyboardType: TextInputType.number,
                    decoration: const InputDecoration(
                      labelText: "Limit per day (₹)",
                      prefixIcon: Icon(Icons.currency_rupee_rounded),
                    ),
                  ),
                  const SizedBox(height: 8),
                  const Text(
                    "You will get a notification the moment a payment pushes today's spend "
                    "past this limit - even when the app is closed.",
                    style: TextStyle(fontSize: 11, height: 1.4),
                  ),
                ],
              ),
            ),
            actions: [
              TextButton(
                onPressed: () => Navigator.pop(context),
                child: const Text("Cancel"),
              ),
              ElevatedButton(
                onPressed: () {
                  final notifier = ref.read(dailyLimitProvider.notifier);
                  if (useAuto) {
                    notifier.setAutoLimit(true);
                  } else {
                    final limit = double.tryParse(controller.text.trim());
                    if (limit == null || limit < 0) return;
                    notifier.setLimit(limit);
                  }
                  Navigator.pop(context);
                },
                style: ElevatedButton.styleFrom(
                  backgroundColor: AppTheme.primaryLight,
                  foregroundColor: Colors.white,
                  shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(8)),
                ),
                child: const Text("Save"),
              ),
            ],
          );
        },
      );
    },
  );
}

IconData insightIcon(InsightLevel level) {
  switch (level) {
    case InsightLevel.critical:
      return Icons.error_rounded;
    case InsightLevel.warning:
      return Icons.warning_amber_rounded;
    case InsightLevel.good:
      return Icons.check_circle_rounded;
    case InsightLevel.info:
      return Icons.lightbulb_outline_rounded;
  }
}

Color insightColor(InsightLevel level) {
  switch (level) {
    case InsightLevel.critical:
      return Colors.red.shade700;
    case InsightLevel.warning:
      return Colors.orange.shade800;
    case InsightLevel.good:
      return Colors.green.shade700;
    case InsightLevel.info:
      return AppTheme.primaryLight;
  }
}
