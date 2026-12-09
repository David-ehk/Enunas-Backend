package com.enunas.backend.order.dto;

import com.enunas.backend.order.ReturnRefundState;
import com.enunas.backend.order.ReturnStatus;

import java.math.BigDecimal;
import java.util.List;

/** What releasing a return's refund sends. {@code stored}: already released, so the amounts are the stored claim.
 *  Postage sits outside the goods amounts: {@code postageClaimed} is the customer's claim (not yet released),
 *  {@code postageAmount} what the release added to {@code total}. */
public record RefundPreviewDto(String returnNumber, ReturnStatus returnStatus, ReturnRefundState refundState,
                               Long brandId, String brandName, List<Line> lines, BigDecimal itemsAmount,
                               BigDecimal shippingAmount, BigDecimal total, boolean stored,
                               BigDecimal postageClaimed, BigDecimal postageAmount) {

    public record Line(Long orderItemId, String productName, String color, String size, int unitsReturned,
                       int unitsOrdered, BigDecimal amount) {}
}
