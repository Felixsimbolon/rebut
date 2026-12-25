-- A ticket offered for resale. Price rules are checked in the same statement that marks the ticket LISTED, so
-- a price over the cap never gets a row. RESERVED means a buyer holds the listing while paying.
CREATE TABLE listing (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    ticket_id    uuid        NOT NULL REFERENCES ticket (id),
    event_id     uuid        NOT NULL,
    seller_id    text        NOT NULL,
    price        bigint      NOT NULL CHECK (price > 0),
    seller_email text,
    status       text        NOT NULL CHECK (status IN ('LISTED', 'RESERVED', 'SOLD', 'CANCELLED')),
    created_at   timestamptz NOT NULL,
    updated_at   timestamptz NOT NULL
);

CREATE UNIQUE INDEX listing_one_live_per_ticket ON listing (ticket_id) WHERE status IN ('LISTED', 'RESERVED');
CREATE INDEX listing_for_sale ON listing (event_id, price, created_at) WHERE status = 'LISTED';
