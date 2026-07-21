-- Per-service rebooking cadence, declared by the master.
--
-- Optional by design: NULL means "not declared" and MUST NOT be treated as a
-- guess. It is the fallback the retention engine uses only when the client has
-- no observed interval of their own (a first-time client), unlocking the
-- rebook reminder for a cohort that previously fell out with
-- INSUFFICIENT_HISTORY.
--
-- Unit is DAYS (nails ~21, colour ~42, haircut ~56). Bounded 1..365: below 1 is
-- meaningless, above a year is not a rebooking cadence.
ALTER TABLE master_services
    ADD COLUMN rebook_interval_days integer;

ALTER TABLE master_services
    ADD CONSTRAINT master_services_rebook_interval_days_check
        CHECK (rebook_interval_days IS NULL OR (rebook_interval_days >= 1 AND rebook_interval_days <= 365));
