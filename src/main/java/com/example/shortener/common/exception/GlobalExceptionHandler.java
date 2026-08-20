package com.example.shortener.common.exception;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.stream.Collectors;

/**
 * Centralized error mapping so every endpoint returns the same
 * {code, message, timestamp, traceId, path} shape. Deliberately never
 * serializes stack traces or exception class names to the client
 * (secure exception responses) - those go to the server log only, keyed
 * by traceId so they can be correlated after the fact.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ErrorResponse> handleApiException(ApiException ex, HttpServletRequest request) {
        ErrorCode code = ex.getErrorCode();
        if (code.getHttpStatus().is5xxServerError()) {
            log.error("Unhandled domain failure [{}] on {}: {}", code, request.getRequestURI(), ex.getMessage(), ex);
        } else {
            log.warn("Request rejected [{}] on {}: {}", code, request.getRequestURI(), ex.getMessage());
        }
        return respond(code, ex.getMessage(), request);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException ex, HttpServletRequest request) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return respond(ErrorCode.VALIDATION_ERROR, message.isBlank() ? "Validation failed" : message, request);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ErrorResponse> handleHandlerMethodValidation(HandlerMethodValidationException ex, HttpServletRequest request) {
        // Fires for constraint annotations on @PathVariable/@RequestParam (e.g. UrlController
        // and RedirectController's shortCode @Pattern) - Spring 6.1's native method validation,
        // separate from MethodArgumentNotValidException (which covers @Valid @RequestBody).
        String message = ex.getAllValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream()
                        .map(error -> parameterName(result) + ": " + error.getDefaultMessage()))
                .collect(Collectors.joining("; "));
        return respond(ErrorCode.VALIDATION_ERROR, message.isBlank() ? "Validation failed" : message, request);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ErrorResponse> handleConstraintViolation(ConstraintViolationException ex, HttpServletRequest request) {
        // Defense in depth: the app doesn't currently use @Validated-style method validation
        // anywhere (HandlerMethodValidationException above covers today's @PathVariable
        // constraints), but this is the exception type that path throws, should it ever be used.
        String message = ex.getConstraintViolations().stream()
                .map(violation -> violation.getPropertyPath() + ": " + violation.getMessage())
                .collect(Collectors.joining("; "));
        return respond(ErrorCode.VALIDATION_ERROR, message.isBlank() ? "Validation failed" : message, request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadable(HttpMessageNotReadableException ex, HttpServletRequest request) {
        return respond(ErrorCode.VALIDATION_ERROR, "Malformed request body", request);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorResponse> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex, HttpServletRequest request) {
        return respond(ErrorCode.VALIDATION_ERROR, ex.getMessage(), request);
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ErrorResponse> handleAuthentication(AuthenticationException ex, HttpServletRequest request) {
        // Safety net: normally the resource server's AuthenticationEntryPoint handles this
        // before it reaches the DispatcherServlet, but kept here for defense in depth.
        return respond(ErrorCode.UNAUTHORIZED, "Authentication required", request);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ErrorResponse> handleAccessDenied(AccessDeniedException ex, HttpServletRequest request) {
        return respond(ErrorCode.FORBIDDEN, "Access denied", request);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ErrorResponse> handleDataIntegrityViolation(DataIntegrityViolationException ex, HttpServletRequest request) {
        // Should normally be caught and retried by ShortUrlWriter; reaching here means an
        // unexpected constraint violation slipped through - logged loudly, mapped conservatively.
        log.error("Unexpected data integrity violation on {}", request.getRequestURI(), ex);
        return respond(ErrorCode.ALIAS_ALREADY_EXISTS, "The request conflicts with an existing resource", request);
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<ErrorResponse> handleOptimisticLock(ObjectOptimisticLockingFailureException ex, HttpServletRequest request) {
        return respond(ErrorCode.CONCURRENT_MODIFICATION, "The resource was modified concurrently; please retry", request);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorResponse> handleNoResourceFound(NoResourceFoundException ex, HttpServletRequest request) {
        // Thrown by Spring's static-resource fallback handler for any request that clears
        // security but matches no controller/actuator mapping at all (e.g. an unexposed
        // actuator endpoint, a typo'd path). Without this handler it falls through to the
        // catch-all below and is misreported as a 500 instead of the 404 it actually is.
        return respond(ErrorCode.NOT_FOUND, "No such endpoint", request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception ex, HttpServletRequest request) {
        log.error("Unhandled exception on {}", request.getRequestURI(), ex);
        return respond(ErrorCode.INTERNAL_ERROR, "An unexpected error occurred", request);
    }

    private String parameterName(org.springframework.validation.method.ParameterValidationResult result) {
        String name = result.getMethodParameter().getParameterName();
        return name != null ? name : "parameter";
    }

    private ResponseEntity<ErrorResponse> respond(ErrorCode code, String message, HttpServletRequest request) {
        HttpStatus status = code.getHttpStatus();
        ErrorResponse body = ErrorResponse.of(code, message, MDC.get("traceId"), request.getRequestURI());
        return ResponseEntity.status(status)
                .headers(HttpHeaders.EMPTY)
                .body(body);
    }
}
