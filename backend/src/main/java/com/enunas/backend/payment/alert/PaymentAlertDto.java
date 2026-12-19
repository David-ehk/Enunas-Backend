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
        return new PaymentAlertDto(a.getId(), a.getOrder().getId(), a.getOrder().getOrderNumber(), a.getType(),
                a.getProviderReference(), a.getAmount(), a.getDetectedAt(), a.getResolvedAt(),
                a.getResolvedByAdminEmail(), a.getResolutionNote(),
                a.getBookingStatus(), a.getBookingNote());
    }
}
