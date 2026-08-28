package com.example.scheduler.common;

import com.example.scheduler.common.ApiExceptions.BadRequestException;
import com.example.scheduler.common.ApiExceptions.ConflictException;
import com.example.scheduler.common.ApiExceptions.IllegalStateTransitionException;
import com.example.scheduler.common.ApiExceptions.NotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.net.URI;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Every error leaves the application through here, as RFC 9457 problem+json.
 *
 * <p>Two rules: the client never receives a stack trace, and every response
 * carries the correlation id so a failure seen in the UI can be found in the logs.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private static final String BASE = "https://example.com/errors/";

    /** One invalid field. */
    public record FieldError(String field, String message) {
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail onValidation(MethodArgumentNotValidException ex, HttpServletRequest req) {
        List<FieldError> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> new FieldError(fe.getField(), fe.getDefaultMessage()))
                .toList();
        ProblemDetail pd = problem(HttpStatus.BAD_REQUEST, "validation",
                "Validation failed", "One or more fields are invalid.", req);
        pd.setProperty("errors", errors);
        return pd;
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ProblemDetail onConstraintViolation(ConstraintViolationException ex, HttpServletRequest req) {
        List<FieldError> errors = ex.getConstraintViolations().stream()
                .map(v -> new FieldError(v.getPropertyPath().toString(), v.getMessage()))
                .toList();
        ProblemDetail pd = problem(HttpStatus.BAD_REQUEST, "validation",
                "Validation failed", "One or more parameters are invalid.", req);
        pd.setProperty("errors", errors);
        return pd;
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public ProblemDetail onMalformed(Exception ex, HttpServletRequest req) {
        return problem(HttpStatus.BAD_REQUEST, "malformed-request", "Malformed request",
                "The request body or a parameter could not be parsed.", req);
    }

    @ExceptionHandler(BadRequestException.class)
    public ProblemDetail onBadRequest(BadRequestException ex, HttpServletRequest req) {
        return problem(HttpStatus.BAD_REQUEST, "bad-request", "Bad request", ex.getMessage(), req);
    }

    @ExceptionHandler({NotFoundException.class, NoResourceFoundException.class})
    public ProblemDetail onNotFound(Exception ex, HttpServletRequest req) {
        String detail = ex instanceof NotFoundException ? ex.getMessage() : "Resource not found.";
        return problem(HttpStatus.NOT_FOUND, "not-found", "Not found", detail, req);
    }

    @ExceptionHandler(ConflictException.class)
    public ProblemDetail onConflict(ConflictException ex, HttpServletRequest req) {
        return problem(HttpStatus.CONFLICT, "conflict", "Conflict", ex.getMessage(), req);
    }

    /**
     * A stale write. The client sent a version that is no longer current, so
     * someone else changed the row first. Never silently overwrite.
     */
    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ProblemDetail onStaleWrite(OptimisticLockingFailureException ex, HttpServletRequest req) {
        ProblemDetail pd = problem(HttpStatus.CONFLICT, "stale-version", "Stale version",
                "This record was modified by someone else. Reload and reapply your change.", req);
        pd.setProperty("errors", List.of(new FieldError("version", "does not match the current version")));
        return pd;
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail onIntegrity(DataIntegrityViolationException ex, HttpServletRequest req) {
        log.warn("Data integrity violation on {}", req.getRequestURI(), ex);
        return problem(HttpStatus.CONFLICT, "constraint-violation", "Constraint violation",
                "The request conflicts with existing data.", req);
    }

    @ExceptionHandler(IllegalStateTransitionException.class)
    public ProblemDetail onIllegalTransition(IllegalStateTransitionException ex, HttpServletRequest req) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "illegal-transition",
                "Illegal state transition", ex.getMessage(), req);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ProblemDetail onAccessDenied(AccessDeniedException ex, HttpServletRequest req) {
        return problem(HttpStatus.FORBIDDEN, "forbidden", "Forbidden",
                "Your role does not permit this operation.", req);
    }

    @ExceptionHandler(AuthenticationException.class)
    public ProblemDetail onUnauthenticated(AuthenticationException ex, HttpServletRequest req) {
        return problem(HttpStatus.UNAUTHORIZED, "unauthorized", "Unauthorized",
                "Authentication is required.", req);
    }

    /**
     * Last resort. The message is deliberately generic; the detail lives in the
     * log, correlated by id.
     */
    @ExceptionHandler(Exception.class)
    public ProblemDetail onUnexpected(Exception ex, HttpServletRequest req) {
        log.error("Unhandled exception on {} {}", req.getMethod(), req.getRequestURI(), ex);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "internal", "Internal server error",
                "An unexpected error occurred. Quote the correlation id when reporting this.", req);
    }

    private ProblemDetail problem(HttpStatus status, String type, String title,
                                  String detail, HttpServletRequest req) {
        ProblemDetail pd = ProblemDetail.forStatus(status);
        pd.setType(URI.create(BASE + type));
        pd.setTitle(title);
        pd.setDetail(detail);
        pd.setInstance(URI.create(req.getRequestURI()));
        pd.setProperty("correlationId", MDC.get(CorrelationIdFilter.MDC_KEY));
        return pd;
    }
}
