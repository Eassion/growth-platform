package io.growth.shared.web;

import io.growth.shared.exception.Failure;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

@RestControllerAdvice(basePackages = "io.growth")
public class FailureHandler {
    @ExceptionHandler(Failure.class)
    ResponseEntity<?> error(Failure failure) {
        int status =
                switch (failure.getMessage()) {
                    case "DEGRADED", "CIRCUIT_OPEN" -> 503;
                    case "RATE_LIMITED" -> 429;
                    case "INVALID_ID" -> 400;
                    case "ACTIVITY_NOT_FOUND", "AWARD_NOT_FOUND" -> 404;
                    case "BLOCKED" -> 403;
                    default -> 409;
                };
        return ResponseEntity.status(status).body(Map.of("code", failure.getMessage()));
    }
}
