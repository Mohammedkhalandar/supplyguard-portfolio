package com.supplyguard.documents;

import java.util.LinkedHashMap;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = DocumentController.class)
class DocumentErrors {
    @ExceptionHandler(DocumentFailure.class)
    ProblemDetail failure(DocumentFailure error) {
        return problem(error.status, error.code, error.getMessage());
    }

    @ExceptionHandler(DataAccessException.class)
    ProblemDetail persistenceFailure(DataAccessException error) {
        LoggerFactory.getLogger(DocumentErrors.class).error("Document persistence failed ({})", error.getClass().getSimpleName());
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "PERSISTENCE_FAILED", "The document operation could not be saved. Try again.");
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalidBody(MethodArgumentNotValidException error) {
        var problem = problem(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Check the highlighted fields.");
        var fields = new LinkedHashMap<String, String>();
        error.getBindingResult().getFieldErrors().forEach(field -> fields.putIfAbsent(field.getField(), field.getDefaultMessage()));
        problem.setProperty("fields", fields);
        return problem;
    }

    @ExceptionHandler({HandlerMethodValidationException.class, MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class})
    ProblemDetail invalidRequest() {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "The request contains an invalid value.");
    }

    private static ProblemDetail problem(HttpStatus status, String code, String message) {
        var problem = ProblemDetail.forStatusAndDetail(status, message);
        problem.setProperty("code", code);
        return problem;
    }
}
