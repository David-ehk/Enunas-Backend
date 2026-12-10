package com.enunas.backend.withdrawal;

import java.time.Instant;
import java.util.List;

/** Published inside the declaration transaction; mails go out after it commits. */
public record WithdrawalReceivedEvent(String customerEmail, String orderNumber, Instant receivedAt, List<Line> lines) {

    public record Line(String description, String brandName, String brandEmail, WithdrawalItemDto.Status status) {}
}
