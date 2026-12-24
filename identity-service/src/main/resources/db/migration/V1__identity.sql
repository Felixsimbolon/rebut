CREATE TABLE users (
    id            uuid PRIMARY KEY,
    username      varchar(32) NOT NULL UNIQUE,
    password_hash varchar(100) NOT NULL,
    email         varchar(254),
    role          varchar(16) NOT NULL DEFAULT 'USER' CHECK (role IN ('USER', 'ADMIN')),
    created_at    timestamptz NOT NULL DEFAULT now()
);

-- Private keys are stored as they are: whoever can read identity_db can sign tokens.
CREATE TABLE signing_key (
    kid         varchar(64) PRIMARY KEY,
    private_key text NOT NULL,
    public_key  text NOT NULL,
    created_at  timestamptz NOT NULL,
    retired_at  timestamptz
);
-- At most one active key, so two instances starting at once cannot both create one.
CREATE UNIQUE INDEX signing_key_one_active ON signing_key ((true)) WHERE retired_at IS NULL;

-- One login and every refresh token rotated from it. The row is what a rotation and a revocation lock.
CREATE TABLE refresh_family (
    id         uuid PRIMARY KEY,
    user_id    uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at timestamptz NOT NULL,
    revoked_at timestamptz
);

CREATE TABLE refresh_token (
    token_hash char(64) PRIMARY KEY,
    family_id  uuid NOT NULL REFERENCES refresh_family (id) ON DELETE CASCADE,
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    used_at    timestamptz
);
CREATE INDEX refresh_token_family ON refresh_token (family_id);
