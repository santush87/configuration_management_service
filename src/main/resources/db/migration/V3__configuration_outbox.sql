-- Independent of config_entries so a DELETE can still be delivered.
CREATE SEQUENCE configuration_event_sequence AS BIGINT NO CYCLE;

CREATE TABLE configuration_outbox (
    event_id UUID PRIMARY KEY,
    aggregate_id BIGINT NOT NULL,
    aggregate_type VARCHAR(32) NOT NULL,
    aggregate_version BIGINT NOT NULL,
    event_sequence BIGINT NOT NULL UNIQUE,
    event_type VARCHAR(16) NOT NULL CHECK (event_type IN ('CREATED','UPDATED','DELETED')),
    schema_version INTEGER NOT NULL,
    payload JSONB NOT NULL CHECK (NOT jsonb_exists(payload, 'configValue')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    publication_status VARCHAR(16) NOT NULL DEFAULT 'PENDING'
        CHECK (publication_status IN ('PENDING','PROCESSING','PUBLISHED','FAILED')),
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ,
    last_failure VARCHAR(128),
    claim_token UUID,
    lease_until TIMESTAMPTZ,
    CHECK ((publication_status = 'PROCESSING') = (claim_token IS NOT NULL)),
    CHECK ((publication_status = 'PROCESSING') = (lease_until IS NOT NULL)),
    CHECK ((publication_status = 'PUBLISHED') = (published_at IS NOT NULL))
);

CREATE INDEX outbox_head ON configuration_outbox (aggregate_id, event_sequence)
    WHERE publication_status <> 'PUBLISHED';
CREATE INDEX outbox_due ON configuration_outbox (next_attempt_at, event_sequence)
    WHERE publication_status = 'PENDING';
CREATE INDEX outbox_expired ON configuration_outbox (lease_until)
    WHERE publication_status = 'PROCESSING';
CREATE INDEX outbox_retention ON configuration_outbox (published_at)
    WHERE publication_status = 'PUBLISHED';
