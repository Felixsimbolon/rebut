-- W3C traceparent of the span that wrote the row; null for rows written before this column.
ALTER TABLE outbox ADD COLUMN traceparent text;
