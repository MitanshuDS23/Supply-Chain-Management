package com.example.common.web;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

/**
 * Builds a {@link PageRequest} from client-supplied page/size values. Invalid values (negative page,
 * size outside 1..max, or a page whose row offset overflows an int) are a 400, not a 500 from deep
 * inside the persistence layer.
 */
public final class Paging {

    public static final int MAX_PAGE_SIZE = 500;

    private Paging() {
    }

    public static PageRequest of(int page, int size) {
        return of(page, size, Sort.unsorted(), MAX_PAGE_SIZE);
    }

    public static PageRequest of(int page, int size, Sort sort) {
        return of(page, size, sort, MAX_PAGE_SIZE);
    }

    public static PageRequest of(int page, int size, Sort sort, int maxSize) {
        if (page < 0) {
            throw new BadRequestException("page must be 0 or greater");
        }
        if (size < 1 || size > maxSize) {
            throw new BadRequestException("size must be between 1 and " + maxSize);
        }
        if ((long) page * size > Integer.MAX_VALUE) {
            throw new BadRequestException("page is too large");
        }
        return PageRequest.of(page, size, sort);
    }
}
