-- ═══════════════════════════════════════════════════════════════
-- V51: Backfill service categories by keyword matching
--
-- Idempotent: WHERE category IS NULL — safe to re-run
-- Tiered: phrases → stems → English aliases (per category)
-- Order: BROWS_LASHES → HAIR_REMOVAL → NAILS → HAIR → MAKEUP → MASSAGE → SKINCARE
-- Unmatched services remain NULL for manual admin review
-- ═══════════════════════════════════════════════════════════════

-- ═══════════════════════════════════════════════════════════════
-- BROWS_LASHES — precedence: before HAIR (ламинирование collision)
-- ═══════════════════════════════════════════════════════════════

-- Tier 1: explicit phrases
UPDATE master_services SET category = 'BROWS_LASHES'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY[
        '%ламинирование ресниц%', '%наращивание ресниц%',
        '%коррекция бровей%', '%окрашивание бровей%',
        '%оформление бровей%', '%архитектура бровей%',
        '%перманентный макияж бровей%'
    ])
);

-- Tier 2: confident stems
UPDATE master_services SET category = 'BROWS_LASHES'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY['%бров%', '%ресниц%'])
);

-- Tier 3: English aliases
UPDATE master_services SET category = 'BROWS_LASHES'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY['%lash%', '%brow%'])
);

-- ═══════════════════════════════════════════════════════════════
-- HAIR_REMOVAL — precedence: before HAIR (лазерн/воск collision)
-- ═══════════════════════════════════════════════════════════════

-- Tier 1: explicit phrases
UPDATE master_services SET category = 'HAIR_REMOVAL'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY[
        '%шугаринг зон%', '%восковая депиляция%', '%лазерная эпиляция%'
    ])
);

-- Tier 2: confident stems
UPDATE master_services SET category = 'HAIR_REMOVAL'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY['%депиляци%', '%эпиляци%', '%шугаринг%'])
);

-- Tier 3: English aliases
UPDATE master_services SET category = 'HAIR_REMOVAL'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY['%wax%', '%laser hair%'])
);

-- ═══════════════════════════════════════════════════════════════
-- NAILS — precedence: before HAIR (наращивание ногтей collision)
-- ═══════════════════════════════════════════════════════════════

-- Tier 1: explicit phrases
UPDATE master_services SET category = 'NAILS'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY[
        '%наращивание ногт%', '%покрытие гель-лак%',
        '%маникюр с покрытием%', '%педикюр аппаратный%',
        '%коррекция ногтей%'
    ])
);

-- Tier 2: confident stems
UPDATE master_services SET category = 'NAILS'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY[
        '%маникюр%', '%педикюр%', '%гель-лак%',
        '%шеллак%', '%ногт%', '%френч%'
    ])
);

-- Tier 3: English aliases
UPDATE master_services SET category = 'NAILS'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY['%nail%', '%shellac%'])
);

-- ═══════════════════════════════════════════════════════════════
-- HAIR — broadest category, after specific ones
-- Note: "волос" is intentionally broad; HAIR_REMOVAL already claimed
--       "удаление волос" / "эпиляция" entries above
-- ═══════════════════════════════════════════════════════════════

-- Tier 1: explicit phrases
UPDATE master_services SET category = 'HAIR'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY[
        '%окрашивание волос%', '%ламинирование волос%',
        '%ботокс для волос%', '%кератиновое выпрямление%'
    ])
);

-- Tier 2: confident stems
UPDATE master_services SET category = 'HAIR'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY[
        '%стрижк%', '%окрашивани%', '%мелировани%', '%тонировани%',
        '%укладк%', '%кератин%', '%нанопластик%', '%причёск%',
        '%прическ%', '%волос%', '%шатуш%', '%балаяж%', '%омбре%'
    ])
);

-- Tier 3: English aliases
UPDATE master_services SET category = 'HAIR'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY['%haircut%', '%coloring%', '%blow dry%'])
);

-- ═══════════════════════════════════════════════════════════════
-- MAKEUP
-- ═══════════════════════════════════════════════════════════════

-- Tier 1: explicit phrases
UPDATE master_services SET category = 'MAKEUP'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY['%свадебный макияж%', '%вечерний макияж%'])
);

-- Tier 2: confident stems
UPDATE master_services SET category = 'MAKEUP'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY['%макияж%', '%визаж%', '%мейкап%'])
);

-- Tier 3: English aliases
UPDATE master_services SET category = 'MAKEUP'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY['%makeup%', '%make-up%'])
);

-- ═══════════════════════════════════════════════════════════════
-- MASSAGE
-- ═══════════════════════════════════════════════════════════════

-- Tier 1: explicit phrases
UPDATE master_services SET category = 'MASSAGE'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY[
        '%массаж спины%', '%лимфодренажный массаж%',
        '%антицеллюлитный массаж%'
    ])
);

-- Tier 2: confident stems
UPDATE master_services SET category = 'MASSAGE'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY['%массаж%', '%лимфодренаж%'])
);

-- Tier 3: English aliases
UPDATE master_services SET category = 'MASSAGE'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY['%massage%'])
);

-- ═══════════════════════════════════════════════════════════════
-- SKINCARE
-- ═══════════════════════════════════════════════════════════════

-- Tier 1: explicit phrases
UPDATE master_services SET category = 'SKINCARE'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY[
        '%чистка лица%', '%уход за лицом%', '%химический пилинг%'
    ])
);

-- Tier 2: confident stems
UPDATE master_services SET category = 'SKINCARE'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY[
        '%пилинг%', '%мезотерапи%', '%биоревитализац%', '%косметолог%'
    ])
);

-- Tier 3: English aliases
UPDATE master_services SET category = 'SKINCARE'
WHERE category IS NULL AND (
    LOWER(name) LIKE ANY(ARRAY['%facial%', '%skincare%'])
);

-- ═══════════════════════════════════════════════════════════════
-- POST-DEPLOY VERIFICATION (run manually after migration)
-- ═══════════════════════════════════════════════════════════════
-- SELECT
--     category,
--     COUNT(*) AS cnt,
--     ROUND(COUNT(*) * 100.0 / SUM(COUNT(*)) OVER(), 1) AS pct
-- FROM master_services
-- WHERE is_active = true
-- GROUP BY category
-- ORDER BY category NULLS LAST;
--
-- SELECT COUNT(*) AS total_active FROM master_services WHERE is_active = true;
-- SELECT COUNT(*) AS uncategorized FROM master_services WHERE is_active = true AND category IS NULL;
