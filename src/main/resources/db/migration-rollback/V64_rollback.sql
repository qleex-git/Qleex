-- Rollback for V64__legal_ranking_dispute_seed.sql.
-- Удаляет seed rows для RANKING_POLICY + DISPUTE_PROCEDURE.
-- Безопасен пока никто их не accept'нул (MANDATORY_AT_SIGNUP их не содержит,
-- поэтому при штатной регистрации rows в user_legal_acceptances не появятся).
--
-- ВНИМАНИЕ: если пользователь явно accept'нул один из этих документов
-- (через manual/API path), сначала очистите acceptances:
--   DELETE FROM user_legal_acceptances WHERE document_id IN
--     (SELECT id FROM legal_documents WHERE type IN ('RANKING_POLICY','DISPUTE_PROCEDURE'));

DELETE FROM legal_documents
 WHERE type IN ('RANKING_POLICY', 'DISPUTE_PROCEDURE')
   AND version = 1
   AND locale = 'ru';

-- Восстанавливаем V39 CHECK constraint к исходному списку из 7 типов.
ALTER TABLE legal_documents
    DROP CONSTRAINT IF EXISTS legal_documents_type_chk;

ALTER TABLE legal_documents
    ADD CONSTRAINT legal_documents_type_chk CHECK (
        type IN (
            'TERMS', 'PRIVACY', 'PD_CONSENT', 'COOKIE_POLICY',
            'MASTER_TERMS', 'REFUND_POLICY', 'AGE_DECLARATION'
        )
    );
