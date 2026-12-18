package com.healthcare.staffing.shared.util;

import com.healthcare.staffing.shared.error.DomainValidationException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class IdempotencyKeysTest {

    @Test
    void acceptsValidKeysAndDerivesSubOperationKeys() {
        assertNull(IdempotencyKeys.normalizeOptionalClientKey(null));
        assertNull(IdempotencyKeys.normalizeOptionalStorageKey(null));
        assertNull(IdempotencyKeys.normalizeOptionalAssignmentToken(null));

        assertEquals("req-123_abc:v1", IdempotencyKeys.normalizeOptionalClientKey("  req-123_abc:v1  "));
        assertEquals("req-123:book", IdempotencyKeys.derive("req-123", ":book"));
        assertEquals("req-123:rollback-pullout", IdempotencyKeys.derive("req-123", ":rollback-pullout"));

        String maxRoot = "k".repeat(IdempotencyKeys.MAX_CLIENT_KEY_LENGTH);
        assertEquals(96, IdempotencyKeys.normalizeOptionalClientKey(maxRoot).length());
        assertEquals(113, IdempotencyKeys.derive(maxRoot, ":rollback-unblock").length());
        assertEquals(113, IdempotencyKeys.derive(maxRoot, ":rollback-pullout").length());

        String generated = IdempotencyKeys.resolveOrGenerateRootKey(null);
        assertNotNull(generated);
        assertEquals(36, generated.length());
    }

    @Test
    void rejectsBlankOversizedAndUnsafeKeys() {
        assertThrows(DomainValidationException.class, () -> IdempotencyKeys.normalizeOptionalClientKey("   "));
        assertThrows(DomainValidationException.class, () -> IdempotencyKeys.normalizeOptionalClientKey("bad key with spaces"));
        assertThrows(DomainValidationException.class, () -> IdempotencyKeys.normalizeOptionalClientKey("bad\nnewline"));
        assertThrows(DomainValidationException.class, () -> IdempotencyKeys.normalizeOptionalClientKey("a".repeat(97)));
        assertThrows(DomainValidationException.class, () -> IdempotencyKeys.normalizeOptionalStorageKey("a".repeat(129)));
        assertThrows(DomainValidationException.class, () -> IdempotencyKeys.normalizeOptionalAssignmentToken("bad/token"));
    }
}
