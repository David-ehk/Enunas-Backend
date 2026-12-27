package com.enunas.backend.order;

/** Published in the transaction that turns an order from PENDING to PAID, so once per order. */
public record OrderPaidEvent(Long orderId) {}
