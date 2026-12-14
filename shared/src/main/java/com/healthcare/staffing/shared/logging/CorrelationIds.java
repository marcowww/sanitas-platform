package com.healthcare.staffing.shared.logging;

import org.slf4j.MDC;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Vendor-neutral correlation-ID validation, MDC management, and safe single-line
 * error-detail sanitization so untrusted headers or downstream error bodies cannot
 * inject log lines or leak PII.
 */
public final class CorrelationIds {

    public static final String HEADER_NAME = "X-Correlation-Id";
    public static final String MDC_KEY = "correlationId";
    public static final int MAX_LENGTH = 64;
    public static final int MAX_ERROR_DETAIL_LENGTH = 160;

    private static final Pattern SAFE_CORRELATION_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PHONE_PATTERN =
            Pattern.compile("(?<!\\w)(?:\\+?\\d[\\d\\s().-]{7,}\\d)(?!\\w)");
    private static final Pattern UUID_PATTERN =
            Pattern.compile("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private CorrelationIds() {
    }

    public static boolean isValid(String candidate) {
        return candidate != null && SAFE_CORRELATION_ID.matcher(candidate).matches();
    }

    /**
     * Returns the trimmed candidate if it matches the safe correlation-ID format,
     * otherwise generates a fresh UUID so untrusted callers cannot inject control
     * characters, newlines, ANSI sequences, or oversized values into logs/headers.
     */
    public static String normalizeOrGenerate(String candidate) {
        if (candidate != null) {
            String trimmed = candidate.trim();
            if (isValid(trimmed)) {
                return trimmed;
            }
        }
        return UUID.randomUUID().toString();
    }

    public static String normalizeOrGenerate(byte[] headerBytes) {
        if (headerBytes == null || headerBytes.length == 0 || headerBytes.length > MAX_LENGTH * 2) {
            return UUID.randomUUID().toString();
        }
        return normalizeOrGenerate(new String(headerBytes, StandardCharsets.UTF_8));
    }

    public static String currentOrGenerate() {
        String existing = MDC.get(MDC_KEY);
        if (isValid(existing)) {
            return existing;
        }
        return UUID.randomUUID().toString();
    }

    /**
     * Produces a bounded, single-line, PII-redacted error summary suitable for caller-facing
     * exception messages without echoing raw HTML, stack traces, emails, or phone numbers.
     */
    public static String sanitizeErrorDetail(String rawBody, int statusCode) {
        String fallback = "HTTP " + statusCode;
        if (rawBody == null) {
            return fallback;
        }
        String collapsed = rawBody.replaceAll("[\\r\\n\\t]+", " ").replaceAll("\\s{2,}", " ").trim();
        if (collapsed.isEmpty() || collapsed.startsWith("<")) {
            return fallback;
        }
        // Protect legitimate UUIDs before redacting phone-like digit sequences
        String redactedEmails = EMAIL_PATTERN.matcher(collapsed).replaceAll("[REDACTED_EMAIL]");
        String redactedPhones = redactPhonesPreservingUuids(redactedEmails);
        if (redactedPhones.length() > MAX_ERROR_DETAIL_LENGTH) {
            return redactedPhones.substring(0, MAX_ERROR_DETAIL_LENGTH) + "...";
        }
        return redactedPhones;
    }

    private static String redactPhonesPreservingUuids(String input) {
        // Temporarily mask UUIDs so hyphenated numeric segments inside a UUID are never mistaken for phones
        java.util.List<String> uuids = new java.util.ArrayList<>();
        java.util.regex.Matcher uuidMatcher = UUID_PATTERN.matcher(input);
        StringBuilder masked = new StringBuilder();
        while (uuidMatcher.find()) {
            String token = "__UUID_" + uuids.size() + "__";
            uuids.add(uuidMatcher.group());
            uuidMatcher.appendReplacement(masked, token);
        }
        uuidMatcher.appendTail(masked);

        String redacted = PHONE_PATTERN.matcher(masked.toString()).replaceAll("[REDACTED_PHONE]");
        for (int i = 0; i < uuids.size(); i++) {
            redacted = redacted.replace("__UUID_" + i + "__", uuids.get(i));
        }
        return redacted;
    }
}
