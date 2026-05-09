-- Audit-2026-05-09 Phase 2 follow-up: corrections to V40 surfaced by DB-reviewer.
--
-- V40 added 9 indexes per audit findings F4/F5/F6 + FK addendum. Two of them
-- need refinement before they earn their keep:
--
-- 1. idx_users_name_trgm — built on plain `name`. Real callers wrap the column
--    in LOWER(): `BookingRepository.findDistinctClients{ByMaster,BySalonMasters}
--    AndName` runs `LOWER(b.client.name) LIKE LOWER(?)`. PostgreSQL's planner
--    cannot apply a GIN(name) index to a `LOWER(name)` expression — index
--    needs to match the wrapped form exactly.
--
-- 2. idx_client_packages_service_id — added with `WHERE service_id IS NOT NULL`.
--    The FK column is declared NOT NULL in JPA (@JoinColumn(nullable=false)),
--    so the partial predicate excludes nothing. Misleading + the planner
--    has to verify the constraint redundantly on each lookup.
--
-- V40 was published to mac-dev as a self-contained commit; modifying the
-- file in-place would shift its Flyway checksum and break boot for any
-- contributor who already ran it locally. Doing the corrections in V41
-- sidesteps that.
--
-- Lock posture: same as V40 — pre-launch, small tables, regular CREATE/DROP
-- INDEX with bounded AccessExclusiveLock.

-- ── 1. users.name → lower(name) expression index ─────────────────────────
DROP INDEX IF EXISTS idx_users_name_trgm;

CREATE INDEX IF NOT EXISTS idx_users_lower_name_trgm
  ON users USING gin (lower(name) gin_trgm_ops);

-- ── 2. client_packages.service_id — drop redundant partial ───────────────
DROP INDEX IF EXISTS idx_client_packages_service_id;

CREATE INDEX IF NOT EXISTS idx_client_packages_service_id
  ON client_packages (service_id);
