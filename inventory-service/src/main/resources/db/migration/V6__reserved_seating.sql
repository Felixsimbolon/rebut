-- A RESERVED category sells particular seats, one row each. Its available column stays at total and is never
-- written by holds: what is left is counted from the seat rows, so there is no hot row.
ALTER TABLE ticket_category
    ADD COLUMN kind text NOT NULL DEFAULT 'GENERAL' CHECK (kind IN ('GENERAL', 'RESERVED'));

-- rank orders seats from best to worst: rows nearer the stage first, then the middle of the row.
CREATE TABLE seat (
    id          uuid PRIMARY KEY DEFAULT uuidv7(),
    category_id uuid NOT NULL REFERENCES ticket_category (id) ON DELETE CASCADE,
    section     text NOT NULL,
    row_label   text NOT NULL,
    number      integer NOT NULL CHECK (number > 0),
    rank        integer NOT NULL,
    status      text NOT NULL DEFAULT 'AVAILABLE' CHECK (status IN ('AVAILABLE', 'HELD', 'SOLD')),
    hold_id     uuid REFERENCES hold (id),
    CONSTRAINT only_a_free_seat_has_no_hold CHECK ((status = 'AVAILABLE') = (hold_id IS NULL)),
    UNIQUE (category_id, section, row_label, number)
);

CREATE INDEX seat_free_by_rank ON seat (category_id, rank, number) WHERE status = 'AVAILABLE';
CREATE INDEX seat_by_hold ON seat (hold_id) WHERE hold_id IS NOT NULL;

-- Why a hold was rejected, so a repeated request gets the same answer. Null means sold out.
ALTER TABLE hold ADD COLUMN reason text;
