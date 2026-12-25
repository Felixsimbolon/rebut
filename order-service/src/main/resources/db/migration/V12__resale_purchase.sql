-- One attempt to buy a listing, followed through by ResaleFlow. A resale purchase id is also the id Payment and the
-- bank know the money by. amount is the listing price the buyer agreed to.
CREATE TABLE resale_purchase (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    listing_id      uuid        NOT NULL REFERENCES listing (id),
    buyer_id        text        NOT NULL,
    idempotency_key text        NOT NULL,
    amount          bigint      NOT NULL CHECK (amount > 0),
    status          text        NOT NULL CHECK (status IN ('RESERVED', 'PAYING', 'PAYMENT_CHECKING', 'TRANSFERRING',
                        'PAYOUT_PENDING', 'COMPLETED', 'PAYMENT_FAILED', 'EXPIRED', 'REFUND_PENDING', 'REFUNDED')),
    reserved_until  timestamptz NOT NULL,
    payment_method  text,
    buyer_email     text,
    created_at      timestamptz NOT NULL,
    updated_at      timestamptz NOT NULL,
    UNIQUE (buyer_id, idempotency_key)
);

-- One buyer at a time holds a listing, and at most one purchase of a listing ever gets its ticket.
CREATE UNIQUE INDEX resale_one_holder ON resale_purchase (listing_id)
    WHERE status IN ('RESERVED', 'PAYING', 'PAYMENT_CHECKING');
CREATE UNIQUE INDEX resale_one_winner ON resale_purchase (listing_id)
    WHERE status IN ('TRANSFERRING', 'PAYOUT_PENDING', 'COMPLETED');
CREATE INDEX resale_deadline ON resale_purchase (reserved_until)
    WHERE status IN ('RESERVED', 'PAYING', 'PAYMENT_CHECKING');
CREATE INDEX resale_buyer ON resale_purchase (buyer_id, created_at);

-- A resale moves its ticket at most once.
ALTER TABLE ticket_transfer ADD COLUMN purchase_id uuid REFERENCES resale_purchase (id);
CREATE UNIQUE INDEX ticket_transfer_purchase ON ticket_transfer (purchase_id);
