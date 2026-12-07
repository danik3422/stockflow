package dev.stockflow.inventory;

/** A delivery would take a product's stock above {@link Inventory#MAX_STOCK_PER_SKU}. */
public class StockLimitExceededException extends RuntimeException {

	public StockLimitExceededException(String sku) {
		super("Stock of " + sku + " would exceed " + Inventory.MAX_STOCK_PER_SKU + " units");
	}
}
