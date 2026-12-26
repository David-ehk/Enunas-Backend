package com.enunas.backend.order.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Body of POST /admin/orders/{orderId}/cancel/reconcile. {@code refundId} is required for RECORD. */
public record ReconcileOrderCancelDto(@NotNull Action action, @Size(max = 64) String refundId) {

    /** RECORD: the refund exists at Mollie, finish the cancellation with it. RELEASE: none exists, undo the claim. */
    public enum Action { RECORD, RELEASE }
}
