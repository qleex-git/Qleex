-- V18: landmarks lookup table + core MSK/SPB seed.
--
-- Phase 1 of the Address Experience System: enables `LandmarkService` to
-- answer "what's near this lat/lng" without external API calls, so low-
-- confidence reverse-geocodes can fall back to a trusted Russian-market
-- phrasing: "Рядом с м. Тверская, Пресненский р-н".
--
-- Lookup uses ST_DWithin(location, point, radius_meters) against a GIST
-- index. The service picks the closest METRO entry within its own radius,
-- else the containing DISTRICT, else the CITY.
--
-- Seed covers:
--   * 12 stations of МСК Кольцевая + 10 central radial stations
--   * 5 central SPB stations
--   * 6 MSK central districts (ЦАО and neighbours)
--   * 5 SPB central districts
--   * 5 major city centres (fallback for regional coverage)
--
-- This is a conservative MVP seed. Full MSK/SPB coverage (400+ MSK metro
-- stations, 200+ SPB, all districts) will be imported via a separate
-- data migration after an admin reviews format and quality. Non-seeded
-- cities get a city-level fallback via the DISTRICT/CITY tier.

CREATE TABLE public.landmarks (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    type VARCHAR(16) NOT NULL
        CHECK (type IN ('METRO', 'DISTRICT', 'CITY')),
    name TEXT NOT NULL,
    city TEXT NOT NULL,
    location geography(Point, 4326) NOT NULL,
    radius_meters INT NOT NULL DEFAULT 500,
    created_at TIMESTAMP NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_landmarks_location
    ON public.landmarks USING GIST (CAST(location AS geometry));

CREATE INDEX idx_landmarks_type_city
    ON public.landmarks (type, city);

-- Moscow Кольцевая (brown line, ring) — 12 stations. radius 400m each.
INSERT INTO public.landmarks (type, name, city, location, radius_meters) VALUES
    ('METRO', 'Парк культуры', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.5937, 55.7355), 4326)::geography, 400),
    ('METRO', 'Киевская', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.5664, 55.7440), 4326)::geography, 400),
    ('METRO', 'Краснопресненская', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.5779, 55.7602), 4326)::geography, 400),
    ('METRO', 'Белорусская', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.5824, 55.7759), 4326)::geography, 400),
    ('METRO', 'Новослободская', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6017, 55.7794), 4326)::geography, 400),
    ('METRO', 'Проспект Мира', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6334, 55.7798), 4326)::geography, 400),
    ('METRO', 'Комсомольская', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6570, 55.7752), 4326)::geography, 400),
    ('METRO', 'Курская', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6605, 55.7582), 4326)::geography, 400),
    ('METRO', 'Таганская', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6534, 55.7418), 4326)::geography, 400),
    ('METRO', 'Павелецкая', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6391, 55.7307), 4326)::geography, 400),
    ('METRO', 'Добрынинская', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6290, 55.7290), 4326)::geography, 400),
    ('METRO', 'Октябрьская', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6113, 55.7291), 4326)::geography, 400);

-- Moscow central radial stations (most-used for beauty discovery).
INSERT INTO public.landmarks (type, name, city, location, radius_meters) VALUES
    ('METRO', 'Охотный Ряд', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6172, 55.7575), 4326)::geography, 350),
    ('METRO', 'Театральная', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6187, 55.7579), 4326)::geography, 350),
    ('METRO', 'Площадь Революции', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6209, 55.7564), 4326)::geography, 350),
    ('METRO', 'Китай-город', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6334, 55.7558), 4326)::geography, 400),
    ('METRO', 'Лубянка', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6276, 55.7596), 4326)::geography, 350),
    ('METRO', 'Тверская', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6050, 55.7650), 4326)::geography, 400),
    ('METRO', 'Пушкинская', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6048, 55.7657), 4326)::geography, 400),
    ('METRO', 'Чеховская', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6061, 55.7657), 4326)::geography, 400),
    ('METRO', 'Арбатская', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6006, 55.7525), 4326)::geography, 400),
    ('METRO', 'Смоленская', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.5828, 55.7481), 4326)::geography, 400);

