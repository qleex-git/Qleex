-- PR-§11.5 B1 — Email Campaigns (admin marketing stream)
--
-- Two tables introduced atomically:
--   1. email_campaigns       — campaign metadata, status, audience filter, body
--   2. email_campaign_sends  — per-recipient idempotency + worklist
--
-- Reasoning for shipping together (not split across V51/V52):
--   The schedule-time audience-snapshot model (decision H1) inserts
--   `email_campaign_sends(PENDING)` rows in the same TX as DRAFT→SCHEDULED.
--   The sends table IS the worklist + idempotency key; it must exist when
--   /schedule first runs. Splitting would mean an awkward intermediate
--   release where /schedule works against a missing table.
--
-- Status enums are TEXT with CHECK constraints — matches the project-wide
-- convention (V1__init enums, @Enumerated(EnumType.STRING)).
--
-- created_by_user_id uses ON DELETE SET NULL (admin can leave the company
-- without nuking audit history). The denormalised snapshot columns
-- (created_by_email_snapshot, created_by_role_snapshot) preserve operator
-- identity for V25 audit-chain lookups even after the FK nulls out.

CREATE TABLE email_campaigns (
    id UUID PRIMARY KEY,
    title VARCHAR(200) NOT NULL,
    subject VARCHAR(200) NOT NULL,
    body_html_sanitized TEXT NOT NULL,
    audience_filter JSONB NOT NULL DEFAULT '{}'::jsonb,
    status TEXT NOT NULL CHECK (status IN (
        'DRAFT', 'SCHEDULED', 'RUNNING', 'PAUSED', 'COMPLETED', 'CANCELLED', 'FAILED'
    )),
    scheduled_at TIMESTAMPTZ,
    started_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    idempotency_key UUID UNIQUE,
    audience_size INT NOT NULL DEFAULT 0 CHECK (audience_size >= 0),
    delivered_count INT NOT NULL DEFAULT 0 CHECK (delivered_count >= 0),
    bounce_count INT NOT NULL DEFAULT 0 CHECK (bounce_count >= 0),
    complaint_count INT NOT NULL DEFAULT 0 CHECK (complaint_count >= 0),
    created_by_user_id UUID REFERENCES users(id) ON DELETE SET NULL,
    created_by_email_snapshot TEXT NOT NULL,
    created_by_role_snapshot TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Scheduler pickup query: WHERE status='SCHEDULED' AND scheduled_at <= now().
-- The composite index makes the partial scan cheap; a partial index on
-- status='SCHEDULED' would be smaller but breaks if Postgres planner skips
-- it for SCHEDULED+RUNNING+PAUSED transitions (the worker re-reads on each
-- chunk).
CREATE INDEX idx_email_campaigns_status_scheduled_at
    ON email_campaigns (status, scheduled_at);

CREATE TABLE email_campaign_sends (
    id UUID PRIMARY KEY,
    campaign_id UUID NOT NULL REFERENCES email_campaigns(id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    status TEXT NOT NULL CHECK (status IN (
        'PENDING', 'SENT', 'SUPPRESSED', 'CONSENT_DENIED', 'FAILED'
    )),
    attempt_count INT NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    last_error TEXT,
    sent_at TIMESTAMPTZ,
    failed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- Per-recipient idempotency: a campaign can have at most one send-row
    -- per recipient. INSERT ON CONFLICT DO NOTHING relies on this.
    UNIQUE (campaign_id, user_id)
);

-- Worker pickup query: WHERE campaign_id=? AND status='PENDING' FOR UPDATE
-- SKIP LOCKED LIMIT 100. Partial index on status='PENDING' keeps the
-- scheduler scan tiny even when a finished 10k campaign leaves 10k SENT
-- rows in the table.
CREATE INDEX idx_email_campaign_sends_pending
    ON email_campaign_sends (campaign_id) WHERE status = 'PENDING';

-- Auto-pause threshold queries scan SENT rows in a campaign over a rolling
-- window. The `(campaign_id, status)` composite is the common access path
-- for both ops dashboards and bounce-rate aggregation.
CREATE INDEX idx_email_campaign_sends_campaign_status
    ON email_campaign_sends (campaign_id, status);
