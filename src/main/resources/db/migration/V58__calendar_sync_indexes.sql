-- T2.2 review follow-up — indexes the CalDAV pull + scheduler rely on (V54 added the tables/columns).

-- The pull's reconciliation loads ALL of a master's EXTERNAL_SYNC blocks every cycle
-- (findAllByMasterIdAndSource) to diff against the upstream feed. Without this the planner uses the
-- (master_id, starts_at, ends_at) btree for the master_id predicate then heap-filters `source` —
-- scanning every manual block too. A partial index on the synced rows serves exactly this query.
CREATE INDEX idx_time_blocks_master_source
    ON public.master_time_blocks (master_id)
    WHERE source = 'EXTERNAL_SYNC';

-- The 15-min pull scheduler scans `findAllByStatusInAndDirectionIn(ACTIVE/ERROR, PULL/BOTH)`. At low
-- row counts a seq scan is fine; this keeps the scheduler tick cheap as the table grows.
CREATE INDEX idx_calendar_sync_account_status_dir
    ON public.calendar_sync_account (status, direction)
    WHERE status IN ('ACTIVE', 'ERROR');
