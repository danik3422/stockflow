package dev.stockflow;

import dev.stockflow.ai.AssistantUnavailableException;
import dev.stockflow.ai.QuestionNotAnswerableException;
import dev.stockflow.inventory.SkuAlreadyExistsException;
import dev.stockflow.inventory.StockLimitExceededException;
import dev.stockflow.inventory.UnknownSkuException;
import dev.stockflow.orders.IdempotencyKeyReuseException;
import dev.stockflow.orders.IllegalOrderTransitionException;
import dev.stockflow.orders.InvalidOrderException;
import dev.stockflow.orders.OrderNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Turns errors into RFC 9457 problem responses. The base class covers Spring MVC errors (bad
 * JSON, failed validation, missing header, wrong path type) so every error has the same shape.
 * <p>
 * Only domain exceptions, whose messages are written for clients, are echoed in {@code detail}.
 * Anything else becomes a generic 500 problem, so SQL and class names never leak.
 */
@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

	@ExceptionHandler({ OrderNotFoundException.class, UnknownSkuException.class })
	ProblemDetail notFound(RuntimeException e) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
	}

	@ExceptionHandler({ IllegalOrderTransitionException.class, SkuAlreadyExistsException.class })
	ProblemDetail conflict(RuntimeException e) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
	}

	@ExceptionHandler(OptimisticLockingFailureException.class)
	ProblemDetail concurrentUpdate() {
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
				"The resource was changed by another request at the same time. Reload it and retry.");
	}

	/** A row stayed locked longer than {@code lock_timeout}: the caller should simply retry. */
	@ExceptionHandler(PessimisticLockingFailureException.class)
	ProblemDetail busy() {
		return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
				"The resource is busy because of a concurrent request. Retry in a moment.");
	}

	@ExceptionHandler(AssistantUnavailableException.class)
	ResponseEntity<ProblemDetail> assistantUnavailable(AssistantUnavailableException e) {
		return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
			.header(HttpHeaders.RETRY_AFTER, "10")
			.body(ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage()));
	}

	/** Last resort: log the real cause, tell the client nothing about it. */
	@ExceptionHandler(Exception.class)
	ProblemDetail unexpected(Exception e) {
		log.error("Unhandled error", e);
		return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Unexpected error");
	}

	@ExceptionHandler({ IdempotencyKeyReuseException.class, InvalidOrderException.class,
			QuestionNotAnswerableException.class, StockLimitExceededException.class })
	ProblemDetail unprocessable(RuntimeException e) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
	}
}
