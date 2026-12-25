package com.enunas.backend.exception;

/** The order costs something else than the total the customer saw; nothing was saved or charged. */
public class TotalChangedException extends IllegalStateException implements ErrorCoded {

    public TotalChangedException() {
        super("Der Preis hat sich geändert. Bitte prüfe den neuen Gesamtbetrag.");
    }

    @Override
    public ErrorCode getErrorCode() {
        return ErrorCode.TOTAL_CHANGED;
    }
}
