-- Client formula field for beauty-specific CRM
ALTER TABLE client_notes ADD COLUMN formula TEXT;
ALTER TABLE client_notes ADD COLUMN formula_updated_at TIMESTAMPTZ;
