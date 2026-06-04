-- Phase 3a review fix — FINANCE is high-privilege (force-capture / payouts / platform-fee), so
-- granting it must be dual-controlled like ADMIN/SUPER_ADMIN. Relax the requested_role CHECK to
-- admit FINANCE; the service's HIGH_PRIV_ROLES set is widened to match.

ALTER TABLE staff_role_grant_requests DROP CONSTRAINT srgr_requested_role_check;
ALTER TABLE staff_role_grant_requests ADD CONSTRAINT srgr_requested_role_check
    CHECK (requested_role = ANY (ARRAY['ADMIN'::text, 'SUPER_ADMIN'::text, 'FINANCE'::text]));
