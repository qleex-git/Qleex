-- #11 финмодуль — Фаза 4 ЗП. Salon-staff payroll as management accounting (payment-independent).
-- Money BIGINT (kopecks), enum-as-TEXT + CHECK, every FK indexed, additive. Feature flag default OFF.

-- Earnings scheme per staff member (one per salon_master).
CREATE TABLE salon_master_payroll (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    salon_master_id  UUID NOT NULL UNIQUE REFERENCES salon_masters (id) ON DELETE CASCADE,
    salon_id         UUID NOT NULL REFERENCES salons (id) ON DELETE CASCADE,
    scheme_type      TEXT NOT NULL CHECK (scheme_type IN ('PERCENT_OF_REVENUE', 'SALARY')),
    percent_bps      INT CHECK (percent_bps IS NULL OR (percent_bps >= 0 AND percent_bps <= 10000)),
    salary_kopecks   BIGINT CHECK (salary_kopecks IS NULL OR salary_kopecks >= 0),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- exactly one of the two scheme parameters is set, matching scheme_type
    CONSTRAINT payroll_scheme_fields CHECK (
        (scheme_type = 'PERCENT_OF_REVENUE' AND percent_bps IS NOT NULL AND salary_kopecks IS NULL)
        OR (scheme_type = 'SALARY' AND salary_kopecks IS NOT NULL AND percent_bps IS NULL)
    )
);
-- salon_master_id is UNIQUE (already indexed); index the other FK.
CREATE INDEX idx_salon_master_payroll_salon ON salon_master_payroll (salon_id);

-- Immutable «расчётная ведомость» — a staff member's earnings for a closed period (scheme + inputs snapshot).
CREATE TABLE payroll_statements (
    id                       UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    salon_id                 UUID NOT NULL REFERENCES salons (id) ON DELETE CASCADE,
    salon_master_id          UUID NOT NULL REFERENCES salon_masters (id) ON DELETE CASCADE,
    period_from              TIMESTAMPTZ NOT NULL,
    period_to                TIMESTAMPTZ NOT NULL,
    scheme_type              TEXT NOT NULL CHECK (scheme_type IN ('PERCENT_OF_REVENUE', 'SALARY')),
    percent_bps              INT,
    salary_kopecks           BIGINT,
    service_revenue_kopecks  BIGINT NOT NULL,
    completed_bookings       INT NOT NULL,
    earned_kopecks           BIGINT NOT NULL,
    generated_at             TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_payroll_statements_staff ON payroll_statements (salon_master_id, generated_at DESC);
CREATE INDEX idx_payroll_statements_salon ON payroll_statements (salon_id);
