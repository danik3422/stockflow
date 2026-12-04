package dev.stockflow;

import dev.stockflow.inventory.UnknownSkuException;
import dev.stockflow.orders.IdempotencyKeyReuseException;
import dev.stockflow.orders.IllegalOrderTransitionException;
import dev.stockflow.orders.OrderNotFoundException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps domain exceptions to RFC 9457 problem responses. */
@RestControllerAdvice
class ApiExceptionHandler {

	@ExceptionHandler({ OrderNotFoundException.class, UnknownSkuException.class })
	ProblemDetail notFound(RuntimeException e) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
	}

	@ExceptionHandler({ IllegalOrderTransitionException.class, OptimisticLockingFailureException.class,
			DuplicateKeyException.class })
	ProblemDetail conflict(RuntimeException e) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
	}

	@ExceptionHandler(IdempotencyKeyReuseException.class)
	ProblemDetail unprocessable(IdempotencyKeyReuseException e) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
	}

	@ExceptionHandler(IllegalArgumentException.class)
	ProblemDetail badRequest(IllegalArgumentException e) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
	}
}
