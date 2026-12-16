package com.healthcare.staffing.shared.dto;

import com.healthcare.staffing.shared.error.DomainValidationException;

import java.util.List;

/**
 * Stable, framework-independent paginated API response contract.
 */
public record PageResponse<T>(
        List<T> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean first,
        boolean last
) {
    public static final int DEFAULT_PAGE = 0;
    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;

    public PageResponse {
        content = content == null ? List.of() : List.copyOf(content);
    }

    public static void validatePagination(int page, int size) {
        if (page < 0) {
            throw new DomainValidationException("page must be greater than or equal to 0");
        }
        if (size < 1 || size > MAX_SIZE) {
            throw new DomainValidationException("size must be between 1 and " + MAX_SIZE);
        }
        if ((long) page * size > Integer.MAX_VALUE) {
            throw new DomainValidationException("Requested page offset exceeds maximum supported range");
        }
    }
}
