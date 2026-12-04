package dev.stockflow.orders;

/** Why an order was rejected or cancelled. */
public enum StatusReason {

	INSUFFICIENT_STOCK, CUSTOMER_REQUEST, PAYMENT_TIMEOUT
}
