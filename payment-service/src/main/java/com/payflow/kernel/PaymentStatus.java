package com.payflow.kernel;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

public enum PaymentStatus {
    RECEIVED, RESERVED, SENT, COMMITTED, REJECTED, UNKNOWN, REVERSED;

    private static final Map<PaymentStatus, Set<PaymentStatus>> ALLOWED = Map.of(
            RECEIVED, EnumSet.of(RESERVED, REJECTED),
            RESERVED, EnumSet.of(SENT, REJECTED),
            SENT, EnumSet.of(COMMITTED, REJECTED, UNKNOWN),
            UNKNOWN, EnumSet.of(COMMITTED, REJECTED),
            COMMITTED, EnumSet.of(REVERSED)
    );

    public boolean canTransitionTo(PaymentStatus target) {
        return ALLOWED.getOrDefault(this, Set.of()).contains(target);
    }

    public void requireTransitionTo(PaymentStatus target) {
        if (!canTransitionTo(target)) throw new IllegalStateException("Invalid payment transition: " + this + " -> " + target);
    }
}

