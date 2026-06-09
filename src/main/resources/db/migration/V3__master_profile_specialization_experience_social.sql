-- V3 (2026-06-09) — small profile-polish fields for masters (RU table-stakes):
-- specialization tags (JSONB array of allowlisted keys), "working since" year, and
-- VK / Telegram / website links (mirror social_instagram / social_tiktok).
-- All columns nullable → additive, trivially reversible, CHECK validation is cheap.

ALTER TABLE public.master_profiles
  ADD COLUMN specialization_tags jsonb DEFAULT NULL,
  ADD COLUMN working_since integer DEFAULT NULL,
  ADD COLUMN social_vk text DEFAULT NULL,
  ADD COLUMN social_telegram text DEFAULT NULL,
  ADD COLUMN website text DEFAULT NULL;

ALTER TABLE public.master_profiles
  ADD CONSTRAINT mp_working_since_range
    CHECK (working_since IS NULL OR working_since BETWEEN 1950 AND 2100),
  ADD CONSTRAINT mp_website_len
    CHECK (website IS NULL OR length(website) <= 500),
  ADD CONSTRAINT mp_social_vk_len
    CHECK (social_vk IS NULL OR length(social_vk) <= 100),
  ADD CONSTRAINT mp_social_telegram_len
    CHECK (social_telegram IS NULL OR length(social_telegram) <= 100);

-- GIN index for the catalog specialization filter (jsonb_exists on a hot read path).
-- Partial (WHERE NOT NULL) — most profiles won't set tags. No CONCURRENTLY (Flyway
-- runs the migration in one transaction; table is small).
CREATE INDEX idx_master_profiles_specialization_tags
  ON public.master_profiles USING gin (specialization_tags)
  WHERE specialization_tags IS NOT NULL;

COMMENT ON COLUMN public.master_profiles.specialization_tags IS
  'JSONB array of curated specialization keys (subset of MasterSpecializations.ALL). Validated server-side.';
COMMENT ON COLUMN public.master_profiles.working_since IS
  'Year the master started working; public "опыт N лет" badge = currentYear - working_since (floored at 0).';
