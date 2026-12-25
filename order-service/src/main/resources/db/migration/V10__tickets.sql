-- The event of the order's category, told by Inventory when the tickets are held. Listings are public per event.
ALTER TABLE orders ADD COLUMN event_id uuid;

-- One row per ticket, made when the order is confirmed. status says what the owner is doing with it: a ticket is
-- ACTIVE, waiting for a claim, or listed for resale, never two of these at once.
CREATE TABLE ticket (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id         uuid        NOT NULL REFERENCES orders (id),
    unit             int         NOT NULL,
    category_id      uuid        NOT NULL,
    event_id         uuid,
    seat             text,
    face_value       bigint      NOT NULL CHECK (face_value >= 0),
    owner_id         text        NOT NULL,
    status           text        NOT NULL CHECK (status IN ('ACTIVE', 'TRANSFER_PENDING', 'LISTED')),
    claim_code_hash  text,
    claim_expires_at timestamptz,
    created_at       timestamptz NOT NULL,
    updated_at       timestamptz NOT NULL,
    UNIQUE (order_id, unit),
    CHECK ((status = 'TRANSFER_PENDING') = (claim_code_hash IS NOT NULL)),
    CHECK ((status = 'TRANSFER_PENDING') = (claim_expires_at IS NOT NULL))
);

CREATE UNIQUE INDEX ticket_claim_code ON ticket (claim_code_hash) WHERE claim_code_hash IS NOT NULL;
CREATE INDEX ticket_owner ON ticket (owner_id, created_at);
CREATE INDEX ticket_claim_expiry ON ticket (claim_expires_at) WHERE status = 'TRANSFER_PENDING';

-- Who has owned each ticket. from_owner is null for the row written when the ticket is issued.
CREATE TABLE ticket_transfer (
    id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    ticket_id  uuid        NOT NULL REFERENCES ticket (id),
    from_owner text,
    to_owner   text        NOT NULL,
    reason     text        NOT NULL CHECK (reason IN ('ISSUED', 'TRANSFER', 'RESALE')),
    created_at timestamptz NOT NULL
);

CREATE INDEX ticket_transfer_ticket ON ticket_transfer (ticket_id, created_at);
