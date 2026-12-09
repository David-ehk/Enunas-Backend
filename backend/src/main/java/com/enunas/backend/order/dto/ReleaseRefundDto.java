package com.enunas.backend.order.dto;

import com.enunas.backend.validation.NoHtml;
import jakarta.validation.constraints.Size;

/**
 * Body of POST /admin/returns/{n}/release-refund. Optional; the reason is required to refund an APPROVED return.
 * {@code reimbursePostage}: also refund the customer's recorded return postage (faulty goods only); absent = false.
 * Boxed on purpose: Jackson 3 rejects a body that omits a primitive record component (400), and older clients
 * send only {@code overrideReason}.
 */
public record ReleaseRefundDto(@Size(max = 500) @NoHtml String overrideReason, Boolean reimbursePostage) {}
