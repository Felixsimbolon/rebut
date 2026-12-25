-- The attempts the log in and sign up limits count. In the database so that every instance of the service counts the
-- same ones; rows older than the windows are deleted by the hourly maintenance.
CREATE TABLE attempt (
    key     text NOT NULL,
    made_at timestamptz NOT NULL
);
CREATE INDEX attempt_key ON attempt (key, made_at);
