/**
 * Security module: who the caller is and which endpoints each role may call. See ADR 0007.
 * <p>
 * Callers get a short-lived token from {@code POST /api/auth/token} (HTTP Basic) and send it as
 * {@code Authorization: Bearer}. Every rule lives in one place, {@code SecurityConfiguration};
 * modules only check ownership (a customer's own orders) using {@link dev.stockflow.security.Roles}.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Security", allowedDependencies = {})
package dev.stockflow.security;
