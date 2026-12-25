-- Ticket transfers and resales are notified too, one row per id and kind like orders.
ALTER TABLE notifications DROP CONSTRAINT notifications_kind_check;
ALTER TABLE notifications ADD CONSTRAINT notifications_kind_check CHECK (kind IN
    ('CONFIRMED', 'PAYMENT_FAILED', 'REFUNDED', 'EXPIRED', 'TRANSFER_RECEIVED', 'RESALE_BOUGHT', 'RESALE_SOLD'));
