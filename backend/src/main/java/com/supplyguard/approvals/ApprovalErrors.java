package com.supplyguard.approvals;

import java.util.LinkedHashMap;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes=ApprovalController.class)
class ApprovalErrors {
    @ExceptionHandler(ApprovalAccess.Failure.class)
    ProblemDetail failure(ApprovalAccess.Failure error) {
        return problem(error.status,error.code,error.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail body(MethodArgumentNotValidException error) {
        var result=problem(HttpStatus.BAD_REQUEST,"VALIDATION_FAILED","Check the highlighted fields.");
        var fields=new LinkedHashMap<String,String>();
        error.getBindingResult().getFieldErrors().forEach(field->fields.putIfAbsent(field.getField(),field.getDefaultMessage()));
        result.setProperty("fields",fields);
        return result;
    }

    @ExceptionHandler(ConcurrencyFailureException.class)
    ProblemDetail concurrent() {
        return problem(HttpStatus.CONFLICT,"CONCURRENT_CHANGE","Another operation changed this record. Reload and try again.");
    }

    @ExceptionHandler(DataAccessException.class)
    ProblemDetail persistence(DataAccessException error) {
        org.slf4j.LoggerFactory.getLogger(ApprovalErrors.class).error("Approval persistence failed ({})",error.getClass().getSimpleName());
        return problem(HttpStatus.INTERNAL_SERVER_ERROR,"PERSISTENCE_FAILED","The approval operation could not be completed.");
    }

    @ExceptionHandler({HandlerMethodValidationException.class,MethodArgumentTypeMismatchException.class,HttpMessageNotReadableException.class})
    ProblemDetail invalid() { return problem(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","The request contains an invalid value."); }

    private static ProblemDetail problem(HttpStatus status,String code,String detail) {
        var value=ProblemDetail.forStatusAndDetail(status,detail);
        value.setProperty("code",code);
        return value;
    }
}
