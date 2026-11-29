-- CANCELLED is final: the buyer gave up a HELD order before paying.
ALTER TABLE orders DROP CONSTRAINT orders_status_check;
ALTER TABLE orders ADD CONSTRAINT orders_status_check CHECK (status IN (
    'PENDING', 'HELD', 'SOLD_OUT', 'FAILED', 'EXPIRED',
    'PAYING', 'PAYMENT_CHECKING', 'CONFIRMING', 'CONFIRMED', 'PAYMENT_FAILED', 'REFUND_PENDING', 'REFUNDED',
    'CANCELLED'));

-- "My orders" reads one buyer's newest rows; without this it would sort every row of the buyer.
CREATE INDEX orders_by_buyer_newest ON orders (buyer_id, created_at DESC, id DESC);
