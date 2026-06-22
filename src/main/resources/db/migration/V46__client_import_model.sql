-- V46 — client-import model (Tier 1, T1.2): imported visit history + import batches (2026-06-22).
--
-- A master imports their existing client base (csv/xlsx/vCard) or logs a historical visit. Past
-- visits CANNOT go into `bookings` — the no_master_double_booking GIST would reject overlapping
-- COMPLETED history — so they live in an append-only `imported_visit`. CRM aggregates read BOTH
-- (completed bookings ∪ imported visits) via the `client_visit_unified` view. Each file import is
-- grouped by an `import_batch` for one-shot revert. Additive; behind app.clients.import.enabled.
-- (V46 — V44/V45 were taken by parallel branches in this shared worktree.)

CREATE TABLE import_batch (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    master_id     uuid NOT NULL REFERENCES master_profiles(id) ON DELETE CASCADE,
    source        TEXT NOT NULL,
    created_count integer NOT NULL DEFAULT 0,
    created_at    timestamptz NOT NULL DEFAULT now(),
    reverted_at   timestamptz,
    CONSTRAINT import_batch_source_check CHECK (source IN ('CSV', 'XLSX', 'VCARD', 'GOOGLE_CONTACTS', 'MANUAL'))
);
CREATE INDEX idx_import_batch_master ON import_batch (master_id);

CREATE TABLE imported_visit (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    master_id       uuid NOT NULL REFERENCES master_profiles(id) ON DELETE CASCADE,
    client_id       uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    service_name    TEXT NOT NULL,
    starts_at       timestamptz NOT NULL,
    price_kopecks   bigint NOT NULL DEFAULT 0,
    source          TEXT NOT NULL,
    import_batch_id uuid REFERENCES import_batch(id) ON DELETE CASCADE,
    created_at      timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT imported_visit_source_check CHECK (source IN ('CSV', 'XLSX', 'VCARD', 'GOOGLE_CONTACTS', 'MANUAL')),
    CONSTRAINT imported_visit_service_name_len CHECK (char_length(service_name) <= 200),
    CONSTRAINT imported_visit_price_nonneg CHECK (price_kopecks >= 0)
);
-- FK-covering indexes (baseline convention) + the merge repoint path (client_id).
CREATE INDEX idx_imported_visit_master_client ON imported_visit (master_id, client_id);
CREATE INDEX idx_imported_visit_client ON imported_visit (client_id);
CREATE INDEX idx_imported_visit_batch ON imported_visit (import_batch_id) WHERE import_batch_id IS NOT NULL;

-- Unified visit history powering the CRM aggregates (visits / spend / last-visit): COMPLETED
-- bookings ∪ imported visits. Money is BIGINT kopecks on both sides; column names aligned. Every
-- consumer already filters by master_id, so the view itself carries no extra scoping.
CREATE VIEW client_visit_unified AS
    SELECT master_id, client_id, starts_at, service_price_snapshot_kopecks AS price_kopecks
    FROM bookings WHERE status = 'COMPLETED'
    UNION ALL
    SELECT master_id, client_id, starts_at, price_kopecks
    FROM imported_visit;
