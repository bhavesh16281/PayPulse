package com.bhavesh16281.PayPulse.exception;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.bhavesh16281.PayPulse.auth.exceptions.DuplicateEmailException;
import com.bhavesh16281.PayPulse.auth.exceptions.PasswordTooLongException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(DuplicateEmailException.class)
    public ResponseEntity<ApiError> handleDuplicateEmail(DuplicateEmailException exception) {
        
        String requestId = UUID.randomUUID().toString();
        ApiError error = new ApiError("EMAIL_ALREADY_EXISTS",exception.getMessage(),requestId,List.of());
        
        return ResponseEntity.status(HttpStatus.CONFLICT).body(error);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleMethodArgumentNotValid(MethodArgumentNotValidException exception) {

        String requestId = UUID.randomUUID().toString();
        ApiError error = new ApiError("VALIDATION_FAILED", exception.getMessage(), requestId, List.of());

        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(error);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> handleHttpMessageNotReadable(HttpMessageNotReadableException exception) {

        String requestId = UUID.randomUUID().toString();
        ApiError error = new ApiError("MESSAGE_NOT_READABLE", exception.getMessage(), requestId, List.of());

        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(error);
    }

    @ExceptionHandler(PasswordTooLongException.class)
    public ResponseEntity<ApiError> handlePasswordTooLong(PasswordTooLongException exception) {

        String requestId = UUID.randomUUID().toString();
        ApiError error = new ApiError("PASSWORD_TOO_LONG","Password cannot exceed 72 UTF-8 bytes",requestId,List.of());
        
        return ResponseEntity.badRequest().body(error);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleGenericException(Exception exception) {

        String requestId = UUID.randomUUID().toString();
        ApiError error = new ApiError("INTERNAL_SERVER_ERROR", exception.getMessage(), requestId, List.of());

        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(error);
    }
}
