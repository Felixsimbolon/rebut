CREATE TABLE payments (
    order_id          uuid PRIMARY KEY,
    amount            bigint NOT NULL,
    payment_method    text NOT NULL,
    hold_expires_at   timestamptz NOT NULL,
    status            text NOT NULL CHECK (status IN ('CHARGING', 'SUCCEEDED', 'FAILED', 'UNKNOWN', 'REFUND_PENDING', 'REFUNDED')),
    failure_reason    text,
    first_unknown_at  timestamptz,
    refund_started_at timestamptz,
    -- When the next RabbitMQ job for this payment is due. A job lost with a crash shows up as a date long past.
    next_attempt_at   timestamptz,
    created_at        timestamptz NOT NULL,
    updated_at        timestamptz NOT NULL
);
CREATE INDEX payments_unsettled ON payments (updated_at) WHERE status IN ('CHARGING', 'UNKNOWN', 'REFUND_PENDING');

CREATE TABLE outbox (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    topic        text NOT NULL,
    message_key  text NOT NULL,
    payload      jsonb NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    published_at timestamptz
);
CREATE INDEX outbox_unpublished ON outbox (id) WHERE published_at IS NULL;

CREATE TABLE inbox (
    message_id   uuid PRIMARY KEY,
    processed_at timestamptz NOT NULL DEFAULT now()
);
