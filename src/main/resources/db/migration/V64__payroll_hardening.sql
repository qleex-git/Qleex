-- #11 финмодуль — Фаза 4 ЗП hardening (review fixes). Additive.

-- HIGH: one statement per (staff, period) — block silent duplicate «расчётных ведомостей»
-- (double-click / retry / concurrent request would otherwise double the visible payout history).
-- Also the concurrency backstop behind the service-level pre-check.
CREATE UNIQUE INDEX uq_payroll_stmt_staff_period
    ON payroll_statements (salon_master_id, period_from, period_to);

-- MEDIUM: mirror the DTO @Max(salaryKopecks) bound in the DB (defence in depth vs a non-DTO write path).
ALTER TABLE salon_master_payroll
    ADD CONSTRAINT salon_master_payroll_salary_max
    CHECK (salary_kopecks IS NULL OR salary_kopecks <= 10000000000);
