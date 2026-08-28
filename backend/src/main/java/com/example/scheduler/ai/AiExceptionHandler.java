package com.example.scheduler.ai;

import com.example.scheduler.common.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The assistant's one error response: {@code 503}, in the house problem+json shape.
 *
 * <p>Two details that are easy to get wrong and are load-bearing here.
 *
 * <p>First, the {@code @Order}. {@code GlobalExceptionHandler} declares a
 * catch-all {@code @ExceptionHandler(Exception.class)}, and Spring resolves an
 * exception by walking advice beans in order and taking the first that offers
 * any match -- not the closest match across all advices. Unordered advices sort
 * last, so without an explicit precedence the two would race and an
 * {@code AiUnavailableException} could surface as a generic {@code 500}. Highest
 * precedence is safe because this advice is scoped to one package and handles
 * exactly one type.
 *
 * <p>Second, the shape is copied field for field from
 * {@code GlobalExceptionHandler}: same {@code type} base URI, same
 * {@code instance}, same {@code correlationId} property from the same MDC key.
 * A client parses one error format, not two, and an operator quoting a
 * correlation id gets the same experience whichever advice produced the body.
 */
@RestControllerAdvice(basePackages = "com.example.scheduler.ai")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(AiExceptionHandler.class);
    private static final String BASE = "https://example.com/errors/";

    /**
     * Every assistant failure -- timeout, {@code 429}, {@code 5xx}, malformed
     * JSON, schema mismatch, an open breaker, and a proposal the validator
     * refused -- arrives here and leaves as the same {@code 503}. The
     * {@code reason} property distinguishes them for support without giving the
     * UI a second code path to implement.
     */
    @ExceptionHandler(AiUnavailableException.class)
    public ProblemDetail onAiUnavailable(AiUnavailableException ex, HttpServletRequest req) {
        // WARN, not ERROR: a refused proposal is the safety gate working, and a
        // provider outage degrades one convenience. Neither is a page-out.
        // The cause carries the provider's own message, and it is the only thing
        // that distinguishes "your key is wrong" from "that model rejects this
        // parameter". Dropping it turned a one-line diagnosis into a bisect --
        // a live PROVIDER_REJECTED was a 400 saying `temperature` is deprecated
        // for the model, and none of that reached the log.
        Throwable cause = ex.getCause();
        log.warn("Schedule assistant unavailable on {} ({}): {}{}",
                req.getRequestURI(), ex.reason(), ex.getMessage(),
                cause == null ? "" : " | provider said: " + cause.getMessage());

        ProblemDetail pd = ProblemDetail.forStatus(HttpStatus.SERVICE_UNAVAILABLE);
        pd.setType(URI.create(BASE + "ai-unavailable"));
        pd.setTitle("Schedule assistant unavailable");
        pd.setDetail(ex.getMessage() + " Enter the cron expression manually to continue.");
        pd.setInstance(URI.create(req.getRequestURI()));
        pd.setProperty("correlationId", MDC.get(CorrelationIdFilter.MDC_KEY));
        pd.setProperty("reason", ex.reason().name());
        return pd;
    }
}
