package com.payflow.kernel;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;

public record Money(BigDecimal amount, Currency currency) {
    public static final Currency INR = Currency.getInstance("INR");

    public Money {
        Objects.requireNonNull(amount, "amount is required");
        Objects.requireNonNull(currency, "currency is required");
        if (!INR.equals(currency)) throw new IllegalArgumentException("Only INR is supported");
        if (amount.scale() > 2) throw new IllegalArgumentException("Amount cannot have more than two decimal places");
        amount = amount.setScale(2, RoundingMode.UNNECESSARY);
    }

    public static Money inr(String amount) {
        return new Money(new BigDecimal(amount), INR);
    }

    public Money add(Money other) {
        requireSameCurrency(other);
        return new Money(amount.add(other.amount), currency);
    }

    public Money negate() {
        return new Money(amount.negate(), currency);
    }

    private void requireSameCurrency(Money other) {
        if (!currency.equals(other.currency)) throw new IllegalArgumentException("Currencies must match");
    }
}

