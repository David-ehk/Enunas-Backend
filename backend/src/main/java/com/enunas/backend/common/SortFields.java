package com.enunas.backend.common;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.util.Set;

/**
 * The sort fields a caller outside the admin area may use. The order of a list gives away the values
 * it is sorted by, and a nested field such as {@code brand.taxNumber} would reach anything in the database.
 */
public final class SortFields {

    public static final Set<String> PRODUCT = Set.of("id", "name", "createdAt", "releaseDate");
    public static final Set<String> LISTING = Set.of("id", "price", "createdAt");
    public static final Set<String> ORDER = Set.of("id", "createdAt");

    private SortFields() {}

    /** Answers 400 for any other field, else hands {@code pageable} back. */
    public static Pageable only(Set<String> allowed, Pageable pageable) {
        for (Sort.Order order : pageable.getSort()) {
            if (!allowed.contains(order.getProperty())) {
                throw new IllegalArgumentException("Sorting by this field is not possible");
            }
        }
        return pageable;
    }
}
