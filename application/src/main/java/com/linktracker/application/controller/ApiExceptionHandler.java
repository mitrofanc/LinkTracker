package com.linktracker.application.controller;

import com.linktracker.application.dto.ApiError;
import com.linktracker.application.exception.EmailAlreadyExistsException;
import com.linktracker.application.exception.InvalidSourceUrlException;
import com.linktracker.application.exception.SubscriptionAlreadyExistsException;
import com.linktracker.application.exception.LoginRateLimitException;
import com.linktracker.application.exception.LoginUnavailableException;
import org.springframework.http.ResponseEntity;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(com.linktracker.application.exception.ProductException.class)
    public ResponseEntity<ApiError> productError(com.linktracker.application.exception.ProductException exception) {
        return ResponseEntity.status(exception.status()).body(new ApiError(exception.getMessage(), exception.getMessage(), Map.of()));
    }

    @ExceptionHandler(LoginRateLimitException.class)
    public ResponseEntity<ApiError> loginRateLimited(LoginRateLimitException exception) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", Long.toString(exception.getRetryAfterSeconds()))
                .body(new ApiError("LOGIN_RATE_LIMITED", exception.getMessage(), Map.of()));
    }

    @ExceptionHandler(LoginUnavailableException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public ApiError loginUnavailable(LoginUnavailableException exception) {
        return new ApiError("LOGIN_UNAVAILABLE", exception.getMessage(), Map.of());
    }

    @ExceptionHandler(InvalidSourceUrlException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiError invalidSourceUrl(InvalidSourceUrlException exception) {
        return new ApiError("INVALID_SOURCE_URL", exception.getMessage(), Map.of());
    }

    @ExceptionHandler(SubscriptionAlreadyExistsException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ApiError subscriptionAlreadyExists(SubscriptionAlreadyExistsException exception) {
        return new ApiError("SUBSCRIPTION_ALREADY_EXISTS", exception.getMessage(), Map.of());
    }

    @ExceptionHandler(BadCredentialsException.class)
    @ResponseStatus(HttpStatus.UNAUTHORIZED)
    public ApiError invalidCredentials() {
        return new ApiError("INVALID_CREDENTIALS", "Invalid credentials or account is unavailable", Map.of());
    }

    @ExceptionHandler(EmailAlreadyExistsException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ApiError emailAlreadyExists(EmailAlreadyExistsException exception) {
        return new ApiError("EMAIL_ALREADY_EXISTS", exception.getMessage(), Map.of());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiError validationFailed(MethodArgumentNotValidException exception) {
        Map<String, String> fields = new TreeMap<>();
        exception.getBindingResult().getFieldErrors().forEach(error ->
                fields.putIfAbsent(error.getField(), error.getDefaultMessage()));
        return new ApiError("VALIDATION_ERROR", "Check the request fields", fields);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiError invalidJson() {
        return new ApiError("INVALID_JSON", "Request body must contain valid JSON data", Map.of());
    }
}
