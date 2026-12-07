package dev.stockflow.ai.internal;

/** Generated SQL passed the guard but the database refused or aborted it (bad column, timeout, ...). */
class QueryFailedException extends RuntimeException {

	QueryFailedException(String message, Throwable cause) {
		super(message, cause);
	}
}
