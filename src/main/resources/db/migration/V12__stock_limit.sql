-- At most 1,000,000,000 units per product (Inventory.MAX_STOCK_PER_SKU). Restocking up to the int
-- limit made the next release of a reservation overflow, which failed every cancellation of that
-- product's orders. Summed as bigint so the check itself cannot overflow.
ALTER TABLE stock_item ADD CONSTRAINT stock_within_limit CHECK (available::bigint + reserved <= 1000000000);
