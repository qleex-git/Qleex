-- V7 — Service category taxonomy v2 (2026-06-10).
--
-- Replaces the original 8 coarse categories with 12 granular, market-aligned
-- verticals (mirrors ServiceCategory.kt — keep in sync):
--   HAIRCUTS, COLORING, MANICURE, PEDICURE, BROWS, LASHES, MAKEUP, MASSAGE,
--   COSMETOLOGY, HAIR_REMOVAL, TATTOO, OTHER
--
-- Split values are remapped by service-name heuristics (RU + EN keywords).
-- Within each split pair the broader bucket wins on ambiguity/combos: the
-- broad-bucket keyword branch is checked FIRST (стрижка → HAIRCUTS even if
-- the name also mentions блонд; «Маникюр + педикюр» → MANICURE; «Брови и
-- ресницы» → BROWS). Admins can re-assign individual services later via
-- PATCH /admin/services/{serviceId}/category (ServiceCategoryAdminService).
--
-- ORDER MATTERS: the old CHECK constraints (V1 baseline) allow ONLY the v1
-- values and are enforced per-row at UPDATE time, so they must be DROPPED
-- BEFORE the remap writes any v2 value. Rows are remapped in the
-- constraint-free window between DROP and ADD; Flyway runs the whole file in
-- one transaction (ALTER TABLE holds ACCESS EXCLUSIVE), so the window is
-- invisible to concurrent sessions.

-- ── 1. Drop the v1 CHECK constraints ────────────────────────────────────────
ALTER TABLE master_services DROP CONSTRAINT master_services_category_check;
ALTER TABLE salon_services DROP CONSTRAINT salon_services_category_check;

-- ── 2. Remap master_services ────────────────────────────────────────────────
UPDATE master_services SET category = CASE
    WHEN category = 'HAIR' AND name ~* '(стриж|haircut|барбер|barber)'
        THEN 'HAIRCUTS'
    WHEN category = 'HAIR' AND name ~* '(окраш|покрас|колор|тонир|мелир|балаяж|шатуш|блонд|седин|глазиров|обесцвеч|осветл|смывк|декапир|брондир|омбре|сомбре|air ?touch|аир ?тач|эйр ?тач|color|balayage|highlight)'
        THEN 'COLORING'
    WHEN category = 'HAIR' THEN 'HAIRCUTS'
    WHEN category = 'NAILS' AND name ~* '(маникюр|manicure)'
        THEN 'MANICURE'
    WHEN category = 'NAILS' AND name ~* '(педикюр|стоп|пятк|pedicure)'
        THEN 'PEDICURE'
    WHEN category = 'NAILS' THEN 'MANICURE'
    WHEN category = 'BROWS_LASHES' AND name ~* '(бров|brow)'
        THEN 'BROWS'
    WHEN category = 'BROWS_LASHES' AND name ~* '(ресниц|наращ|ламинир|lash)'
        THEN 'LASHES'
    WHEN category = 'BROWS_LASHES' THEN 'BROWS'
    WHEN category = 'SKINCARE' THEN 'COSMETOLOGY'
    ELSE category
END
WHERE category IN ('HAIR', 'NAILS', 'BROWS_LASHES', 'SKINCARE');

-- ── 3. Remap salon_services (same heuristics; category is nullable here) ───
UPDATE salon_services SET category = CASE
    WHEN category = 'HAIR' AND name ~* '(стриж|haircut|барбер|barber)'
        THEN 'HAIRCUTS'
    WHEN category = 'HAIR' AND name ~* '(окраш|покрас|колор|тонир|мелир|балаяж|шатуш|блонд|седин|глазиров|обесцвеч|осветл|смывк|декапир|брондир|омбре|сомбре|air ?touch|аир ?тач|эйр ?тач|color|balayage|highlight)'
        THEN 'COLORING'
    WHEN category = 'HAIR' THEN 'HAIRCUTS'
    WHEN category = 'NAILS' AND name ~* '(маникюр|manicure)'
        THEN 'MANICURE'
    WHEN category = 'NAILS' AND name ~* '(педикюр|стоп|пятк|pedicure)'
        THEN 'PEDICURE'
    WHEN category = 'NAILS' THEN 'MANICURE'
    WHEN category = 'BROWS_LASHES' AND name ~* '(бров|brow)'
        THEN 'BROWS'
    WHEN category = 'BROWS_LASHES' AND name ~* '(ресниц|наращ|ламинир|lash)'
        THEN 'LASHES'
    WHEN category = 'BROWS_LASHES' THEN 'BROWS'
    WHEN category = 'SKINCARE' THEN 'COSMETOLOGY'
    ELSE category
END
WHERE category IN ('HAIR', 'NAILS', 'BROWS_LASHES', 'SKINCARE');

-- ── 4. Add the v2 CHECK constraints ─────────────────────────────────────────
ALTER TABLE master_services ADD CONSTRAINT master_services_category_check CHECK (
    category = ANY (ARRAY[
        'HAIRCUTS'::text, 'COLORING'::text, 'MANICURE'::text, 'PEDICURE'::text,
        'BROWS'::text, 'LASHES'::text, 'MAKEUP'::text, 'MASSAGE'::text,
        'COSMETOLOGY'::text, 'HAIR_REMOVAL'::text, 'TATTOO'::text, 'OTHER'::text
    ])
);

ALTER TABLE salon_services ADD CONSTRAINT salon_services_category_check CHECK (
    (category IS NULL) OR category = ANY (ARRAY[
        'HAIRCUTS'::text, 'COLORING'::text, 'MANICURE'::text, 'PEDICURE'::text,
        'BROWS'::text, 'LASHES'::text, 'MAKEUP'::text, 'MASSAGE'::text,
        'COSMETOLOGY'::text, 'HAIR_REMOVAL'::text, 'TATTOO'::text, 'OTHER'::text
    ])
);
