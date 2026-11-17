CREATE TABLE notifications (
    order_id    uuid NOT NULL,
    kind        text NOT NULL CHECK (kind IN ('CONFIRMED', 'PAYMENT_FAILED', 'REFUNDED', 'EXPIRED')),
    buyer_id    text NOT NULL,
    message_id  uuid NOT NULL,
    occurred_at timestamptz NOT NULL,
    sent_at     timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (order_id, kind)
);
