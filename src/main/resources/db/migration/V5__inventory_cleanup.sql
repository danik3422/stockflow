-- Inventory module housekeeping after code review.

-- Stock rows are protected by conditional UPDATEs (ADR 0003), not optimistic locking, so the
-- version column was never read. Dropping it avoids suggesting a check that does not exist.
ALTER TABLE stock_item DROP COLUMN version;

-- Consistent constraint names: <table>_<what>_ck
ALTER TABLE stock_item RENAME CONSTRAINT stock_non_negative TO stock_item_quantities_ck;
ALTER TABLE stock_item RENAME CONSTRAINT stock_reorder_point_non_negative TO stock_item_reorder_point_ck;

-- The journal is read by SKU and paged by id.
DROP INDEX stock_movement_sku_time_idx;
CREATE INDEX stock_movement_sku_id_idx ON stock_movement (sku, id);
