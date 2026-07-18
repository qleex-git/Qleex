-- V71 — CLIENT-side city demand waitlist ("сообщите, когда в моём городе появятся мастера").
--
-- The DEMAND side: a visitor who lands on an empty catalog for a city with no masters asks to be
-- notified when masters appear there. Distinct from the MASTER/supply-side city-request feature
-- (com.qleex.waitlist is per-slot; V68 master_city_requests is a partial index on master_profiles
-- for off-platform masters). This is a brand-new, standalone table — it does NOT touch either.
--
-- Anonymous visitors are first-class (user_id NULL); an authenticated caller's id is captured when a
-- valid JWT is present. Net-new, additive, empty on prod → applies instantly. Flyway runs the whole
-- file in one transaction (no CONCURRENTLY, all plain CREATE INDEX).

CREATE TABLE public.city_waitlist_subscriptions (
    id           uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id      uuid,
    city_name    text NOT NULL,
    city_slug    text,
    search_query text,
    created_at   timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT city_waitlist_subscriptions_pkey PRIMARY KEY (id),
    CONSTRAINT city_waitlist_subscriptions_city_name_len
        CHECK (char_length(city_name) BETWEEN 1 AND 120),
    CONSTRAINT city_waitlist_subscriptions_city_slug_len
        CHECK (city_slug IS NULL OR char_length(city_slug) <= 160),
    CONSTRAINT city_waitlist_subscriptions_query_len
        CHECK (search_query IS NULL OR char_length(search_query) <= 300),
    -- 152-ФЗ erasure: keep the (now-anonymous) demand signal, drop only the user link — the city
    -- still had demand. Mirrors the retail_sales.client_id ON DELETE SET NULL precedent (V66).
    CONSTRAINT city_waitlist_subscriptions_user_fk FOREIGN KEY (user_id)
        REFERENCES public.users (id) ON DELETE SET NULL
);

-- Dedup guard for AUTHENTICATED subscribers: at most one demand row per (user, city, query),
-- case-insensitively, treating a NULL query the same as an empty one. Because it is partial over
-- `user_id IS NOT NULL` and leads with user_id, this index ALSO serves as the FK index for user_id
-- (FK integrity only ever probes non-null user_id) — no separate (user_id) index is added, since it
-- would be a strict prefix of this one (per the repo's "-20 redundant indexes" DB-hardening rule).
--
-- ANONYMOUS rows (user_id IS NULL) are intentionally NOT deduped at the DB level: with no
-- server-side visitor identity, every anonymous "notify me" click is a distinct demand vote.
-- Collapsing them would UNDERCOUNT demand, which defeats the whole purpose of the signal. Accidental
-- double-submits are a minor, acceptable inflation for an ops-only demand gauge; front-end debounce
-- covers the common case, and IP-level rate limiting (RateLimitFilter) is the place to add a
-- flood guard if one is ever needed.
CREATE UNIQUE INDEX uq_city_waitlist_authed
    ON public.city_waitlist_subscriptions (user_id, lower(city_name), lower(coalesce(search_query, '')))
    WHERE user_id IS NOT NULL;

-- Backs the admin demand aggregation (GROUP BY city_name) and any per-city filter.
CREATE INDEX idx_city_waitlist_city_name
    ON public.city_waitlist_subscriptions (city_name);
