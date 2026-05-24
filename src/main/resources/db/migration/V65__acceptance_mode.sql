-- Forensic audit-trail enhancement (2026-05-24 audit closure).
--
-- Текущие user_legal_acceptances rows предполагают что каждая запись —
-- это явный click на чекбокс (click-wrap). Это было верно для 4-checkbox
-- UI shape, но в новой slim consent UX часть документов (T&C, Privacy)
-- могут приниматься через browse-wrap (микрокопия + клик кнопки), где
-- юзер не тикает явный чекбокс именно для конкретного документа.
--
-- 156-ФЗ + Roskomnadzor 2025-2026 enforcement reading требуют для
-- ПДн-consent (152-ФЗ ст.9) только CLICK; для civil-law oferta
-- (T&C — ГК ст.435) допустим BROWSE. Forensic auditor должен мочь
-- отличить эти два режима в audit row.
--
-- Default 'CLICK' для back-compat — все исторические rows V39-V64 были
-- эффективно click-wrap (alternative UI ещё не существовал).
-- CHECK constraint enforces enum domain at DB layer.
--
-- Rollback: db/migration-rollback/V65_rollback.sql

ALTER TABLE user_legal_acceptances
    ADD COLUMN acceptance_mode VARCHAR(16) NOT NULL DEFAULT 'CLICK';

ALTER TABLE user_legal_acceptances
    ADD CONSTRAINT chk_user_legal_acceptances_mode
    CHECK (acceptance_mode IN ('CLICK', 'BROWSE'));

COMMENT ON COLUMN user_legal_acceptances.acceptance_mode IS
    'CLICK = user ticked an explicit checkbox before submit. BROWSE = user
     clicked submit with disclosure microcopy referencing the document
     (civil-law oferta acceptance). PD_CONSENT / AGE_DECLARATION / marketing
     MUST be CLICK per 156-ФЗ; T&C/Privacy may be BROWSE.';
