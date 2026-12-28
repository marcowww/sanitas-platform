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

    /**
     * Validates pagination parameters and slices an already-ordered in-memory list into a {@link PageResponse}.
     */
    public static <T> PageResponse<T> slice(List<T> allItems, int page, int size) {
        validatePagination(page, size);
        List<T> safeItems = allItems == null ? List.of() : allItems;
        long totalElements = safeItems.size();
        int totalPages = totalElements == 0 ? 0 : (int) ((totalElements + size - 1) / size);
        int fromIndex = (int) Math.min((long) page * size, totalElements);
        int toIndex = (int) Math.min((long) fromIndex + size, totalElements);
        List<T> content = fromIndex >= toIndex ? List.of() : safeItems.subList(fromIndex, toIndex);
        boolean first = page == 0;
        boolean last = totalPages == 0 || page >= totalPages - 1;
        return new PageResponse<>(content, page, size, totalElements, totalPages, first, last);
    }
}
