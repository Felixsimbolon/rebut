-- A payment is for an order or for a resale purchase; order_id holds that id either way.
ALTER TABLE payments ADD COLUMN purpose text NOT NULL DEFAULT 'ORDER' CHECK (purpose IN ('ORDER', 'RESALE'));

-- Money owed to the seller of a resold ticket, one row per resale purchase. PENDING until the bank confirms.
CREATE TABLE payouts (
    reference_id    uuid PRIMARY KEY,
    payee           text        NOT NULL,
    amount          bigint      NOT NULL CHECK (amount > 0),
    status          text        NOT NULL CHECK (status IN ('PENDING', 'PAID')),
    next_attempt_at timestamptz,
    created_at      timestamptz NOT NULL,
    updated_at      timestamptz NOT NULL
);

CREATE INDEX payouts_due ON payouts (next_attempt_at) WHERE status = 'PENDING';
