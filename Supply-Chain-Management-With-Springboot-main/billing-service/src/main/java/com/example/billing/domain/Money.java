package com.example.billing.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Helpers for money amounts. Money is always a BigDecimal with 2 decimals, rounded HALF_UP. */
public final class Money {

    public static final int SCALE = 2;
    public static final BigDecimal ZERO = BigDecimal.ZERO.setScale(SCALE);

    private Money() {
    }

    /** Rounds the value to 2 decimals. Null counts as 0.00. */
    public static BigDecimal of(BigDecimal value) {
        if (value == null) {
            return ZERO;
        }
        return value.setScale(SCALE, RoundingMode.HALF_UP);
    }

    /** subtotal x rate, rounded to 2 decimals. */
    public static BigDecimal tax(BigDecimal subtotal, BigDecimal rate) {
        return of(subtotal.multiply(rate));
    }
}
