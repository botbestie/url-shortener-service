-- V1__create_short_url_table.sql
-- Core table backing the URL shortener. This is the single source of truth;
-- Redis (added later) is a read-through cache in front of it, never authoritative.

CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE short_url (
    id                UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    short_code        VARCHAR(20)   NOT NULL,
    original_url      VARCHAR(2048) NOT NULL,
    owner_id          VARCHAR(255)  NOT NULL,
    active            BOOLEAN       NOT NULL DEFAULT TRUE,
    click_count       BIGINT        NOT NULL DEFAULT 0,
    last_accessed_at  TIMESTAMPTZ,
    expires_at        TIMESTAMPTZ,
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    version           BIGINT        NOT NULL DEFAULT 0,

    -- Enforced at the DB level, not just checked in application code: see README
    -- "Short Code Generation" section for the concurrency reasoning.
    CONSTRAINT uq_short_url_short_code UNIQUE (short_code),
    CONSTRAINT ck_short_url_click_count_non_negative CHECK (click_count >= 0)
);

-- Supports owner-scoped lookups (authorization checks, future "list my urls").
CREATE INDEX idx_short_url_owner_id ON short_url (owner_id);

-- Partial index: only rows that actually have an expiry are relevant to
-- expiry-driven queries (e.g. a future cleanup job), so we skip indexing NULLs.
CREATE INDEX idx_short_url_expires_at ON short_url (expires_at) WHERE expires_at IS NOT NULL;

COMMENT ON TABLE short_url IS 'Shortened URL mappings and click statistics.';
COMMENT ON COLUMN short_url.short_code IS 'Base62 short code; uniqueness enforced at DB level to guard against concurrent generation collisions.';
COMMENT ON COLUMN short_url.owner_id IS 'Subject (sub claim) of the JWT that created this URL.';
COMMENT ON COLUMN short_url.version IS 'Optimistic locking column used by JPA @Version.';
