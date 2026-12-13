CREATE TABLE IF NOT EXISTS registration_consents (
    account_id uuid PRIMARY KEY REFERENCES accounts(id) ON DELETE CASCADE,
    document_version text NOT NULL,
    document_sha256 text NOT NULL CHECK (document_sha256 ~ '^[0-9a-f]{64}$'),
    accepted_at timestamptz NOT NULL DEFAULT now()
);
