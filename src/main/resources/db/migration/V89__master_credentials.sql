-- V89 — «Документы» мастера: дипломы, сертификаты, лицензии, награды.
--
-- ЗАЧЕМ. Клиент выбирает бьюти-мастера в том числе по подтверждённой квалификации.
-- Портфолио (`master_portfolio_photos`) показывает РАБОТЫ; отдельная сущность нужна
-- под ДОКУМЕНТЫ доверия (диплом/сертификат/лицензия/награда) с заголовком, типом,
-- эмитентом и годом выдачи. Показывается на публичном профиле мастера.
--
-- МОДЕЛЬ. Зеркалит `master_portfolio_photos`: владелец — `master_profiles` (id),
-- изображение документа лежит либо по внешнему `url`, либо загружается пресайном и
-- тогда есть `storage_key`. `moderation_status` — тот же набор, что у портфолио
-- (авто-APPROVE на загрузке, REJECTED прячется из публичных чтений). `kind` —
-- enum-as-TEXT с CHECK (конвенция baseline: каждый enum-as-TEXT имеет CHECK).

CREATE TABLE master_credentials (
    id                UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    master_id         UUID NOT NULL REFERENCES master_profiles (id) ON DELETE CASCADE,
    title             TEXT NOT NULL,
    url               TEXT NOT NULL,
    storage_key       TEXT,
    kind              TEXT NOT NULL DEFAULT 'CERTIFICATE'
                          CONSTRAINT chk_master_credentials_kind
                          CHECK (kind IN ('DIPLOMA', 'CERTIFICATE', 'LICENSE', 'AWARD', 'OTHER')),
    issuer            TEXT,
    issued_year       INT,
    sort_order        INT NOT NULL DEFAULT 0,
    moderation_status TEXT NOT NULL DEFAULT 'APPROVED'
                          CONSTRAINT chk_master_credentials_moderation_status
                          CHECK (moderation_status IN ('PENDING', 'APPROVED', 'REJECTED')),
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- FK-индекс (конвенция baseline: каждый FK индексирован). Публичное и владельческое
-- чтение идут по master_id с сортировкой по sort_order.
CREATE INDEX idx_master_credentials_master_id ON master_credentials (master_id);
