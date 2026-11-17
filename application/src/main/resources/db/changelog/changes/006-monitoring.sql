--liquibase formatted sql

--changeset andreev:006-monitoring
ALTER TABLE sources DROP CONSTRAINT ck_sources_type;
ALTER TABLE sources ADD CONSTRAINT ck_sources_type CHECK (type IN ('GITHUB', 'GITLAB', 'STACK_OVERFLOW'));
ALTER TABLE sources DROP CONSTRAINT ck_sources_external_id;
ALTER TABLE sources ADD CONSTRAINT ck_sources_external_id CHECK (
    external_id <> '' AND external_id = btrim(external_id)
    AND (type <> 'GITHUB' OR external_id = lower(external_id))
);

CREATE TABLE monitoring_states (
    source_id BIGINT PRIMARY KEY REFERENCES sources(id),
    revision BIGINT NOT NULL CHECK (revision > 0),
    snapshot JSONB NOT NULL,
    last_checked_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE source_check_receipts (
    check_id UUID PRIMARY KEY,
    source_id BIGINT NOT NULL REFERENCES sources(id),
    expected_revision BIGINT NOT NULL CHECK (expected_revision >= 0),
    payload_hash VARCHAR(64) NOT NULL,
    baseline BOOLEAN NOT NULL,
    change_count INTEGER NOT NULL CHECK (change_count >= 0),
    accepted_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_source_check_revision UNIQUE(source_id, expected_revision)
);
CREATE TABLE source_changes (
    event_id UUID PRIMARY KEY,
    check_id UUID NOT NULL REFERENCES source_check_receipts(check_id),
    source_id BIGINT NOT NULL REFERENCES sources(id),
    kind VARCHAR(64) NOT NULL,
    item_id TEXT NOT NULL,
    version VARCHAR(64) NOT NULL,
    title TEXT NOT NULL,
    url TEXT NOT NULL,
    before_state TEXT,
    after_state TEXT NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    detected_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX ix_source_changes_source_id ON source_changes(source_id, detected_at);

-- Downgrade requires removing non-GitHub sources first.
--rollback DROP TABLE source_changes;
--rollback DROP TABLE source_check_receipts;
--rollback DROP TABLE monitoring_states;
--rollback ALTER TABLE sources DROP CONSTRAINT ck_sources_external_id;
--rollback ALTER TABLE sources ADD CONSTRAINT ck_sources_external_id CHECK (external_id <> '' AND external_id = lower(btrim(external_id)));
--rollback ALTER TABLE sources DROP CONSTRAINT ck_sources_type;
--rollback ALTER TABLE sources ADD CONSTRAINT ck_sources_type CHECK (type IN ('GITHUB'));
