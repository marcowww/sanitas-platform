package com.healthcare.staffing.shared.util;

import java.math.BigDecimal;

public final class DecimalValues {
    private DecimalValues() {
    }

    public static BigDecimal fromNumber(Object value, String field) {
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException(field + " must be a number");
        }
        try {
            return new BigDecimal(number.toString());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(field + " must be a finite decimal number", e);
        }
    }
}
