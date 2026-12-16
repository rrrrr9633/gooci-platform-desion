package io.dsh.runtime.api.http;

import io.dsh.runtime.api.auth.OAuthFailure;
import io.dsh.runtime.contract.ErrorCode;
import io.dsh.runtime.contract.PlatformException;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.HttpMediaTypeNotSupportedException;

@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(OAuthFailure.class)
    ResponseEntity<?> oauth(OAuthFailure error) {
        return ResponseEntity.status(error.status()).cacheControl(CacheControl.noStore()).header("Pragma", "no-cache")
                .body(Map.of("error", error.code()));
    }
    @ExceptionHandler(PlatformException.class)
    ResponseEntity<ErrorBody> platform(PlatformException error) {
        int status = switch (error.code()) {
            case UNAUTHENTICATED -> 401; case FORBIDDEN -> 403; case NOT_FOUND -> 404; case CONFLICT -> 409;
            case TRANSACTION_ABORTED -> 409; case COMMIT_UNKNOWN -> 503;
            case VALIDATION_ERROR -> 400; case RESOURCE_LIMIT -> 429; case INTERNAL_ERROR -> 500;
        };
        // Diagnostic exceptions (with details) are built from names and rules only and are safe to return.
        if (!error.details().isEmpty()) {
            var response = ResponseEntity.status(status);
            // Database concurrency queue: the client may retry after a short delay (the page SDK retries once).
            String retryAfter = error.details().get("retryAfterSeconds");
            if (retryAfter != null && retryAfter.matches("[1-9]")) response.header("Retry-After", retryAfter);
            return response.body(new ErrorBody(error.code().name(), error.getMessage(), error.details()));
        }
        // Otherwise do not serialize exception messages: database errors can contain sensitive values.
        String message = switch (error.code()) {
            case UNAUTHENTICATED -> "Authentication required"; case FORBIDDEN -> "Access denied";
            case NOT_FOUND -> "Resource not found"; case CONFLICT -> "Operation conflicts with current state";
            case VALIDATION_ERROR -> "Invalid request"; case RESOURCE_LIMIT -> "Resource limit reached";
            case INTERNAL_ERROR -> "Request could not be completed";
            case TRANSACTION_ABORTED -> "Transaction was rolled back";
            case COMMIT_UNKNOWN -> "Commit outcome unknown; do not retry blindly";
        };
        return ResponseEntity.status(status).body(new ErrorBody(error.code().name(), message, null));
    }
    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class})
    ResponseEntity<ErrorBody> badInput(Exception error) {
        return ResponseEntity.badRequest().body(new ErrorBody("VALIDATION_ERROR", "Invalid request", null));
    }
    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    ResponseEntity<ErrorBody> notFound(Exception error) {
        return ResponseEntity.status(404).body(new ErrorBody("NOT_FOUND", "Resource not found", null));
    }
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ErrorBody> wrongMethod(Exception error) {
        return ResponseEntity.status(405).body(new ErrorBody("VALIDATION_ERROR", "Method not allowed", null));
    }
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ErrorBody> unsupportedMedia(Exception error) {
        return ResponseEntity.status(415).body(new ErrorBody("VALIDATION_ERROR", "Unsupported media type", null));
    }
    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorBody> unexpected(Exception error) {
        return ResponseEntity.internalServerError().body(new ErrorBody("INTERNAL_ERROR", "Request could not be completed", null));
    }
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record ErrorBody(String code, String message, java.util.Map<String, String> details) {}
}
