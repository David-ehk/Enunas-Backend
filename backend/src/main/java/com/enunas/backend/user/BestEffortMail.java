package com.enunas.backend.user;

import org.slf4j.Logger;

/** For mails whose failure must never break the business step before them: it is logged and swallowed. */
public final class BestEffortMail {

    private BestEffortMail() {}

    /**
     * EMAIL_DELIVERY_FAILURE is a stable marker for a log-based alert (e.g. CloudWatch Logs metric filter).
     * {@code reference} is the finished text, for example {@code order=ENS-1 return=RET-2}. Build the mail
     * inside {@code mail}, so that a failure there is caught too.
     */
    public static void send(Logger log, String type, String reference, Runnable mail) {
        try {
            mail.run();
        } catch (Exception e) {
            log.error("EMAIL_DELIVERY_FAILURE type={} {} reason={}", type, reference, e.getMessage());
        }
    }
}
