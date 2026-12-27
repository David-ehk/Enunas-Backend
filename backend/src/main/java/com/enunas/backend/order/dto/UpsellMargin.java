package com.enunas.backend.order.dto;

import com.enunas.backend.order.OrderItem;

import java.math.BigDecimal;
import java.util.List;

/** Enunas' net commission on an order bought with an upsell offer: without and with the discount it pays. */
public record UpsellMargin(BigDecimal commissionBefore, BigDecimal commissionAfter) {

    public static UpsellMargin of(List<OrderItem> items) {
        return new UpsellMargin(
                items.stream().map(OrderItem::getBaseCommissionNet).reduce(BigDecimal.ZERO, BigDecimal::add),
                items.stream().map(OrderItem::getCommissionNet).reduce(BigDecimal.ZERO, BigDecimal::add));
    }
}
