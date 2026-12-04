package dev.stockflow.orders;

/** The request is well-formed but cannot become an order, e.g. it names an unknown SKU. */
public class InvalidOrderException extends RuntimeException {

	public InvalidOrderException(String message) {
		super(message);
	}
}
