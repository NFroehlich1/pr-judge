package io.github.prjudge.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.IntStream;

public record ReviewPolicy(boolean web, Map<String, Budget> budgets) {
    public ReviewPolicy {
        budgets = Map.copyOf(budgets);
        for (String name : budgets.keySet()) {
            if (!name.matches("[A-Za-z0-9_.-]{1,80}")) throw new IllegalArgumentException("Invalid budget name");
        }
    }

    public List<String> requiredRows() {
        var rows = new ArrayList<>(ids("Q", 16));
        if (web) rows.addAll(ids("A", 10));
        return List.copyOf(rows);
    }

    private static List<String> ids(String prefix, int count) {
        return IntStream.rangeClosed(1, count)
                .mapToObj(index -> String.format(Locale.ROOT, "%s%02d", prefix, index))
                .toList();
    }

    public enum Bound { MAXIMUM, MINIMUM }

    public record Budget(String unit, Bound bound, BigDecimal limit, String release, BigDecimal reference) {
        public Budget {
            if (!unit.matches("[A-Za-z0-9_./%µ-]{1,30}") || bound == null || release.isBlank() ||
                    !validAmount(limit) || !validAmount(reference)) {
                throw new IllegalArgumentException("Invalid resource budget");
            }
        }

        public static boolean validAmount(BigDecimal amount) {
            return amount != null && amount.signum() >= 0 && amount.scale() >= -20 && amount.scale() <= 20;
        }

        public BigDecimal margin(BigDecimal candidate) {
            return switch (bound) {
                case MAXIMUM -> limit.subtract(candidate);
                case MINIMUM -> candidate.subtract(limit);
            };
        }
    }
}
