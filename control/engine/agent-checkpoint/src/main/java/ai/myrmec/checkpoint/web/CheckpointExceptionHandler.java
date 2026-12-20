// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.web; import ai.myrmec.checkpoint.dto.ErrorResponse;
import ai.myrmec.checkpoint.security.CheckpointAuthException; import ai.myrmec.checkpoint.security.CheckpointNotFoundException;
import ai.myrmec.checkpoint.validation.CheckpointValidationException; import org.springframework.http.HttpStatus;
import org.springframework.core.Ordered; import org.springframework.core.annotation.Order; import org.springframework.http.ResponseEntity; import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException; import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler; import org.springframework.web.bind.annotation.RestControllerAdvice;
@RestControllerAdvice(assignableTypes = AgentCheckpointController.class) @Order(Ordered.HIGHEST_PRECEDENCE)
public class CheckpointExceptionHandler {
    @ExceptionHandler(CheckpointValidationException.class)     public ResponseEntity<ErrorResponse> handleValidation(
            CheckpointValidationException exception) {         return response(HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR", exception.getMessage());     }     @ExceptionHandler({
            HttpMessageNotReadableException.class,             MethodArgumentNotValidException.class,
            IllegalArgumentException.class})     public ResponseEntity<ErrorResponse> handleMalformedRequest(
            Exception ignored) {         return response(HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR", "Invalid checkpoint request");     }     @ExceptionHandler(CheckpointAuthException.class)
    public ResponseEntity<ErrorResponse> handleUnauthorized(             CheckpointAuthException ignored) {
        return response(HttpStatus.UNAUTHORIZED,                 "UNAUTHORIZED", "Invalid or missing HOST_JWT");     }
    @ExceptionHandler(AccessDeniedException.class)     public ResponseEntity<ErrorResponse> handleForbidden(
            AccessDeniedException ignored) {         return response(HttpStatus.FORBIDDEN,                 "FORBIDDEN", "Access denied");
    }     @ExceptionHandler(CheckpointNotFoundException.class)     public ResponseEntity<ErrorResponse> handleNotFound(
            CheckpointNotFoundException ignored) {         return response(HttpStatus.NOT_FOUND,
                "RESOURCE_NOT_FOUND", "Checkpoint not found");     }     private ResponseEntity<ErrorResponse> response(
            HttpStatus status,             String errorCode,             String message) {         return ResponseEntity.status(status)
                .body(ErrorResponse.of(errorCode, message));     } }
