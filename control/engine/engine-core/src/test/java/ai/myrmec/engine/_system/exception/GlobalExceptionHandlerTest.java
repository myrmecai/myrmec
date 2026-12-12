// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._system.exception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.server.ResponseStatusException;

class GlobalExceptionHandlerTest {

    @Test
    void responseStatusOnSseSetsStatusWithoutJsonBody() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(request.getHeader(HttpHeaders.ACCEPT)).thenReturn(MediaType.TEXT_EVENT_STREAM_VALUE);
        when(response.isCommitted()).thenReturn(false);

        var result = new GlobalExceptionHandler().handleResponseStatus(
                new ResponseStatusException(HttpStatus.UNAUTHORIZED, "User missing or inactive"),
                request,
                response);

        assertNull(result);
        verify(response).sendError(HttpStatus.UNAUTHORIZED.value(), "User missing or inactive");
    }

    @Test
    void responseStatusOnJsonRequestReturnsStructuredError() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(request.getHeader(HttpHeaders.ACCEPT)).thenReturn(MediaType.APPLICATION_JSON_VALUE);
        when(response.isCommitted()).thenReturn(false);

        var result = new GlobalExceptionHandler().handleResponseStatus(
                new ResponseStatusException(HttpStatus.FORBIDDEN, "No view access on conversation"),
                request,
                response);

        assertEquals(HttpStatus.FORBIDDEN, result.getStatusCode());
        assertEquals("FORBIDDEN", result.getBody().getErrorCode());
        assertEquals("No view access on conversation", result.getBody().getMessage());
    }
}
