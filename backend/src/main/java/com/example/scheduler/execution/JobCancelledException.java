package com.example.scheduler.execution;

/** Thrown by a handler that observed a cancellation request and stopped cleanly. */
public class JobCancelledException extends RuntimeException {
    public JobCancelledException(String message) {
        super(message);
    }
}
