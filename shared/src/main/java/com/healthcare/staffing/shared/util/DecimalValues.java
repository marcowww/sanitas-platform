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

    public static Integer fromExactInteger(Object value, String field) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException(field + " must be an integer");
        }
        if (number instanceof Integer i) {
            return i;
        }
        try {
            BigDecimal decimal = new BigDecimal(number.toString());
            return decimal.intValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            throw new IllegalArgumentException(field + " must be an exact 32-bit integer", e);
        }
    }
}
