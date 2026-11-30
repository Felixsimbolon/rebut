-- A held order gets a 16-digit code the buyer can pay with, like a bank virtual account. Orders held before this
-- migration keep a null code and are paid by order id as before.
ALTER TABLE orders ADD COLUMN payment_code text;
ALTER TABLE orders ADD COLUMN payment_expires_at timestamptz;
-- Only for pay by code: lets a repeat of the same key get the first answer while another key learns it is paid.
ALTER TABLE orders ADD COLUMN payment_idempotency_key text;

ALTER TABLE orders ADD CONSTRAINT orders_payment_code_shape CHECK (payment_code ~ '^[0-9]{16}$');
-- Null codes (orders that are not held yet) do not collide in a unique index.
CREATE UNIQUE INDEX orders_payment_code ON orders (payment_code);
