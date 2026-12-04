package dev.stockflow.inventory;

public class UnknownSkuException extends RuntimeException {

	public UnknownSkuException(String sku) {
		super("Unknown SKU: " + sku);
	}
}
