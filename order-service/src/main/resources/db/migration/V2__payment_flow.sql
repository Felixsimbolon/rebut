-- amount comes with TicketsHeld; payment_method is set once, when the buyer asks to pay.
ALTER TABLE orders ADD COLUMN amount bigint;
ALTER TABLE orders ADD COLUMN payment_method text;

ALTER TABLE orders DROP CONSTRAINT orders_status_check;
ALTER TABLE orders ADD CONSTRAINT orders_status_check CHECK (status IN (
    'PENDING', 'HELD', 'SOLD_OUT', 'FAILED', 'EXPIRED',
    'PAYING', 'PAYMENT_CHECKING', 'CONFIRMING', 'CONFIRMED', 'PAYMENT_FAILED', 'REFUND_PENDING', 'REFUNDED'));
