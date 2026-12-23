package me.mdabo.breakit;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** A limit was reached. The message is written for the visitor. */
class BusyException extends ResponseStatusException {
    BusyException(String message) {
        super(HttpStatus.TOO_MANY_REQUESTS, message);
    }
}
