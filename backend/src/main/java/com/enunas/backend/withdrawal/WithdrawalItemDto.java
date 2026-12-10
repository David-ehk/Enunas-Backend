package com.enunas.backend.withdrawal;

import java.time.LocalDate;

/** One order line as the withdrawal form shows it. {@code deadline} is Berlin-local, null before delivery. */
public record WithdrawalItemDto(Long itemId, String productName, String brandName, String size, String color,
                                int quantity, Status status, LocalDate deadline, boolean withdrawable,
                                Reason reasonNotWithdrawable) {

    public enum Status { NOT_SHIPPED, SHIPPED, DELIVERED }

    public enum Reason { CANCELLED, ALREADY_WITHDRAWN, ALREADY_RETURNED, DEADLINE_PASSED }
}
