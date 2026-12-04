package dev.stockflow.orders.internal;

import jakarta.persistence.Embeddable;

@Embeddable
public record OrderLine(String sku, int quantity) {
}
