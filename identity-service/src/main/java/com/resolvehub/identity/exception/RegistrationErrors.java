package com.resolvehub.identity.exception;

import com.resolvehub.identity.dto.response.RegistrationResponse;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.sql.SQLException;

@RestControllerAdvice
public class RegistrationErrors {
    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ResponseEntity<RegistrationResponse> invalid() {
        return error(400, "INVALID_REQUEST");
    }

    @ExceptionHandler(RegistrationConflict.class)
    ResponseEntity<RegistrationResponse> conflict() {
        return error(409, "REGISTRATION_CONFLICT");
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<RegistrationResponse> constraint(DataIntegrityViolationException ex) {
        if (ex.getMostSpecificCause() instanceof SQLException sql && "23505".equals(sql.getSQLState())) {
            return conflict();
        }
        return failure();
    }

    @ExceptionHandler(ManagementError.class)
    ResponseEntity<RegistrationResponse> management(ManagementError ex) {
        return error(ex.status(), ex.getMessage());
    }

    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    ResponseEntity<RegistrationResponse> malformedParameter() {
        return invalid();
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<RegistrationResponse> failure() {
        return error(500, "REGISTRATION_FAILED");
    }

    private ResponseEntity<RegistrationResponse> error(int status, String code) {
        return ResponseEntity.status(status).body(new RegistrationResponse(code));
    }
}
