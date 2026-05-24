-- Rollback for V65__acceptance_mode.sql.
-- Удаляет acceptance_mode column + CHECK constraint.
-- Безопасно — column был NOT NULL DEFAULT 'CLICK', никакой бизнес-логики
-- от его наличия не зависит (поле опционально-форензическое; LegalDocumentService
-- читает его если есть, иначе подразумевает CLICK).
--
-- ВНИМАНИЕ: forensic значения BROWSE rows ПОТЕРЯЮТСЯ. Если для compliance
-- нужно сохранить — сделать pg_dump table перед rollback.

ALTER TABLE user_legal_acceptances
    DROP CONSTRAINT IF EXISTS chk_user_legal_acceptances_mode;

ALTER TABLE user_legal_acceptances
    DROP COLUMN IF EXISTS acceptance_mode;
