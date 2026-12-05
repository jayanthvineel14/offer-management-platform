package dev.vineel.offers.web;

import dev.vineel.offers.application.ConflictException;
import dev.vineel.offers.application.MakerCheckerViolationException;
import dev.vineel.offers.application.NotFoundException;
import dev.vineel.offers.application.PreconditionFailedException;
import dev.vineel.offers.application.ValidationException;
import dev.vineel.offers.domain.InvalidTransitionException;
import dev.vineel.offers.domain.Violation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Maps errors to RFC 7807 problem details. Every problem carries a stable
 * {@code code} and the request id; validation problems add an {@code errors}
 * list of {field, message} that the UI maps onto form controls. Standard
 * Spring MVC errors (unreadable body, missing header, bad path variable) are
 * handled by the base class and also come back as problem details.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(NotFoundException.class)
    public ResponseEntity<ProblemDetail> notFound(NotFoundException ex) {
        return problem(HttpStatus.NOT_FOUND, "Not found", ex.getMessage(), "not_found");
    }

    @ExceptionHandler(ValidationException.class)
    public ResponseEntity<ProblemDetail> invalid(ValidationException ex) {
        return validationProblem(ex.violations());
    }

    @ExceptionHandler(MakerCheckerViolationException.class)
    public ResponseEntity<ProblemDetail> makerChecker(MakerCheckerViolationException ex) {
        return problem(HttpStatus.FORBIDDEN, "Maker-checker violation", ex.getMessage(), "maker_checker");
    }

    @ExceptionHandler(PreconditionFailedException.class)
    public ResponseEntity<ProblemDetail> preconditionFailed(PreconditionFailedException ex) {
        return problem(HttpStatus.PRECONDITION_FAILED, "Precondition failed", ex.getMessage(), "precondition_failed");
    }

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<ProblemDetail> conflict(ConflictException ex) {
        return problem(HttpStatus.CONFLICT, "Conflict", ex.getMessage(), ex.code());
    }

    @ExceptionHandler(InvalidTransitionException.class)
    public ResponseEntity<ProblemDetail> invalidTransition(InvalidTransitionException ex) {
        return problem(HttpStatus.CONFLICT, "Invalid state transition", ex.getMessage(), "invalid_transition");
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetail> integrity(DataIntegrityViolationException ex) {
        log.warn("Write rejected by a database constraint", ex);
        return problem(HttpStatus.CONFLICT, "Conflict",
                "The change conflicts with data written by another request", "constraint_violation");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> unexpected(Exception ex) {
        log.error("Unhandled error", ex);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "Internal error",
                "Unexpected error; quote the request id when reporting it", "internal_error");
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
                                                                  HttpHeaders headers,
                                                                  HttpStatusCode status,
                                                                  WebRequest request) {
        List<Violation> violations = new ArrayList<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            String message = error.getDefaultMessage() == null ? "is invalid" : error.getDefaultMessage();
            violations.add(new Violation(error.getField(), message));
        }
        violations.sort(Comparator.comparing(Violation::field).thenComparing(Violation::message));
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(validationProblem(violations).getBody());
    }

    /** Adds the request id to problems produced by the base class for standard Spring MVC errors. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
                                                             HttpStatusCode statusCode, WebRequest request) {
        String requestId = MDC.get(RequestIds.MDC_KEY);
        if (body instanceof ProblemDetail problem && requestId != null) {
            problem.setProperty("requestId", requestId);
        }
        return super.handleExceptionInternal(ex, body, headers, statusCode, request);
    }

    private static ResponseEntity<ProblemDetail> validationProblem(List<Violation> violations) {
        ResponseEntity<ProblemDetail> response = problem(HttpStatus.BAD_REQUEST, "Validation failed",
                "The request has " + violations.size() + " invalid field(s)", "validation_failed");
        ProblemDetail body = response.getBody();
        if (body != null) {
            body.setProperty("errors", violations);
        }
        return response;
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String title, String detail, String code) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        problem.setProperty("code", code);
        String requestId = MDC.get(RequestIds.MDC_KEY);
        if (requestId != null) {
            problem.setProperty("requestId", requestId);
        }
        return ResponseEntity.status(status).body(problem);
    }
}
