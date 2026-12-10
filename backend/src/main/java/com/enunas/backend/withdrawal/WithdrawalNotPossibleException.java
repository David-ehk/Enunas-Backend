package com.enunas.backend.withdrawal;

import java.util.List;

/** 409 for a submit that includes items that cannot be withdrawn; handled in {@link WithdrawalController}. */
class WithdrawalNotPossibleException extends RuntimeException {

    record Blocked(Long itemId, WithdrawalItemDto.Reason reasonNotWithdrawable) {}

    private final List<Blocked> items;

    WithdrawalNotPossibleException(List<Blocked> items) {
        super("Mindestens ein Artikel kann nicht widerrufen werden.");
        this.items = items;
    }

    List<Blocked> items() {
        return items;
    }
}
