package com.example.scheduler.ai;

/**
 * The single failure type for the whole assistant.
 *
 * <p>Timeout, {@code 429}, {@code 5xx}, malformed JSON, a reply that parses but
 * does not match the agreed shape, an open circuit breaker, and a proposal the
 * deterministic validator refused -- all of them collapse to this, and this
 * becomes one {@code 503} with a friendly message.
 *
 * <p>Collapsing them is deliberate. The operator's next action is identical in
 * every case: type the cron by hand into the field that is always rendered
 * beside the assistant. Distinguishing "the model was rate-limited" from "the
 * model hallucinated a cron" is a support concern, not a UI one -- hence
 * {@link Reason}, which is carried on the problem detail but never changes the
 * status code.
 */
public class AiUnavailableException extends RuntimeException {

    /** Why the assistant could not produce a usable proposal. Diagnostic only. */
    public enum Reason {
        /** The call exceeded {@code app.ai.timeout-seconds}. */
        TIMEOUT(true),
        /** The provider returned {@code 429}. Retrying inside the same request would only be limited again. */
        RATE_LIMITED(false),
        /** The provider returned {@code 5xx} or could not be reached. */
        PROVIDER_ERROR(true),
        /** The provider rejected the request itself: bad key, unknown model, malformed call. */
        PROVIDER_REJECTED(false),
        /** The reply was not JSON. */
        MALFORMED_RESPONSE(false),
        /** The reply was JSON but not the agreed shape. */
        SCHEMA_MISMATCH(false),
        /** The proposal parsed but failed the deterministic gate. This is the good outcome. */
        REJECTED_BY_VALIDATOR(false),
        /** Three consecutive failures; the breaker is open and we are not calling out at all. */
        CIRCUIT_OPEN(false);

        private final boolean retryable;

        Reason(boolean retryable) {
            this.retryable = retryable;
        }

        /**
         * Whether {@link AiCallGuard} should spend a second attempt on this.
         * Taken straight from LangChain4j's own {@code RetriableException} /
         * {@code NonRetriableException} split by the adapter that maps into it.
         */
        public boolean retryable() {
            return retryable;
        }
    }

    private final Reason reason;

    public AiUnavailableException(Reason reason, String message) {
        this(reason, message, null);
    }

    public AiUnavailableException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
