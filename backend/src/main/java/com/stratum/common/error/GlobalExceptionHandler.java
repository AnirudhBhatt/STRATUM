package com.stratum.common.error;

import java.net.URI;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import com.stratum.common.web.CorrelationIdFilter;
import com.stratum.common.web.RequestBodyLimitFilter;

/**
 * Translates exceptions into RFC 9457 problem details. Internal messages, SQL and stack traces never
 * leave the server; unexpected failures are logged with the correlation id the client receives.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    public record FieldViolation(String field, String message) {
    }

    @ExceptionHandler(StratumException.class)
    ResponseEntity<ProblemDetail> handleDomain(StratumException ex, HttpServletRequest request) {
        return respond(ex.code(), ex.getMessage(), request, null);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ProblemDetail> handleBodyValidation(MethodArgumentNotValidException ex, HttpServletRequest request) {
        List<FieldViolation> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(e -> new FieldViolation(e.getField(), e.getDefaultMessage()))
                .toList();
        return respond(ErrorCode.VALIDATION_FAILED, "One or more fields are invalid", request, errors);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    ResponseEntity<ProblemDetail> handleParameterValidation(HandlerMethodValidationException ex, HttpServletRequest request) {
        // With a constrained header or path parameter, Spring validates the whole method, so body errors also
        // arrive here; ParameterErrors keeps their field paths (e.g. items[0].quantity).
        List<FieldViolation> errors = ex.getParameterValidationResults().stream()
                .flatMap(r -> r instanceof ParameterErrors bean
                        ? bean.getFieldErrors().stream().map(e -> new FieldViolation(e.getField(), e.getDefaultMessage()))
                        : r.getResolvableErrors().stream().map(e -> new FieldViolation(parameterName(r), e.getDefaultMessage())))
                .toList();
        return respond(ErrorCode.VALIDATION_FAILED, "One or more parameters are invalid", request, errors);
    }

    private static String parameterName(ParameterValidationResult result) {
        var header = result.getMethodParameter().getParameterAnnotation(RequestHeader.class);
        if (header != null && !header.value().isEmpty()) {
            return header.value();
        }
        return result.getMethodParameter().getParameterName();
    }

    @ExceptionHandler(ConstraintViolationException.class)
    ResponseEntity<ProblemDetail> handleConstraint(ConstraintViolationException ex, HttpServletRequest request) {
        List<FieldViolation> errors = ex.getConstraintViolations().stream()
                .map(v -> new FieldViolation(v.getPropertyPath().toString(), v.getMessage()))
                .toList();
        return respond(ErrorCode.VALIDATION_FAILED, "One or more parameters are invalid", request, errors);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ProblemDetail> handleUnreadable(HttpMessageNotReadableException ex, HttpServletRequest request) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof RequestBodyLimitFilter.BodyTooLarge) {
                return respond(ErrorCode.PAYLOAD_TOO_LARGE, "Request bodies are limited to 64 KiB", request, null);
            }
        }
        return respond(ErrorCode.MALFORMED_REQUEST,
                "The request body is not valid JSON for this endpoint or contains unknown fields", request, null);
    }

    @ExceptionHandler({MissingRequestHeaderException.class, MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class})
    ResponseEntity<ProblemDetail> handleBadParameter(Exception ex, HttpServletRequest request) {
        String detail = switch (ex) {
            case MissingRequestHeaderException e -> "Required header '" + e.getHeaderName() + "' is missing";
            case MissingServletRequestParameterException e -> "Required parameter '" + e.getParameterName() + "' is missing";
            case MethodArgumentTypeMismatchException e -> "Parameter '" + e.getName() + "' has an invalid value";
            default -> "Invalid request";
        };
        return respond(ErrorCode.INVALID_REQUEST, detail, request, null);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ProblemDetail> handleMethod(HttpRequestMethodNotSupportedException ex, HttpServletRequest request) {
        ProblemDetail body = problem(HttpStatus.METHOD_NOT_ALLOWED, "Method not allowed", "INVALID_REQUEST",
                "Method " + ex.getMethod() + " is not supported for this resource", request);
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ProblemDetail> handleMediaType(HttpMediaTypeNotSupportedException ex, HttpServletRequest request) {
        ProblemDetail body = problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type", "INVALID_REQUEST",
                "Use Content-Type: application/json", request);
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ProblemDetail> handleNoResource(NoResourceFoundException ex, HttpServletRequest request) {
        return respond(ErrorCode.RESOURCE_NOT_FOUND, "No endpoint at this path", request, null);
    }

    @ExceptionHandler({AccessDeniedException.class, AuthorizationDeniedException.class})
    ResponseEntity<ProblemDetail> handleAccessDenied(Exception ex, HttpServletRequest request) {
        return respond(ErrorCode.ACCESS_DENIED, "Your role does not permit this operation", request, null);
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    ResponseEntity<ProblemDetail> handleOptimisticLock(ObjectOptimisticLockingFailureException ex, HttpServletRequest request) {
        return respond(ErrorCode.CONCURRENT_MODIFICATION,
                "The resource was changed by another operation. Reload and try again.", request, null);
    }

    /**
     * The database could not be reached (no connection within the pool's connection timeout). Answered quickly with
     * 503 and Retry-After instead of a 500, and logged without a stack trace: it is an outage, not a bug.
     */
    @ExceptionHandler({DataAccessResourceFailureException.class, CannotCreateTransactionException.class})
    ResponseEntity<ProblemDetail> handleDatabaseUnavailable(Exception ex, HttpServletRequest request) {
        log.warn("Database unavailable on {} {}: {}", request.getMethod(), request.getRequestURI(), ex.getMessage());
        ResponseEntity<ProblemDetail> response = respond(ErrorCode.DATABASE_UNAVAILABLE,
                "The service cannot reach its database right now. Try again in a few seconds.", request, null);
        return ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders())
                .header(HttpHeaders.RETRY_AFTER, "5").body(response.getBody());
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnexpected(Exception ex, HttpServletRequest request) {
        log.error("Unhandled exception on {} {}", request.getMethod(), request.getRequestURI(), ex);
        return respond(ErrorCode.INTERNAL_ERROR,
                "An unexpected error occurred. Quote the correlation id when reporting it.", request, null);
    }

    private ResponseEntity<ProblemDetail> respond(ErrorCode code, String detail, HttpServletRequest request,
                                                  List<FieldViolation> errors) {
        ProblemDetail body = problem(code.status(), code.title(), code.name(), detail, request);
        body.setType(URI.create(code.typeUri()));
        if (errors != null && !errors.isEmpty()) {
            body.setProperty("errors", errors);
        }
        return ResponseEntity.status(code.status()).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
    }

    public static ProblemDetail problem(HttpStatus status, String title, String code, String detail, HttpServletRequest request) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setTitle(title);
        body.setInstance(URI.create(request.getRequestURI()));
        body.setProperty("code", code);
        body.setProperty("correlationId", CorrelationIdFilter.current().toString());
        return body;
    }
}
