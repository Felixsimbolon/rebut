CREATE TABLE users (
    id            uuid PRIMARY KEY,
    username      varchar(32) NOT NULL UNIQUE,
    password_hash varchar(100) NOT NULL,
    email         varchar(254),
    role          varchar(16) NOT NULL DEFAULT 'USER' CHECK (role IN ('USER', 'ADMIN')),
    created_at    timestamptz NOT NULL DEFAULT now()
);
