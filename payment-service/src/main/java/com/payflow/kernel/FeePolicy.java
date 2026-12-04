package com.payflow.kernel;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class FeePolicy {
    public static final String VERSION = "INR-25BP-MIN1-MAX25-v1";
    private static final BigDecimal RATE = new BigDecimal("0.0025");
    private static final BigDecimal MIN = new BigDecimal("1.00");
    private static final BigDecimal MAX = new BigDecimal("25.00");

    private FeePolicy() {}

    public static Money calculate(Money amount) {
        if (amount.amount().signum() <= 0) throw new IllegalArgumentException("Amount must be positive");
        BigDecimal fee = amount.amount().multiply(RATE).setScale(2, RoundingMode.HALF_UP);
        fee = fee.max(MIN).min(MAX);
        return new Money(fee, amount.currency());
    }
}

