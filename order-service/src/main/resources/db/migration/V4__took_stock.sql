-- True when the stock gate took the order's tickets from the Redis counter, so only those orders give them back.
ALTER TABLE orders ADD COLUMN took_stock boolean NOT NULL DEFAULT false;
-- The reconciliation sums these every few seconds; PENDING orders are few and short-lived.
CREATE INDEX orders_pending_took_stock ON orders (category_id) WHERE status = 'PENDING' AND took_stock;
