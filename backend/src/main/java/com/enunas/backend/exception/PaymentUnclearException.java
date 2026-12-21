package com.enunas.backend.exception;

/** An inline (Apple Pay) charge may have gone through although the checkout failed: don't invite a second payment. */
public class PaymentUnclearException extends PaymentException implements ErrorCoded {

    public PaymentUnclearException(Throwable cause) {
        super("We could not confirm your payment. Please check your orders and emails before trying again.", cause);
    }

    @Override
    public ErrorCode getErrorCode() {
        return ErrorCode.PAYMENT_UNCLEAR;
    }
}
