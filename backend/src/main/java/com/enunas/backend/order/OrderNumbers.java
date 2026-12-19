package com.enunas.backend.order;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.function.Predicate;

/** Generates the customer-facing numbers of orders and returns. */
final class OrderNumbers {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ORDER_NUM_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";

    private OrderNumbers() {}

    /**
     * {@code PREFIX-<year>-<6 random chars>} over a 36-character alphabet (2.2 billion suffixes per
     * year), re-drawn until {@code taken} reports the candidate free.
     *
     * <p>This is a collision check, not a lock: two concurrent callers can both see the same
     * candidate as free. The unique constraints on {@code orders.order_number} and
     * {@code return_orders.return_number} are what actually guarantee uniqueness — this loop only
     * keeps them from ever realistically firing. Iterating rather than recursing (as both
     * generators used to) keeps a pathological run off the call stack.
     */
    static String generate(String prefix, Predicate<String> taken) {
        String year = String.valueOf(LocalDateTime.now().getYear());
        String candidate;
        do {
            StringBuilder suffix = new StringBuilder(6);
            for (int i = 0; i < 6; i++) {
                suffix.append(ORDER_NUM_CHARS.charAt(RANDOM.nextInt(ORDER_NUM_CHARS.length())));
            }
            candidate = prefix + "-" + year + "-" + suffix;
        } while (taken.test(candidate));
        return candidate;
    }
}
