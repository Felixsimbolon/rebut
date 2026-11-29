-- Where to send the confirmation mail. Null for orders placed without one, which only get the log line.
ALTER TABLE orders ADD COLUMN email text;
