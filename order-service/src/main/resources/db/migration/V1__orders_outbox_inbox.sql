CREATE TABLE orders (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    buyer_id        text NOT NULL,
    idempotency_key text NOT NULL,
    category_id     uuid NOT NULL,
    quantity        int NOT NULL CHECK (quantity > 0),
    status          text NOT NULL CHECK (status IN ('PENDING', 'HELD', 'SOLD_OUT', 'FAILED', 'EXPIRED')),
    hold_expires_at timestamptz,
    failure_reason  text,
    created_at      timestamptz NOT NULL,
    updated_at      timestamptz NOT NULL,
    UNIQUE (buyer_id, idempotency_key)
);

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
