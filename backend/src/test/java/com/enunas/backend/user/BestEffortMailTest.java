package com.enunas.backend.user;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import static org.assertj.core.api.Assertions.assertThat;

class BestEffortMailTest {

    @Test
    void failure_isSwallowedAndLoggedInTheCallersLog() {
        Logger log = (Logger) LoggerFactory.getLogger("some.Listener");
        ListAppender<ILoggingEvent> lines = new ListAppender<>();
        lines.start();
        log.addAppender(lines);

        BestEffortMail.send(log, "refund-completed", "order=ENS-1 return=RET-2", () -> {
            throw new IllegalStateException("smtp down");
        });

        assertThat(lines.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly(
                "EMAIL_DELIVERY_FAILURE type=refund-completed order=ENS-1 return=RET-2 reason=smtp down");
    }
}
