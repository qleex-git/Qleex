-- 289-ФЗ «О платформенной экономике» effective 1 октября 2026 — обязательная
-- публикация двух новых документов:
--   * Политика ранжирования (RANKING_POLICY, ст.10)
--   * Порядок разбора жалоб и споров (DISPUTE_PROCEDURE, ст.13)
--
-- Документы уже отрендерены на frontend:
--   /legal/ranking-policy/page.tsx
--   /legal/dispute-procedure/page.tsx
-- Но в backend `legal_documents` отсутствовали — а `LegalDocumentService`
-- ожидает row для каждого `LegalDocumentType` (иначе getCurrentDocuments(ru)
-- возвращает неполный список, и любой будущий gate через эти типы упадёт
-- с "Документ X не опубликован"). Сидим их сразу, чтобы 1 окт 2026 backend
-- был готов; гейтить через них при регистрации НЕ будем (они reference-only,
-- НЕ входят в LegalDocumentType.MANDATORY_AT_SIGNUP).
--
-- effective_at = 2026-10-01T00:00:00Z — дата вступления 289-ФЗ. До этой даты
-- frontend показывает баннер «⚠️ Действует с 1 октября 2026»; backend
-- row уже существует и доступен через getCurrentDocuments, что нормально
-- (closed-beta период — мы хотим иметь документ к запросу).
--
-- Идемпотентно — повторный seed ON CONFLICT DO NOTHING.
--
-- Rollback: db/migration-rollback/V64_rollback.sql

-- (1) Сначала расширяем V39 CHECK constraint legal_documents_type_chk —
--     иначе INSERT ниже падает с "new row violates check constraint".
--     DROP + ADD единственный способ изменить CHECK в Postgres.
ALTER TABLE legal_documents
    DROP CONSTRAINT IF EXISTS legal_documents_type_chk;

ALTER TABLE legal_documents
    ADD CONSTRAINT legal_documents_type_chk CHECK (
        type IN (
            'TERMS', 'PRIVACY', 'PD_CONSENT', 'COOKIE_POLICY',
            'MASTER_TERMS', 'REFUND_POLICY', 'AGE_DECLARATION',
            'RANKING_POLICY', 'DISPUTE_PROCEDURE'
        )
    );

-- (2) Сидим сами документы.
INSERT INTO legal_documents (type, version, locale, effective_at, content_hash, content_url)
VALUES
    ('RANKING_POLICY',    1, 'ru', '2026-10-01T00:00:00Z', 'initial-1', '/legal/ranking-policy'),
    ('DISPUTE_PROCEDURE', 1, 'ru', '2026-10-01T00:00:00Z', 'initial-1', '/legal/dispute-procedure')
ON CONFLICT (type, version, locale) DO NOTHING;
