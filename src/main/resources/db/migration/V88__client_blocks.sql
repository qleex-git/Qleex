-- V88 — чёрный список: мастер может запретить конкретному клиенту онлайн-самозапись.
--
-- ЗАЧЕМ. У мастера нет способа отказать проблемному клиенту в самозаписи (частые
-- неявки/поздние отмены ловятся глобальными счётчиками, но это про ВСЕХ мастеров;
-- персонального «этот человек — больше нет» не было). DIKIDI даёт «чёрный список»
-- (жёсткий блок либо предоплата-только). Пока платежи выключены — жёсткий блок.
--
-- МОДЕЛЬ. Блок персональный: (мастер, клиент). Мастер здесь — это `master_profiles`
-- (владелец календаря); салонная самозапись клиента идёт на профиль владельца, так
-- что один блок покрывает и прямую, и салонную онлайн-запись к этому мастеру.
-- Запись «вживую» (walk-in) мастер инициирует сам — блок к ней НЕ применяется.
--
-- UNIQUE (master_id, client_id) — идемпотентный блок, один на пару.

CREATE TABLE client_blocks (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    master_id   UUID NOT NULL REFERENCES master_profiles (id) ON DELETE CASCADE,
    client_id   UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    reason      TEXT,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_client_blocks_master_client UNIQUE (master_id, client_id)
);

-- FK-индексы (конвенция baseline: каждый FK индексирован). Композит выше уже
-- покрывает master_id-префикс, поэтому отдельный индекс на master_id избыточен;
-- нужен только на client_id.
CREATE INDEX idx_client_blocks_client_id ON client_blocks (client_id);
