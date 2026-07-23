-- V90 — сменный/цикличный график мастера (Feature 4).
--
-- ЗАЧЕМ. До сих пор график только по дням недели (`master_schedules`). Салонному
-- ремеслу этого мало: смены «2 через 2» / «своя схема» — норма (YCLIENTS
-- «Посменный», DIKIDI «Цикличный график»). Заводим на профиле мастера тип
-- графика и параметры ротации.
--
-- МОДЕЛЬ. `schedule_type = WEEKLY` (дефолт, поведение байт-в-байт как было) либо
-- `CYCLIC`. Для CYCLIC: cycle_work_days рабочих дней подряд, затем cycle_off_days
-- выходных, фаза от cycle_anchor_date (день 0 = первый рабочий), одни и те же часы
-- cycle_start_time..cycle_end_time на каждый рабочий день. Необязательный период
-- действия schedule_effective_from..schedule_effective_to (NULL = бесконечно —
-- «бесконечный горизонт», лучше, чем period+дозаполнение у конкурентов).
--
-- Движок (SlotEngine.CyclicSchedule) при CYCLIC считает доступность дня из ротации
-- вместо недельной сетки; отпуск и разовые исключения на дату по-прежнему выше.
-- Все столбцы NULLable, кроме schedule_type — при WEEKLY они не нужны; их
-- обязательность при CYCLIC проверяет сервис/валидатор, не БД (как buffer/slot-step).

ALTER TABLE master_profiles
    ADD COLUMN schedule_type           TEXT NOT NULL DEFAULT 'WEEKLY',
    ADD COLUMN cycle_work_days         INTEGER,
    ADD COLUMN cycle_off_days          INTEGER,
    ADD COLUMN cycle_anchor_date       DATE,
    ADD COLUMN cycle_start_time        TIME,
    ADD COLUMN cycle_end_time          TIME,
    ADD COLUMN schedule_effective_from DATE,
    ADD COLUMN schedule_effective_to   DATE;

ALTER TABLE master_profiles
    ADD CONSTRAINT master_profiles_schedule_type_check
        CHECK (schedule_type IN ('WEEKLY', 'CYCLIC'));

-- Целостность параметров ротации на уровне БД (в дополнение к серверной валидации):
-- при CYCLIC рабочих дней ≥1, выходных ≥0, длина цикла ≥1, часы и якорь заданы,
-- начало строго раньше конца. При WEEKLY цикл-поля значения не имеют.
ALTER TABLE master_profiles
    ADD CONSTRAINT master_profiles_cyclic_shape_check
        CHECK (
            schedule_type <> 'CYCLIC' OR (
                cycle_work_days IS NOT NULL AND cycle_work_days >= 1 AND cycle_work_days <= 31
                AND cycle_off_days IS NOT NULL AND cycle_off_days >= 0 AND cycle_off_days <= 31
                AND (cycle_work_days + cycle_off_days) >= 1
                AND cycle_anchor_date IS NOT NULL
                AND cycle_start_time IS NOT NULL
                AND cycle_end_time IS NOT NULL
                AND cycle_start_time < cycle_end_time
            )
        );
