-- T1.2 — client-base import COMMIT path. Additive; behind app.clients.import.enabled.

-- The CRM read-model now surfaces every client a master CREATED (created_by_master_id), so imported
-- contacts with no booking/visit are visible. That query — plus the import dedup + the ownership
-- gates (upsertNote / master-recurring / past-visit) — match created_by REGARDLESS of contact_kind,
-- but V43's idx_users_stub_by_master is partial WHERE contact_kind='STUB' and so misses promoted /
-- phone-imported REGISTERED clients (which keep created_by). Add a created_by index covering ALL such
-- rows so those reads are index scans, not seq scans. (The STUB-partial index stays — it is the more
-- selective index for the per-master active-stub CAP count, which filters contact_kind='STUB'.)
CREATE INDEX idx_users_created_by_master_all
    ON users (created_by_master_id)
    WHERE created_by_master_id IS NOT NULL;

-- Link import-created clients to their batch → one-shot revert (T1.2 undo, next increment) can find
-- exactly the rows a batch created. Nullable; set only on import-created clients. ON DELETE SET NULL
-- so deleting a batch never deletes a client.
ALTER TABLE users
    ADD COLUMN import_batch_id uuid;
ALTER TABLE users
    ADD CONSTRAINT users_import_batch_id_fkey
        FOREIGN KEY (import_batch_id) REFERENCES import_batch(id) ON DELETE SET NULL;
CREATE INDEX idx_users_import_batch
    ON users (import_batch_id)
    WHERE import_batch_id IS NOT NULL;
