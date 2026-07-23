-- V87 — Кабинеты/ресурсы салона (rooms & equipment as a bookable dimension).
--
-- ЗАЧЕМ. Салон бронирует не только людей: кабинет, кресло, аппарат — конечный
-- ресурс, который тоже нельзя занять дважды в одно время. YCLIENTS показывает
-- их отдельным измерением журнала («Ресурсы» рядом с «Сотрудники»). До сих пор
-- у нас брони держали только `master_id` + `salon_master_id`; ресурса не было.
--
-- МОДЕЛЬ. `salon_resources` — простая справочная таблица на салон. У брони
-- появляется НЕОБЯЗАТЕЛЬНЫЙ `salon_resource_id`: запись может занимать ресурс,
-- а может и нет (услуга без кабинета). Ресурс ортогонален сотруднику — один
-- кабинет обслуживает разных мастеров в разное время, поэтому это отдельный
-- FK, а не поле на `salon_masters`.
--
-- ЗАЩИТА ОТ ДВОЙНОГО БРОНИРОВАНИЯ. Тот же приём, что и для мастеров/сотрудников
-- (V86, `no_salon_master_double_booking`): частичный EXCLUDE USING gist. Ключ —
-- `salon_resource_id`, диапазон — `[starts_at, ends_at)`, предикат ограничивает
-- охрану непустым ресурсом и неотменёнными записями. Записи без ресурса
-- (`salon_resource_id IS NULL`) в ограничение не попадают, поэтому обычные
-- (не-салонные) брони его не касаются. Требует `btree_gist` для `=` по uuid —
-- расширение уже в baseline.

CREATE TABLE salon_resources (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    salon_id    UUID NOT NULL REFERENCES salons (id),
    name        TEXT NOT NULL,
    kind        TEXT NOT NULL DEFAULT 'ROOM',
    sort_order  INTEGER NOT NULL DEFAULT 0,
    is_active   BOOLEAN NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT salon_resources_kind_check CHECK (kind IN ('ROOM', 'EQUIPMENT'))
);

-- FK-индекс (каждый FK индексируется — конвенция baseline).
CREATE INDEX idx_salon_resources_salon_id ON salon_resources (salon_id);

-- Ресурс на брони — необязателен. `ON DELETE SET NULL` — как у соседнего
-- необязательного измерения `salon_master_id` (baseline): даже если ресурс
-- когда-нибудь удалят физически (сейчас только soft-delete), история броней
-- не должна падать на FK — ссылка просто обнулится.
ALTER TABLE bookings
    ADD COLUMN salon_resource_id UUID REFERENCES salon_resources (id) ON DELETE SET NULL;

CREATE INDEX idx_bookings_salon_resource_id
    ON bookings (salon_resource_id)
    WHERE salon_resource_id IS NOT NULL;

-- Один ресурс не может держать две пересекающиеся неотменённые записи.
ALTER TABLE bookings
    ADD CONSTRAINT no_resource_double_booking
        EXCLUDE USING gist (
            salon_resource_id WITH =,
            tstzrange(starts_at, ends_at, '[)'::text) WITH &&
        ) WHERE (salon_resource_id IS NOT NULL AND status <> 'CANCELLED'::text);
