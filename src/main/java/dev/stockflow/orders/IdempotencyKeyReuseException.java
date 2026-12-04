package dev.stockflow.orders;

/** Same Idempotency-Key sent with a different request body. */
public class IdempotencyKeyReuseException extends RuntimeException {

	public IdempotencyKeyReuseException(String key) {
		super("Idempotency-Key '%s' was already used with a different request".formatted(key));
	}
}
