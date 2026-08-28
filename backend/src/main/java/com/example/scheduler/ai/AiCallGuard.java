package com.example.scheduler.ai;

import com.example.scheduler.ai.AiUnavailableException.Reason;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Timeout, one retry, and a breaker -- so a dead provider costs one click, not every click.
 *
 * <p>The timeout is enforced here rather than left to the HTTP client, because
 * the budget that matters is the operator's: five seconds of wall clock from the
 * button press, whatever the transport is doing. The provider's own timeout is
 * set as well ({@link AiProviderConfig}); this is the backstop.
 *
 * <p>The breaker is the part that earns its keep. Without it, a provider outage
 * adds the full timeout to every proposal request for as long as the outage
 * lasts, and the assistant stops being a convenience and becomes a five-second
 * pause in front of a cron field the operator can already type into. Three
 * consecutive failures open it for sixty seconds; the next call after that is a
 * probe, and one success closes it.
 *
 * <p>Deliberately hand-rolled rather than Resilience4j: three counters and a
 * timestamp do not justify another dependency, and every number here is visible
 * on one screen.
 */
public class AiCallGuard implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AiCallGuard.class);

    /** Consecutive failures that open the breaker. */
    static final int FAILURE_THRESHOLD = 3;

    /** How long the breaker stays open before it allows a probe. */
    static final Duration OPEN_FOR = Duration.ofSeconds(60);

    /** Jitter bounds for the single retry, so replicas do not retry in lockstep. */
    private static final long MIN_BACKOFF_MS = 50;
    private static final long MAX_BACKOFF_MS = 250;

    private final Clock clock;
    private final Duration timeout;
    private final ExecutorService executor;

    private final AtomicInteger consecutiveFailures = new AtomicInteger();
    private final AtomicReference<Instant> openUntil = new AtomicReference<>();

    public AiCallGuard(Clock clock, Duration timeout) {
        this.clock = clock;
        this.timeout = timeout;
        // One virtual thread per call. The work is a blocking HTTP request, which
        // is exactly what carrier-thread parking is for; nothing is pooled.
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
    }

    /**
     * Runs one provider call under the full policy.
     *
     * @param call the provider call; it must translate its own failures into
     *             {@link AiUnavailableException} so that retry and breaker
     *             decisions are made on one taxonomy
     * @throws AiUnavailableException on timeout, an open breaker, or a failure
     *                                that survived its retry
     */
    public <T> T call(Callable<T> call) {
        assertClosedOrProbe();
        try {
            T result = attempt(call);
            consecutiveFailures.set(0);
            openUntil.set(null);
            return result;
        } catch (AiUnavailableException first) {
            if (!first.reason().retryable()) {
                recordFailure(first);
                throw first;
            }
            log.warn("AI call failed ({}), retrying once: {}", first.reason(), first.getMessage());
            backOff();
            try {
                T result = attempt(call);
                consecutiveFailures.set(0);
                openUntil.set(null);
                return result;
            } catch (AiUnavailableException second) {
                recordFailure(second);
                throw second;
            }
        }
    }

    /** One attempt, capped at the wall-clock budget regardless of what the transport does. */
    private <T> T attempt(Callable<T> call) {
        Future<T> future = CompletableFuture.supplyAsync(() -> {
            try {
                return call.call();
            } catch (AiUnavailableException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new AiUnavailableException(Reason.PROVIDER_ERROR,
                        "The scheduling assistant could not be reached.", ex);
            }
        }, executor);

        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            future.cancel(true);
            throw new AiUnavailableException(Reason.TIMEOUT,
                    "The scheduling assistant did not respond within "
                            + timeout.toSeconds() + " seconds.", ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof AiUnavailableException unavailable) {
                throw unavailable;
            }
            throw new AiUnavailableException(Reason.PROVIDER_ERROR,
                    "The scheduling assistant could not be reached.", cause);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            throw new AiUnavailableException(Reason.PROVIDER_ERROR,
                    "The scheduling assistant call was interrupted.", ex);
        }
    }

    /** Refuses immediately while the breaker is open; lets exactly one probe through after it expires. */
    private void assertClosedOrProbe() {
        Instant until = openUntil.get();
        if (until == null) {
            return;
        }
        if (clock.instant().isBefore(until)) {
            throw new AiUnavailableException(Reason.CIRCUIT_OPEN,
                    "The scheduling assistant is temporarily disabled after repeated failures.");
        }
        // Half-open: clear the counter so a single probe decides the next state.
        if (openUntil.compareAndSet(until, null)) {
            consecutiveFailures.set(0);
            log.info("AI circuit breaker half-open; allowing one probe call");
        }
    }

    private void recordFailure(AiUnavailableException ex) {
        if (consecutiveFailures.incrementAndGet() >= FAILURE_THRESHOLD) {
            openUntil.set(clock.instant().plus(OPEN_FOR));
            log.warn("AI circuit breaker opened for {}s after {} consecutive failures; last was {}",
                    OPEN_FOR.toSeconds(), FAILURE_THRESHOLD, ex.reason());
        }
    }

    private void backOff() {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(MIN_BACKOFF_MS, MAX_BACKOFF_MS));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /** Visible for tests and for a future health indicator. */
    boolean isOpen() {
        Instant until = openUntil.get();
        return until != null && clock.instant().isBefore(until);
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
