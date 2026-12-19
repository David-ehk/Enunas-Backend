package com.enunas.backend.exception;

/** The customer's wallet payment (Apple Pay) was refused: nothing was charged, they may retry or pick another method. */
public class PaymentDeclinedException extends PaymentRejectedException implements ErrorCoded {

    /** Shown to the customer as is; the provider's own reason belongs in the log and the cause. */
    public static final String CUSTOMER_MESSAGE =
            "Apple Pay payment was declined. Please try again or choose another payment method.";

    public PaymentDeclinedException(String message, Throwable cause) {
        super(message, cause);
    }

    @Override
    public ErrorCode getErrorCode() {
        return ErrorCode.PAYMENT_DECLINED;
    }
}
