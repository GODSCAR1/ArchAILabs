CREATE TABLE payments.authorizations (
    id UUID PRIMARY KEY,
    subject VARCHAR(255) NOT NULL,
    idempotency_key VARCHAR(255) NOT NULL,
    amount NUMERIC NOT NULL,
    currency VARCHAR(32) NOT NULL,
    result VARCHAR(32) NOT NULL,
    CONSTRAINT uk_authorization_subject_key UNIQUE (subject, idempotency_key)
);
