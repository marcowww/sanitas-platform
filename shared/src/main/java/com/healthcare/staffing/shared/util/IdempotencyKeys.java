package com.healthcare.staffing.shared.util;

import com.healthcare.staffing.shared.error.DomainValidationException;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Shared validation and deterministic key derivation for Idempotency-Key and
 * X-Assignment-Token headers across write services and the booking orchestrator.
 */
public final class IdempotencyKeys {

    public static final String HEADER_NAME = "Idempotency-Key";
    public static final String ASSIGNMENT_TOKEN_HEADER = "X-Assignment-Token";

    public static final int MAX_CLIENT_KEY_LENGTH = 96;
    public static final int MAX_STORAGE_KEY_LENGTH = 128;

    private static final Pattern SAFE_CLIENT_KEY = Pattern.compile("^[A-Za-z0-9._:-]{1,96}$");
    private static final Pattern SAFE_STORAGE_KEY = Pattern.compile("^[A-Za-z0-9._:-]{1,128}$");

    private IdempotencyKeys() {
    }

    /**
     * Validates an optional client-facing Idempotency-Key (<= 96 chars so derived
     * sub-operation keys fit within the 128-char database storage limit).
     */
    public static String normalizeOptionalClientKey(String rawKey) {
        if (rawKey == null) {
            return null;
        }
        String trimmed = rawKey.trim();
        if (!SAFE_CLIENT_KEY.matcher(trimmed).matches()) {
            throw new DomainValidationException(
                    HEADER_NAME + " must be 1-96 characters of [A-Za-z0-9._:-]");
        }
        return trimmed;
    }

    /**
     * Resolves an optional client Idempotency-Key or generates a fresh UUID root key.
     */
    public static String resolveOrGenerateRootKey(String rawClientKey) {
        String normalized = normalizeOptionalClientKey(rawClientKey);
        return normalized != null ? normalized : UUID.randomUUID().toString();
    }

    /**
     * Validates an optional storage/downstream Idempotency-Key (<= 128 chars).
     */
    public static String normalizeOptionalStorageKey(String rawKey) {
        if (rawKey == null) {
            return null;
        }
        String trimmed = rawKey.trim();
        if (!SAFE_STORAGE_KEY.matcher(trimmed).matches()) {
            throw new DomainValidationException(
                    HEADER_NAME + " must be 1-128 characters of [A-Za-z0-9._:-]");
        }
        return trimmed;
    }

    /**
     * Validates an optional X-Assignment-Token header (<= 128 chars).
     */
    public static String normalizeOptionalAssignmentToken(String rawToken) {
        if (rawToken == null) {
            return null;
        }
        String trimmed = rawToken.trim();
        if (!SAFE_STORAGE_KEY.matcher(trimmed).matches()) {
            throw new DomainValidationException(
                    ASSIGNMENT_TOKEN_HEADER + " must be 1-128 characters of [A-Za-z0-9._:-]");
        }
        return trimmed;
    }

    /**
     * Derives a deterministic child operation key (e.g. {@code <rootKey>:book}) that
     * stays within {@link #MAX_STORAGE_KEY_LENGTH}.
     */
    public static String derive(String rootKey, String suffix) {
        String normalizedRoot = normalizeOptionalClientKey(rootKey);
        if (normalizedRoot == null) {
            throw new DomainValidationException("rootKey must not be null");
        }
        if (suffix == null || suffix.isBlank()) {
            throw new DomainValidationException("suffix must not be blank");
        }
        String derived = normalizedRoot + suffix;
        if (!SAFE_STORAGE_KEY.matcher(derived).matches()) {
            throw new DomainValidationException(
                    "Derived idempotency key exceeds allowed length or character set");
        }
        return derived;
    }
}
