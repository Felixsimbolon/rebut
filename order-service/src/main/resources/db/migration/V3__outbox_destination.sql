-- KAFKA rows carry a topic in "topic"; RABBIT rows carry a queue name there.
ALTER TABLE outbox ADD COLUMN destination text NOT NULL DEFAULT 'KAFKA' CHECK (destination IN ('KAFKA', 'RABBIT'));
