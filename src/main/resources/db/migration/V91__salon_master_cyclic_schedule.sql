-- V91 — сменный/цикличный график салонного мастера (Feature 4 → доводка на салон).
--
-- ЗАЧЕМ. Ротации «2 через 2» / «сутки трое» — норма именно для салонных сотрудников
-- (V90 дал это индивидуальным мастерам; смены — их основной кейс). У `salon_masters`
-- свой график (как свои `slot_step_minutes`/`slot_type`, V84/V85), поэтому и цикл —
-- на самой строке сотрудника, не наследуется от владельца.
--
-- Зеркалит V90 (`master_profiles`) по столбцам, CHECK и семантике. Движок для
-- салонных мастеров имеет ЕДИНУЮ точку входа (`SlotAvailabilityService
-- .buildSalonMasterDayContext` → и слоты, и `assertBookable`), поэтому cyclic там
-- достаточно проставить один раз — расхождения read/write быть не может.

ALTER TABLE salon_masters
    ADD COLUMN schedule_type           TEXT NOT NULL DEFAULT 'WEEKLY',
    ADD COLUMN cycle_work_days         INTEGER,
    ADD COLUMN cycle_off_days          INTEGER,
    ADD COLUMN cycle_anchor_date       DATE,
    ADD COLUMN cycle_start_time        TIME,
    ADD COLUMN cycle_end_time          TIME,
    ADD COLUMN schedule_effective_from DATE,
    ADD COLUMN schedule_effective_to   DATE;

ALTER TABLE salon_masters
    ADD CONSTRAINT salon_masters_schedule_type_check
        CHECK (schedule_type IN ('WEEKLY', 'CYCLIC'));

ALTER TABLE salon_masters
    ADD CONSTRAINT salon_masters_cyclic_shape_check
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
