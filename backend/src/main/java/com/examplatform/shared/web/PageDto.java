package com.examplatform.shared.web;

import java.util.List;

/**
 * One page of a cursor-paginated listing (ARCHITECTURE §6.1).
 *
 * @param nextCursor opaque cursor for the next page, or {@code null} on the last page
 */
public record PageDto<T>(List<T> items, String nextCursor) {

    public static final int MAX_LIMIT = 100;

    public PageDto {
        items = List.copyOf(items);
    }

    /** Clamps a requested page size into {@code [1, MAX_LIMIT]}. */
    public static int clampLimit(Integer requested, int defaultLimit) {
        int limit = requested == null ? defaultLimit : requested;
        return Math.clamp(limit, 1, MAX_LIMIT);
    }
}
