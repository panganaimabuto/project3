package com.example.scheduler.common;

/** Typed application exceptions, each mapped to one HTTP status by the advice. */
public final class ApiExceptions {

    private ApiExceptions() {
    }

    /** 404 - the resource does not exist, or the caller may not know that it does. */
    public static class NotFoundException extends RuntimeException {
        public NotFoundException(String message) {
            super(message);
        }
    }

    /** 409 - the request lost a race (stale version) or violates a uniqueness rule. */
    public static class ConflictException extends RuntimeException {
        public ConflictException(String message) {
            super(message);
        }
    }

    /** 400 - semantically invalid request that Bean Validation cannot express. */
    public static class BadRequestException extends RuntimeException {
        public BadRequestException(String message) {
            super(message);
        }
    }

    /** 422 - the requested state transition is not legal from the current state. */
    public static class IllegalStateTransitionException extends RuntimeException {
        public IllegalStateTransitionException(String message) {
            super(message);
        }
    }
}
