// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.web;

import ai.myrmec.checkpoint.dto.ErrorResponse;
import ai.myrmec.checkpoint.security.CheckpointAuthException;
import ai.myrmec.checkpoint.security.CheckpointNotFoundException;
import ai.myrmec.checkpoint.validation.CheckpointValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.HttpMediaTypeException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = AgentCheckpointController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CheckpointExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(CheckpointExceptionHandler.class);

	@ExceptionHandler(CheckpointValidationException.class)
	public ResponseEntity<ErrorResponse> handleValidation(
			CheckpointValidationException exception) {
		return response(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", exception.getMessage());
	}

	@ExceptionHandler({
			HttpMediaTypeException.class,
			HttpMessageNotReadableException.class,
			HttpRequestMethodNotSupportedException.class,
			MethodArgumentNotValidException.class,
			MissingRequestHeaderException.class,
			MissingServletRequestParameterException.class,
			MethodArgumentTypeMismatchException.class,
			IllegalArgumentException.class})
	public ResponseEntity<ErrorResponse> handleMalformedRequest(Exception ignored) {
		return response(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
				"Invalid checkpoint request");
	}

	@ExceptionHandler(CheckpointAuthException.class)
	public ResponseEntity<ErrorResponse> handleUnauthorized(
			CheckpointAuthException ignored) {
		return response(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED",
				"Invalid or missing HOST_JWT");
	}

	@ExceptionHandler(AccessDeniedException.class)
	public ResponseEntity<ErrorResponse> handleForbidden(
			AccessDeniedException ignored) {
		return response(HttpStatus.FORBIDDEN, "FORBIDDEN", "Access denied");
	}

	@ExceptionHandler(CheckpointNotFoundException.class)
	public ResponseEntity<ErrorResponse> handleNotFound(
			CheckpointNotFoundException ignored) {
		return response(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "Checkpoint not found");
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<ErrorResponse> handleUnexpected(Exception exception) {
		log.error("Unexpected checkpoint service error", exception);
		return response(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
				"Unexpected checkpoint service error");
	}

	private ResponseEntity<ErrorResponse> response(HttpStatus status, String errorCode,
			String message) {
		return ResponseEntity.status(status)
				.header(org.springframework.http.HttpHeaders.CONTENT_TYPE,
						org.springframework.http.MediaType.APPLICATION_JSON_VALUE)
				.body(ErrorResponse.of(errorCode, message));
	}
}