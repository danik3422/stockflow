/**
 * AI module: questions about the shop's data in plain language, answered with SQL written by a
 * language model and run under strict guardrails. See ADR 0006.
 * <p>
 * Reads only the views in database schema {@code ai}; depends on no other module.
 */
@org.springframework.modulith.ApplicationModule(displayName = "AI", allowedDependencies = {})
package dev.stockflow.ai;
