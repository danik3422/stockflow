package dev.stockflow.orders.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/**
 * SHA-256 of an order request. Stored with the idempotency key so a retry can be told apart from a
 * different request that reuses the same key.
 * <p>
 * Unambiguous because a SKU cannot contain {@code :} or {@code ;} ({@link dev.stockflow.inventory.Inventory#SKU_PATTERN},
 * checked by {@link OrderService} before this runs).
 */
final class RequestFingerprint {

	private RequestFingerprint() {
	}

	/** @param lines one line per SKU, sorted by SKU, so equal requests give equal fingerprints */
	static String of(List<OrderLine> lines) {
		var digest = sha256();
		lines.forEach(line -> digest.update((line.sku() + ':' + line.quantity() + ';').getBytes(StandardCharsets.UTF_8)));
		return HexFormat.of().formatHex(digest.digest());
	}

	private static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 is required by every JVM", e);
		}
	}
}
