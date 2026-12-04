package dev.stockflow.orders.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Cancels reserved orders that were not paid in time, so their stock goes back on sale.
 * <p>
 * Safe to run on several instances at once: each cancellation locks the order row in its own
 * transaction, so a second instance (or a payment arriving at the same moment) waits, then sees
 * the order is no longer reserved and leaves it alone.
 */
@Component
class PaymentTimeoutJob {

	private static final Logger log = LoggerFactory.getLogger(PaymentTimeoutJob.class);

	private final OrderService orders;

	PaymentTimeoutJob(OrderService orders) {
		this.orders = orders;
	}

	@Scheduled(initialDelayString = "${stockflow.orders.expiry-check-interval}",
			fixedDelayString = "${stockflow.orders.expiry-check-interval}")
	void cancelOverdueOrders() {
		int cancelled = orders.cancelOverdueOrders();
		if (cancelled > 0) {
			log.info("Cancelled {} unpaid order(s) after payment timeout", cancelled);
		}
	}
}
