-- Phase 12 audit-2026-05-09: replace name-based fuzzy match in SalonBookingService
-- with a stored FK. The FK is populated at service-assignment time by SalonMasterService
-- (admin action); booking time reads FK directly — no fuzzy match under transactional load.
-- Nullable for now so existing rows remain valid; backfill via re-save or a future migration.
ALTER TABLE salon_master_services
    ADD COLUMN master_service_id UUID REFERENCES master_services(id);

CREATE INDEX idx_salon_master_services_master_service_id
    ON salon_master_services (master_service_id)
    WHERE master_service_id IS NOT NULL;
