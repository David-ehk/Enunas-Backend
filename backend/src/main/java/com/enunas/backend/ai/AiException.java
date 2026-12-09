package com.enunas.backend.ai;

import com.enunas.backend.exception.ErrorCode;
import com.enunas.backend.exception.ErrorCoded;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/** An AI call that cannot answer, carrying the status the client gets. */
@Getter
public class AiException extends RuntimeException implements ErrorCoded {

    private final HttpStatus status;
    private final ErrorCode errorCode;

    public AiException(HttpStatus status, String message) {
        this(status, message, null);
    }

    public AiException(HttpStatus status, String message, ErrorCode errorCode) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
    }
}
