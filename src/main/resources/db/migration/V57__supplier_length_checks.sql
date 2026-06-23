-- V57 — #11 suppliers: DB-level length CHECKs mirroring UpsertSupplierDto @Size validation, matching
-- the baseline convention of enforcing string bounds at the DB layer (defence against non-API inserts).
-- Inventory feature is flag-OFF (suppliers table empty on prod) → validates instantly.

ALTER TABLE public.suppliers
    ADD CONSTRAINT suppliers_name_length CHECK (char_length(name) BETWEEN 1 AND 120),
    ADD CONSTRAINT suppliers_contact_length CHECK (contact IS NULL OR char_length(contact) <= 200),
    ADD CONSTRAINT suppliers_note_length CHECK (note IS NULL OR char_length(note) <= 500);
