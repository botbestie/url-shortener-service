package com.example.shortener.security;

import com.example.shortener.common.exception.ErrorCode;
import com.example.shortener.common.exception.ErrorResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * Ensures a missing/invalid JWT produces the same JSON error contract as
 * every other endpoint (GlobalExceptionHandler covers everything past
 * DispatcherServlet, but auth failures are rejected earlier in the filter
 * chain and need their own writer). Never logs the credential itself.
 */
@Component
public class RestAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final ObjectMapper objectMapper;

    public RestAuthenticationEntryPoint(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException authException)
            throws IOException {
        response.setStatus(ErrorCode.UNAUTHORIZED.getHttpStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        ErrorResponse body = ErrorResponse.of(ErrorCode.UNAUTHORIZED, "Authentication required", MDC.get("traceId"), request.getRequestURI());
        objectMapper.writeValue(response.getWriter(), body);
    }
}
