package dev.stockflow.security;

import java.util.Set;

import org.springframework.security.core.Authentication;

/** The roles a caller can have. What each may call is decided in one place: SecurityConfiguration. */
public final class Roles {

	/** Places orders; sees and cancels only their own. */
	public static final String CUSTOMER = "CUSTOMER";

	/** Warehouse: stock, shipping, any customer's order. */
	public static final String STAFF = "STAFF";

	/** Sales analytics, questions about the data, operational endpoints. */
	public static final String MANAGER = "MANAGER";

	/** The payment provider's callback: the only caller that may mark an order paid. */
	public static final String PAYMENTS = "PAYMENTS";

	public static final Set<String> ALL = Set.of(CUSTOMER, STAFF, MANAGER, PAYMENTS);

	private Roles() {
	}

	public static boolean has(Authentication caller, String role) {
		return caller != null
				&& caller.getAuthorities().stream().anyMatch(authority -> ("ROLE_" + role).equals(authority.getAuthority()));
	}
}
