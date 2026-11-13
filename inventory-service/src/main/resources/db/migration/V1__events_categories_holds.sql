CREATE TABLE event (
    id         uuid PRIMARY KEY DEFAULT uuidv7(),
    name       text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

-- Only the remaining count is stored. Held and sold are summed from the hold table,
-- so confirming a purchase never has to touch this row.
CREATE TABLE ticket_category (
    id        uuid PRIMARY KEY DEFAULT uuidv7(),
    event_id  uuid NOT NULL REFERENCES event (id),
    name      text NOT NULL,
    total     integer NOT NULL CHECK (total > 0),
    available integer NOT NULL,
    CONSTRAINT available_within_total CHECK (available BETWEEN 0 AND total),
    UNIQUE (event_id, name)
);

-- One row per order, including rejected ones, so a repeated request always gets the first answer.
CREATE TABLE hold (
    id          uuid PRIMARY KEY DEFAULT uuidv7(),
    order_id    uuid NOT NULL UNIQUE,
    category_id uuid NOT NULL REFERENCES ticket_category (id),
    quantity    integer NOT NULL CHECK (quantity > 0),
    status      text NOT NULL CHECK (status IN ('HELD', 'CONFIRMED', 'RELEASED', 'EXPIRED', 'REJECTED')),
    expires_at  timestamptz,
    created_at  timestamptz NOT NULL,
    updated_at  timestamptz NOT NULL,
    CONSTRAINT rejected_has_no_deadline CHECK ((status = 'REJECTED') = (expires_at IS NULL))
);

CREATE INDEX hold_due_for_expiry ON hold (expires_at) WHERE status = 'HELD';
CREATE INDEX hold_by_category ON hold (category_id, status);
