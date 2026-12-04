package com.payflow.kernel;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class SettlementCalculator {
    private SettlementCalculator() {}

    public record Transfer(String sourceParticipant, String destinationParticipant, BigDecimal amount) {}

    public static Map<String, BigDecimal> netPositions(List<Transfer> transfers) {
        Map<String, BigDecimal> result = new LinkedHashMap<>();
        for (Transfer transfer : transfers) {
            result.merge(transfer.sourceParticipant(), transfer.amount().negate(), BigDecimal::add);
            result.merge(transfer.destinationParticipant(), transfer.amount(), BigDecimal::add);
        }
        BigDecimal sum = result.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (sum.compareTo(BigDecimal.ZERO) != 0) throw new IllegalStateException("Settlement positions do not sum to zero");
        return Map.copyOf(result);
    }
}
