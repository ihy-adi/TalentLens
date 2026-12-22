package com.talentlens.ats.api;

import java.net.URI;
import java.sql.SQLException;

import com.talentlens.common.error.ProblemTypes;
import com.talentlens.common.error.Problems;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Persistence failures a client can cause. Ordered ahead of the shared handler, whose catch-all
 * would turn them into 500s.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class PersistenceExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(PersistenceExceptionHandler.class);

    /** Two requests changed the same row at once and neither sent a stale {@code If-Match}. */
    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<ProblemDetail> handleConcurrentUpdate(HttpServletRequest request) {
        return answer(HttpStatus.PRECONDITION_FAILED, ProblemTypes.PRECONDITION_FAILED, "Version conflict",
                "Someone else changed the resource at the same time. Fetch it again and retry.", request);
    }

    /** A deadlock or lock timeout, for example erasing a candidate while their application moves. */
    @ExceptionHandler(PessimisticLockingFailureException.class)
    public ResponseEntity<ProblemDetail> handleLockFailure(HttpServletRequest request) {
        return answer(HttpStatus.CONFLICT, ProblemTypes.CONFLICT, "Concurrent change",
                "Another request was changing the same data. Retry.", request);
    }

    /**
     * Services check for duplicates first, so a constraint violation (SQLState class 23) means two
     * requests raced. Class 22 is a value Postgres cannot store, such as text containing NUL.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetail> handleIntegrity(DataIntegrityViolationException ex,
                                                         HttpServletRequest request) {
        String sqlState = ex.getMostSpecificCause() instanceof SQLException sql ? sql.getSQLState() : null;
        log.warn("Data integrity failure (SQLState {}) for {} {}", sqlState, request.getMethod(),
                request.getRequestURI());
        if (sqlState != null && sqlState.startsWith("22")) {
            return answer(HttpStatus.BAD_REQUEST, ProblemTypes.VALIDATION, "Validation failed",
                    "The request contains a value that cannot be stored.", request);
        }
        return answer(HttpStatus.CONFLICT, ProblemTypes.CONFLICT, "Conflict",
                "The change conflicts with existing data.", request);
    }

    private static ResponseEntity<ProblemDetail> answer(HttpStatus status, URI type, String title, String detail,
                                                        HttpServletRequest request) {
        return ResponseEntity.status(status)
                .body(Problems.create(status, type, title, detail, request.getRequestURI()));
    }
}
