package com.enunas.backend.product.productlisting;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * PAngV §11: the price a reduction may be measured against is the lowest price charged in the 30 days
 * before the reduction began. It is fixed at that moment, so it is worked out when a price is written.
 */
final class PriceReference {

    private static final int WINDOW_DAYS = 30;

    /** A price charged from {@code validFrom} until the next point. */
    record Point(BigDecimal price, boolean onSale, LocalDateTime validFrom) {}

    /**
     * @param history earlier prices of this listing, oldest first, without the one being written
     * @return null when there is no reduction, or no earlier price is known
     */
    static BigDecimal of(BigDecimal newPrice, boolean onSale, BigDecimal currentReference,
                         List<Point> history, LocalDateTime now) {
        if (!onSale) return null;
        Point last = history.isEmpty() ? null : history.get(history.size() - 1);
        // §11(2): a sale that only gets deeper keeps the price it started from.
        if (last != null && last.onSale() && currentReference != null && newPrice.compareTo(last.price()) <= 0) {
            return currentReference;
        }
        LocalDateTime windowStart = now.minusDays(WINDOW_DAYS);
        BigDecimal lowest = null;
        for (int i = 0; i < history.size(); i++) {
            boolean endedBeforeWindow = i + 1 < history.size() && !history.get(i + 1).validFrom().isAfter(windowStart);
            BigDecimal price = history.get(i).price();
            if (!endedBeforeWindow && (lowest == null || price.compareTo(lowest) < 0)) lowest = price;
        }
        return lowest;
    }
}
