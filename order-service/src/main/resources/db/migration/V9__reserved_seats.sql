-- seat_choice is what the buyer asked for in a reserved category, so a repeat of the same Idempotency-Key with other
-- seats is refused. seats are the labels Inventory held, one per line.
ALTER TABLE orders
    ADD COLUMN seat_choice text,
    ADD COLUMN seats text;
