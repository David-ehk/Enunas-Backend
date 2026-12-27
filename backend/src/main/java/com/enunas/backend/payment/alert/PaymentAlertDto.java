package com.enunas.backend.payment.alert;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record PaymentAlertDto(
        Long id,
        Long orderId,
        String orderNumber,
        PaymentAlert.Type type,
        String providerReference,
        BigDecimal amount,
        LocalDateTime detectedAt,
        LocalDateTime resolvedAt,
        String resolvedByAdminEmail,
        String resolutionNote,
        PaymentAlert.BookingStatus bookingStatus,
        String bookingNote
) {
    static PaymentAlertDto from(PaymentAlert a) {
        return new PaymentAlertDto(a.getId(), a.getOrder().getId(), a.getOrder().getOrderNumber(), websiteType(a.getType()),
                a.getProviderReference(), a.getAmount(), a.getDetectedAt(), a.getResolvedAt(),
                a.getResolvedByAdminEmail(), a.getResolutionNote(),
                a.getBookingStatus(), a.getBookingNote());
    }

    /** The website picks its text and the unclear note by ITEM_REFUND_FAILED, so all three kinds go out as that. */
    private static PaymentAlert.Type websiteType(PaymentAlert.Type type) {
        return switch (type) {
            case ORDER_REFUND_FAILED, REFUND_UNCLEAR -> PaymentAlert.Type.ITEM_REFUND_FAILED;
            default -> type;
        };
    }
}
