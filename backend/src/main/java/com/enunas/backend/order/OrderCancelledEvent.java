package com.enunas.backend.order;

import java.math.BigDecimal;

/**
 * Published after an admin's order-cancellation transaction commits. Leaves out the admin's note: it
 * is internal, and this event becomes a customer mail.
 *
 * @param refundAmount the amount refunded to the customer, or null when the order was never paid
 */
public record OrderCancelledEvent(String buyerEmail, String orderNumber, CancelReason reason,
                                  BigDecimal refundAmount, String currency) {}
