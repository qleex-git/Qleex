-- Phase 3b refinement — two-stage role-expiry warnings (7d + 1d). A single warned-at timestamp can't
-- track which threshold already fired, so add a stage counter: 0=none, 1=first window (7d), 2=second
-- (1d). Reset to 0 when a new expiry is set so a re-grant re-warns. Additive; defaults 0.

ALTER TABLE users ADD COLUMN role_expiry_warn_stage INT NOT NULL DEFAULT 0;
