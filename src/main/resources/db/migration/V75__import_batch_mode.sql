-- Phase 3 review fix. An import batch now has two shapes (clients / per-visit history) and REVERT
-- must treat them differently:
--
--  * a CLIENTS batch may leave survivors — clients kept because the master has used them since the
--    import. Their imported history belongs to those kept clients and must NOT be wiped;
--  * a VISITS batch creates no clients at all, so its visits are the only thing there is to revert.
--
-- Without knowing the mode, revert either strands a VISITS import (deletes nothing) or destroys the
-- history of exactly the clients the survivor guard exists to protect. Inferring the mode from row
-- counts is guesswork; recording it is not.
ALTER TABLE import_batch
    ADD COLUMN mode TEXT NOT NULL DEFAULT 'CLIENTS';

ALTER TABLE import_batch
    ADD CONSTRAINT import_batch_mode_check CHECK (mode IN ('CLIENTS', 'VISITS'));