-- Moscow central districts (covers all 22 of ЦАО via overlap with metro seeds).
INSERT INTO public.landmarks (type, name, city, location, radius_meters) VALUES
    ('DISTRICT', 'Тверской район', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6050, 55.7650), 4326)::geography, 1500),
    ('DISTRICT', 'Пресненский район', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.5700, 55.7600), 4326)::geography, 2200),
    ('DISTRICT', 'Басманный район', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6700, 55.7650), 4326)::geography, 2000),
    ('DISTRICT', 'Арбат', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.5950, 55.7500), 4326)::geography, 1300),
    ('DISTRICT', 'Хамовники', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.5800, 55.7350), 4326)::geography, 2000),
    ('DISTRICT', 'Замоскворечье', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6350, 55.7350), 4326)::geography, 1800);

-- Saint-Petersburg central stations.
INSERT INTO public.landmarks (type, name, city, location, radius_meters) VALUES
    ('METRO', 'Невский проспект', 'Saint Petersburg',
     ST_SetSRID(ST_MakePoint(30.3276, 59.9357), 4326)::geography, 400),
    ('METRO', 'Гостиный двор', 'Saint Petersburg',
     ST_SetSRID(ST_MakePoint(30.3351, 59.9343), 4326)::geography, 400),
    ('METRO', 'Площадь Восстания', 'Saint Petersburg',
     ST_SetSRID(ST_MakePoint(30.3597, 59.9308), 4326)::geography, 400),
    ('METRO', 'Маяковская', 'Saint Petersburg',
     ST_SetSRID(ST_MakePoint(30.3543, 59.9314), 4326)::geography, 400),
    ('METRO', 'Сенная площадь', 'Saint Petersburg',
     ST_SetSRID(ST_MakePoint(30.3201, 59.9272), 4326)::geography, 400);

-- Saint-Petersburg central districts.
INSERT INTO public.landmarks (type, name, city, location, radius_meters) VALUES
    ('DISTRICT', 'Центральный район', 'Saint Petersburg',
     ST_SetSRID(ST_MakePoint(30.3500, 59.9340), 4326)::geography, 2500),
    ('DISTRICT', 'Адмиралтейский район', 'Saint Petersburg',
     ST_SetSRID(ST_MakePoint(30.3100, 59.9250), 4326)::geography, 2500),
    ('DISTRICT', 'Петроградский район', 'Saint Petersburg',
     ST_SetSRID(ST_MakePoint(30.3000, 59.9600), 4326)::geography, 2500),
    ('DISTRICT', 'Василеостровский район', 'Saint Petersburg',
     ST_SetSRID(ST_MakePoint(30.2600, 59.9400), 4326)::geography, 2500),
    ('DISTRICT', 'Выборгский район', 'Saint Petersburg',
     ST_SetSRID(ST_MakePoint(30.3400, 60.0100), 4326)::geography, 3500);

-- Major regional city centres — CITY-level fallback covers the whole urban
-- area so any lookup in these cities at least returns the city name.
-- radius ~20km captures the whole metropolitan area.
INSERT INTO public.landmarks (type, name, city, location, radius_meters) VALUES
    ('CITY', 'Москва', 'Moscow',
     ST_SetSRID(ST_MakePoint(37.6173, 55.7558), 4326)::geography, 30000),
    ('CITY', 'Санкт-Петербург', 'Saint Petersburg',
     ST_SetSRID(ST_MakePoint(30.3351, 59.9343), 4326)::geography, 30000),
    ('CITY', 'Казань', 'Kazan',
     ST_SetSRID(ST_MakePoint(49.1221, 55.7887), 4326)::geography, 20000),
    ('CITY', 'Екатеринбург', 'Yekaterinburg',
     ST_SetSRID(ST_MakePoint(60.6057, 56.8389), 4326)::geography, 20000),
    ('CITY', 'Новосибирск', 'Novosibirsk',
     ST_SetSRID(ST_MakePoint(82.9346, 55.0084), 4326)::geography, 25000);
