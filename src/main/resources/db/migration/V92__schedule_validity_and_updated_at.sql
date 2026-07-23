-- V92 — доводка по DB-ревью перед деплоем (2 MEDIUM-находки).
--
-- НЕ трогает V87–V91 (уже запушены → правка сломала бы Flyway-checksum), всё
-- добавляется форвард-миграцией со следующим свободным номером.

-- 1) Окно действия цикличного графика (V90/V91): from ≤ to.
--    Приложение это уже проверяет одинаково в двух местах
--    (MasterProfileService / SalonMasterScheduleService), но CHECK — последняя
--    линия защиты для любой записи мимо сервиса (admin SQL, бэкфилл). Без него
--    можно записать effective_to < effective_from → isWithinValidity ложен для
--    ЛЮБОЙ даты → мастер молча «никогда не работает» (тихий баг «нет слотов»
--    вместо громкого отказа). NULL-и допускаются (бесконечный горизонт).
--    Паттерн NOT VALID + VALIDATE как в V83/84/85: VALIDATE берёт лишь
--    SHARE UPDATE EXCLUSIVE, чтения/записи не блокируются. Существующие строки
--    проходят тривиально: WEEKLY → обе даты NULL; CYCLIC создан сервисом → from ≤ to.
ALTER TABLE master_profiles
    ADD CONSTRAINT master_profiles_schedule_effective_order_check
        CHECK (
            schedule_effective_from IS NULL
            OR schedule_effective_to IS NULL
            OR schedule_effective_from <= schedule_effective_to
        ) NOT VALID;
ALTER TABLE master_profiles VALIDATE CONSTRAINT master_profiles_schedule_effective_order_check;

ALTER TABLE salon_masters
    ADD CONSTRAINT salon_masters_schedule_effective_order_check
        CHECK (
            schedule_effective_from IS NULL
            OR schedule_effective_to IS NULL
            OR schedule_effective_from <= schedule_effective_to
        ) NOT VALID;
ALTER TABLE salon_masters VALIDATE CONSTRAINT salon_masters_schedule_effective_order_check;

-- 2) updated_at на изменяемых по месту таблицах.
--    client_blocks.reason (V88) и поля master_credentials (V89) переписываются
--    без следа времени правки — при споре («мастер поменял причину блокировки»)
--    восстановить нечего. Добавляем updated_at; сервис проставляет его при мутации.
--    ADD COLUMN ... NOT NULL DEFAULT now() — PG11+ fast-path, без переписи таблицы,
--    безопасно на заполненной таблице (существующие строки получают текущее время).
ALTER TABLE client_blocks
    ADD COLUMN updated_at TIMESTAMPTZ NOT NULL DEFAULT now();

ALTER TABLE master_credentials
    ADD COLUMN updated_at TIMESTAMPTZ NOT NULL DEFAULT now();
