package com.enunas.backend.withdrawal;

import java.time.Instant;
import java.util.List;

/** Published inside the declaration transaction; mails go out after it commits. */
public record WithdrawalReceivedEvent(String customerEmail, String customerName, String orderNumber, Instant receivedAt,
                                      String note, List<Line> lines) {

    /**
     * {@code returnAddress} is null while the brand has not shipped. {@code returnOpened} is false for a
     * delivered item that waits because its brand already has a return in progress.
     */
    public record Line(String description, String brandName, String brandEmail, WithdrawalItemDto.Status status,
                       String returnAddress, boolean returnOpened) {}
}
