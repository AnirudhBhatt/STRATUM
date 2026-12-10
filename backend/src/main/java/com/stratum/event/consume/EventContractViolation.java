package com.stratum.event.consume;

/** The message does not match the event contract. Retrying cannot fix it, so it goes straight to the dead-letter topic. */
public class EventContractViolation extends RuntimeException {

    public EventContractViolation(String message) {
        super(message);
    }
}
