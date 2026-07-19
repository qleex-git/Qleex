-- Phase 3 of the client-base portability plan (docs/plans/client-base-portability.md).
--
-- 1) Fuzzy name dedup for the import preview.
--    Exact-equality name matching only catches «Мария Кузнецова» = «Мария Кузнецова». The duplicate
--    a master actually creates when re-importing is «Маша К.» next to «Мария Кузнецова» — different
--    strings, same person. pg_trgm similarity finds those; the extension is already installed by the
--    baseline. The index is what keeps the preview from sequential-scanning `users` per import.
--
--    Partial: only rows that can BE this master's client (a live user with a name). That keeps the
--    index small — it is a preview-time convenience, not a hot path.
--
--    Deliberately NOT `CONCURRENTLY`. `users` is the busiest table we have, so the question is real:
--    a plain CREATE INDEX holds SHARE on it (reads fine, writes — logins, registrations — wait) for
--    the duration of the build. At the current row count that build is milliseconds, and CONCURRENTLY
--    is not free in exchange: it needs `executeInTransaction=false`, so a failure mid-way leaves an
--    INVALID index behind that a later run of THIS script would happily skip (`IF NOT EXISTS` matches
--    on the name, not on validity) — a silently unused index and a preview back to sequential scans.
--    Revisit before `users` reaches ~1M rows, or if a deploy ever has to run against a hot database:
--    at that point split it into its own `executeInTransaction=false` script with a validity check.
CREATE INDEX IF NOT EXISTS idx_users_name_trgm
    ON users USING gin (LOWER(name) gin_trgm_ops)
    WHERE name IS NOT NULL AND merged_into_user_id IS NULL;

-- 2) Per-visit history import must be re-runnable.
--    In VISITS mode every file row becomes one imported_visit. Without a uniqueness rule, importing
--    the same export twice silently doubles a client's visit history — and unlike client rows there
--    is no phone to dedup on. The natural key is (master, client, when, what).
--
--    A plain UNIQUE index would REJECT the second import with a constraint violation, which inside
--    the single commit transaction would discard the whole batch. So this index exists to let the
--    importer CHECK cheaply and skip the row itself, reporting it — see ImportedVisitRepository.
CREATE INDEX IF NOT EXISTS idx_imported_visit_natural_key
    ON imported_visit (master_id, client_id, starts_at, service_name);
