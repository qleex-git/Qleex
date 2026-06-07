-- ============================================================================
-- V1__baseline.sql — squashed + hardened schema baseline (replaces V1..V82).
--
-- Generated 2026-06-08: pg_dump of a fresh PostgreSQL 18 + PostGIS 3.6 DB with
-- ALL former migrations V1–V82 applied, then folded in:
--   • index-review fixes — +3 native-geography GIST indexes (radius ST_DWithin,
--     alongside the kept geometry-cast indexes for ST_Intersects bbox);
--     −2 redundant prefix indexes; +notification_email_engagement.user_id idx+FK;
--     booking_number_seq CACHE 50;
--   • hardening — +10 indexes covering every foreign key; search_path pinned on
--     all 4 custom functions (audit hash-chain trigger + canonical_audit_payload
--     + master/salon location triggers).
--
-- Audited clean: every FK indexed, every table has a PK, no SECURITY DEFINER
-- functions, money is BIGINT, timestamps TIMESTAMPTZ. Parity + full test suite
-- (5798) verified. DO NOT edit by hand — generated snapshot. New migrations: V83+.
-- See docs/runbooks/migration-squash.md.
-- ============================================================================
--
-- PostgreSQL database dump
--


-- Dumped from database version 18.1 (Debian 18.1-1.pgdg13+2)
-- Dumped by pg_dump version 18.1 (Debian 18.1-1.pgdg13+2)

SET statement_timeout = 0;
SET lock_timeout = 0;
SET idle_in_transaction_session_timeout = 0;
SET transaction_timeout = 0;
SET client_encoding = 'UTF8';
SET standard_conforming_strings = on;
SET check_function_bodies = false;
SET xmloption = content;
SET client_min_messages = warning;
SET row_security = off;

--
-- Name: btree_gist; Type: EXTENSION; Schema: -; Owner: -
--

CREATE EXTENSION IF NOT EXISTS btree_gist WITH SCHEMA public;


--
-- Name: EXTENSION btree_gist; Type: COMMENT; Schema: -; Owner: -
--

COMMENT ON EXTENSION btree_gist IS 'support for indexing common datatypes in GiST';


--
-- Name: pg_trgm; Type: EXTENSION; Schema: -; Owner: -
--

CREATE EXTENSION IF NOT EXISTS pg_trgm WITH SCHEMA public;


--
-- Name: EXTENSION pg_trgm; Type: COMMENT; Schema: -; Owner: -
--

COMMENT ON EXTENSION pg_trgm IS 'text similarity measurement and index searching based on trigrams';


--
-- Name: pgcrypto; Type: EXTENSION; Schema: -; Owner: -
--

CREATE EXTENSION IF NOT EXISTS pgcrypto WITH SCHEMA public;


--
-- Name: EXTENSION pgcrypto; Type: COMMENT; Schema: -; Owner: -
--

COMMENT ON EXTENSION pgcrypto IS 'cryptographic functions';


--
-- Name: postgis; Type: EXTENSION; Schema: -; Owner: -
--

CREATE EXTENSION IF NOT EXISTS postgis WITH SCHEMA public;


--
-- Name: EXTENSION postgis; Type: COMMENT; Schema: -; Owner: -
--

COMMENT ON EXTENSION postgis IS 'PostGIS geometry and geography spatial types and functions';


--
-- Name: audit_events_hash_chain_fn(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.audit_events_hash_chain_fn() RETURNS trigger
    LANGUAGE plpgsql
    SET search_path TO 'public', 'pg_temp'
    AS $$
DECLARE
  prev_h TEXT;
BEGIN
  PERFORM pg_advisory_xact_lock(9001001::bigint);

  SELECT current_hash INTO prev_h
    FROM audit_events
   ORDER BY seq_num DESC
   LIMIT 1;

  IF prev_h IS NULL THEN
    prev_h := repeat('0', 64);
  END IF;

  NEW.prev_hash := prev_h;
  NEW.current_hash := encode(
    digest(
      canonical_audit_payload(
        NEW.id, NEW.created_at, NEW.actor_id, NEW.action, NEW.metadata, NEW.prev_hash
      ),
      'sha256'
    ),
    'hex'
  );
  RETURN NEW;
END;
$$;


--
-- Name: canonical_audit_payload(uuid, timestamp with time zone, uuid, text, jsonb, text); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.canonical_audit_payload(p_id uuid, p_created_at timestamp with time zone, p_actor_id uuid, p_action text, p_metadata jsonb, p_prev_hash text) RETURNS text
    LANGUAGE sql IMMUTABLE
    SET search_path TO 'public', 'pg_temp'
    AS $$
  SELECT
    COALESCE(p_id::text, '') ||
    COALESCE(to_char(p_created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'), '') ||
    COALESCE(p_actor_id::text, '') ||
    COALESCE(p_action, '') ||
    COALESCE(p_metadata::text, '') ||
    COALESCE(p_prev_hash, '');
$$;


--
-- Name: update_master_location(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.update_master_location() RETURNS trigger
    LANGUAGE plpgsql
    SET search_path TO 'public', 'pg_temp'
    AS $$
BEGIN
  IF NEW.latitude IS NOT NULL AND NEW.longitude IS NOT NULL THEN
    NEW.location := ST_SetSRID(ST_MakePoint(NEW.longitude, NEW.latitude), 4326)::geography;
  ELSE
    NEW.location := NULL;
  END IF;
  RETURN NEW;
END;
$$;


--
-- Name: update_salon_location(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.update_salon_location() RETURNS trigger
    LANGUAGE plpgsql
    SET search_path TO 'public', 'pg_temp'
    AS $$
BEGIN
  IF NEW.latitude IS NOT NULL AND NEW.longitude IS NOT NULL THEN
    NEW.location := ST_SetSRID(ST_MakePoint(NEW.longitude, NEW.latitude), 4326)::geography;
  ELSE
    NEW.location := NULL;
  END IF;
  RETURN NEW;
END;
$$;


SET default_tablespace = '';

SET default_table_access_method = heap;

--
-- Name: alert_incidents; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.alert_incidents (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    indicator_name text NOT NULL,
    severity text NOT NULL,
    current_value bigint NOT NULL,
    threshold bigint NOT NULL,
    policy_version integer DEFAULT 1 NOT NULL,
    started_at timestamp with time zone DEFAULT now() NOT NULL,
    resolved_at timestamp with time zone,
    last_evaluated_at timestamp with time zone DEFAULT now() NOT NULL,
    grace_remaining integer DEFAULT 0 NOT NULL,
    notification_sent_at timestamp with time zone,
    notification_attempts integer DEFAULT 0 NOT NULL,
    recovery_sent_at timestamp with time zone,
    acknowledged_at timestamp with time zone,
    acknowledged_by uuid,
    CONSTRAINT alert_incidents_severity_check CHECK ((severity = ANY (ARRAY['warning'::text, 'critical'::text])))
);


--
-- Name: analytics_events; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.analytics_events (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    event_name text NOT NULL,
    user_id uuid,
    session_id text,
    properties jsonb,
    page_url text,
    referrer text,
    device_type text,
    platform text,
    ip_address text,
    user_agent text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    event_version integer DEFAULT 1 NOT NULL
);


--
-- Name: audit_events; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.audit_events (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    actor_id uuid,
    action text NOT NULL,
    entity_type text,
    entity_id text,
    metadata jsonb,
    ip_address text,
    user_agent text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    reason text,
    request_id text,
    prev_hash text NOT NULL,
    current_hash text NOT NULL,
    seq_num bigint NOT NULL,
    CONSTRAINT audit_events_current_hash_len CHECK (((current_hash IS NULL) OR (length(current_hash) = 64))),
    CONSTRAINT audit_events_prev_hash_len CHECK (((prev_hash IS NULL) OR (length(prev_hash) = 64)))
)
WITH (autovacuum_vacuum_scale_factor='0.05', autovacuum_analyze_scale_factor='0.02');

ALTER TABLE ONLY public.audit_events FORCE ROW LEVEL SECURITY;


--
-- Name: TABLE audit_events; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON TABLE public.audit_events IS '152-ФЗ tamper-evident hash chain (V25). RLS DENY UPDATE/DELETE; FORCE RLS — но PostgreSQL superuser bypasses RLS, проверь rolsuper=false для app-role.';


--
-- Name: audit_events_seq_num_seq; Type: SEQUENCE; Schema: public; Owner: -
--

ALTER TABLE public.audit_events ALTER COLUMN seq_num ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.audit_events_seq_num_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);


--
-- Name: booking_chat_threads; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.booking_chat_threads (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    booking_id uuid NOT NULL,
    status text DEFAULT 'OPEN'::text NOT NULL,
    opened_at timestamp with time zone DEFAULT now() NOT NULL,
    closed_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT booking_chat_threads_status_check CHECK ((status = ANY (ARRAY['OPEN'::text, 'CLOSED'::text])))
);


--
-- Name: booking_intents; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.booking_intents (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    client_id uuid NOT NULL,
    master_id uuid NOT NULL,
    service_id uuid NOT NULL,
    variant_id uuid,
    desired_start timestamp with time zone NOT NULL,
    status text DEFAULT 'ACTIVE'::text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    notified_at timestamp with time zone,
    notification_attempts integer DEFAULT 0 NOT NULL,
    converted_at timestamp with time zone,
    converted_booking_id uuid,
    dismissed_at timestamp with time zone,
    CONSTRAINT booking_intents_status_check CHECK ((status = ANY (ARRAY['ACTIVE'::text, 'NOTIFIED'::text, 'CONVERTED'::text, 'EXPIRED'::text, 'DISMISSED'::text])))
);


--
-- Name: bookings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.bookings (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    client_id uuid NOT NULL,
    master_id uuid NOT NULL,
    service_id uuid NOT NULL,
    starts_at timestamp with time zone NOT NULL,
    ends_at timestamp with time zone NOT NULL,
    status text DEFAULT 'PENDING'::text NOT NULL,
    cancelled_by text,
    cancel_reason text,
    reminder_24h_sent_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    is_late_cancellation boolean DEFAULT false NOT NULL,
    service_price_snapshot_kopecks bigint NOT NULL,
    deposit_percent_snapshot integer NOT NULL,
    payment_mode text DEFAULT 'DEPOSIT_PLUS_CASH'::text NOT NULL,
    arrived_reminder_sent_at timestamp with time zone,
    complete_reminder_sent_at timestamp with time zone,
    auto_completed_at timestamp with time zone,
    promo_code_id uuid,
    discount_amount_kopecks bigint DEFAULT 0 NOT NULL,
    reschedule_count integer DEFAULT 0 NOT NULL,
    completed_at timestamp with time zone,
    recurring_booking_id uuid,
    master_note text,
    client_request character varying(500),
    booking_number bigint NOT NULL,
    aftercare_sent_at timestamp with time zone,
    variant_id uuid,
    variant_name_snapshot text,
    gift_card_id uuid,
    gift_card_amount_kopecks bigint DEFAULT 0 NOT NULL,
    client_package_id uuid,
    salon_master_id uuid,
    arrived_at timestamp with time zone,
    cancelled_at timestamp with time zone,
    no_show_at timestamp with time zone,
    CONSTRAINT bookings_cancelled_by_check CHECK ((cancelled_by = ANY (ARRAY['CLIENT'::text, 'MASTER'::text, 'SYSTEM'::text]))),
    CONSTRAINT bookings_master_note_check CHECK (((master_note IS NULL) OR (char_length(master_note) <= 500))),
    CONSTRAINT bookings_payment_mode_check CHECK ((payment_mode = ANY (ARRAY['FULL_CARD'::text, 'DEPOSIT_PLUS_CASH'::text]))),
    CONSTRAINT bookings_reschedule_count_non_negative CHECK ((reschedule_count >= 0)),
    CONSTRAINT bookings_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'CONFIRMED'::text, 'CANCELLED'::text, 'COMPLETED'::text, 'NO_SHOW'::text, 'CLIENT_ARRIVED'::text]))),
    CONSTRAINT chk_booking_times CHECK ((ends_at > starts_at))
);


--
-- Name: booking_number_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.booking_number_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 50;


--
-- Name: booking_number_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.booking_number_seq OWNED BY public.bookings.booking_number;


--
-- Name: booking_services; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.booking_services (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    booking_id uuid NOT NULL,
    service_id uuid,
    service_name text NOT NULL,
    price_kopecks bigint NOT NULL,
    duration_minutes integer NOT NULL,
    sort_order integer DEFAULT 0 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    variant_id uuid,
    variant_name text,
    CONSTRAINT booking_services_duration_minutes_check CHECK ((duration_minutes > 0)),
    CONSTRAINT booking_services_price_kopecks_check CHECK ((price_kopecks >= 0)),
    CONSTRAINT booking_services_sort_order_check CHECK ((sort_order >= 0))
);


--
-- Name: card_binding_intents; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.card_binding_intents (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    device_id text,
    provider text DEFAULT 'TBANK'::text NOT NULL,
    provider_idempotence_key uuid NOT NULL,
    external_payment_id text,
    status text DEFAULT 'PENDING'::text NOT NULL,
    consent_given_at timestamp with time zone DEFAULT now() NOT NULL,
    consent_ip text,
    consent_user_agent text,
    expires_at timestamp with time zone NOT NULL,
    completed_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT card_binding_intents_provider_check CHECK ((provider = ANY (ARRAY['STUB'::text, 'TBANK'::text]))),
    CONSTRAINT card_binding_intents_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'COMPLETED'::text, 'EXPIRED'::text, 'FAILED'::text])))
);


--
-- Name: chat_messages; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.chat_messages (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    thread_id uuid NOT NULL,
    sender_id uuid NOT NULL,
    client_message_id uuid,
    message_type text DEFAULT 'TEXT'::text NOT NULL,
    message text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT chat_messages_message_check CHECK (((length(message) >= 1) AND (length(message) <= 1000))),
    CONSTRAINT chat_messages_message_type_check CHECK ((message_type = ANY (ARRAY['TEXT'::text, 'SYSTEM'::text])))
);


--
-- Name: chat_read_cursors; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.chat_read_cursors (
    thread_id uuid NOT NULL,
    user_id uuid NOT NULL,
    last_read_at timestamp with time zone NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: client_notes; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.client_notes (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    client_id uuid NOT NULL,
    note text NOT NULL,
    alert text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    birthday date,
    internal_rating smallint,
    referral_source text,
    last_birthday_greeting_year integer,
    formula text,
    formula_updated_at timestamp with time zone,
    CONSTRAINT client_notes_alert_check CHECK (((alert IS NULL) OR (char_length(alert) <= 500))),
    CONSTRAINT client_notes_internal_rating_check CHECK (((internal_rating IS NULL) OR ((internal_rating >= 1) AND (internal_rating <= 5)))),
    CONSTRAINT client_notes_note_check CHECK ((char_length(note) <= 2000)),
    CONSTRAINT client_notes_referral_source_check CHECK (((referral_source IS NULL) OR (char_length(referral_source) <= 100)))
);


--
-- Name: client_packages; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.client_packages (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    client_id uuid NOT NULL,
    package_id uuid NOT NULL,
    master_id uuid NOT NULL,
    service_id uuid NOT NULL,
    sessions_total integer NOT NULL,
    sessions_remaining integer NOT NULL,
    price_kopecks bigint NOT NULL,
    status text DEFAULT 'ACTIVE'::text NOT NULL,
    payment_id uuid,
    purchased_at timestamp with time zone DEFAULT now() NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    completed_at timestamp with time zone,
    CONSTRAINT chk_sessions CHECK ((sessions_remaining <= sessions_total)),
    CONSTRAINT client_packages_sessions_remaining_check CHECK ((sessions_remaining >= 0)),
    CONSTRAINT client_packages_status_check CHECK ((status = ANY (ARRAY['ACTIVE'::text, 'COMPLETED'::text, 'EXPIRED'::text, 'CANCELLED'::text])))
);


--
-- Name: client_tag_assignments; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.client_tag_assignments (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    client_id uuid NOT NULL,
    tag_id uuid NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: consent_audit_log; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.consent_audit_log (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    device_id text NOT NULL,
    user_id uuid,
    action text NOT NULL,
    category text NOT NULL,
    old_decision text,
    new_decision text NOT NULL,
    consent_version integer NOT NULL,
    ip_address text,
    user_agent text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT consent_audit_log_action_check CHECK ((action = ANY (ARRAY['INITIAL'::text, 'UPDATE'::text, 'REVOKE_ALL'::text, 'MERGED_FROM_DEVICE'::text, 'MERGED_USER_WINS'::text]))),
    CONSTRAINT consent_audit_log_category_check CHECK ((category = ANY (ARRAY['FUNCTIONAL'::text, 'ANALYTICS'::text, 'MARKETING'::text]))),
    CONSTRAINT consent_audit_log_new_decision_check CHECK ((new_decision = ANY (ARRAY['UNDECIDED'::text, 'GRANTED'::text, 'DENIED'::text]))),
    CONSTRAINT consent_audit_log_old_decision_check CHECK ((old_decision = ANY (ARRAY['UNDECIDED'::text, 'GRANTED'::text, 'DENIED'::text])))
);


--
-- Name: consent_preferences; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.consent_preferences (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    device_id text NOT NULL,
    user_id uuid,
    functional text DEFAULT 'UNDECIDED'::text NOT NULL,
    analytics text DEFAULT 'UNDECIDED'::text NOT NULL,
    analytics_mode text DEFAULT 'OFF'::text NOT NULL,
    marketing text DEFAULT 'UNDECIDED'::text NOT NULL,
    consent_version integer DEFAULT 0 NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT chk_analytics_mode_consistency CHECK (((analytics = 'GRANTED'::text) OR (analytics_mode = 'OFF'::text))),
    CONSTRAINT consent_preferences_analytics_check CHECK ((analytics = ANY (ARRAY['UNDECIDED'::text, 'GRANTED'::text, 'DENIED'::text]))),
    CONSTRAINT consent_preferences_analytics_mode_check CHECK ((analytics_mode = ANY (ARRAY['OFF'::text, 'REDUCED'::text, 'FULL'::text]))),
    CONSTRAINT consent_preferences_functional_check CHECK ((functional = ANY (ARRAY['UNDECIDED'::text, 'GRANTED'::text, 'DENIED'::text]))),
    CONSTRAINT consent_preferences_marketing_check CHECK ((marketing = ANY (ARRAY['UNDECIDED'::text, 'GRANTED'::text, 'DENIED'::text])))
);


--
-- Name: daily_stats; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.daily_stats (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    stat_date date NOT NULL,
    new_users integer DEFAULT 0 NOT NULL,
    active_users integer DEFAULT 0 NOT NULL,
    users_by_provider jsonb,
    bookings_created integer DEFAULT 0 NOT NULL,
    bookings_confirmed integer DEFAULT 0 NOT NULL,
    bookings_completed integer DEFAULT 0 NOT NULL,
    bookings_cancelled integer DEFAULT 0 NOT NULL,
    bookings_no_show integer DEFAULT 0 NOT NULL,
    avg_lead_time_minutes double precision,
    avg_confirm_minutes double precision,
    active_masters integer DEFAULT 0 NOT NULL,
    new_masters integer DEFAULT 0 NOT NULL,
    funnel_page_view integer DEFAULT 0 NOT NULL,
    funnel_master_viewed integer DEFAULT 0 NOT NULL,
    funnel_booking_started integer DEFAULT 0 NOT NULL,
    funnel_booking_confirmed integer DEFAULT 0 NOT NULL,
    funnel_booking_success integer DEFAULT 0 NOT NULL,
    web_sessions integer DEFAULT 0 NOT NULL,
    telegram_sessions integer DEFAULT 0 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: email_campaign_sends; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.email_campaign_sends (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    campaign_id uuid NOT NULL,
    user_id uuid NOT NULL,
    status text NOT NULL,
    attempt_count bigint DEFAULT 0 NOT NULL,
    last_error text,
    sent_at timestamp with time zone,
    failed_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT email_campaign_sends_attempt_count_check CHECK ((attempt_count >= 0)),
    CONSTRAINT email_campaign_sends_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'SENT'::text, 'SUPPRESSED'::text, 'CONSENT_DENIED'::text, 'FAILED'::text])))
);


--
-- Name: email_campaigns; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.email_campaigns (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    title character varying(200) NOT NULL,
    subject character varying(200) NOT NULL,
    body_html_sanitized text NOT NULL,
    audience_filter jsonb DEFAULT '{}'::jsonb NOT NULL,
    status text NOT NULL,
    scheduled_at timestamp with time zone,
    started_at timestamp with time zone,
    completed_at timestamp with time zone,
    idempotency_key uuid,
    audience_size bigint DEFAULT 0 NOT NULL,
    delivered_count bigint DEFAULT 0 NOT NULL,
    bounce_count bigint DEFAULT 0 NOT NULL,
    complaint_count bigint DEFAULT 0 NOT NULL,
    created_by_user_id uuid,
    created_by_email_snapshot text NOT NULL,
    created_by_role_snapshot text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    approved_by_user_id uuid,
    approved_at timestamp with time zone,
    review_notes text,
    CONSTRAINT email_campaigns_audience_size_check CHECK ((audience_size >= 0)),
    CONSTRAINT email_campaigns_bounce_count_check CHECK ((bounce_count >= 0)),
    CONSTRAINT email_campaigns_complaint_count_check CHECK ((complaint_count >= 0)),
    CONSTRAINT email_campaigns_delivered_count_check CHECK ((delivered_count >= 0)),
    CONSTRAINT email_campaigns_status_check CHECK ((status = ANY (ARRAY['DRAFT'::text, 'SCHEDULED'::text, 'RUNNING'::text, 'PAUSED'::text, 'COMPLETED'::text, 'CANCELLED'::text, 'FAILED'::text])))
);


--
-- Name: email_suppression; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.email_suppression (
    email character varying(254) NOT NULL,
    reason character varying(32) NOT NULL,
    bounce_subtype character varying(64),
    source_message_id character varying(128),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    notes character varying(512),
    CONSTRAINT email_suppression_email_lowercase CHECK (((email)::text = lower((email)::text))),
    CONSTRAINT email_suppression_reason_check CHECK (((reason)::text = ANY (ARRAY[('HARD_BOUNCE'::character varying)::text, ('COMPLAINT'::character varying)::text, ('MANUAL'::character varying)::text])))
);


--
-- Name: favorites; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.favorites (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    master_id uuid NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: gift_card_usages; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.gift_card_usages (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    gift_card_id uuid NOT NULL,
    booking_id uuid NOT NULL,
    amount_kopecks bigint NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: gift_cards; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.gift_cards (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    code text NOT NULL,
    purchaser_id uuid NOT NULL,
    amount_kopecks bigint NOT NULL,
    balance_kopecks bigint NOT NULL,
    status text DEFAULT 'PENDING'::text NOT NULL,
    recipient_email text,
    recipient_phone text,
    recipient_name text,
    message text,
    master_id uuid,
    payment_id uuid,
    purchased_at timestamp with time zone,
    activated_at timestamp with time zone,
    expires_at timestamp with time zone NOT NULL,
    redeemed_by uuid,
    redeemed_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT gift_cards_amount_kopecks_check CHECK (((amount_kopecks >= 100000) AND (amount_kopecks <= 5000000))),
    CONSTRAINT gift_cards_check CHECK (((balance_kopecks >= 0) AND (balance_kopecks <= amount_kopecks))),
    CONSTRAINT gift_cards_message_check CHECK (((message IS NULL) OR (char_length(message) <= 500))),
    CONSTRAINT gift_cards_recipient_name_check CHECK (((recipient_name IS NULL) OR (char_length(recipient_name) <= 100))),
    CONSTRAINT gift_cards_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'ACTIVE'::text, 'PARTIALLY_USED'::text, 'FULLY_USED'::text, 'EXPIRED'::text, 'CANCELLED'::text])))
);


--
-- Name: hourly_booking_stats; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.hourly_booking_stats (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    stat_date date NOT NULL,
    hour_of_day integer NOT NULL,
    bookings_created integer DEFAULT 0 NOT NULL,
    CONSTRAINT hourly_booking_stats_hour_of_day_check CHECK (((hour_of_day >= 0) AND (hour_of_day <= 23)))
);


--
-- Name: inbox_notifications; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.inbox_notifications (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    type text NOT NULL,
    title text NOT NULL,
    body text NOT NULL,
    entity_id uuid,
    entity_type text,
    read_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT inbox_notifications_entity_type_check CHECK ((entity_type = ANY (ARRAY['BOOKING'::text, 'TICKET'::text, 'REVIEW'::text, 'PAYMENT'::text]))),
    CONSTRAINT inbox_notifications_type_check CHECK ((type = ANY (ARRAY['BOOKING_CREATED'::text, 'BOOKING_CONFIRMED'::text, 'BOOKING_CANCELLED'::text, 'BOOKING_COMPLETED'::text, 'BOOKING_NO_SHOW'::text, 'BOOKING_REMINDER_24H'::text, 'BOOKING_REMINDER_1H'::text, 'BOOKING_RESCHEDULED'::text, 'REVIEW_RECEIVED'::text, 'REVIEW_REPLY'::text, 'TIP_RECEIVED'::text, 'TICKET_STATUS_CHANGED'::text, 'TICKET_REPLY'::text, 'SYSTEM'::text, 'BOOKING_CLIENT_ARRIVED'::text, 'AUTO_COMPLETED'::text, 'AUTO_NO_SHOW'::text, 'REMINDER_24H'::text, 'REMINDER_1H'::text, 'REVIEW_CREATED'::text, 'TICKET_REPLY_ADDED'::text, 'TICKET_RESOLVED'::text, 'TICKET_REOPENED'::text])))
);


--
-- Name: intake_forms; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.intake_forms (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    service_id uuid NOT NULL,
    name text NOT NULL,
    questions jsonb NOT NULL,
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT intake_forms_name_check CHECK (((char_length(name) >= 1) AND (char_length(name) <= 100)))
);


--
-- Name: intake_responses; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.intake_responses (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    booking_id uuid NOT NULL,
    form_id uuid NOT NULL,
    questions_snapshot jsonb NOT NULL,
    answers jsonb NOT NULL,
    submitted_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: landmarks; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.landmarks (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    type character varying(16) NOT NULL,
    name text NOT NULL,
    city text NOT NULL,
    location public.geography(Point,4326) NOT NULL,
    radius_meters integer DEFAULT 500 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT landmarks_type_check CHECK (((type)::text = ANY (ARRAY[('METRO'::character varying)::text, ('DISTRICT'::character varying)::text, ('CITY'::character varying)::text])))
);


--
-- Name: COLUMN landmarks.created_at; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.landmarks.created_at IS 'TIMESTAMPTZ since V59. Bare TIMESTAMP in V18 → V23 timezone-naive sweep missed this seed table.';


--
-- Name: legal_documents; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.legal_documents (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    type character varying(32) NOT NULL,
    version integer NOT NULL,
    locale character varying(8) DEFAULT 'ru'::character varying NOT NULL,
    effective_at timestamp with time zone NOT NULL,
    content_hash character varying(64) NOT NULL,
    content_url character varying(255) NOT NULL,
    deprecated_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT legal_documents_type_chk CHECK (((type)::text = ANY (ARRAY[('TERMS'::character varying)::text, ('PRIVACY'::character varying)::text, ('PD_CONSENT'::character varying)::text, ('COOKIE_POLICY'::character varying)::text, ('MASTER_TERMS'::character varying)::text, ('REFUND_POLICY'::character varying)::text, ('AGE_DECLARATION'::character varying)::text, ('RANKING_POLICY'::character varying)::text, ('DISPUTE_PROCEDURE'::character varying)::text]))),
    CONSTRAINT legal_documents_version_chk CHECK ((version >= 1))
);


--
-- Name: TABLE legal_documents; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON TABLE public.legal_documents IS 'Versioned legal document registry. New version = INSERT with version+1 + UPDATE prev.deprecated_at. content_hash detects post-acceptance tampering.';


--
-- Name: COLUMN legal_documents.content_hash; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.legal_documents.content_hash IS 'sha256 of the rendered document text. Seed value `initial-1` is replaced when the
     real document text is published. Used for post-acceptance tampering detection.';


--
-- Name: magic_link_tokens; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.magic_link_tokens (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    identifier text NOT NULL,
    account_context text NOT NULL,
    token_hash text NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    consumed_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    request_ip_prefix text,
    request_user_agent_short text,
    CONSTRAINT magic_link_tokens_account_context_check CHECK ((account_context = ANY (ARRAY['CLIENT'::text, 'MASTER'::text])))
);


--
-- Name: master_payout_settings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.master_payout_settings (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    method text DEFAULT 'CARD'::text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    inn text,
    phone text,
    card_number_encrypted text,
    bank_account_encrypted text,
    bik text,
    is_self_employed boolean DEFAULT false NOT NULL,
    verification_status text DEFAULT 'UNVERIFIED'::text NOT NULL,
    verified_at timestamp with time zone,
    verification_error text,
    CONSTRAINT chk_payout_method CHECK ((method = ANY (ARRAY['CARD'::text, 'BANK_ACCOUNT'::text, 'SBP'::text]))),
    CONSTRAINT master_payout_settings_verification_status_check CHECK ((verification_status = ANY (ARRAY['UNVERIFIED'::text, 'PENDING_REVIEW'::text, 'VERIFIED'::text, 'REJECTED'::text])))
);


--
-- Name: master_portfolio_photos; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.master_portfolio_photos (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    url text NOT NULL,
    sort_order integer DEFAULT 0 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    storage_key text,
    thumbnail_url text,
    medium_url text,
    moderation_status text DEFAULT 'APPROVED'::text NOT NULL,
    service_id uuid,
    CONSTRAINT chk_portfolio_moderation_status CHECK ((moderation_status = ANY (ARRAY['PENDING'::text, 'APPROVED'::text, 'REJECTED'::text])))
);


--
-- Name: master_profiles; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.master_profiles (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    display_name text NOT NULL,
    avatar_url text,
    bio text,
    city text NOT NULL,
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    cancellation_window_hours integer DEFAULT 24 NOT NULL,
    timezone text DEFAULT 'Europe/Moscow'::text NOT NULL,
    platform_fee_percent numeric(5,2) DEFAULT 5.00 NOT NULL,
    salon_id uuid,
    is_featured boolean DEFAULT false NOT NULL,
    slug text,
    slug_changed_at timestamp with time zone,
    profile_completeness_percent smallint DEFAULT 0 NOT NULL,
    buffer_minutes integer DEFAULT 0 NOT NULL,
    vacation_start date,
    vacation_end date,
    favorites_count integer DEFAULT 0 NOT NULL,
    address text,
    latitude double precision,
    longitude double precision,
    location public.geography(Point,4326),
    geo_source text,
    geo_updated_at timestamp with time zone,
    social_instagram character varying(100),
    social_tiktok character varying(100),
    min_advance_minutes integer DEFAULT 120 NOT NULL,
    max_advance_days integer DEFAULT 90 NOT NULL,
    avg_response_minutes double precision,
    confirm_count integer DEFAULT 0 NOT NULL,
    last_active_at timestamp with time zone,
    city_id text,
    profile_type text DEFAULT 'INDIVIDUAL'::text NOT NULL,
    deletion_requested_at timestamp with time zone,
    deletion_finalized_at timestamp with time zone,
    deletion_previously_active boolean,
    deletion_last_restored_at timestamp with time zone,
    deactivated_by_salon boolean DEFAULT false NOT NULL,
    precision_level character varying(16) DEFAULT 'EXACT'::character varying NOT NULL,
    short_address text,
    access_notes jsonb,
    landmark text,
    confidence double precision,
    fee_promotion_ends_at timestamp with time zone,
    fee_promotion_t7_sent_at timestamp with time zone,
    version bigint DEFAULT 0 NOT NULL,
    avg_rating numeric(3,2),
    review_count integer DEFAULT 0 NOT NULL,
    tax_status character varying(16) DEFAULT 'NOT_SET'::character varying NOT NULL,
    inn character varying(12),
    inn_verified_at timestamp with time zone,
    tax_status_declared_at timestamp with time zone,
    inn_verify_attempts integer DEFAULT 0 NOT NULL,
    inn_verify_last_error text,
    inn_verify_next_attempt_at timestamp with time zone,
    inn_verified_via character varying(32),
    fns_bind_status character varying(16) DEFAULT 'NOT_BOUND'::character varying NOT NULL,
    fns_bound_at timestamp with time zone,
    fns_revoked_at timestamp with time zone,
    fns_granted_permissions jsonb,
    fns_last_verified_at timestamp with time zone,
    fns_request_id character varying(64),
    fns_bind_intent_at timestamp with time zone,
    CONSTRAINT chk_buffer_minutes CHECK (((buffer_minutes >= 0) AND (buffer_minutes <= 120))),
    CONSTRAINT chk_platform_fee_percent CHECK (((platform_fee_percent >= (0)::numeric) AND (platform_fee_percent <= (100)::numeric))),
    CONSTRAINT chk_profile_type CHECK ((profile_type = ANY (ARRAY['INDIVIDUAL'::text, 'SALON_OWNER'::text]))),
    CONSTRAINT chk_vacation_range CHECK ((((vacation_start IS NULL) AND (vacation_end IS NULL)) OR ((vacation_start IS NOT NULL) AND (vacation_end IS NOT NULL) AND (vacation_end >= vacation_start)))),
    CONSTRAINT master_profiles_confidence_check CHECK (((confidence IS NULL) OR ((confidence >= (0)::double precision) AND (confidence <= (1)::double precision)))),
    CONSTRAINT master_profiles_coords_paired CHECK (((latitude IS NULL) = (longitude IS NULL))),
    CONSTRAINT master_profiles_fns_bind_status_check CHECK (((fns_bind_status)::text = ANY (ARRAY[('NOT_BOUND'::character varying)::text, ('PENDING'::character varying)::text, ('BOUND'::character varying)::text, ('REVOKED'::character varying)::text, ('FAILED'::character varying)::text]))),
    CONSTRAINT master_profiles_geo_source_check CHECK ((geo_source = ANY (ARRAY['MANUAL'::text, 'BROWSER'::text, 'GEOCODER'::text, 'IMPORT'::text]))),
    CONSTRAINT master_profiles_max_advance_days_check CHECK (((max_advance_days >= 1) AND (max_advance_days <= 365))),
    CONSTRAINT master_profiles_min_advance_minutes_check CHECK (((min_advance_minutes >= 0) AND (min_advance_minutes <= 10080))),
    CONSTRAINT master_profiles_precision_level_check CHECK (((precision_level)::text = ANY (ARRAY[('EXACT'::character varying)::text, ('GENERALIZED'::character varying)::text, ('AREA'::character varying)::text, ('NONE'::character varying)::text]))),
    CONSTRAINT master_profiles_tax_status_check CHECK (((tax_status)::text = ANY (ARRAY[('NOT_SET'::character varying)::text, ('NPD'::character varying)::text, ('IP'::character varying)::text, ('OOO'::character varying)::text])))
);


--
-- Name: COLUMN master_profiles.fee_promotion_ends_at; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.master_profiles.fee_promotion_ends_at IS 'Per-master 0%-commission promo deadline. While now() < this timestamp the effective platform fee is 0% regardless of platform_fee_percent. NULL = no active promo (either Founding lifetime where platform_fee_percent is also 0, or the 90-day promo has been cleared by admin).';


--
-- Name: COLUMN master_profiles.fee_promotion_t7_sent_at; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.master_profiles.fee_promotion_t7_sent_at IS 'Idempotency timestamp for the T-7 promo expiry notification. Set when FeePromotionExpiryScheduler dispatches the "ends in a week" reminder; the cron skips rows where this is non-null. Cleared when the admin sets a new fee_promotion_ends_at via PATCH /admin/.../fee-promotion so the next promo gets its own reminder.';


--
-- Name: COLUMN master_profiles.version; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.master_profiles.version IS 'Optimistic-locking counter managed by JPA @Version. Hibernate increments on every UPDATE; concurrent writers see a mismatch and the second commit fails fast with ObjectOptimisticLockingFailureException → HTTP 409.';


--
-- Name: COLUMN master_profiles.tax_status; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.master_profiles.tax_status IS 'Tax status declared by master at signup. NOT_SET — wizard not completed.';


--
-- Name: COLUMN master_profiles.inn; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.master_profiles.inn IS '10-digit ИНН for ООО, 12-digit ИНН for физ.лицо/ИП. Self-declared; verified via DaData later.';


--
-- Name: COLUMN master_profiles.inn_verified_at; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.master_profiles.inn_verified_at IS 'Timestamp of last successful ИНН verification (DaData / FНС). NULL = not yet verified.';


--
-- Name: COLUMN master_profiles.tax_status_declared_at; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.master_profiles.tax_status_declared_at IS 'When master declared their tax status. Once set, change requires admin approval.';


--
-- Name: COLUMN master_profiles.inn_verify_attempts; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.master_profiles.inn_verify_attempts IS 'Number of ИНН verification attempts. Increments on each scheduled probe; capped at 10 before manual review.';


--
-- Name: COLUMN master_profiles.inn_verified_via; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.master_profiles.inn_verified_via IS 'Provider that confirmed the ИНН: FNS_NPD (statusnpd.nalog.ru), DADATA (suggestions.dadata.ru), MANUAL_BY_ADMIN (admin override), SELF_DECLARED (default — un-verified).';


--
-- Name: COLUMN master_profiles.fns_bind_status; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.master_profiles.fns_bind_status IS 'Master FNS НПД partner-binding status. NOT_BOUND = no intent yet. PENDING = master initiated bind (request awaiting confirmation in «Мой налог»). BOUND = active partner, can issue чеки. REVOKED = master pulled the rug. FAILED = FNS rejected the request.';


--
-- Name: COLUMN master_profiles.fns_granted_permissions; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.master_profiles.fns_granted_permissions IS 'JSONB array of permission codes granted by master. Example: ["INCOME_REGISTRATION","CANCEL_INCOME","INCOME_LIST"]. Re-fetched daily.';


--
-- Name: master_schedule_exceptions; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.master_schedule_exceptions (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    exception_date date NOT NULL,
    type text NOT NULL,
    start_time time without time zone,
    end_time time without time zone,
    note text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT chk_custom_hours CHECK (((type = 'DAY_OFF'::text) OR ((start_time IS NOT NULL) AND (end_time IS NOT NULL) AND (end_time > start_time)))),
    CONSTRAINT chk_day_off_no_times CHECK (((type <> 'DAY_OFF'::text) OR ((start_time IS NULL) AND (end_time IS NULL)))),
    CONSTRAINT master_schedule_exceptions_type_check CHECK ((type = ANY (ARRAY['DAY_OFF'::text, 'CUSTOM_HOURS'::text])))
);


--
-- Name: master_schedules; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.master_schedules (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    day_of_week text NOT NULL,
    start_time time without time zone NOT NULL,
    end_time time without time zone NOT NULL,
    CONSTRAINT chk_schedule_times CHECK ((end_time > start_time)),
    CONSTRAINT master_schedules_day_of_week_check CHECK ((day_of_week = ANY (ARRAY['MONDAY'::text, 'TUESDAY'::text, 'WEDNESDAY'::text, 'THURSDAY'::text, 'FRIDAY'::text, 'SATURDAY'::text, 'SUNDAY'::text])))
);


--
-- Name: master_services; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.master_services (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    name text NOT NULL,
    price_kopecks bigint NOT NULL,
    duration_minutes integer NOT NULL,
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    category text,
    description character varying(500),
    sort_order integer DEFAULT 0 NOT NULL,
    auto_confirm boolean DEFAULT false NOT NULL,
    aftercare_text text,
    CONSTRAINT master_services_aftercare_text_check CHECK (((aftercare_text IS NULL) OR (char_length(aftercare_text) <= 1000))),
    CONSTRAINT master_services_category_check CHECK ((category = ANY (ARRAY['HAIR'::text, 'NAILS'::text, 'MAKEUP'::text, 'BROWS_LASHES'::text, 'MASSAGE'::text, 'SKINCARE'::text, 'HAIR_REMOVAL'::text, 'OTHER'::text]))),
    CONSTRAINT master_services_duration_minutes_check CHECK ((duration_minutes > 0)),
    CONSTRAINT master_services_price_kopecks_check CHECK ((price_kopecks >= 0))
);


--
-- Name: master_slug_history; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.master_slug_history (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    slug text NOT NULL,
    replaced_by text,
    active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: master_tags; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.master_tags (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    name text NOT NULL,
    color text,
    sort_order integer DEFAULT 0 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT master_tags_color_check CHECK (((color IS NULL) OR (color ~ '^#[0-9a-fA-F]{6}$'::text))),
    CONSTRAINT master_tags_name_check CHECK ((char_length(name) <= 30))
);


--
-- Name: master_time_blocks; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.master_time_blocks (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    starts_at timestamp with time zone NOT NULL,
    ends_at timestamp with time zone NOT NULL,
    reason text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT chk_time_block_max_duration CHECK (((ends_at - starts_at) <= '24:00:00'::interval)),
    CONSTRAINT chk_time_block_range CHECK ((ends_at > starts_at)),
    CONSTRAINT master_time_blocks_reason_check CHECK (((reason IS NULL) OR (char_length(reason) <= 100)))
);


--
-- Name: notification_category_opt_outs; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.notification_category_opt_outs (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    category text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT notification_category_opt_outs_category_check CHECK ((category = ANY (ARRAY['REBOOK_REMINDERS'::text, 'DAILY_SUMMARY'::text, 'BIRTHDAY_MESSAGES'::text, 'AFTERCARE_TIPS'::text, 'ABANDONED_BOOKING'::text, 'PROMO_CAMPAIGNS'::text])))
);


--
-- Name: notification_deliveries; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.notification_deliveries (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    outbox_event_id uuid,
    user_id uuid NOT NULL,
    channel text NOT NULL,
    event_type text NOT NULL,
    recipient text NOT NULL,
    status text DEFAULT 'PENDING'::text NOT NULL,
    failure_class text,
    error_message text,
    provider_message_id text,
    attempts integer DEFAULT 0 NOT NULL,
    max_attempts integer DEFAULT 5 NOT NULL,
    next_retry_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    sent_at timestamp with time zone,
    failed_at timestamp with time zone,
    subject character varying(512),
    html_body text,
    plain_body text,
    text_body text,
    campaign_id uuid,
    campaign_send_id uuid,
    CONSTRAINT notification_deliveries_channel_check CHECK ((channel = ANY (ARRAY['EMAIL'::text, 'SMS'::text, 'PUSH'::text]))),
    CONSTRAINT notification_deliveries_failure_class_check CHECK ((failure_class = ANY (ARRAY['TRANSIENT'::text, 'PERMANENT'::text, 'INVALID_RECIPIENT'::text, 'RATE_LIMITED'::text]))),
    CONSTRAINT notification_deliveries_source_link_check CHECK (((outbox_event_id IS NOT NULL) OR (campaign_id IS NOT NULL))),
    CONSTRAINT notification_deliveries_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'SENT'::text, 'FAILED'::text, 'SKIPPED'::text])))
);


--
-- Name: COLUMN notification_deliveries.subject; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.notification_deliveries.subject IS 'Email subject persisted at first-attempt time so retries can replay (F47).';


--
-- Name: COLUMN notification_deliveries.html_body; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.notification_deliveries.html_body IS 'Email HTML body persisted at first-attempt time so retries can replay (F47).';


--
-- Name: COLUMN notification_deliveries.plain_body; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.notification_deliveries.plain_body IS 'Email plain-text alternative persisted at first-attempt time (F47).';


--
-- Name: COLUMN notification_deliveries.text_body; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.notification_deliveries.text_body IS 'SMS text persisted at first-attempt time so retries can replay (F47). Avoids the SQL keyword `text` to keep the column reference unambiguous in tooling.';


--
-- Name: notification_email_engagement; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.notification_email_engagement (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    delivery_id uuid NOT NULL,
    provider_message_id character varying(128) NOT NULL,
    user_id uuid NOT NULL,
    template character varying(64) NOT NULL,
    locale character varying(8) NOT NULL,
    action character varying(20) NOT NULL,
    user_agent_short character varying(120),
    country_code character varying(2),
    occurred_at timestamp with time zone NOT NULL,
    received_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT notification_email_engagement_action_chk CHECK (((action)::text = ANY (ARRAY[('OPEN'::character varying)::text, ('CLICK'::character varying)::text, ('DELIVERY'::character varying)::text])))
);


--
-- Name: TABLE notification_email_engagement; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON TABLE public.notification_email_engagement IS 'Postbox engagement webhook log. Open + Click + Delivery events. Populated only when user has ANALYTICS consent at webhook time. 90-day retention.';


--
-- Name: COLUMN notification_email_engagement.user_agent_short; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.notification_email_engagement.user_agent_short IS 'Truncated UA string (first 120 chars). NEVER full IP — only IP-derived country_code per legal-full-plan.md retention rule.';


--
-- Name: notification_email_webhook_dedup; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.notification_email_webhook_dedup (
    event_key character varying(256) NOT NULL,
    provider_message_id character varying(128) NOT NULL,
    event_type character varying(40) NOT NULL,
    occurred_at timestamp with time zone NOT NULL,
    received_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    cleanup_after timestamp with time zone NOT NULL
);


--
-- Name: TABLE notification_email_webhook_dedup; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON TABLE public.notification_email_webhook_dedup IS 'Idempotency log for Postbox webhook events. event_key = "{provider_message_id}:{event_type}:{occurred_at}". 7-day TTL via cleanup_after.';


--
-- Name: otp_codes; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.otp_codes (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    identifier text NOT NULL,
    type text NOT NULL,
    code_hash text NOT NULL,
    attempts integer DEFAULT 0 NOT NULL,
    max_attempts integer DEFAULT 5 NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    verified_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    fallback_sent boolean DEFAULT false NOT NULL,
    CONSTRAINT otp_codes_type_check CHECK ((type = ANY (ARRAY['PHONE'::text, 'EMAIL'::text, 'TELEGRAM_LOGIN'::text, 'EMAIL_STAFF'::text, 'EMAIL_ADD'::text, 'EMAIL_CHANGE'::text, 'PHONE_ADD'::text, 'PHONE_CHANGE'::text])))
);


--
-- Name: outbox_events; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.outbox_events (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    aggregate_type text NOT NULL,
    aggregate_id uuid NOT NULL,
    event_type text NOT NULL,
    payload jsonb NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    processed_at timestamp with time zone,
    retry_count integer DEFAULT 0 NOT NULL,
    last_failed_at timestamp with time zone,
    dead_lettered_at timestamp with time zone,
    last_error character varying(512)
);


--
-- Name: COLUMN outbox_events.retry_count; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.outbox_events.retry_count IS 'Number of failed handler attempts. Reset to 0 only on successful processing.';


--
-- Name: COLUMN outbox_events.dead_lettered_at; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.outbox_events.dead_lettered_at IS 'Set when retry_count reaches OutboxEvent.DEAD_LETTER_THRESHOLD. Excluded from findUnprocessedForUpdate.';


--
-- Name: outbox_handler_runs; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.outbox_handler_runs (
    outbox_event_id uuid NOT NULL,
    handler_name text NOT NULL,
    processed_at timestamp with time zone,
    attempts integer DEFAULT 0 NOT NULL,
    last_error text,
    last_attempted_at timestamp with time zone
);


--
-- Name: TABLE outbox_handler_runs; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON TABLE public.outbox_handler_runs IS 'Wave 2c per-handler dedup. One row per (outbox_event_id, handler_name). processed_at IS NOT NULL means the handler succeeded; on replay the handler short-circuits. NULL processed_at + attempts > 0 = handler failed and will be retried on the next OutboxProcessingService tick.';


--
-- Name: payment_reconfirmation_intents; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.payment_reconfirmation_intents (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    booking_id uuid NOT NULL,
    saved_payment_method_id uuid,
    device_id text,
    provider_idempotence_key uuid CONSTRAINT payment_reconfirmation_intent_provider_idempotence_key_not_null NOT NULL,
    status text DEFAULT 'PENDING'::text NOT NULL,
    provider_flow_type text DEFAULT 'REDIRECT'::text NOT NULL,
    payment_id uuid,
    expires_at timestamp with time zone NOT NULL,
    completed_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT payment_reconfirmation_intents_provider_flow_type_check CHECK ((provider_flow_type = ANY (ARRAY['REDIRECT'::text, 'WIDGET'::text, 'MOBILE_SDK'::text]))),
    CONSTRAINT payment_reconfirmation_intents_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'COMPLETED'::text, 'EXPIRED'::text, 'FAILED'::text])))
);


--
-- Name: payments; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.payments (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    booking_id uuid NOT NULL,
    amount_kopecks bigint NOT NULL,
    status text DEFAULT 'PENDING'::text NOT NULL,
    provider text DEFAULT 'STUB'::text NOT NULL,
    external_id text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    platform_fee_kopecks bigint DEFAULT 0 NOT NULL,
    master_payout_kopecks bigint DEFAULT 0 NOT NULL,
    role text DEFAULT 'DEPOSIT'::text NOT NULL,
    idempotency_key uuid,
    confirmation_url text,
    platform_fee_percent_snapshot numeric(5,2) DEFAULT 0 NOT NULL,
    saved_payment_method_id uuid,
    save_payment_method_requested boolean DEFAULT false NOT NULL,
    device_id text,
    reconfirmation_intent_id uuid,
    capture_mode text,
    deposit_amount_kopecks bigint,
    hold_expires_at timestamp with time zone,
    capture_idempotency_key uuid,
    cancel_idempotency_key uuid,
    captured_amount_kopecks bigint,
    provider_raw_status text,
    provider_last_error_code text,
    provider_payment_id text,
    captured_at timestamp with time zone,
    CONSTRAINT payments_capture_mode_check CHECK (((capture_mode = ANY (ARRAY['IMMEDIATE'::text, 'TWO_STAGE'::text])) OR (capture_mode IS NULL))),
    CONSTRAINT payments_provider_check CHECK ((provider = ANY (ARRAY['STUB'::text, 'TBANK'::text]))),
    CONSTRAINT payments_role_check CHECK ((role = ANY (ARRAY['DEPOSIT'::text, 'REMAINING'::text, 'TIP'::text]))),
    CONSTRAINT payments_status_check CHECK ((status = ANY (ARRAY['CREATING'::text, 'PENDING'::text, 'AUTHORIZED'::text, 'CAPTURED'::text, 'REFUNDED'::text, 'FAILED'::text, 'CANCELED'::text])))
);


--
-- Name: payouts; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.payouts (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    payment_id uuid NOT NULL,
    master_id uuid NOT NULL,
    master_user_id uuid NOT NULL,
    gross_amount_kopecks bigint NOT NULL,
    platform_fee_kopecks bigint NOT NULL,
    net_amount_kopecks bigint NOT NULL,
    status text DEFAULT 'PENDING'::text NOT NULL,
    available_at timestamp with time zone NOT NULL,
    scheduled_at timestamp with time zone,
    processed_at timestamp with time zone,
    provider text DEFAULT 'STUB'::text NOT NULL,
    provider_payout_id text,
    provider_operation_key text,
    provider_flow_type text DEFAULT 'BANK_TRANSFER'::text NOT NULL,
    provider_batch_id text,
    provider_correlation_id text,
    attempt_no integer DEFAULT 1 NOT NULL,
    error_message text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT payouts_provider_check CHECK ((provider = ANY (ARRAY['STUB'::text, 'TBANK'::text]))),
    CONSTRAINT payouts_provider_flow_type_check CHECK ((provider_flow_type = ANY (ARRAY['BANK_TRANSFER'::text, 'SELF_EMPLOYED_REGISTRY'::text]))),
    CONSTRAINT payouts_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'PROCESSING'::text, 'SUCCEEDED'::text, 'FAILED'::text, 'CANCELLED'::text])))
);


--
-- Name: pending_email_changes; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.pending_email_changes (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    old_email text NOT NULL,
    new_email text NOT NULL,
    revert_token_hash text NOT NULL,
    old_email_alert_sent_at timestamp with time zone NOT NULL,
    revert_expires_at timestamp with time zone NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    finalized_at timestamp with time zone,
    reverted_at timestamp with time zone,
    revoked_at timestamp with time zone,
    CONSTRAINT pending_email_changes_emails_nonblank CHECK (((length(TRIM(BOTH FROM old_email)) > 0) AND (length(TRIM(BOTH FROM new_email)) > 0))),
    CONSTRAINT pending_email_changes_terminal_xor CHECK ((((
CASE
    WHEN (finalized_at IS NOT NULL) THEN 1
    ELSE 0
END +
CASE
    WHEN (reverted_at IS NOT NULL) THEN 1
    ELSE 0
END) +
CASE
    WHEN (revoked_at IS NOT NULL) THEN 1
    ELSE 0
END) <= 1)),
    CONSTRAINT pending_email_changes_window_positive CHECK ((revert_expires_at > old_email_alert_sent_at))
);


--
-- Name: TABLE pending_email_changes; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON TABLE public.pending_email_changes IS 'In-flight email-change operations + 24h revert window per user. See docs/plans/email-system.md §1.6.';


--
-- Name: pending_phone_changes; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.pending_phone_changes (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    old_phone text NOT NULL,
    new_phone text NOT NULL,
    revert_token_hash text NOT NULL,
    old_phone_alert_sent_at timestamp with time zone NOT NULL,
    revert_expires_at timestamp with time zone NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    finalized_at timestamp with time zone,
    reverted_at timestamp with time zone,
    revoked_at timestamp with time zone,
    CONSTRAINT pending_phone_changes_phones_format CHECK (((old_phone ~ '^\+[1-9][0-9]{6,14}$'::text) AND (new_phone ~ '^\+[1-9][0-9]{6,14}$'::text))),
    CONSTRAINT pending_phone_changes_terminal_xor CHECK ((((
CASE
    WHEN (finalized_at IS NOT NULL) THEN 1
    ELSE 0
END +
CASE
    WHEN (reverted_at IS NOT NULL) THEN 1
    ELSE 0
END) +
CASE
    WHEN (revoked_at IS NOT NULL) THEN 1
    ELSE 0
END) <= 1)),
    CONSTRAINT pending_phone_changes_window_positive CHECK ((revert_expires_at > old_phone_alert_sent_at))
);


--
-- Name: TABLE pending_phone_changes; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON TABLE public.pending_phone_changes IS 'In-flight phone-change operations + 24h revert window per user. See plan snazzy-swinging-river.md Stage 3.';


--
-- Name: promo_codes; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.promo_codes (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    code text NOT NULL,
    type text NOT NULL,
    discount_type text NOT NULL,
    discount_value bigint NOT NULL,
    discount_cap_kopecks bigint,
    min_order_kopecks bigint DEFAULT 100000 NOT NULL,
    max_uses_total integer,
    max_uses_per_user integer DEFAULT 1 NOT NULL,
    status text DEFAULT 'ACTIVE'::text NOT NULL,
    owner_user_id uuid,
    valid_from timestamp with time zone DEFAULT now() NOT NULL,
    valid_until timestamp with time zone,
    description text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT chk_discount_value_positive CHECK ((discount_value > 0)),
    CONSTRAINT chk_max_per_user_positive CHECK ((max_uses_per_user > 0)),
    CONSTRAINT chk_max_uses_positive CHECK (((max_uses_total IS NULL) OR (max_uses_total > 0))),
    CONSTRAINT chk_min_order_nonneg CHECK ((min_order_kopecks >= 0)),
    CONSTRAINT chk_percent_range CHECK (((discount_type <> 'PERCENT'::text) OR ((discount_value >= 1) AND (discount_value <= 100)))),
    CONSTRAINT chk_promo_code_format CHECK ((code ~ '^[A-Z0-9_-]{3,32}$'::text)),
    CONSTRAINT chk_valid_window CHECK (((valid_until IS NULL) OR (valid_until > valid_from))),
    CONSTRAINT promo_codes_discount_type_check CHECK ((discount_type = ANY (ARRAY['PERCENT'::text, 'FIXED'::text]))),
    CONSTRAINT promo_codes_status_check CHECK ((status = ANY (ARRAY['ACTIVE'::text, 'DISABLED'::text, 'EXPIRED'::text]))),
    CONSTRAINT promo_codes_type_check CHECK ((type = ANY (ARRAY['REFERRAL_FRIEND'::text, 'REFERRAL_REWARD'::text, 'PARTNER_PROMO'::text, 'MARKETING'::text])))
);


--
-- Name: promo_usages; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.promo_usages (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    promo_code_id uuid NOT NULL,
    user_id uuid NOT NULL,
    booking_id uuid NOT NULL,
    discount_kopecks bigint NOT NULL,
    status text DEFAULT 'APPLIED'::text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT promo_usages_discount_kopecks_check CHECK ((discount_kopecks > 0)),
    CONSTRAINT promo_usages_status_check CHECK ((status = ANY (ARRAY['APPLIED'::text, 'RETURNED'::text, 'CONSUMED'::text])))
);


--
-- Name: push_delivery_attempts; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.push_delivery_attempts (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    delivery_id uuid NOT NULL,
    push_endpoint_id uuid NOT NULL,
    status text NOT NULL,
    provider_status integer,
    failure_class text,
    error_message text,
    attempted_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT push_delivery_attempts_failure_class_check CHECK ((failure_class = ANY (ARRAY['TRANSIENT'::text, 'PERMANENT'::text, 'INVALID_RECIPIENT'::text, 'RATE_LIMITED'::text]))),
    CONSTRAINT push_delivery_attempts_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'SENT'::text, 'FAILED'::text])))
);


--
-- Name: push_endpoints; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.push_endpoints (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    platform text NOT NULL,
    provider text NOT NULL,
    endpoint text NOT NULL,
    p256dh text,
    auth_secret text,
    user_agent text,
    device_label text,
    status text DEFAULT 'ACTIVE'::text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    last_seen_at timestamp with time zone,
    last_success_at timestamp with time zone,
    last_failure_at timestamp with time zone,
    failure_count integer DEFAULT 0 NOT NULL,
    CONSTRAINT push_endpoints_platform_check CHECK ((platform = ANY (ARRAY['WEB'::text, 'IOS'::text, 'ANDROID'::text]))),
    CONSTRAINT push_endpoints_provider_check CHECK ((provider = ANY (ARRAY['WEB_PUSH'::text, 'APNS'::text, 'FCM'::text]))),
    CONSTRAINT push_endpoints_status_check CHECK ((status = ANY (ARRAY['ACTIVE'::text, 'EXPIRED'::text, 'REVOKED'::text, 'FAILED'::text])))
);


--
-- Name: recurring_bookings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.recurring_bookings (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    client_id uuid NOT NULL,
    master_id uuid NOT NULL,
    service_id uuid NOT NULL,
    interval_weeks integer NOT NULL,
    day_of_week text NOT NULL,
    preferred_time time without time zone NOT NULL,
    master_timezone text NOT NULL,
    status text DEFAULT 'ACTIVE'::text NOT NULL,
    ends_on date,
    next_occurrence_date date NOT NULL,
    last_generated_date date,
    consecutive_skips integer DEFAULT 0 NOT NULL,
    cancellation_reason text,
    cancelled_by text,
    cancelled_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT recurring_bookings_cancellation_reason_check CHECK ((cancellation_reason = ANY (ARRAY['CLIENT_REQUEST'::text, 'MASTER_REQUEST'::text, 'MASTER_INACTIVE'::text, 'SERVICE_INACTIVE'::text, 'NO_SHOW_POLICY'::text, 'NATURAL_EXPIRY'::text, 'UNGENERATABLE'::text, 'SCHEDULE_CHANGED'::text]))),
    CONSTRAINT recurring_bookings_cancelled_by_check CHECK ((cancelled_by = ANY (ARRAY['CLIENT'::text, 'MASTER'::text, 'SYSTEM'::text]))),
    CONSTRAINT recurring_bookings_day_of_week_check CHECK ((day_of_week = ANY (ARRAY['MONDAY'::text, 'TUESDAY'::text, 'WEDNESDAY'::text, 'THURSDAY'::text, 'FRIDAY'::text, 'SATURDAY'::text, 'SUNDAY'::text]))),
    CONSTRAINT recurring_bookings_interval_weeks_check CHECK (((interval_weeks >= 1) AND (interval_weeks <= 4))),
    CONSTRAINT recurring_bookings_status_check CHECK ((status = ANY (ARRAY['ACTIVE'::text, 'CANCELLED'::text])))
);


--
-- Name: refresh_tokens; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.refresh_tokens (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    token_hash text NOT NULL,
    device_id text,
    expires_at timestamp with time zone NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    session_id uuid NOT NULL,
    last_used_at timestamp with time zone,
    user_agent_short character varying(160),
    ip_prefix character varying(48)
);


--
-- Name: COLUMN refresh_tokens.session_id; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.refresh_tokens.session_id IS 'Stable per-session UUID. Encoded as JWT `sid` claim. Used for isCurrent + per-session revoke.';


--
-- Name: COLUMN refresh_tokens.last_used_at; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.refresh_tokens.last_used_at IS 'Bumped at refresh-rotation only (throttled). NEVER updated per authenticated request.';


--
-- Name: COLUMN refresh_tokens.user_agent_short; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.refresh_tokens.user_agent_short IS 'First 160 chars of User-Agent header. Truncated for compactness + privacy.';


--
-- Name: COLUMN refresh_tokens.ip_prefix; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.refresh_tokens.ip_prefix IS 'IP /24 (IPv4) or /48 (IPv6) — never full IP. 152-ФЗ ст.5 data-minimisation.';


--
-- Name: refunds; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.refunds (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    payment_id uuid NOT NULL,
    amount_kopecks bigint NOT NULL,
    provider_refund_id text,
    idempotency_key uuid NOT NULL,
    status text DEFAULT 'PENDING'::text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    requested_amount_kopecks bigint,
    provider_operation_key text,
    provider_observed_status text,
    attempt_no integer DEFAULT 1 NOT NULL,
    resolved_at timestamp with time zone,
    CONSTRAINT refunds_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'SUCCEEDED'::text, 'FAILED'::text])))
);


--
-- Name: registration_pending_tokens; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.registration_pending_tokens (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    token_hash character(64) NOT NULL,
    provider character varying(32) NOT NULL,
    provider_user_id character varying(254) NOT NULL,
    account_context character varying(16) NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    consumed_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: retention_reminders; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.retention_reminders (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    client_id uuid NOT NULL,
    master_id uuid NOT NULL,
    service_id uuid,
    trigger_type text NOT NULL,
    status text DEFAULT 'QUEUED'::text NOT NULL,
    overdue_days integer NOT NULL,
    predicted_next_visit_at date,
    next_slot_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    dispatched_at timestamp with time zone,
    converted_booking_id uuid,
    converted_at timestamp with time zone,
    CONSTRAINT retention_reminders_status_check CHECK ((status = ANY (ARRAY['QUEUED'::text, 'DISPATCHED'::text, 'FAILED'::text, 'SKIPPED'::text]))),
    CONSTRAINT retention_reminders_trigger_type_check CHECK ((trigger_type = 'SMART_REBOOK'::text))
);


--
-- Name: review_photos; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.review_photos (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    review_id uuid NOT NULL,
    photo_url text NOT NULL,
    storage_key text NOT NULL,
    sort_order integer DEFAULT 0 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: reviews; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.reviews (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    booking_id uuid NOT NULL,
    client_id uuid NOT NULL,
    master_id uuid NOT NULL,
    rating smallint NOT NULL,
    text text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    master_reply text,
    master_reply_at timestamp with time zone,
    master_reply_edited_at timestamp with time zone,
    moderation_status text DEFAULT 'APPROVED'::text NOT NULL,
    moderation_reason text,
    moderated_by uuid,
    moderated_at timestamp with time zone,
    CONSTRAINT chk_review_reply CHECK (((master_reply IS NULL) = (master_reply_at IS NULL))),
    CONSTRAINT reviews_moderation_status_check CHECK ((moderation_status = ANY (ARRAY['APPROVED'::text, 'REJECTED'::text, 'PENDING_REVIEW'::text]))),
    CONSTRAINT reviews_rating_check CHECK (((rating >= 1) AND (rating <= 5)))
);


--
-- Name: salon_master_schedule_exceptions; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.salon_master_schedule_exceptions (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    salon_master_id uuid NOT NULL,
    exception_date date NOT NULL,
    type text NOT NULL,
    start_time time without time zone,
    end_time time without time zone,
    note text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT chk_smse_custom CHECK (((type <> 'CUSTOM_HOURS'::text) OR ((start_time IS NOT NULL) AND (end_time IS NOT NULL) AND (end_time > start_time)))),
    CONSTRAINT chk_smse_dayoff CHECK (((type <> 'DAY_OFF'::text) OR ((start_time IS NULL) AND (end_time IS NULL)))),
    CONSTRAINT chk_smse_type CHECK ((type = ANY (ARRAY['DAY_OFF'::text, 'CUSTOM_HOURS'::text])))
);


--
-- Name: salon_master_schedules; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.salon_master_schedules (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    salon_master_id uuid NOT NULL,
    day_of_week text NOT NULL,
    start_time time without time zone NOT NULL,
    end_time time without time zone NOT NULL,
    CONSTRAINT salon_master_schedules_day_of_week_check CHECK ((day_of_week = ANY (ARRAY['MONDAY'::text, 'TUESDAY'::text, 'WEDNESDAY'::text, 'THURSDAY'::text, 'FRIDAY'::text, 'SATURDAY'::text, 'SUNDAY'::text])))
);


--
-- Name: salon_master_services; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.salon_master_services (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    salon_master_id uuid NOT NULL,
    sort_order integer DEFAULT 0 NOT NULL,
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    salon_service_id uuid NOT NULL,
    price_kopecks_override bigint,
    duration_minutes_override integer,
    master_service_id uuid,
    CONSTRAINT salon_master_services_sort_order_check CHECK ((sort_order >= 0))
);


--
-- Name: salon_master_time_blocks; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.salon_master_time_blocks (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    salon_master_id uuid NOT NULL,
    starts_at timestamp with time zone NOT NULL,
    ends_at timestamp with time zone NOT NULL,
    reason text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT chk_smtb_max_duration CHECK (((ends_at - starts_at) <= '24:00:00'::interval)),
    CONSTRAINT chk_smtb_range CHECK ((ends_at > starts_at))
);


--
-- Name: salon_masters; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.salon_masters (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    salon_id uuid NOT NULL,
    display_name text NOT NULL,
    avatar_url text,
    bio text,
    sort_order integer DEFAULT 0 NOT NULL,
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    buffer_minutes integer DEFAULT 0 NOT NULL,
    vacation_start date,
    vacation_end date,
    CONSTRAINT chk_sm_buffer CHECK (((buffer_minutes >= 0) AND (buffer_minutes <= 120))),
    CONSTRAINT chk_sm_vacation CHECK ((((vacation_start IS NULL) AND (vacation_end IS NULL)) OR ((vacation_start IS NOT NULL) AND (vacation_end IS NOT NULL) AND (vacation_end >= vacation_start))))
);


--
-- Name: salon_services; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.salon_services (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    salon_id uuid NOT NULL,
    name text NOT NULL,
    price_kopecks bigint NOT NULL,
    duration_minutes integer DEFAULT 60 NOT NULL,
    category text,
    description text,
    auto_confirm boolean DEFAULT false NOT NULL,
    aftercare_text text,
    sort_order integer DEFAULT 0 NOT NULL,
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT salon_services_category_check CHECK (((category IS NULL) OR (category = ANY (ARRAY['HAIR'::text, 'NAILS'::text, 'MAKEUP'::text, 'BROWS_LASHES'::text, 'MASSAGE'::text, 'SKINCARE'::text, 'HAIR_REMOVAL'::text, 'OTHER'::text])))),
    CONSTRAINT salon_services_duration_minutes_check CHECK ((duration_minutes > 0)),
    CONSTRAINT salon_services_price_kopecks_check CHECK ((price_kopecks >= 0))
);


--
-- Name: salons; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.salons (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    name text NOT NULL,
    owner_id uuid NOT NULL,
    logo_url text,
    primary_color text DEFAULT '#000000'::text,
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    description text,
    deletion_requested_at timestamp with time zone,
    deletion_finalized_at timestamp with time zone,
    deletion_previously_active boolean,
    deletion_last_restored_at timestamp with time zone,
    address text,
    short_address text,
    city text,
    latitude double precision,
    longitude double precision,
    location public.geography(Point,4326),
    precision_level character varying(16) DEFAULT 'EXACT'::character varying NOT NULL,
    geo_source character varying(16),
    geo_updated_at timestamp with time zone,
    access_notes jsonb,
    landmark text,
    confidence double precision,
    CONSTRAINT salons_confidence_check CHECK (((confidence IS NULL) OR ((confidence >= (0)::double precision) AND (confidence <= (1)::double precision)))),
    CONSTRAINT salons_coords_paired CHECK (((latitude IS NULL) = (longitude IS NULL))),
    CONSTRAINT salons_precision_level_check CHECK (((precision_level)::text = ANY (ARRAY[('EXACT'::character varying)::text, ('GENERALIZED'::character varying)::text, ('AREA'::character varying)::text, ('NONE'::character varying)::text])))
);


--
-- Name: saved_payment_methods; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.saved_payment_methods (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    provider text DEFAULT 'TBANK'::text NOT NULL,
    provider_payment_method_id text NOT NULL,
    payment_method_type text DEFAULT 'BANK_CARD'::text NOT NULL,
    status text DEFAULT 'PENDING_BINDING'::text NOT NULL,
    deactivation_reason text,
    usage_type text DEFAULT 'CIT_ONLY'::text NOT NULL,
    binding_source text DEFAULT 'PAYMENT'::text NOT NULL,
    card_type text,
    card_last4 text,
    card_expiry_month integer,
    card_expiry_year integer,
    is_default boolean DEFAULT false NOT NULL,
    consent_given_at timestamp with time zone,
    consent_source text,
    consent_ip text,
    consent_user_agent text,
    activated_at timestamp with time zone,
    deactivated_at timestamp with time zone,
    last_used_at timestamp with time zone,
    last_autopay_attempt_at timestamp with time zone,
    last_autopay_failure_reason text,
    device_id_at_binding text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT chk_active_consent CHECK (((status <> 'ACTIVE'::text) OR (consent_given_at IS NOT NULL))),
    CONSTRAINT saved_payment_methods_binding_source_check CHECK ((binding_source = ANY (ARRAY['PAYMENT'::text, 'ZERO_AMOUNT_BIND'::text]))),
    CONSTRAINT saved_payment_methods_consent_source_check CHECK (((consent_source IS NULL) OR (consent_source = ANY (ARRAY['CHECKOUT_SAVE'::text, 'PROFILE_BIND'::text])))),
    CONSTRAINT saved_payment_methods_deactivation_reason_check CHECK (((deactivation_reason IS NULL) OR (deactivation_reason = ANY (ARRAY['USER_REQUEST'::text, 'ACCOUNT_DELETION'::text, 'PROVIDER_PERMISSION_REVOKED'::text, 'PROVIDER_METHOD_RESTRICTED'::text, 'PROVIDER_FRAUD_SUSPECTED'::text, 'PROVIDER_COUNTRY_FORBIDDEN'::text, 'CARD_EXPIRED'::text, 'REPEATED_PROVIDER_FAILURES'::text, 'ADMIN_ACTION'::text])))),
    CONSTRAINT saved_payment_methods_payment_method_type_check CHECK ((payment_method_type = 'BANK_CARD'::text)),
    CONSTRAINT saved_payment_methods_provider_check CHECK ((provider = ANY (ARRAY['STUB'::text, 'TBANK'::text]))),
    CONSTRAINT saved_payment_methods_status_check CHECK ((status = ANY (ARRAY['PENDING_BINDING'::text, 'ACTIVE'::text, 'DEACTIVATED'::text, 'REVOKED'::text, 'EXPIRED'::text]))),
    CONSTRAINT saved_payment_methods_usage_type_check CHECK ((usage_type = ANY (ARRAY['CIT_ONLY'::text, 'MIT_ALLOWED'::text])))
);


--
-- Name: service_packages; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.service_packages (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    service_id uuid NOT NULL,
    name text NOT NULL,
    description text,
    sessions_total integer NOT NULL,
    price_kopecks bigint NOT NULL,
    valid_days integer NOT NULL,
    is_active boolean DEFAULT true NOT NULL,
    sort_order integer DEFAULT 0 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT service_packages_description_check CHECK (((description IS NULL) OR (char_length(description) <= 500))),
    CONSTRAINT service_packages_name_check CHECK (((char_length(name) >= 1) AND (char_length(name) <= 100))),
    CONSTRAINT service_packages_price_kopecks_check CHECK ((price_kopecks > 0)),
    CONSTRAINT service_packages_sessions_total_check CHECK (((sessions_total >= 2) AND (sessions_total <= 50))),
    CONSTRAINT service_packages_valid_days_check CHECK (((valid_days >= 7) AND (valid_days <= 365)))
);


--
-- Name: service_variants; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.service_variants (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    service_id uuid NOT NULL,
    name text NOT NULL,
    price_kopecks bigint NOT NULL,
    duration_minutes integer NOT NULL,
    sort_order integer DEFAULT 0 NOT NULL,
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT service_variants_duration_minutes_check CHECK (((duration_minutes > 0) AND (duration_minutes <= 480))),
    CONSTRAINT service_variants_name_check CHECK (((char_length(name) >= 1) AND (char_length(name) <= 100))),
    CONSTRAINT service_variants_price_kopecks_check CHECK ((price_kopecks > 0))
);


--
-- Name: staff_invite_tokens; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.staff_invite_tokens (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    identifier text NOT NULL,
    target_role text NOT NULL,
    token_hash text NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    consumed_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT staff_invite_tokens_target_role_check CHECK ((target_role = ANY (ARRAY['ADMIN'::text, 'SUPPORT'::text])))
);


--
-- Name: staff_recovery_codes; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.staff_recovery_codes (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    code_hash text NOT NULL,
    used_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: staff_role_grant_requests; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.staff_role_grant_requests (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    target_user_id uuid NOT NULL,
    requested_role text NOT NULL,
    requested_by_user_id uuid NOT NULL,
    approved_by_user_id uuid,
    status text DEFAULT 'PENDING'::text NOT NULL,
    reason text NOT NULL,
    resolution_notes text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    resolved_at timestamp with time zone,
    CONSTRAINT srgr_requested_role_check CHECK ((requested_role = ANY (ARRAY['ADMIN'::text, 'SUPER_ADMIN'::text, 'FINANCE'::text]))),
    CONSTRAINT srgr_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'APPROVED'::text, 'REJECTED'::text, 'EXPIRED'::text])))
);


--
-- Name: support_tickets; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.support_tickets (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    author_id uuid NOT NULL,
    booking_id uuid,
    type text NOT NULL,
    status text DEFAULT 'OPEN'::text NOT NULL,
    category text DEFAULT 'OTHER'::text NOT NULL,
    severity text DEFAULT 'STANDARD'::text NOT NULL,
    source text DEFAULT 'DIRECT'::text NOT NULL,
    subject text,
    reply_count integer DEFAULT 0 NOT NULL,
    last_reply_at timestamp with time zone,
    last_reply_preview text,
    last_reply_by_role text,
    has_unread_staff_reply boolean DEFAULT false NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    first_reply_at timestamp with time zone,
    resolved_at timestamp with time zone,
    assigned_to uuid,
    CONSTRAINT support_tickets_category_check CHECK ((category = ANY (ARRAY['PAYMENT'::text, 'NO_SHOW'::text, 'QUALITY'::text, 'LATENESS'::text, 'TECHNICAL'::text, 'SAFETY'::text, 'ACCOUNT'::text, 'OTHER'::text]))),
    CONSTRAINT support_tickets_severity_check CHECK ((severity = ANY (ARRAY['STANDARD'::text, 'URGENT'::text, 'SAFETY'::text]))),
    CONSTRAINT support_tickets_source_check CHECK ((source = ANY (ARRAY['BOOKING_DETAIL'::text, 'PROFILE'::text, 'DIRECT'::text]))),
    CONSTRAINT support_tickets_status_check CHECK ((status = ANY (ARRAY['OPEN'::text, 'IN_PROGRESS'::text, 'RESOLVED'::text, 'CLOSED'::text]))),
    CONSTRAINT support_tickets_type_check CHECK ((type = ANY (ARRAY['COMPLAINT'::text, 'GENERAL'::text])))
);


--
-- Name: team_chat_messages; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.team_chat_messages (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    thread_id uuid NOT NULL,
    sender_id uuid,
    sender_name text NOT NULL,
    sender_role text DEFAULT 'MASTER'::text NOT NULL,
    message text NOT NULL,
    booking_ref_id uuid,
    is_quick_action boolean DEFAULT false NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT chk_team_chat_messages_sender_role CHECK ((sender_role = ANY (ARRAY['MASTER'::text, 'SALON_OWNER'::text])))
);


--
-- Name: COLUMN team_chat_messages.sender_id; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.team_chat_messages.sender_id IS 'FK to users(id), ON DELETE SET NULL since V59. Nullable to allow 152-ФЗ erasure to land without blocking on chat-message history.';


--
-- Name: team_chat_reads; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.team_chat_reads (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    thread_id uuid NOT NULL,
    last_read_message_id uuid,
    last_read_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: team_chat_threads; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.team_chat_threads (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    salon_id uuid NOT NULL,
    status text DEFAULT 'OPEN'::text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT chk_team_chat_threads_status CHECK ((status = ANY (ARRAY['OPEN'::text, 'CLOSED'::text])))
);


--
-- Name: telegram_link_tokens; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.telegram_link_tokens (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    token text NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    used_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    bot_context text DEFAULT 'CLIENT'::text NOT NULL,
    CONSTRAINT telegram_link_tokens_bot_context_check CHECK ((bot_context = ANY (ARRAY['CLIENT'::text, 'MASTER'::text])))
);


--
-- Name: telegram_login_sessions; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.telegram_login_sessions (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    session_token text NOT NULL,
    telegram_user_id bigint,
    telegram_chat_id bigint,
    status text DEFAULT 'PENDING'::text NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    bot_context text DEFAULT 'CLIENT'::text NOT NULL,
    CONSTRAINT telegram_login_sessions_bot_context_check CHECK ((bot_context = ANY (ARRAY['CLIENT'::text, 'MASTER'::text]))),
    CONSTRAINT telegram_login_sessions_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'CODE_SENT'::text, 'VERIFIED'::text, 'EXPIRED'::text])))
);


--
-- Name: ticket_replies; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.ticket_replies (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    ticket_id uuid NOT NULL,
    author_id uuid NOT NULL,
    message text NOT NULL,
    is_internal boolean DEFAULT false NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: trusted_devices; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.trusted_devices (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    device_id text NOT NULL,
    platform text DEFAULT 'WEB'::text NOT NULL,
    device_name text,
    trust_status text DEFAULT 'PENDING'::text NOT NULL,
    trusted_at timestamp with time zone,
    trust_expires_at timestamp with time zone,
    first_seen_at timestamp with time zone DEFAULT now() NOT NULL,
    last_seen_at timestamp with time zone DEFAULT now() NOT NULL,
    last_ip_hash text,
    last_ua_hash text,
    fingerprint_hash text,
    revoked_reason text,
    risk_score integer DEFAULT 0 NOT NULL,
    consecutive_failures integer DEFAULT 0 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT trusted_devices_platform_check CHECK ((platform = ANY (ARRAY['WEB'::text, 'ANDROID'::text, 'IOS'::text, 'TMA'::text]))),
    CONSTRAINT trusted_devices_revoked_reason_check CHECK (((revoked_reason IS NULL) OR (revoked_reason = ANY (ARRAY['EXPIRED'::text, 'USER_REQUEST'::text, 'ACCOUNT_DELETION'::text, 'FINGERPRINT_DRIFT'::text, 'CONSECUTIVE_FAILURES'::text, 'ADMIN_ACTION'::text])))),
    CONSTRAINT trusted_devices_trust_status_check CHECK ((trust_status = ANY (ARRAY['PENDING'::text, 'TRUSTED'::text, 'REVOKED'::text])))
);


--
-- Name: user_auth_identities; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.user_auth_identities (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    provider text NOT NULL,
    provider_user_id text NOT NULL,
    verified boolean DEFAULT false NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    account_context text DEFAULT 'CLIENT'::text NOT NULL,
    CONSTRAINT user_auth_identities_account_context_check CHECK ((account_context = ANY (ARRAY['CLIENT'::text, 'MASTER'::text]))),
    CONSTRAINT user_auth_identities_provider_check CHECK ((provider = ANY (ARRAY['PHONE'::text, 'EMAIL'::text, 'TELEGRAM'::text, 'GOOGLE'::text, 'APPLE'::text])))
);


--
-- Name: user_legal_acceptances; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.user_legal_acceptances (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    document_id uuid NOT NULL,
    document_version integer NOT NULL,
    accepted_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    ip_address character varying(64),
    user_agent character varying(512),
    request_id character varying(64),
    withdrawn_at timestamp with time zone,
    withdrawal_reason character varying(500),
    acceptance_mode character varying(16) DEFAULT 'CLICK'::character varying NOT NULL,
    CONSTRAINT chk_user_legal_acceptances_mode CHECK (((acceptance_mode)::text = ANY (ARRAY[('CLICK'::character varying)::text, ('BROWSE'::character varying)::text]))),
    CONSTRAINT user_legal_acceptances_version_chk CHECK ((document_version >= 1))
);


--
-- Name: TABLE user_legal_acceptances; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON TABLE public.user_legal_acceptances IS 'Immutable per-user legal-document acceptance log. Withdrawal sets withdrawn_at; row is never deleted.';


--
-- Name: COLUMN user_legal_acceptances.acceptance_mode; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.user_legal_acceptances.acceptance_mode IS 'CLICK = user ticked an explicit checkbox before submit. BROWSE = user
     clicked submit with disclosure microcopy referencing the document
     (civil-law oferta acceptance). PD_CONSENT / AGE_DECLARATION / marketing
     MUST be CLICK per 156-ФЗ; T&C/Privacy may be BROWSE.';


--
-- Name: user_notification_preferences; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.user_notification_preferences (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    channel text NOT NULL,
    enabled boolean DEFAULT false NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT user_notification_preferences_channel_check CHECK ((channel = ANY (ARRAY['EMAIL'::text, 'SMS'::text, 'PUSH'::text])))
);


--
-- Name: user_notification_settings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.user_notification_settings (
    user_id uuid NOT NULL,
    quiet_hours_start time without time zone,
    quiet_hours_end time without time zone,
    quiet_hours_tz text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT user_notification_settings_quiet_hours_atomic_chk CHECK ((((quiet_hours_start IS NULL) AND (quiet_hours_end IS NULL) AND (quiet_hours_tz IS NULL)) OR ((quiet_hours_start IS NOT NULL) AND (quiet_hours_end IS NOT NULL) AND (quiet_hours_tz IS NOT NULL)))),
    CONSTRAINT user_notification_settings_quiet_hours_tz_length_chk CHECK (((quiet_hours_tz IS NULL) OR (char_length(quiet_hours_tz) <= 64)))
);


--
-- Name: user_saved_addresses; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.user_saved_addresses (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    label character varying(16) NOT NULL,
    title text,
    address text NOT NULL,
    short_address text,
    latitude double precision NOT NULL,
    longitude double precision NOT NULL,
    precision_level character varying(16) DEFAULT 'EXACT'::character varying NOT NULL,
    geo_source character varying(16),
    access_notes jsonb,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    landmark text,
    confidence double precision,
    CONSTRAINT user_saved_addresses_confidence_check CHECK (((confidence IS NULL) OR ((confidence >= (0)::double precision) AND (confidence <= (1)::double precision)))),
    CONSTRAINT user_saved_addresses_coords_paired CHECK (((latitude IS NOT NULL) = (longitude IS NOT NULL))),
    CONSTRAINT user_saved_addresses_label_check CHECK (((label)::text = ANY (ARRAY[('HOME'::character varying)::text, ('WORK'::character varying)::text, ('OTHER'::character varying)::text]))),
    CONSTRAINT user_saved_addresses_precision_level_check CHECK (((precision_level)::text = ANY (ARRAY[('EXACT'::character varying)::text, ('GENERALIZED'::character varying)::text, ('AREA'::character varying)::text, ('NONE'::character varying)::text])))
);


--
-- Name: users; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.users (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    role text NOT NULL,
    status text DEFAULT 'ACTIVE'::text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    name text,
    account_context text DEFAULT 'CLIENT'::text NOT NULL,
    telegram_client_chat_id bigint,
    telegram_master_chat_id bigint,
    deletion_requested_at timestamp with time zone,
    deletion_finalized_at timestamp with time zone,
    deletion_previous_status text,
    deletion_last_restored_at timestamp with time zone,
    last_data_export_at timestamp with time zone,
    last_earnings_export_at timestamp with time zone,
    avatar_url text,
    password_hash text,
    failed_login_attempts integer DEFAULT 0 NOT NULL,
    locked_until timestamp with time zone,
    password_changed_at timestamp with time zone,
    preferred_language character varying(2) DEFAULT 'RU'::character varying NOT NULL,
    gender character varying(16) DEFAULT 'NOT_SPECIFIED'::character varying NOT NULL,
    birth_date date,
    age_declared_at timestamp with time zone,
    ui_state jsonb DEFAULT '{}'::jsonb NOT NULL,
    must_change_password boolean DEFAULT false NOT NULL,
    must_reenroll_mfa boolean DEFAULT false NOT NULL,
    role_expires_at timestamp with time zone,
    role_expiry_warned_at timestamp with time zone,
    last_login_geoname_id bigint,
    last_login_at timestamp with time zone,
    role_expiry_warn_stage integer DEFAULT 0 NOT NULL,
    telegram_phone_verified_at timestamp with time zone,
    CONSTRAINT chk_user_role CHECK ((role = ANY (ARRAY['CLIENT'::text, 'MASTER'::text, 'ADMIN'::text, 'SUPPORT'::text, 'SUPER_ADMIN'::text, 'FINANCE'::text]))),
    CONSTRAINT chk_user_status CHECK ((status = ANY (ARRAY['ACTIVE'::text, 'SUSPENDED'::text, 'BANNED'::text, 'PENDING_DELETION'::text, 'DELETED'::text]))),
    CONSTRAINT users_account_context_check CHECK ((account_context = ANY (ARRAY['CLIENT'::text, 'MASTER'::text]))),
    CONSTRAINT users_gender_chk CHECK (((gender)::text = ANY (ARRAY[('NOT_SPECIFIED'::character varying)::text, ('MALE'::character varying)::text, ('FEMALE'::character varying)::text]))),
    CONSTRAINT users_preferred_language_chk CHECK (((preferred_language)::text = ANY (ARRAY[('RU'::character varying)::text, ('EN'::character varying)::text])))
);


--
-- Name: COLUMN users.preferred_language; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.users.preferred_language IS 'ISO 639-1 language code (uppercase) — drives EmailTemplateRenderer locale + Thymeleaf MessageSource lookups. Mirrors com.qleex.users.enums.Language.';


--
-- Name: COLUMN users.gender; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.users.gender IS 'Self-declared gender for service personalization. NOT_SPECIFIED is the privacy-respecting default. Editable from /settings/profile.';


--
-- Name: COLUMN users.birth_date; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.users.birth_date IS 'Optional self-declared date of birth. Validated ≥18 years at signup, ≥14 years on profile edits. NOT a binding age proof — see age_declared_at for the legally-binding declaration.';


--
-- Name: COLUMN users.age_declared_at; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.users.age_declared_at IS 'Timestamp of the binding 18+ self-declaration recorded at registration via the AGE_DECLARATION legal-document acceptance flow. IMMUTABLE post-set — enforced by application code.';


--
-- Name: COLUMN users.ui_state; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.users.ui_state IS 'Per-account UI state: dismissals, preferences. Allowlist-bounded by UiStateValidator
   (server). Unknown keys rejected at API. Total doc size capped at 4KB. Read into
   UserDto.uiState and exposed via GET /api/v1/app/me + PATCH /api/v1/app/me/ui-state.';


--
-- Name: visit_photos; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.visit_photos (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    booking_id uuid NOT NULL,
    master_id uuid NOT NULL,
    client_id uuid NOT NULL,
    type text NOT NULL,
    status text DEFAULT 'PENDING'::text NOT NULL,
    photo_url text,
    storage_key text NOT NULL,
    sort_order integer DEFAULT 0 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT visit_photos_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'READY'::text]))),
    CONSTRAINT visit_photos_type_check CHECK ((type = ANY (ARRAY['BEFORE'::text, 'AFTER'::text])))
);


--
-- Name: waitlist_entries; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.waitlist_entries (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    client_id uuid NOT NULL,
    master_id uuid NOT NULL,
    service_id uuid NOT NULL,
    desired_date date NOT NULL,
    desired_time_from time without time zone,
    desired_time_to time without time zone,
    status text DEFAULT 'ACTIVE'::text NOT NULL,
    offered_at timestamp with time zone,
    offer_expires_at timestamp with time zone,
    booked_at timestamp with time zone,
    cancelled_at timestamp with time zone,
    converted_booking_id uuid,
    expires_at timestamp with time zone NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    version bigint DEFAULT 0 NOT NULL,
    CONSTRAINT waitlist_entries_status_check CHECK ((status = ANY (ARRAY['ACTIVE'::text, 'OFFERED'::text, 'BOOKED'::text, 'EXPIRED'::text, 'CANCELLED'::text])))
);


--
-- Name: webauthn_credentials; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.webauthn_credentials (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    credential_id text NOT NULL,
    public_key_cose bytea NOT NULL,
    sign_count bigint DEFAULT 0 NOT NULL,
    transports text,
    aaguid text,
    label text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    last_used_at timestamp with time zone
);


--
-- Name: webhook_events; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.webhook_events (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    source text NOT NULL,
    external_id text,
    event_type text NOT NULL,
    payload jsonb NOT NULL,
    received_at timestamp with time zone DEFAULT now() NOT NULL,
    processed_at timestamp with time zone,
    error text,
    attempts integer DEFAULT 0 NOT NULL,
    next_retry_at timestamp with time zone,
    CONSTRAINT webhook_events_source_check CHECK ((source = ANY (ARRAY['TBANK'::text])))
);


--
-- Name: bookings booking_number; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.bookings ALTER COLUMN booking_number SET DEFAULT nextval('public.booking_number_seq'::regclass);


--
-- Data for Name: alert_incidents; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: analytics_events; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: audit_events; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.audit_events OVERRIDING SYSTEM VALUE VALUES ('95a0397d-0ee9-40f1-8bc9-c7753830fe91', NULL, 'AUDIT_HASH_CHAIN_INITIALIZED', NULL, NULL, '{"method": "sha256", "migration": "V25", "genesis_hash": "0000000000000000000000000000000000000000000000000000000000000000"}', NULL, NULL, '2026-06-07 19:25:15.807277+00', NULL, NULL, '0000000000000000000000000000000000000000000000000000000000000000', '4987e9840416d03022f56ead0180ad0b9e1a3b0ce8a84f64c150380cadf11926', 1);
INSERT INTO public.audit_events OVERRIDING SYSTEM VALUE VALUES ('ccd60dd7-50c7-4465-a783-2b4ea5f57510', NULL, 'AUDIT_HASH_CHAIN_SEQ_NUM_INTRODUCED', NULL, NULL, '{"fix": "UUID tie-breaking at sub-microsecond inserts", "migration": "V26", "autovacuum_scale_factor": 0.05, "autoanalyze_scale_factor": 0.02}', NULL, NULL, '2026-06-07 19:25:15.826277+00', NULL, NULL, '4987e9840416d03022f56ead0180ad0b9e1a3b0ce8a84f64c150380cadf11926', '77944ffbc3e2943291e7ddf1e420e1fefbd0a7bf164dc330abd6e87776714491', 2);
INSERT INTO public.audit_events OVERRIDING SYSTEM VALUE VALUES ('39818d2e-5431-44cf-bb35-2340c3d13eb3', NULL, 'SCHEMA_AUDIT_FIXES_APPLIED', NULL, NULL, '{"migration": "V27", "findings_deferred": {"H3": "salon_master_id race — fixed in BookingService.kt code, not SQL", "H4": "V1 squash baseline still shows INTEGER for money — DR/staging trap; needs comment block in V1", "H5": "V26 IDENTITY across cluster failover — needs cluster-aware lock service (Phase 3 HA)", "L4": "BookingServiceItem.variant_id raw UUID vs @ManyToOne — minor inconsistency", "L7": "alert_incidents.acknowledged_by FK unindexed — small table", "M3": "outbox/webhook need application-side SKIP LOCKED — design-level", "M5": "payments/saved_payment_methods/payouts no RLS — ops/I27 scope", "M6": "V26 DESC unique index — documentation only", "M11": "booking_services UNIQUE non-DEFERRABLE — defer until BookingLifecycleCommandService is reviewed", "M8/M9": "V15/V16 TIMESTAMP→TIMESTAMPTZ already fixed in V23; V1 squash drift"}, "pass1_findings_closed": ["C1", "C2", "H1", "H2", "M1", "M2", "M4"], "pass2_findings_closed": ["C3", "C4", "H6", "H7", "H8", "H9", "H10", "H11", "M7", "M10"]}', NULL, NULL, '2026-06-07 19:25:15.847152+00', NULL, NULL, '77944ffbc3e2943291e7ddf1e420e1fefbd0a7bf164dc330abd6e87776714491', 'beb17e2ece2d13d91ccad64fd2523855a4017729fac7f66423057e49d0c1f0df', 3);
INSERT INTO public.audit_events OVERRIDING SYSTEM VALUE VALUES ('41b8244e-9499-4be0-9cb9-ae26636b5cb3', NULL, 'SCHEMA_AUDIT_REMAINING_DEFERRALS_CLOSED', NULL, NULL, '{"migration": "V28", "still_deferred": {"I27_role_split": "multi-DB-role architecture — ops scope", "Phase3_HA_lock": "cluster-aware lock service — Phase 3", "L4_jpa_refactor": "BookingServiceItem variantId @ManyToOne — minor"}, "sql_findings_closed": ["M5", "M11", "L7"], "code_findings_closed": ["M3"], "docs_findings_closed": ["H4", "H5", "M6", "M8", "M9"]}', NULL, NULL, '2026-06-07 19:25:15.8632+00', NULL, NULL, 'beb17e2ece2d13d91ccad64fd2523855a4017729fac7f66423057e49d0c1f0df', 'daad0b3546af757454c1183aa53c8545b76ea759b0f72f1bbc409d182fc22362', 4);


--
-- Data for Name: booking_chat_threads; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: booking_intents; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: booking_services; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: bookings; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: card_binding_intents; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: chat_messages; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: chat_read_cursors; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: client_notes; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: client_packages; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: client_tag_assignments; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: consent_audit_log; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: consent_preferences; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: daily_stats; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: email_campaign_sends; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: email_campaigns; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: email_suppression; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: favorites; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: gift_card_usages; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: gift_cards; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: hourly_booking_stats; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: inbox_notifications; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: intake_forms; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: intake_responses; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: landmarks; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.landmarks VALUES ('09f288d2-5c62-48dc-b6da-e4ae067f5aa8', 'METRO', 'Парк культуры', 'Moscow', '0101000020E61000004ED1915CFECB4240A01A2FDD24DE4B40', 400, '2026-06-07 19:25:15.67208+00');
INSERT INTO public.landmarks VALUES ('d5c914d4-ad1d-4ac4-95d9-cd289448b491', 'METRO', 'Киевская', 'Moscow', '0101000020E61000002A3A92CB7FC84240AC1C5A643BDF4B40', 400, '2026-06-07 19:25:15.67208+00');
INSERT INTO public.landmarks VALUES ('e9869f72-f169-44b9-9569-4be8701e06df', 'METRO', 'Краснопресненская', 'Moscow', '0101000020E6100000E02D90A0F8C94240A835CD3B4EE14B40', 400, '2026-06-07 19:25:15.67208+00');
INSERT INTO public.landmarks VALUES ('ae2dcf49-2732-4aa3-a213-5e07009fce9a', 'METRO', 'Белорусская', 'Moscow', '0101000020E61000005F984C158CCA4240B37BF2B050E34B40', 400, '2026-06-07 19:25:15.67208+00');
INSERT INTO public.landmarks VALUES ('94d559be-0a7a-4c88-a9c4-1ef42efa72f8', 'METRO', 'Новослободская', 'Moscow', '0101000020E610000069006F8104CD42404F401361C3E34B40', 400, '2026-06-07 19:25:15.67208+00');
INSERT INTO public.landmarks VALUES ('b2c52dfb-83fe-4964-a130-3e0df09e6703', 'METRO', 'Проспект Мира', 'Moscow', '0101000020E6100000A9A44E4013D14240DDB5847CD0E34B40', 400, '2026-06-07 19:25:15.67208+00');
INSERT INTO public.landmarks VALUES ('809970d4-b302-4c37-8ec8-0c52c568193a', 'METRO', 'Комсомольская', 'Moscow', '0101000020E61000006ABC749318D44240FAEDEBC039E34B40', 400, '2026-06-07 19:25:15.67208+00');
INSERT INTO public.landmarks VALUES ('1f2ab800-9269-4e73-9354-c9fd78d6ecfa', 'METRO', 'Курская', 'Moscow', '0101000020E6100000068195438BD44240E2E995B20CE14B40', 400, '2026-06-07 19:25:15.67208+00');
INSERT INTO public.landmarks VALUES ('466a0653-36cd-43db-86da-b6a60584f9f5', 'METRO', 'Таганская', 'Moscow', '0101000020E61000006B9A779CA2D342401E166A4DF3DE4B40', 400, '2026-06-07 19:25:15.67208+00');
INSERT INTO public.landmarks VALUES ('981d4059-0570-4ec1-abe0-64bce4febb48', 'METRO', 'Павелецкая', 'Moscow', '0101000020E6100000D26F5F07CED14240F697DD9387DD4B40', 400, '2026-06-07 19:25:15.67208+00');
INSERT INTO public.landmarks VALUES ('0d515e58-d00a-40ea-a432-3f0b239ac569', 'METRO', 'Добрынинская', 'Moscow', '0101000020E61000008D976E1283D042405A643BDF4FDD4B40', 400, '2026-06-07 19:25:15.67208+00');
INSERT INTO public.landmarks VALUES ('cfcaa2ba-d34b-4e47-ae4b-91bc110a70d7', 'METRO', 'Октябрьская', 'Moscow', '0101000020E6100000BC0512143FCE4240BEC1172653DD4B40', 400, '2026-06-07 19:25:15.67208+00');
INSERT INTO public.landmarks VALUES ('112c9912-ef9a-4f7e-9fb5-448ba18c49a5', 'METRO', 'Охотный Ряд', 'Moscow', '0101000020E6100000AC8BDB6800CF4240295C8FC2F5E04B40', 350, '2026-06-07 19:25:15.672729+00');
INSERT INTO public.landmarks VALUES ('d997cd49-af33-4edc-bd57-bf17f37d3c1e', 'METRO', 'Театральная', 'Moscow', '0101000020E61000008104C58F31CF4240B7D100DE02E14B40', 350, '2026-06-07 19:25:15.672729+00');
INSERT INTO public.landmarks VALUES ('63f304c7-832a-48fd-8688-f38ce1c1d577', 'METRO', 'Площадь Революции', 'Moscow', '0101000020E61000000F0BB5A679CF4240E25817B7D1E04B40', 350, '2026-06-07 19:25:15.672729+00');
INSERT INTO public.landmarks VALUES ('d7145efc-5853-44f9-a19c-ed3c2971d338', 'METRO', 'Китай-город', 'Moscow', '0101000020E6100000A9A44E4013D142408D28ED0DBEE04B40', 400, '2026-06-07 19:25:15.672729+00');
INSERT INTO public.landmarks VALUES ('cb9a7005-4c45-4836-a1ff-47c13851e3ca', 'METRO', 'Лубянка', 'Moscow', '0101000020E61000001C7C613255D042405305A3923AE14B40', 350, '2026-06-07 19:25:15.672729+00');
INSERT INTO public.landmarks VALUES ('a0ea4104-ab23-4fc7-955f-8336b6cf028f', 'METRO', 'Тверская', 'Moscow', '0101000020E61000003D0AD7A370CD424052B81E85EBE14B40', 400, '2026-06-07 19:25:15.672729+00');
INSERT INTO public.landmarks VALUES ('ee78776a-ca02-452b-b919-40e0603621d8', 'METRO', 'Пушкинская', 'Moscow', '0101000020E6100000764F1E166ACD42400B46257502E24B40', 400, '2026-06-07 19:25:15.672729+00');
INSERT INTO public.landmarks VALUES ('218e7dad-31f1-4491-af2e-4656f82097dc', 'METRO', 'Чеховская', 'Moscow', '0101000020E6100000840D4FAF94CD42400B46257502E24B40', 400, '2026-06-07 19:25:15.672729+00');
INSERT INTO public.landmarks VALUES ('1fa6ae02-bf7d-4d4d-ba46-27e4c76f00aa', 'METRO', 'Арбатская', 'Moscow', '0101000020E610000022FDF675E0CC4240B81E85EB51E04B40', 400, '2026-06-07 19:25:15.672729+00');
INSERT INTO public.landmarks VALUES ('1219b7fa-b373-4a46-b1eb-06960da5af09', 'METRO', 'Смоленская', 'Moscow', '0101000020E6100000ED0DBE3099CA42409D11A5BDC1DF4B40', 400, '2026-06-07 19:25:15.672729+00');
INSERT INTO public.landmarks VALUES ('08013451-f3ff-4831-957f-a4af3840b0a5', 'DISTRICT', 'Тверской район', 'Moscow', '0101000020E61000003D0AD7A370CD424052B81E85EBE14B40', 1500, '2026-06-07 19:25:15.673005+00');
INSERT INTO public.landmarks VALUES ('7511b268-0f93-4e40-8abe-7d4d1f85b900', 'DISTRICT', 'Пресненский район', 'Moscow', '0101000020E6100000295C8FC2F5C84240E17A14AE47E14B40', 2200, '2026-06-07 19:25:15.673005+00');
INSERT INTO public.landmarks VALUES ('1c405900-ba0e-482d-900b-29dd48e6687e', 'DISTRICT', 'Басманный район', 'Moscow', '0101000020E6100000F6285C8FC2D5424052B81E85EBE14B40', 2000, '2026-06-07 19:25:15.673005+00');
INSERT INTO public.landmarks VALUES ('8a2dc0af-1478-474b-91d2-66e2859946ba', 'DISTRICT', 'Арбат', 'Moscow', '0101000020E61000005C8FC2F528CC42400000000000E04B40', 1300, '2026-06-07 19:25:15.673005+00');
INSERT INTO public.landmarks VALUES ('f20a4a3b-9b94-45d8-9bf6-62a74c163cd6', 'DISTRICT', 'Хамовники', 'Moscow', '0101000020E61000000AD7A3703DCA4240AE47E17A14DE4B40', 2000, '2026-06-07 19:25:15.673005+00');
INSERT INTO public.landmarks VALUES ('00422776-f58e-4516-b2da-fbd3baf310bd', 'DISTRICT', 'Замоскворечье', 'Moscow', '0101000020E6100000E17A14AE47D14240AE47E17A14DE4B40', 1800, '2026-06-07 19:25:15.673005+00');
INSERT INTO public.landmarks VALUES ('5dc01f56-d137-4a22-b064-1b0c84e236c4', 'METRO', 'Невский проспект', 'Saint Petersburg', '0101000020E61000006B2BF697DD533E40006F8104C5F74D40', 400, '2026-06-07 19:25:15.673211+00');
INSERT INTO public.landmarks VALUES ('67d637cc-6145-4703-90fe-54604295ceb2', 'METRO', 'Гостиный двор', 'Saint Petersburg', '0101000020E6100000BDE3141DC9553E408F53742497F74D40', 400, '2026-06-07 19:25:15.673211+00');
INSERT INTO public.landmarks VALUES ('beb3f9ff-f175-42cf-847f-1604bc871607', 'METRO', 'Площадь Восстания', 'Saint Petersburg', '0101000020E6100000075F984C155C3E40F38E537424F74D40', 400, '2026-06-07 19:25:15.673211+00');
INSERT INTO public.landmarks VALUES ('fb8ea796-5827-4422-af9f-dca7fe239d56', 'METRO', 'Маяковская', 'Saint Petersburg', '0101000020E610000009F9A067B35A3E4048BF7D1D38F74D40', 400, '2026-06-07 19:25:15.673211+00');
INSERT INTO public.landmarks VALUES ('4645c1ee-25f1-4f1f-b51e-f468137f59c4', 'METRO', 'Сенная площадь', 'Saint Petersburg', '0101000020E61000001973D712F2513E40F46C567DAEF64D40', 400, '2026-06-07 19:25:15.673211+00');
INSERT INTO public.landmarks VALUES ('4ceb0bb7-da19-4aa9-a8f6-2bd26d2822f1', 'DISTRICT', 'Центральный район', 'Saint Petersburg', '0101000020E61000009A99999999593E40643BDF4F8DF74D40', 2500, '2026-06-07 19:25:15.67339+00');
INSERT INTO public.landmarks VALUES ('6c628d9d-5629-42ba-8919-5faa5efaf149', 'DISTRICT', 'Адмиралтейский район', 'Saint Petersburg', '0101000020E61000008FC2F5285C4F3E406666666666F64D40', 2500, '2026-06-07 19:25:15.67339+00');
INSERT INTO public.landmarks VALUES ('ef6e2f97-d65d-46f5-a20e-c3b3501c1c63', 'DISTRICT', 'Петроградский район', 'Saint Petersburg', '0101000020E6100000CDCCCCCCCC4C3E407B14AE47E1FA4D40', 2500, '2026-06-07 19:25:15.67339+00');
INSERT INTO public.landmarks VALUES ('e0c9acda-d8cc-4cc3-98ea-47d3f53108ad', 'DISTRICT', 'Василеостровский район', 'Saint Petersburg', '0101000020E6100000C3F5285C8F423E40B81E85EB51F84D40', 2500, '2026-06-07 19:25:15.67339+00');
INSERT INTO public.landmarks VALUES ('02c4e564-1afa-4432-a29e-8f6129e0801e', 'DISTRICT', 'Выборгский район', 'Saint Petersburg', '0101000020E6100000D7A3703D0A573E40E17A14AE47014E40', 3500, '2026-06-07 19:25:15.67339+00');
INSERT INTO public.landmarks VALUES ('171eadc0-c471-4809-aaa2-ab45b6eb601a', 'CITY', 'Москва', 'Moscow', '0101000020E610000010E9B7AF03CF42408D28ED0DBEE04B40', 30000, '2026-06-07 19:25:15.673577+00');
INSERT INTO public.landmarks VALUES ('8caa140a-d0c7-4e0e-beab-4b88410007ce', 'CITY', 'Санкт-Петербург', 'Saint Petersburg', '0101000020E6100000BDE3141DC9553E408F53742497F74D40', 30000, '2026-06-07 19:25:15.673577+00');
INSERT INTO public.landmarks VALUES ('f77cac4a-1385-4e14-9860-a4c93903eadc', 'CITY', 'Казань', 'Kazan', '0101000020E6100000BA6B09F9A08F4840772D211FF4E44B40', 20000, '2026-06-07 19:25:15.673577+00');
INSERT INTO public.landmarks VALUES ('1900cbdf-28dd-4f74-8e21-95163ab0caf0', 'CITY', 'Екатеринбург', 'Yekaterinburg', '0101000020E6100000F697DD93874D4E40A54E4013616B4C40', 20000, '2026-06-07 19:25:15.673577+00');
INSERT INTO public.landmarks VALUES ('fac6433e-3b10-4d20-8f9d-4f63661fdcfe', 'CITY', 'Новосибирск', 'Novosibirsk', '0101000020E6100000DDB5847CD0BB5440A9A44E4013814B40', 25000, '2026-06-07 19:25:15.673577+00');


--
-- Data for Name: legal_documents; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.legal_documents VALUES ('1e1ff2b2-7dee-4666-976b-95df4626076d', 'TERMS', 1, 'ru', '2026-06-07 19:25:16.038845+00', 'initial-1', '/terms', NULL, '2026-06-07 19:25:16.038845+00');
INSERT INTO public.legal_documents VALUES ('c467c613-7a3a-4fb1-bda1-bb4fb024ff25', 'PRIVACY', 1, 'ru', '2026-06-07 19:25:16.038845+00', 'initial-1', '/privacy', NULL, '2026-06-07 19:25:16.038845+00');
INSERT INTO public.legal_documents VALUES ('ea93d564-f794-45c4-b80a-d7cb61e7683c', 'PD_CONSENT', 1, 'ru', '2026-06-07 19:25:16.038845+00', 'initial-1', '/legal/pd-consent', NULL, '2026-06-07 19:25:16.038845+00');
INSERT INTO public.legal_documents VALUES ('7d28d06c-2005-45d9-a3b4-e310f537d619', 'COOKIE_POLICY', 1, 'ru', '2026-06-07 19:25:16.038845+00', 'initial-1', '/legal/cookies', NULL, '2026-06-07 19:25:16.038845+00');
INSERT INTO public.legal_documents VALUES ('5dd59f1f-68ef-4a81-bbd3-6b5622c9906a', 'REFUND_POLICY', 1, 'ru', '2026-06-07 19:25:16.038845+00', 'initial-1', '/legal/refunds', NULL, '2026-06-07 19:25:16.038845+00');
INSERT INTO public.legal_documents VALUES ('b30181b7-7e87-4060-adc6-82005c3753bd', 'MASTER_TERMS', 1, 'ru', '2026-06-07 19:25:16.038845+00', 'initial-1', '/legal/master-terms', NULL, '2026-06-07 19:25:16.038845+00');
INSERT INTO public.legal_documents VALUES ('a1d7111b-e7e3-47f9-872e-ad2a81b9255a', 'RANKING_POLICY', 1, 'ru', '2026-10-01 00:00:00+00', 'initial-1', '/legal/ranking-policy', NULL, '2026-06-07 19:25:16.527356+00');
INSERT INTO public.legal_documents VALUES ('867a6360-24eb-45a8-a65f-0cb422b84cb4', 'DISPUTE_PROCEDURE', 1, 'ru', '2026-10-01 00:00:00+00', 'initial-1', '/legal/dispute-procedure', NULL, '2026-06-07 19:25:16.527356+00');
INSERT INTO public.legal_documents VALUES ('f262e31e-2f48-4287-a581-9b6d750128a1', 'AGE_DECLARATION', 1, 'ru', '2026-06-07 19:25:16.038845+00', 'initial-1', '/legal/age-declaration', NULL, '2026-06-07 19:25:16.038845+00');


--
-- Data for Name: magic_link_tokens; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: master_payout_settings; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: master_portfolio_photos; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: master_profiles; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: master_schedule_exceptions; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: master_schedules; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: master_services; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: master_slug_history; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: master_tags; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: master_time_blocks; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: notification_category_opt_outs; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: notification_deliveries; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: notification_email_engagement; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: notification_email_webhook_dedup; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: otp_codes; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: outbox_events; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: outbox_handler_runs; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: payment_reconfirmation_intents; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: payments; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: payouts; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: pending_email_changes; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: pending_phone_changes; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: promo_codes; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: promo_usages; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: push_delivery_attempts; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: push_endpoints; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: recurring_bookings; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: refresh_tokens; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: refunds; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: registration_pending_tokens; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: retention_reminders; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: review_photos; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: reviews; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: salon_master_schedule_exceptions; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: salon_master_schedules; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: salon_master_services; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: salon_master_time_blocks; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: salon_masters; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: salon_services; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: salons; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: saved_payment_methods; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: service_packages; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: service_variants; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: staff_invite_tokens; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: staff_recovery_codes; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: staff_role_grant_requests; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: support_tickets; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: team_chat_messages; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: team_chat_reads; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: team_chat_threads; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: telegram_link_tokens; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: telegram_login_sessions; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: ticket_replies; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: trusted_devices; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: user_auth_identities; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: user_legal_acceptances; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: user_notification_preferences; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: user_notification_settings; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: user_saved_addresses; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: users; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: visit_photos; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: waitlist_entries; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: webauthn_credentials; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: webhook_events; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Name: audit_events_seq_num_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.audit_events_seq_num_seq', 4, true);


--
-- Name: booking_number_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.booking_number_seq', 1, false);


--
-- Name: alert_incidents alert_incidents_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.alert_incidents
    ADD CONSTRAINT alert_incidents_pkey PRIMARY KEY (id);


--
-- Name: analytics_events analytics_events_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.analytics_events
    ADD CONSTRAINT analytics_events_pkey PRIMARY KEY (id);


--
-- Name: audit_events audit_events_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.audit_events
    ADD CONSTRAINT audit_events_pkey PRIMARY KEY (id);


--
-- Name: booking_chat_threads booking_chat_threads_booking_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.booking_chat_threads
    ADD CONSTRAINT booking_chat_threads_booking_id_key UNIQUE (booking_id);


--
-- Name: booking_chat_threads booking_chat_threads_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.booking_chat_threads
    ADD CONSTRAINT booking_chat_threads_pkey PRIMARY KEY (id);


--
-- Name: booking_intents booking_intents_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.booking_intents
    ADD CONSTRAINT booking_intents_pkey PRIMARY KEY (id);


--
-- Name: booking_services booking_services_booking_id_sort_order_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.booking_services
    ADD CONSTRAINT booking_services_booking_id_sort_order_key UNIQUE (booking_id, sort_order) DEFERRABLE;


--
-- Name: booking_services booking_services_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.booking_services
    ADD CONSTRAINT booking_services_pkey PRIMARY KEY (id);


--
-- Name: bookings bookings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_pkey PRIMARY KEY (id);


--
-- Name: card_binding_intents card_binding_intents_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.card_binding_intents
    ADD CONSTRAINT card_binding_intents_pkey PRIMARY KEY (id);


--
-- Name: chat_messages chat_messages_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chat_messages
    ADD CONSTRAINT chat_messages_pkey PRIMARY KEY (id);


--
-- Name: chat_messages chat_messages_thread_id_client_message_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chat_messages
    ADD CONSTRAINT chat_messages_thread_id_client_message_id_key UNIQUE (thread_id, client_message_id);


--
-- Name: chat_read_cursors chat_read_cursors_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chat_read_cursors
    ADD CONSTRAINT chat_read_cursors_pkey PRIMARY KEY (thread_id, user_id);


--
-- Name: client_notes client_notes_master_id_client_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.client_notes
    ADD CONSTRAINT client_notes_master_id_client_id_key UNIQUE (master_id, client_id);


--
-- Name: client_notes client_notes_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.client_notes
    ADD CONSTRAINT client_notes_pkey PRIMARY KEY (id);


--
-- Name: client_packages client_packages_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.client_packages
    ADD CONSTRAINT client_packages_pkey PRIMARY KEY (id);


--
-- Name: client_tag_assignments client_tag_assignments_master_id_client_id_tag_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.client_tag_assignments
    ADD CONSTRAINT client_tag_assignments_master_id_client_id_tag_id_key UNIQUE (master_id, client_id, tag_id);


--
-- Name: client_tag_assignments client_tag_assignments_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.client_tag_assignments
    ADD CONSTRAINT client_tag_assignments_pkey PRIMARY KEY (id);


--
-- Name: consent_audit_log consent_audit_log_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.consent_audit_log
    ADD CONSTRAINT consent_audit_log_pkey PRIMARY KEY (id);


--
-- Name: consent_preferences consent_preferences_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.consent_preferences
    ADD CONSTRAINT consent_preferences_pkey PRIMARY KEY (id);


--
-- Name: daily_stats daily_stats_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.daily_stats
    ADD CONSTRAINT daily_stats_pkey PRIMARY KEY (id);


--
-- Name: daily_stats daily_stats_stat_date_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.daily_stats
    ADD CONSTRAINT daily_stats_stat_date_key UNIQUE (stat_date);


--
-- Name: email_campaign_sends email_campaign_sends_campaign_id_user_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.email_campaign_sends
    ADD CONSTRAINT email_campaign_sends_campaign_id_user_id_key UNIQUE (campaign_id, user_id);


--
-- Name: email_campaign_sends email_campaign_sends_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.email_campaign_sends
    ADD CONSTRAINT email_campaign_sends_pkey PRIMARY KEY (id);


--
-- Name: email_campaigns email_campaigns_idempotency_key_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.email_campaigns
    ADD CONSTRAINT email_campaigns_idempotency_key_key UNIQUE (idempotency_key);


--
-- Name: email_campaigns email_campaigns_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.email_campaigns
    ADD CONSTRAINT email_campaigns_pkey PRIMARY KEY (id);


--
-- Name: email_suppression email_suppression_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.email_suppression
    ADD CONSTRAINT email_suppression_pkey PRIMARY KEY (email);


--
-- Name: favorites favorites_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.favorites
    ADD CONSTRAINT favorites_pkey PRIMARY KEY (id);


--
-- Name: favorites favorites_user_id_master_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.favorites
    ADD CONSTRAINT favorites_user_id_master_id_key UNIQUE (user_id, master_id);


--
-- Name: gift_card_usages gift_card_usages_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.gift_card_usages
    ADD CONSTRAINT gift_card_usages_pkey PRIMARY KEY (id);


--
-- Name: gift_cards gift_cards_code_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.gift_cards
    ADD CONSTRAINT gift_cards_code_key UNIQUE (code);


--
-- Name: gift_cards gift_cards_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.gift_cards
    ADD CONSTRAINT gift_cards_pkey PRIMARY KEY (id);


--
-- Name: hourly_booking_stats hourly_booking_stats_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.hourly_booking_stats
    ADD CONSTRAINT hourly_booking_stats_pkey PRIMARY KEY (id);


--
-- Name: hourly_booking_stats hourly_booking_stats_stat_date_hour_of_day_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.hourly_booking_stats
    ADD CONSTRAINT hourly_booking_stats_stat_date_hour_of_day_key UNIQUE (stat_date, hour_of_day);


--
-- Name: inbox_notifications inbox_notifications_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.inbox_notifications
    ADD CONSTRAINT inbox_notifications_pkey PRIMARY KEY (id);


--
-- Name: intake_forms intake_forms_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.intake_forms
    ADD CONSTRAINT intake_forms_pkey PRIMARY KEY (id);


--
-- Name: intake_responses intake_responses_booking_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.intake_responses
    ADD CONSTRAINT intake_responses_booking_id_key UNIQUE (booking_id);


--
-- Name: intake_responses intake_responses_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.intake_responses
    ADD CONSTRAINT intake_responses_pkey PRIMARY KEY (id);


--
-- Name: landmarks landmarks_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.landmarks
    ADD CONSTRAINT landmarks_pkey PRIMARY KEY (id);


--
-- Name: legal_documents legal_documents_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.legal_documents
    ADD CONSTRAINT legal_documents_pkey PRIMARY KEY (id);


--
-- Name: legal_documents legal_documents_unique; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.legal_documents
    ADD CONSTRAINT legal_documents_unique UNIQUE (type, version, locale);


--
-- Name: magic_link_tokens magic_link_tokens_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.magic_link_tokens
    ADD CONSTRAINT magic_link_tokens_pkey PRIMARY KEY (id);


--
-- Name: master_payout_settings master_payout_settings_master_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_payout_settings
    ADD CONSTRAINT master_payout_settings_master_id_key UNIQUE (master_id);


--
-- Name: master_payout_settings master_payout_settings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_payout_settings
    ADD CONSTRAINT master_payout_settings_pkey PRIMARY KEY (id);


--
-- Name: master_portfolio_photos master_portfolio_photos_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_portfolio_photos
    ADD CONSTRAINT master_portfolio_photos_pkey PRIMARY KEY (id);


--
-- Name: master_profiles master_profiles_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_profiles
    ADD CONSTRAINT master_profiles_pkey PRIMARY KEY (id);


--
-- Name: master_profiles master_profiles_user_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_profiles
    ADD CONSTRAINT master_profiles_user_id_key UNIQUE (user_id);


--
-- Name: master_schedule_exceptions master_schedule_exceptions_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_schedule_exceptions
    ADD CONSTRAINT master_schedule_exceptions_pkey PRIMARY KEY (id);


--
-- Name: master_schedules master_schedules_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_schedules
    ADD CONSTRAINT master_schedules_pkey PRIMARY KEY (id);


--
-- Name: master_services master_services_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_services
    ADD CONSTRAINT master_services_pkey PRIMARY KEY (id);


--
-- Name: master_slug_history master_slug_history_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_slug_history
    ADD CONSTRAINT master_slug_history_pkey PRIMARY KEY (id);


--
-- Name: master_tags master_tags_master_id_name_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_tags
    ADD CONSTRAINT master_tags_master_id_name_key UNIQUE (master_id, name);


--
-- Name: master_tags master_tags_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_tags
    ADD CONSTRAINT master_tags_pkey PRIMARY KEY (id);


--
-- Name: master_time_blocks master_time_blocks_master_id_tstzrange_excl; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_time_blocks
    ADD CONSTRAINT master_time_blocks_master_id_tstzrange_excl EXCLUDE USING gist (master_id WITH =, tstzrange(starts_at, ends_at, '[)'::text) WITH &&);


--
-- Name: master_time_blocks master_time_blocks_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_time_blocks
    ADD CONSTRAINT master_time_blocks_pkey PRIMARY KEY (id);


--
-- Name: bookings no_master_double_booking; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT no_master_double_booking EXCLUDE USING gist (master_id WITH =, tstzrange(starts_at, ends_at, '[)'::text) WITH &&) WHERE ((status <> 'CANCELLED'::text));


--
-- Name: bookings no_salon_master_double_booking; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT no_salon_master_double_booking EXCLUDE USING gist (salon_master_id WITH =, tstzrange(starts_at, ends_at, '[)'::text) WITH &&) WHERE (((salon_master_id IS NOT NULL) AND (status <> 'CANCELLED'::text)));


--
-- Name: salon_master_time_blocks no_sm_time_block_overlap; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salon_master_time_blocks
    ADD CONSTRAINT no_sm_time_block_overlap EXCLUDE USING gist (salon_master_id WITH =, tstzrange(starts_at, ends_at, '[)'::text) WITH &&);


--
-- Name: notification_category_opt_outs notification_category_opt_outs_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.notification_category_opt_outs
    ADD CONSTRAINT notification_category_opt_outs_pkey PRIMARY KEY (id);


--
-- Name: notification_category_opt_outs notification_category_opt_outs_user_id_category_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.notification_category_opt_outs
    ADD CONSTRAINT notification_category_opt_outs_user_id_category_key UNIQUE (user_id, category);


--
-- Name: notification_deliveries notification_deliveries_outbox_event_id_channel_user_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.notification_deliveries
    ADD CONSTRAINT notification_deliveries_outbox_event_id_channel_user_id_key UNIQUE (outbox_event_id, channel, user_id);


--
-- Name: notification_deliveries notification_deliveries_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.notification_deliveries
    ADD CONSTRAINT notification_deliveries_pkey PRIMARY KEY (id);


--
-- Name: notification_email_engagement notification_email_engagement_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.notification_email_engagement
    ADD CONSTRAINT notification_email_engagement_pkey PRIMARY KEY (id);


--
-- Name: notification_email_webhook_dedup notification_email_webhook_dedup_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.notification_email_webhook_dedup
    ADD CONSTRAINT notification_email_webhook_dedup_pkey PRIMARY KEY (event_key);


--
-- Name: otp_codes otp_codes_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.otp_codes
    ADD CONSTRAINT otp_codes_pkey PRIMARY KEY (id);


--
-- Name: outbox_events outbox_events_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.outbox_events
    ADD CONSTRAINT outbox_events_pkey PRIMARY KEY (id);


--
-- Name: outbox_handler_runs outbox_handler_runs_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.outbox_handler_runs
    ADD CONSTRAINT outbox_handler_runs_pkey PRIMARY KEY (outbox_event_id, handler_name);


--
-- Name: payment_reconfirmation_intents payment_reconfirmation_intents_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payment_reconfirmation_intents
    ADD CONSTRAINT payment_reconfirmation_intents_pkey PRIMARY KEY (id);


--
-- Name: payments payments_booking_role_unique; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_booking_role_unique UNIQUE (booking_id, role);


--
-- Name: payments payments_external_id_unique; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_external_id_unique UNIQUE (external_id);


--
-- Name: payments payments_idempotency_key_unique; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_idempotency_key_unique UNIQUE (idempotency_key);


--
-- Name: payments payments_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_pkey PRIMARY KEY (id);


--
-- Name: payouts payouts_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payouts
    ADD CONSTRAINT payouts_pkey PRIMARY KEY (id);


--
-- Name: pending_email_changes pending_email_changes_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.pending_email_changes
    ADD CONSTRAINT pending_email_changes_pkey PRIMARY KEY (id);


--
-- Name: pending_phone_changes pending_phone_changes_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.pending_phone_changes
    ADD CONSTRAINT pending_phone_changes_pkey PRIMARY KEY (id);


--
-- Name: promo_codes promo_codes_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.promo_codes
    ADD CONSTRAINT promo_codes_pkey PRIMARY KEY (id);


--
-- Name: promo_usages promo_usages_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.promo_usages
    ADD CONSTRAINT promo_usages_pkey PRIMARY KEY (id);


--
-- Name: push_delivery_attempts push_delivery_attempts_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.push_delivery_attempts
    ADD CONSTRAINT push_delivery_attempts_pkey PRIMARY KEY (id);


--
-- Name: push_endpoints push_endpoints_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.push_endpoints
    ADD CONSTRAINT push_endpoints_pkey PRIMARY KEY (id);


--
-- Name: push_endpoints push_endpoints_user_id_platform_endpoint_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.push_endpoints
    ADD CONSTRAINT push_endpoints_user_id_platform_endpoint_key UNIQUE (user_id, platform, endpoint);


--
-- Name: recurring_bookings recurring_bookings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.recurring_bookings
    ADD CONSTRAINT recurring_bookings_pkey PRIMARY KEY (id);


--
-- Name: refresh_tokens refresh_tokens_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.refresh_tokens
    ADD CONSTRAINT refresh_tokens_pkey PRIMARY KEY (id);


--
-- Name: refresh_tokens refresh_tokens_session_id_unique; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.refresh_tokens
    ADD CONSTRAINT refresh_tokens_session_id_unique UNIQUE (session_id);


--
-- Name: refresh_tokens refresh_tokens_token_hash_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.refresh_tokens
    ADD CONSTRAINT refresh_tokens_token_hash_key UNIQUE (token_hash);


--
-- Name: refunds refunds_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.refunds
    ADD CONSTRAINT refunds_pkey PRIMARY KEY (id);


--
-- Name: registration_pending_tokens registration_pending_tokens_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.registration_pending_tokens
    ADD CONSTRAINT registration_pending_tokens_pkey PRIMARY KEY (id);


--
-- Name: registration_pending_tokens registration_pending_tokens_token_hash_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.registration_pending_tokens
    ADD CONSTRAINT registration_pending_tokens_token_hash_key UNIQUE (token_hash);


--
-- Name: retention_reminders retention_reminders_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.retention_reminders
    ADD CONSTRAINT retention_reminders_pkey PRIMARY KEY (id);


--
-- Name: review_photos review_photos_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.review_photos
    ADD CONSTRAINT review_photos_pkey PRIMARY KEY (id);


--
-- Name: reviews reviews_booking_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reviews
    ADD CONSTRAINT reviews_booking_id_key UNIQUE (booking_id);


--
-- Name: reviews reviews_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reviews
    ADD CONSTRAINT reviews_pkey PRIMARY KEY (id);


--
-- Name: salon_master_schedule_exceptions salon_master_schedule_exceptions_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salon_master_schedule_exceptions
    ADD CONSTRAINT salon_master_schedule_exceptions_pkey PRIMARY KEY (id);


--
-- Name: salon_master_schedules salon_master_schedules_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salon_master_schedules
    ADD CONSTRAINT salon_master_schedules_pkey PRIMARY KEY (id);


--
-- Name: salon_master_services salon_master_services_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salon_master_services
    ADD CONSTRAINT salon_master_services_pkey PRIMARY KEY (id);


--
-- Name: salon_master_time_blocks salon_master_time_blocks_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salon_master_time_blocks
    ADD CONSTRAINT salon_master_time_blocks_pkey PRIMARY KEY (id);


--
-- Name: salon_masters salon_masters_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salon_masters
    ADD CONSTRAINT salon_masters_pkey PRIMARY KEY (id);


--
-- Name: salon_services salon_services_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salon_services
    ADD CONSTRAINT salon_services_pkey PRIMARY KEY (id);


--
-- Name: salons salons_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salons
    ADD CONSTRAINT salons_pkey PRIMARY KEY (id);


--
-- Name: saved_payment_methods saved_payment_methods_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.saved_payment_methods
    ADD CONSTRAINT saved_payment_methods_pkey PRIMARY KEY (id);


--
-- Name: service_packages service_packages_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.service_packages
    ADD CONSTRAINT service_packages_pkey PRIMARY KEY (id);


--
-- Name: service_variants service_variants_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.service_variants
    ADD CONSTRAINT service_variants_pkey PRIMARY KEY (id);


--
-- Name: staff_invite_tokens staff_invite_tokens_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.staff_invite_tokens
    ADD CONSTRAINT staff_invite_tokens_pkey PRIMARY KEY (id);


--
-- Name: staff_recovery_codes staff_recovery_codes_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.staff_recovery_codes
    ADD CONSTRAINT staff_recovery_codes_pkey PRIMARY KEY (id);


--
-- Name: staff_role_grant_requests staff_role_grant_requests_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.staff_role_grant_requests
    ADD CONSTRAINT staff_role_grant_requests_pkey PRIMARY KEY (id);


--
-- Name: support_tickets support_tickets_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.support_tickets
    ADD CONSTRAINT support_tickets_pkey PRIMARY KEY (id);


--
-- Name: team_chat_messages team_chat_messages_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.team_chat_messages
    ADD CONSTRAINT team_chat_messages_pkey PRIMARY KEY (id);


--
-- Name: team_chat_reads team_chat_reads_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.team_chat_reads
    ADD CONSTRAINT team_chat_reads_pkey PRIMARY KEY (id);


--
-- Name: team_chat_threads team_chat_threads_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.team_chat_threads
    ADD CONSTRAINT team_chat_threads_pkey PRIMARY KEY (id);


--
-- Name: telegram_link_tokens telegram_link_tokens_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.telegram_link_tokens
    ADD CONSTRAINT telegram_link_tokens_pkey PRIMARY KEY (id);


--
-- Name: telegram_link_tokens telegram_link_tokens_token_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.telegram_link_tokens
    ADD CONSTRAINT telegram_link_tokens_token_key UNIQUE (token);


--
-- Name: telegram_login_sessions telegram_login_sessions_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.telegram_login_sessions
    ADD CONSTRAINT telegram_login_sessions_pkey PRIMARY KEY (id);


--
-- Name: telegram_login_sessions telegram_login_sessions_session_token_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.telegram_login_sessions
    ADD CONSTRAINT telegram_login_sessions_session_token_key UNIQUE (session_token);


--
-- Name: ticket_replies ticket_replies_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.ticket_replies
    ADD CONSTRAINT ticket_replies_pkey PRIMARY KEY (id);


--
-- Name: trusted_devices trusted_devices_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.trusted_devices
    ADD CONSTRAINT trusted_devices_pkey PRIMARY KEY (id);


--
-- Name: bookings uq_booking_number; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT uq_booking_number UNIQUE (booking_number);


--
-- Name: team_chat_reads uq_chat_read_user_thread; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.team_chat_reads
    ADD CONSTRAINT uq_chat_read_user_thread UNIQUE (user_id, thread_id);


--
-- Name: gift_card_usages uq_gift_card_usage_booking; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.gift_card_usages
    ADD CONSTRAINT uq_gift_card_usage_booking UNIQUE (gift_card_id, booking_id);


--
-- Name: user_auth_identities uq_identity_provider_userid_context; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_auth_identities
    ADD CONSTRAINT uq_identity_provider_userid_context UNIQUE (provider, provider_user_id, account_context);


--
-- Name: intake_forms uq_intake_form_service; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.intake_forms
    ADD CONSTRAINT uq_intake_form_service UNIQUE (service_id);


--
-- Name: master_schedule_exceptions uq_master_exception_date; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_schedule_exceptions
    ADD CONSTRAINT uq_master_exception_date UNIQUE (master_id, exception_date);


--
-- Name: notification_category_opt_outs uq_notification_opt_out_user_category; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.notification_category_opt_outs
    ADD CONSTRAINT uq_notification_opt_out_user_category UNIQUE (user_id, category);


--
-- Name: CONSTRAINT uq_notification_opt_out_user_category ON notification_category_opt_outs; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON CONSTRAINT uq_notification_opt_out_user_category ON public.notification_category_opt_outs IS 'M16 — prevents duplicate opt-out rows for the same (user, category). Audit 2026-05-21.';


--
-- Name: payouts uq_payouts_payment; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payouts
    ADD CONSTRAINT uq_payouts_payment UNIQUE (payment_id);


--
-- Name: payouts uq_payouts_provider_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payouts
    ADD CONSTRAINT uq_payouts_provider_key UNIQUE (provider, provider_operation_key);


--
-- Name: promo_codes uq_promo_code; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.promo_codes
    ADD CONSTRAINT uq_promo_code UNIQUE (code);


--
-- Name: promo_usages uq_promo_usage_booking; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.promo_usages
    ADD CONSTRAINT uq_promo_usage_booking UNIQUE (booking_id);


--
-- Name: refunds uq_refunds_idempotency_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.refunds
    ADD CONSTRAINT uq_refunds_idempotency_key UNIQUE (idempotency_key);


--
-- Name: salon_master_schedule_exceptions uq_smse_date; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salon_master_schedule_exceptions
    ADD CONSTRAINT uq_smse_date UNIQUE (salon_master_id, exception_date);


--
-- Name: team_chat_threads uq_team_thread_salon; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.team_chat_threads
    ADD CONSTRAINT uq_team_thread_salon UNIQUE (salon_id);


--
-- Name: users uq_users_tg_client_chat; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.users
    ADD CONSTRAINT uq_users_tg_client_chat UNIQUE (telegram_client_chat_id);


--
-- Name: users uq_users_tg_master_chat; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.users
    ADD CONSTRAINT uq_users_tg_master_chat UNIQUE (telegram_master_chat_id);


--
-- Name: waitlist_entries uq_waitlist_client_master_service_date; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.waitlist_entries
    ADD CONSTRAINT uq_waitlist_client_master_service_date UNIQUE (client_id, master_id, service_id, desired_date);


--
-- Name: user_auth_identities user_auth_identities_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_auth_identities
    ADD CONSTRAINT user_auth_identities_pkey PRIMARY KEY (id);


--
-- Name: user_legal_acceptances user_legal_acceptances_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_legal_acceptances
    ADD CONSTRAINT user_legal_acceptances_pkey PRIMARY KEY (id);


--
-- Name: user_notification_preferences user_notification_preferences_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_notification_preferences
    ADD CONSTRAINT user_notification_preferences_pkey PRIMARY KEY (id);


--
-- Name: user_notification_preferences user_notification_preferences_user_id_channel_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_notification_preferences
    ADD CONSTRAINT user_notification_preferences_user_id_channel_key UNIQUE (user_id, channel);


--
-- Name: user_notification_settings user_notification_settings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_notification_settings
    ADD CONSTRAINT user_notification_settings_pkey PRIMARY KEY (user_id);


--
-- Name: user_saved_addresses user_saved_addresses_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_saved_addresses
    ADD CONSTRAINT user_saved_addresses_pkey PRIMARY KEY (id);


--
-- Name: users users_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.users
    ADD CONSTRAINT users_pkey PRIMARY KEY (id);


--
-- Name: visit_photos visit_photos_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.visit_photos
    ADD CONSTRAINT visit_photos_pkey PRIMARY KEY (id);


--
-- Name: waitlist_entries waitlist_entries_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.waitlist_entries
    ADD CONSTRAINT waitlist_entries_pkey PRIMARY KEY (id);


--
-- Name: webauthn_credentials webauthn_credentials_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.webauthn_credentials
    ADD CONSTRAINT webauthn_credentials_pkey PRIMARY KEY (id);


--
-- Name: webhook_events webhook_events_dedup; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.webhook_events
    ADD CONSTRAINT webhook_events_dedup UNIQUE (source, external_id, event_type);


--
-- Name: webhook_events webhook_events_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.webhook_events
    ADD CONSTRAINT webhook_events_pkey PRIMARY KEY (id);


--
-- Name: idx_alert_incidents_acknowledged_by; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_alert_incidents_acknowledged_by ON public.alert_incidents USING btree (acknowledged_by) WHERE (acknowledged_by IS NOT NULL);


--
-- Name: INDEX idx_alert_incidents_acknowledged_by; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON INDEX public.idx_alert_incidents_acknowledged_by IS 'L7 — backs FK alert_incidents.acknowledged_by → users(id); partial excludes unacknowledged rows.';


--
-- Name: idx_alert_incidents_open; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX idx_alert_incidents_open ON public.alert_incidents USING btree (indicator_name) WHERE (resolved_at IS NULL);


--
-- Name: idx_alert_incidents_resolved; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_alert_incidents_resolved ON public.alert_incidents USING btree (resolved_at) WHERE (resolved_at IS NOT NULL);


--
-- Name: idx_analytics_events_created_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_analytics_events_created_at ON public.analytics_events USING btree (created_at);


--
-- Name: idx_analytics_events_name_created; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_analytics_events_name_created ON public.analytics_events USING btree (event_name, created_at);


--
-- Name: idx_analytics_events_properties_gin; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_analytics_events_properties_gin ON public.analytics_events USING gin (properties);


--
-- Name: idx_analytics_events_session_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_analytics_events_session_id ON public.analytics_events USING btree (session_id);


--
-- Name: idx_analytics_events_user_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_analytics_events_user_id ON public.analytics_events USING btree (user_id);


--
-- Name: idx_audit_events_action; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_audit_events_action ON public.audit_events USING btree (action);


--
-- Name: idx_audit_events_action_created_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_audit_events_action_created_at ON public.audit_events USING btree (action, created_at DESC);


--
-- Name: INDEX idx_audit_events_action_created_at; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON INDEX public.idx_audit_events_action_created_at IS 'F17 — backs admin date-range export filtered by action; replaces sort step over idx_audit_events_action.';


--
-- Name: idx_audit_events_actor_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_audit_events_actor_id ON public.audit_events USING btree (actor_id);


--
-- Name: idx_audit_events_entity_type_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_audit_events_entity_type_id ON public.audit_events USING btree (entity_type, entity_id) WHERE (entity_type IS NOT NULL);


--
-- Name: INDEX idx_audit_events_entity_type_id; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON INDEX public.idx_audit_events_entity_type_id IS 'F23 — backs forensic per-entity timeline queries. Partial index excludes rows without entityType to keep size proportional.';


--
-- Name: idx_audit_events_seq_num; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX idx_audit_events_seq_num ON public.audit_events USING btree (seq_num DESC);


--
-- Name: idx_booking_intents_client; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_booking_intents_client ON public.booking_intents USING btree (client_id, created_at DESC);


--
-- Name: idx_booking_intents_conversion; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_booking_intents_conversion ON public.booking_intents USING btree (client_id, master_id, service_id, desired_start) WHERE (status = ANY (ARRAY['ACTIVE'::text, 'NOTIFIED'::text]));


--
-- Name: idx_booking_intents_converted_booking; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_booking_intents_converted_booking ON public.booking_intents USING btree (converted_booking_id) WHERE (converted_booking_id IS NOT NULL);


--
-- Name: idx_booking_intents_master; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_booking_intents_master ON public.booking_intents USING btree (master_id, created_at DESC) WHERE (status = ANY (ARRAY['ACTIVE'::text, 'NOTIFIED'::text]));


--
-- Name: idx_booking_intents_open; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_booking_intents_open ON public.booking_intents USING btree (created_at) WHERE (status = ANY (ARRAY['ACTIVE'::text, 'NOTIFIED'::text]));


--
-- Name: idx_booking_intents_service_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_booking_intents_service_id ON public.booking_intents USING btree (service_id) WHERE (service_id IS NOT NULL);


--
-- Name: idx_booking_intents_variant_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_booking_intents_variant_id ON public.booking_intents USING btree (variant_id) WHERE (variant_id IS NOT NULL);


--
-- Name: idx_booking_services_booking; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_booking_services_booking ON public.booking_services USING btree (booking_id);


--
-- Name: idx_booking_services_service_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_booking_services_service_id ON public.booking_services USING btree (service_id);


--
-- Name: idx_booking_services_variant_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_booking_services_variant_id ON public.booking_services USING btree (variant_id);


--
-- Name: idx_bookings_aftercare; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_aftercare ON public.bookings USING btree (completed_at) WHERE ((aftercare_sent_at IS NULL) AND (completed_at IS NOT NULL));


--
-- Name: INDEX idx_bookings_aftercare; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON INDEX public.idx_bookings_aftercare IS 'B11 — backs aftercare scheduler findNeedingAftercare; partial excludes already-sent and pending-completion bookings.';


--
-- Name: idx_bookings_arrival_reminder; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_arrival_reminder ON public.bookings USING btree (starts_at) WHERE ((arrived_reminder_sent_at IS NULL) AND (status = 'CONFIRMED'::text));


--
-- Name: idx_bookings_arrived_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_arrived_at ON public.bookings USING btree (arrived_at) WHERE (status = 'CLIENT_ARRIVED'::text);


--
-- Name: idx_bookings_client_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_client_id ON public.bookings USING btree (client_id);


--
-- Name: idx_bookings_client_late_cancel_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_client_late_cancel_at ON public.bookings USING btree (client_id, cancelled_at) WHERE ((is_late_cancellation = true) AND (cancelled_by = 'CLIENT'::text));


--
-- Name: idx_bookings_client_no_show_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_client_no_show_at ON public.bookings USING btree (client_id, no_show_at) WHERE (status = 'NO_SHOW'::text);


--
-- Name: idx_bookings_client_package_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_client_package_id ON public.bookings USING btree (client_package_id) WHERE (client_package_id IS NOT NULL);


--
-- Name: idx_bookings_client_starts_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_client_starts_at ON public.bookings USING btree (client_id, starts_at DESC);


--
-- Name: idx_bookings_complete_reminder; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_complete_reminder ON public.bookings USING btree (ends_at) WHERE ((complete_reminder_sent_at IS NULL) AND (status = 'CLIENT_ARRIVED'::text));


--
-- Name: idx_bookings_gift_card_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_gift_card_id ON public.bookings USING btree (gift_card_id) WHERE (gift_card_id IS NOT NULL);


--
-- Name: idx_bookings_master_client_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_master_client_status ON public.bookings USING btree (master_id, client_id, status, starts_at DESC);


--
-- Name: idx_bookings_master_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_master_id ON public.bookings USING btree (master_id);


--
-- Name: idx_bookings_master_starts_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_master_starts_status ON public.bookings USING btree (master_id, starts_at) WHERE (status <> 'CANCELLED'::text);


--
-- Name: idx_bookings_promo_code_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_promo_code_id ON public.bookings USING btree (promo_code_id) WHERE (promo_code_id IS NOT NULL);


--
-- Name: idx_bookings_rebook_keyset; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_rebook_keyset ON public.bookings USING btree (client_id, master_id, starts_at DESC) WHERE (status = 'COMPLETED'::text);


--
-- Name: idx_bookings_recurring; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_recurring ON public.bookings USING btree (recurring_booking_id) WHERE (recurring_booking_id IS NOT NULL);


--
-- Name: idx_bookings_recurring_occurrence; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX idx_bookings_recurring_occurrence ON public.bookings USING btree (recurring_booking_id, starts_at) WHERE (recurring_booking_id IS NOT NULL);


--
-- Name: idx_bookings_reminder_24h; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_reminder_24h ON public.bookings USING btree (starts_at) WHERE ((reminder_24h_sent_at IS NULL) AND (status = ANY (ARRAY['PENDING'::text, 'CONFIRMED'::text])));


--
-- Name: idx_bookings_salon_master; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_salon_master ON public.bookings USING btree (salon_master_id) WHERE (salon_master_id IS NOT NULL);


--
-- Name: idx_bookings_salon_master_range; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_salon_master_range ON public.bookings USING btree (salon_master_id, starts_at, ends_at) WHERE ((salon_master_id IS NOT NULL) AND (status <> 'CANCELLED'::text));


--
-- Name: idx_bookings_service_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_service_id ON public.bookings USING btree (service_id);


--
-- Name: idx_bookings_starts_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_starts_at ON public.bookings USING btree (starts_at);


--
-- Name: idx_bookings_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_status ON public.bookings USING btree (status);


--
-- Name: idx_bookings_status_client_arrived_ends; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_status_client_arrived_ends ON public.bookings USING btree (status, ends_at) WHERE (status = 'CLIENT_ARRIVED'::text);


--
-- Name: idx_bookings_status_confirmed_starts; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_status_confirmed_starts ON public.bookings USING btree (status, starts_at) WHERE (status = 'CONFIRMED'::text);


--
-- Name: idx_bookings_status_ends; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_status_ends ON public.bookings USING btree (status, ends_at) WHERE (status = 'CONFIRMED'::text);


--
-- Name: idx_bookings_variant_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_bookings_variant_id ON public.bookings USING btree (variant_id) WHERE (variant_id IS NOT NULL);


--
-- Name: idx_card_binding_intents_user_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_card_binding_intents_user_id ON public.card_binding_intents USING btree (user_id);


--
-- Name: idx_cbi_external; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_cbi_external ON public.card_binding_intents USING btree (external_payment_id) WHERE (status = 'PENDING'::text);


--
-- Name: idx_chat_messages_sender_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_chat_messages_sender_id ON public.chat_messages USING btree (sender_id);


--
-- Name: idx_chat_messages_thread; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_chat_messages_thread ON public.chat_messages USING btree (thread_id, created_at, id);


--
-- Name: idx_chat_read_cursors_user_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_chat_read_cursors_user_id ON public.chat_read_cursors USING btree (user_id);


--
-- Name: idx_client_notes_client_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_client_notes_client_id ON public.client_notes USING btree (client_id);


--
-- Name: idx_client_notes_master; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_client_notes_master ON public.client_notes USING btree (master_id);


--
-- Name: idx_client_packages_client; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_client_packages_client ON public.client_packages USING btree (client_id, status);


--
-- Name: idx_client_packages_master; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_client_packages_master ON public.client_packages USING btree (master_id, client_id);


--
-- Name: idx_client_packages_package_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_client_packages_package_id ON public.client_packages USING btree (package_id);


--
-- Name: idx_client_packages_payment_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_client_packages_payment_id ON public.client_packages USING btree (payment_id) WHERE (payment_id IS NOT NULL);


--
-- Name: idx_client_packages_service_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_client_packages_service_id ON public.client_packages USING btree (service_id);


--
-- Name: idx_client_tag_assignments_client_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_client_tag_assignments_client_id ON public.client_tag_assignments USING btree (client_id);


--
-- Name: idx_client_tag_assignments_master_client; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_client_tag_assignments_master_client ON public.client_tag_assignments USING btree (master_id, client_id);


--
-- Name: idx_client_tag_assignments_master_tag; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_client_tag_assignments_master_tag ON public.client_tag_assignments USING btree (master_id, tag_id);


--
-- Name: idx_client_tag_assignments_tag_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_client_tag_assignments_tag_id ON public.client_tag_assignments USING btree (tag_id);


--
-- Name: idx_consent_audit_created; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_consent_audit_created ON public.consent_audit_log USING btree (created_at);


--
-- Name: idx_consent_audit_device; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_consent_audit_device ON public.consent_audit_log USING btree (device_id);


--
-- Name: idx_consent_audit_user; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_consent_audit_user ON public.consent_audit_log USING btree (user_id) WHERE (user_id IS NOT NULL);


--
-- Name: idx_consent_device; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_consent_device ON public.consent_preferences USING btree (device_id);


--
-- Name: idx_email_campaign_sends_campaign_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_email_campaign_sends_campaign_status ON public.email_campaign_sends USING btree (campaign_id, status);


--
-- Name: idx_email_campaign_sends_pending; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_email_campaign_sends_pending ON public.email_campaign_sends USING btree (campaign_id) WHERE (status = 'PENDING'::text);


--
-- Name: idx_email_campaign_sends_user_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_email_campaign_sends_user_id ON public.email_campaign_sends USING btree (user_id);


--
-- Name: idx_email_campaigns_approved_by_user_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_email_campaigns_approved_by_user_id ON public.email_campaigns USING btree (approved_by_user_id) WHERE (approved_by_user_id IS NOT NULL);


--
-- Name: idx_email_campaigns_created_by_user_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_email_campaigns_created_by_user_id ON public.email_campaigns USING btree (created_by_user_id);


--
-- Name: idx_email_campaigns_status_scheduled_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_email_campaigns_status_scheduled_at ON public.email_campaigns USING btree (status, scheduled_at);


--
-- Name: idx_email_suppression_created_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_email_suppression_created_at ON public.email_suppression USING btree (created_at DESC);


--
-- Name: idx_favorites_master_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_favorites_master_id ON public.favorites USING btree (master_id);


--
-- Name: idx_favorites_user_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_favorites_user_id ON public.favorites USING btree (user_id);


--
-- Name: idx_gift_card_usages_booking; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_gift_card_usages_booking ON public.gift_card_usages USING btree (booking_id);


--
-- Name: idx_gift_card_usages_card; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_gift_card_usages_card ON public.gift_card_usages USING btree (gift_card_id);


--
-- Name: idx_gift_cards_code; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_gift_cards_code ON public.gift_cards USING btree (code);


--
-- Name: idx_gift_cards_master_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_gift_cards_master_id ON public.gift_cards USING btree (master_id) WHERE (master_id IS NOT NULL);


--
-- Name: idx_gift_cards_payment_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_gift_cards_payment_id ON public.gift_cards USING btree (payment_id);


--
-- Name: idx_gift_cards_purchaser; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_gift_cards_purchaser ON public.gift_cards USING btree (purchaser_id, created_at DESC);


--
-- Name: idx_gift_cards_redeemed_by; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_gift_cards_redeemed_by ON public.gift_cards USING btree (redeemed_by) WHERE (redeemed_by IS NOT NULL);


--
-- Name: idx_inbox_dedup; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX idx_inbox_dedup ON public.inbox_notifications USING btree (user_id, type, entity_id) WHERE (entity_id IS NOT NULL);


--
-- Name: idx_inbox_user_created; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_inbox_user_created ON public.inbox_notifications USING btree (user_id, created_at DESC);


--
-- Name: idx_inbox_user_unread; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_inbox_user_unread ON public.inbox_notifications USING btree (user_id) WHERE (read_at IS NULL);


--
-- Name: idx_intake_forms_master; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_intake_forms_master ON public.intake_forms USING btree (master_id) WHERE is_active;


--
-- Name: idx_intake_responses_form_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_intake_responses_form_id ON public.intake_responses USING btree (form_id);


--
-- Name: idx_landmarks_location; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_landmarks_location ON public.landmarks USING gist (((location)::public.geometry));


--
-- Name: idx_landmarks_location_geog; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_landmarks_location_geog ON public.landmarks USING gist (location);


--
-- Name: idx_landmarks_type_city; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_landmarks_type_city ON public.landmarks USING btree (type, city);


--
-- Name: idx_legal_documents_current; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_legal_documents_current ON public.legal_documents USING btree (type, locale, version DESC) WHERE (deprecated_at IS NULL);


--
-- Name: idx_magic_link_tokens_created_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_magic_link_tokens_created_at ON public.magic_link_tokens USING btree (created_at);


--
-- Name: idx_magic_link_tokens_identifier_created; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_magic_link_tokens_identifier_created ON public.magic_link_tokens USING btree (identifier, created_at);


--
-- Name: idx_master_portfolio_master_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_portfolio_master_id ON public.master_portfolio_photos USING btree (master_id);


--
-- Name: idx_master_portfolio_photos_service_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_portfolio_photos_service_id ON public.master_portfolio_photos USING btree (service_id);


--
-- Name: idx_master_profiles_active_promotion; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_profiles_active_promotion ON public.master_profiles USING btree (fee_promotion_ends_at) WHERE (fee_promotion_ends_at IS NOT NULL);


--
-- Name: INDEX idx_master_profiles_active_promotion; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON INDEX public.idx_master_profiles_active_promotion IS 'Backs FeePromotionExpiryScheduler T-7 notification cron. Partial — only rows with a non-null promo deadline are indexed.';


--
-- Name: idx_master_profiles_city; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_profiles_city ON public.master_profiles USING btree (city);


--
-- Name: idx_master_profiles_city_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_profiles_city_id ON public.master_profiles USING btree (city_id);


--
-- Name: idx_master_profiles_display_name_trgm; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_profiles_display_name_trgm ON public.master_profiles USING gin (display_name public.gin_trgm_ops);


--
-- Name: idx_master_profiles_favorites_count; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_profiles_favorites_count ON public.master_profiles USING btree (favorites_count DESC);


--
-- Name: idx_master_profiles_featured; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_profiles_featured ON public.master_profiles USING btree (is_featured) WHERE (is_featured = true);


--
-- Name: idx_master_profiles_fns_pending; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_profiles_fns_pending ON public.master_profiles USING btree (fns_bind_intent_at) WHERE ((fns_bind_status)::text = 'PENDING'::text);


--
-- Name: idx_master_profiles_fns_re_verify; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_profiles_fns_re_verify ON public.master_profiles USING btree (fns_last_verified_at) WHERE ((fns_bind_status)::text = 'BOUND'::text);


--
-- Name: idx_master_profiles_inn_verify_pending; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_profiles_inn_verify_pending ON public.master_profiles USING btree (inn_verify_next_attempt_at) WHERE ((inn IS NOT NULL) AND (inn_verified_at IS NULL) AND (inn_verify_attempts < 10));


--
-- Name: idx_master_profiles_is_active; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_profiles_is_active ON public.master_profiles USING btree (is_active);


--
-- Name: idx_master_profiles_location; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_profiles_location ON public.master_profiles USING gist (((location)::public.geometry));


--
-- Name: idx_master_profiles_location_geog; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_profiles_location_geog ON public.master_profiles USING gist (location);


--
-- Name: idx_master_profiles_salon_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_profiles_salon_id ON public.master_profiles USING btree (salon_id);


--
-- Name: idx_master_profiles_slug; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX idx_master_profiles_slug ON public.master_profiles USING btree (slug) WHERE (slug IS NOT NULL);


--
-- Name: idx_master_profiles_tax_status_active; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_profiles_tax_status_active ON public.master_profiles USING btree (tax_status) WHERE ((tax_status)::text <> 'NOT_SET'::text);


--
-- Name: idx_master_profiles_user_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_profiles_user_id ON public.master_profiles USING btree (user_id);


--
-- Name: idx_master_schedules_master_day; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_schedules_master_day ON public.master_schedules USING btree (master_id, day_of_week);


--
-- Name: idx_master_services_category_active; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_services_category_active ON public.master_services USING btree (category, master_id) WHERE ((is_active = true) AND (category IS NOT NULL));


--
-- Name: idx_master_services_master_active; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_services_master_active ON public.master_services USING btree (master_id, is_active) WHERE (is_active = true);


--
-- Name: idx_master_services_master_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_services_master_id ON public.master_services USING btree (master_id);


--
-- Name: idx_master_services_name_trgm; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_services_name_trgm ON public.master_services USING gin (name public.gin_trgm_ops);


--
-- Name: idx_master_slug_history_master_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_slug_history_master_id ON public.master_slug_history USING btree (master_id);


--
-- Name: idx_master_slug_history_slug; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX idx_master_slug_history_slug ON public.master_slug_history USING btree (slug);


--
-- Name: idx_master_tags_master; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_master_tags_master ON public.master_tags USING btree (master_id);


--
-- Name: idx_notif_delivery_pending; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_notif_delivery_pending ON public.notification_deliveries USING btree (next_retry_at) WHERE ((status = 'PENDING'::text) AND (next_retry_at IS NOT NULL));


--
-- Name: idx_notif_delivery_user; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_notif_delivery_user ON public.notification_deliveries USING btree (user_id, created_at DESC);


--
-- Name: idx_notif_pref_user; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_notif_pref_user ON public.user_notification_preferences USING btree (user_id);


--
-- Name: idx_notification_deliveries_campaign_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_notification_deliveries_campaign_id ON public.notification_deliveries USING btree (campaign_id) WHERE (campaign_id IS NOT NULL);


--
-- Name: idx_notification_deliveries_campaign_send_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_notification_deliveries_campaign_send_id ON public.notification_deliveries USING btree (campaign_send_id) WHERE (campaign_send_id IS NOT NULL);


--
-- Name: idx_notification_deliveries_failed_at_scrub; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_notification_deliveries_failed_at_scrub ON public.notification_deliveries USING btree (failed_at) WHERE ((status = 'FAILED'::text) AND (failed_at IS NOT NULL));


--
-- Name: INDEX idx_notification_deliveries_failed_at_scrub; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON INDEX public.idx_notification_deliveries_failed_at_scrub IS 'B2 — backs nightly body scrub UPDATE on notification_deliveries (status=FAILED, failed_at < cutoff).';


--
-- Name: idx_notification_deliveries_outbox_event; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_notification_deliveries_outbox_event ON public.notification_deliveries USING btree (outbox_event_id) WHERE (outbox_event_id IS NOT NULL);


--
-- Name: idx_notification_deliveries_provider_message_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_notification_deliveries_provider_message_id ON public.notification_deliveries USING btree (provider_message_id) WHERE (provider_message_id IS NOT NULL);


--
-- Name: idx_notification_deliveries_retryable; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_notification_deliveries_retryable ON public.notification_deliveries USING btree (next_retry_at) WHERE ((status = 'PENDING'::text) AND (next_retry_at IS NOT NULL) AND (attempts < max_attempts));


--
-- Name: INDEX idx_notification_deliveries_retryable; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON INDEX public.idx_notification_deliveries_retryable IS 'M13 — backs NotificationDeliveryRetryProcessor read path; partial excludes exhausted-attempts rows.';


--
-- Name: idx_notification_deliveries_sent_at_scrub; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_notification_deliveries_sent_at_scrub ON public.notification_deliveries USING btree (sent_at) WHERE ((status = 'SENT'::text) AND (sent_at IS NOT NULL));


--
-- Name: INDEX idx_notification_deliveries_sent_at_scrub; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON INDEX public.idx_notification_deliveries_sent_at_scrub IS 'B2 — backs nightly body scrub UPDATE on notification_deliveries (status=SENT, sent_at < cutoff).';


--
-- Name: idx_notification_email_engagement_delivery_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_notification_email_engagement_delivery_id ON public.notification_email_engagement USING btree (delivery_id);


--
-- Name: idx_notification_email_engagement_received_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_notification_email_engagement_received_at ON public.notification_email_engagement USING btree (received_at);


--
-- Name: idx_notification_email_engagement_template_action; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_notification_email_engagement_template_action ON public.notification_email_engagement USING btree (template, action, occurred_at);


--
-- Name: idx_notification_email_engagement_user_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_notification_email_engagement_user_id ON public.notification_email_engagement USING btree (user_id);


--
-- Name: idx_notification_email_webhook_dedup_cleanup_after; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_notification_email_webhook_dedup_cleanup_after ON public.notification_email_webhook_dedup USING btree (cleanup_after);


--
-- Name: idx_notification_email_webhook_dedup_provider_message; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_notification_email_webhook_dedup_provider_message ON public.notification_email_webhook_dedup USING btree (provider_message_id);


--
-- Name: idx_otp_codes_expires_cleanup; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_otp_codes_expires_cleanup ON public.otp_codes USING btree (expires_at) WHERE (verified_at IS NULL);


--
-- Name: idx_otp_codes_identifier_type; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_otp_codes_identifier_type ON public.otp_codes USING btree (identifier, type);


--
-- Name: idx_outbox_events_dead_lettered; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_outbox_events_dead_lettered ON public.outbox_events USING btree (dead_lettered_at DESC) WHERE (dead_lettered_at IS NOT NULL);


--
-- Name: idx_outbox_events_unprocessed_live; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_outbox_events_unprocessed_live ON public.outbox_events USING btree (created_at) WHERE ((processed_at IS NULL) AND (dead_lettered_at IS NULL));


--
-- Name: idx_outbox_handler_runs_stuck; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_outbox_handler_runs_stuck ON public.outbox_handler_runs USING btree (attempts DESC, last_attempted_at) WHERE ((processed_at IS NULL) AND (attempts >= 5));


--
-- Name: idx_outbox_handler_runs_unprocessed; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_outbox_handler_runs_unprocessed ON public.outbox_handler_runs USING btree (outbox_event_id) WHERE (processed_at IS NULL);


--
-- Name: idx_payment_reconfirmation_intents_saved_payment_method_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_payment_reconfirmation_intents_saved_payment_method_id ON public.payment_reconfirmation_intents USING btree (saved_payment_method_id);


--
-- Name: idx_payment_reconfirmation_intents_user_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_payment_reconfirmation_intents_user_id ON public.payment_reconfirmation_intents USING btree (user_id);


--
-- Name: idx_payments_booking_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_payments_booking_id ON public.payments USING btree (booking_id);


--
-- Name: idx_payments_creating; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_payments_creating ON public.payments USING btree (created_at) WHERE (status = 'CREATING'::text);


--
-- Name: idx_payments_pending_stale; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_payments_pending_stale ON public.payments USING btree (created_at) WHERE (status = 'PENDING'::text);


--
-- Name: idx_payments_provider_payment_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_payments_provider_payment_id ON public.payments USING btree (provider_payment_id) WHERE (provider_payment_id IS NOT NULL);


--
-- Name: idx_payments_reconfirmation_intent_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_payments_reconfirmation_intent_id ON public.payments USING btree (reconfirmation_intent_id) WHERE (reconfirmation_intent_id IS NOT NULL);


--
-- Name: idx_payments_saved_payment_method_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_payments_saved_payment_method_id ON public.payments USING btree (saved_payment_method_id) WHERE (saved_payment_method_id IS NOT NULL);


--
-- Name: idx_payments_status_authorized_hold; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_payments_status_authorized_hold ON public.payments USING btree (status, hold_expires_at) WHERE (status = 'AUTHORIZED'::text);


--
-- Name: idx_payouts_master_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_payouts_master_id ON public.payouts USING btree (master_id);


--
-- Name: idx_payouts_master_user_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_payouts_master_user_id ON public.payouts USING btree (master_user_id);


--
-- Name: idx_payouts_status_available; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_payouts_status_available ON public.payouts USING btree (status, available_at) WHERE (status = 'PENDING'::text);


--
-- Name: idx_payouts_status_processing; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_payouts_status_processing ON public.payouts USING btree (status) WHERE (status = 'PROCESSING'::text);


--
-- Name: idx_pending_email_changes_reaper; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_pending_email_changes_reaper ON public.pending_email_changes USING btree (revert_expires_at) WHERE ((finalized_at IS NULL) AND (reverted_at IS NULL) AND (revoked_at IS NULL));


--
-- Name: idx_pending_email_changes_user; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_pending_email_changes_user ON public.pending_email_changes USING btree (user_id);


--
-- Name: idx_pending_phone_changes_reaper; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_pending_phone_changes_reaper ON public.pending_phone_changes USING btree (revert_expires_at) WHERE ((finalized_at IS NULL) AND (reverted_at IS NULL) AND (revoked_at IS NULL));


--
-- Name: idx_pending_phone_changes_user; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_pending_phone_changes_user ON public.pending_phone_changes USING btree (user_id);


--
-- Name: idx_portfolio_photos_rejected; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_portfolio_photos_rejected ON public.master_portfolio_photos USING btree (master_id) WHERE (moderation_status = 'REJECTED'::text);


--
-- Name: idx_pri_booking; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_pri_booking ON public.payment_reconfirmation_intents USING btree (booking_id) WHERE (status = 'PENDING'::text);


--
-- Name: idx_promo_codes_active; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_promo_codes_active ON public.promo_codes USING btree (status) WHERE (status = 'ACTIVE'::text);


--
-- Name: idx_promo_codes_owner; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_promo_codes_owner ON public.promo_codes USING btree (owner_user_id) WHERE (owner_user_id IS NOT NULL);


--
-- Name: idx_promo_usages_active; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_promo_usages_active ON public.promo_usages USING btree (promo_code_id, status) WHERE (status = ANY (ARRAY['APPLIED'::text, 'CONSUMED'::text]));


--
-- Name: idx_promo_usages_code; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_promo_usages_code ON public.promo_usages USING btree (promo_code_id);


--
-- Name: idx_promo_usages_user; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_promo_usages_user ON public.promo_usages USING btree (user_id);


--
-- Name: idx_push_delivery_attempts_delivery; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_push_delivery_attempts_delivery ON public.push_delivery_attempts USING btree (delivery_id);


--
-- Name: idx_push_delivery_attempts_push_endpoint_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_push_delivery_attempts_push_endpoint_id ON public.push_delivery_attempts USING btree (push_endpoint_id);


--
-- Name: idx_push_endpoints_active; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_push_endpoints_active ON public.push_endpoints USING btree (user_id, status) WHERE (status = 'ACTIVE'::text);


--
-- Name: idx_push_endpoints_user; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_push_endpoints_user ON public.push_endpoints USING btree (user_id);


--
-- Name: idx_recurring_bookings_active; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_recurring_bookings_active ON public.recurring_bookings USING btree (status, next_occurrence_date) WHERE (status = 'ACTIVE'::text);


--
-- Name: idx_recurring_bookings_client; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_recurring_bookings_client ON public.recurring_bookings USING btree (client_id);


--
-- Name: idx_recurring_bookings_master; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_recurring_bookings_master ON public.recurring_bookings USING btree (master_id);


--
-- Name: idx_recurring_bookings_service_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_recurring_bookings_service_id ON public.recurring_bookings USING btree (service_id);


--
-- Name: idx_recurring_bookings_unique_active; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX idx_recurring_bookings_unique_active ON public.recurring_bookings USING btree (client_id, master_id, service_id, day_of_week, preferred_time) WHERE (status = 'ACTIVE'::text);


--
-- Name: idx_refresh_tokens_expires_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_refresh_tokens_expires_at ON public.refresh_tokens USING btree (expires_at);


--
-- Name: idx_refresh_tokens_user_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_refresh_tokens_user_id ON public.refresh_tokens USING btree (user_id);


--
-- Name: idx_refresh_tokens_user_last_used; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_refresh_tokens_user_last_used ON public.refresh_tokens USING btree (user_id, last_used_at DESC);


--
-- Name: idx_refunds_payment_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_refunds_payment_id ON public.refunds USING btree (payment_id);


--
-- Name: idx_refunds_provider_operation_key; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_refunds_provider_operation_key ON public.refunds USING btree (provider_operation_key) WHERE (provider_operation_key IS NOT NULL);


--
-- Name: idx_refunds_status_created_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_refunds_status_created_at ON public.refunds USING btree (status, created_at);


--
-- Name: idx_reg_pending_expires_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_reg_pending_expires_at ON public.registration_pending_tokens USING btree (expires_at) WHERE (consumed_at IS NULL);


--
-- Name: idx_retention_reminders_converted_booking_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_retention_reminders_converted_booking_id ON public.retention_reminders USING btree (converted_booking_id);


--
-- Name: idx_retention_reminders_lookup; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_retention_reminders_lookup ON public.retention_reminders USING btree (client_id, master_id, created_at DESC);


--
-- Name: idx_retention_reminders_master_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_retention_reminders_master_id ON public.retention_reminders USING btree (master_id);


--
-- Name: idx_retention_reminders_service_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_retention_reminders_service_id ON public.retention_reminders USING btree (service_id);


--
-- Name: idx_retention_reminders_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_retention_reminders_status ON public.retention_reminders USING btree (status, created_at);


--
-- Name: idx_review_photos_review; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_review_photos_review ON public.review_photos USING btree (review_id);


--
-- Name: idx_reviews_client_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_reviews_client_id ON public.reviews USING btree (client_id);


--
-- Name: idx_reviews_master_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_reviews_master_id ON public.reviews USING btree (master_id);


--
-- Name: idx_reviews_moderated_by; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_reviews_moderated_by ON public.reviews USING btree (moderated_by) WHERE (moderated_by IS NOT NULL);


--
-- Name: idx_reviews_moderation_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_reviews_moderation_status ON public.reviews USING btree (moderation_status);


--
-- Name: idx_salon_master_services_master_service_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_salon_master_services_master_service_id ON public.salon_master_services USING btree (master_service_id) WHERE (master_service_id IS NOT NULL);


--
-- Name: idx_salon_masters_salon; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_salon_masters_salon ON public.salon_masters USING btree (salon_id);


--
-- Name: idx_salon_services_salon; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_salon_services_salon ON public.salon_services USING btree (salon_id);


--
-- Name: idx_salons_location; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_salons_location ON public.salons USING gist (((location)::public.geometry));


--
-- Name: idx_salons_location_geog; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_salons_location_geog ON public.salons USING gist (location);


--
-- Name: idx_salons_owner; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_salons_owner ON public.salons USING btree (owner_id);


--
-- Name: idx_schedule_exceptions_master_date; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_schedule_exceptions_master_date ON public.master_schedule_exceptions USING btree (master_id, exception_date);


--
-- Name: idx_service_packages_master; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_service_packages_master ON public.service_packages USING btree (master_id) WHERE is_active;


--
-- Name: idx_service_packages_service_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_service_packages_service_id ON public.service_packages USING btree (service_id);


--
-- Name: idx_service_variants_service; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_service_variants_service ON public.service_variants USING btree (service_id) WHERE is_active;


--
-- Name: idx_sm_schedules_master; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_sm_schedules_master ON public.salon_master_schedules USING btree (salon_master_id);


--
-- Name: idx_sm_services_master; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_sm_services_master ON public.salon_master_services USING btree (salon_master_id);


--
-- Name: idx_sm_services_salon_service; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_sm_services_salon_service ON public.salon_master_services USING btree (salon_service_id);


--
-- Name: idx_smse_master_date; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_smse_master_date ON public.salon_master_schedule_exceptions USING btree (salon_master_id, exception_date);


--
-- Name: idx_smtb_master_range; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_smtb_master_range ON public.salon_master_time_blocks USING btree (salon_master_id, starts_at, ends_at);


--
-- Name: idx_spm_user_active; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_spm_user_active ON public.saved_payment_methods USING btree (user_id) WHERE (status = 'ACTIVE'::text);


--
-- Name: idx_srgr_approved_by; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_srgr_approved_by ON public.staff_role_grant_requests USING btree (approved_by_user_id);


--
-- Name: idx_srgr_requested_by; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_srgr_requested_by ON public.staff_role_grant_requests USING btree (requested_by_user_id);


--
-- Name: idx_srgr_status_created; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_srgr_status_created ON public.staff_role_grant_requests USING btree (status, created_at);


--
-- Name: idx_staff_invite_tokens_created_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_staff_invite_tokens_created_at ON public.staff_invite_tokens USING btree (created_at);


--
-- Name: idx_staff_invite_tokens_identifier_created; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_staff_invite_tokens_identifier_created ON public.staff_invite_tokens USING btree (identifier, created_at);


--
-- Name: idx_staff_recovery_codes_user; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_staff_recovery_codes_user ON public.staff_recovery_codes USING btree (user_id);


--
-- Name: idx_support_tickets_assigned_to; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_support_tickets_assigned_to ON public.support_tickets USING btree (assigned_to);


--
-- Name: idx_support_tickets_author; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_support_tickets_author ON public.support_tickets USING btree (author_id);


--
-- Name: idx_support_tickets_booking; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_support_tickets_booking ON public.support_tickets USING btree (booking_id) WHERE (booking_id IS NOT NULL);


--
-- Name: idx_support_tickets_first_reply_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_support_tickets_first_reply_at ON public.support_tickets USING btree (first_reply_at);


--
-- Name: idx_support_tickets_resolved_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_support_tickets_resolved_at ON public.support_tickets USING btree (resolved_at);


--
-- Name: idx_support_tickets_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_support_tickets_status ON public.support_tickets USING btree (status);


--
-- Name: idx_support_tickets_updated; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_support_tickets_updated ON public.support_tickets USING btree (updated_at DESC);


--
-- Name: idx_tcm_thread_time; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_tcm_thread_time ON public.team_chat_messages USING btree (thread_id, created_at);


--
-- Name: idx_td_trust_expires; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_td_trust_expires ON public.trusted_devices USING btree (trust_expires_at) WHERE (trust_status = 'TRUSTED'::text);


--
-- Name: idx_td_user_trusted; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_td_user_trusted ON public.trusted_devices USING btree (user_id) WHERE (trust_status = 'TRUSTED'::text);


--
-- Name: idx_team_chat_messages_booking_ref_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_team_chat_messages_booking_ref_id ON public.team_chat_messages USING btree (booking_ref_id);


--
-- Name: idx_team_chat_messages_sender_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_team_chat_messages_sender_id ON public.team_chat_messages USING btree (sender_id);


--
-- Name: idx_team_chat_reads_last_read_msg; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_team_chat_reads_last_read_msg ON public.team_chat_reads USING btree (last_read_message_id) WHERE (last_read_message_id IS NOT NULL);


--
-- Name: idx_team_chat_reads_thread_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_team_chat_reads_thread_id ON public.team_chat_reads USING btree (thread_id);


--
-- Name: idx_telegram_link_tokens_token; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_telegram_link_tokens_token ON public.telegram_link_tokens USING btree (token);


--
-- Name: idx_telegram_link_tokens_user_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_telegram_link_tokens_user_id ON public.telegram_link_tokens USING btree (user_id);


--
-- Name: idx_tg_login_sessions_token; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_tg_login_sessions_token ON public.telegram_login_sessions USING btree (session_token);


--
-- Name: idx_ticket_replies_author_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_ticket_replies_author_id ON public.ticket_replies USING btree (author_id);


--
-- Name: idx_ticket_replies_ticket; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_ticket_replies_ticket ON public.ticket_replies USING btree (ticket_id);


--
-- Name: idx_time_blocks_master_range; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_time_blocks_master_range ON public.master_time_blocks USING btree (master_id, starts_at, ends_at);


--
-- Name: idx_trusted_devices_user_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_trusted_devices_user_id ON public.trusted_devices USING btree (user_id);


--
-- Name: idx_user_auth_identities_email_partial; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_user_auth_identities_email_partial ON public.user_auth_identities USING btree (user_id) WHERE (provider = 'EMAIL'::text);


--
-- Name: idx_user_auth_identities_user_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_user_auth_identities_user_id ON public.user_auth_identities USING btree (user_id);


--
-- Name: idx_user_legal_acceptances_active; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_user_legal_acceptances_active ON public.user_legal_acceptances USING btree (user_id, document_id) WHERE (withdrawn_at IS NULL);


--
-- Name: idx_user_legal_acceptances_document; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_user_legal_acceptances_document ON public.user_legal_acceptances USING btree (document_id);


--
-- Name: idx_user_legal_acceptances_user_recent; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_user_legal_acceptances_user_recent ON public.user_legal_acceptances USING btree (user_id, accepted_at DESC);


--
-- Name: idx_user_saved_addresses_home; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX idx_user_saved_addresses_home ON public.user_saved_addresses USING btree (user_id) WHERE ((label)::text = 'HOME'::text);


--
-- Name: idx_user_saved_addresses_user_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_user_saved_addresses_user_id ON public.user_saved_addresses USING btree (user_id);


--
-- Name: idx_user_saved_addresses_work; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX idx_user_saved_addresses_work ON public.user_saved_addresses USING btree (user_id) WHERE ((label)::text = 'WORK'::text);


--
-- Name: idx_users_lower_name_trgm; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_users_lower_name_trgm ON public.users USING gin (lower(name) public.gin_trgm_ops);


--
-- Name: idx_users_role_active_partial; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_users_role_active_partial ON public.users USING btree (role) WHERE ((status = 'ACTIVE'::text) AND (deletion_finalized_at IS NULL));


--
-- Name: idx_users_role_expires_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_users_role_expires_at ON public.users USING btree (role_expires_at) WHERE (role_expires_at IS NOT NULL);


--
-- Name: idx_visit_photos_booking; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_visit_photos_booking ON public.visit_photos USING btree (booking_id);


--
-- Name: idx_visit_photos_client; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_visit_photos_client ON public.visit_photos USING btree (master_id, client_id, created_at DESC);


--
-- Name: idx_visit_photos_client_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_visit_photos_client_id ON public.visit_photos USING btree (client_id);


--
-- Name: idx_waitlist_client_active; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_waitlist_client_active ON public.waitlist_entries USING btree (client_id) WHERE (status = ANY (ARRAY['ACTIVE'::text, 'OFFERED'::text]));


--
-- Name: idx_waitlist_entries_converted_booking_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_waitlist_entries_converted_booking_id ON public.waitlist_entries USING btree (converted_booking_id);


--
-- Name: idx_waitlist_entries_service_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_waitlist_entries_service_id ON public.waitlist_entries USING btree (service_id);


--
-- Name: idx_waitlist_expires; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_waitlist_expires ON public.waitlist_entries USING btree (expires_at) WHERE (status = 'ACTIVE'::text);


--
-- Name: idx_waitlist_master_date_active; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_waitlist_master_date_active ON public.waitlist_entries USING btree (master_id, desired_date) WHERE (status = 'ACTIVE'::text);


--
-- Name: idx_waitlist_master_date_offered; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_waitlist_master_date_offered ON public.waitlist_entries USING btree (master_id, desired_date) WHERE (status = 'OFFERED'::text);


--
-- Name: idx_waitlist_offer_expires; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_waitlist_offer_expires ON public.waitlist_entries USING btree (offer_expires_at) WHERE (status = 'OFFERED'::text);


--
-- Name: idx_webauthn_credentials_user; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_webauthn_credentials_user ON public.webauthn_credentials USING btree (user_id);


--
-- Name: idx_webhook_events_processed_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_webhook_events_processed_at ON public.webhook_events USING btree (processed_at) WHERE (processed_at IS NOT NULL);


--
-- Name: idx_webhook_events_ready; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_webhook_events_ready ON public.webhook_events USING btree (received_at) WHERE (processed_at IS NULL);


--
-- Name: uq_cbi_pending_external; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_cbi_pending_external ON public.card_binding_intents USING btree (external_payment_id) WHERE ((status = 'PENDING'::text) AND (external_payment_id IS NOT NULL));


--
-- Name: uq_consent_device_anon; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_consent_device_anon ON public.consent_preferences USING btree (device_id) WHERE (user_id IS NULL);


--
-- Name: uq_consent_user; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_consent_user ON public.consent_preferences USING btree (user_id) WHERE (user_id IS NOT NULL);


--
-- Name: uq_pending_email_changes_new_email_active; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_pending_email_changes_new_email_active ON public.pending_email_changes USING btree (new_email) WHERE ((reverted_at IS NULL) AND (finalized_at IS NULL) AND (revoked_at IS NULL));


--
-- Name: uq_pending_email_changes_token_active; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_pending_email_changes_token_active ON public.pending_email_changes USING btree (revert_token_hash) WHERE ((reverted_at IS NULL) AND (finalized_at IS NULL) AND (revoked_at IS NULL));


--
-- Name: uq_pending_phone_changes_new_phone_active; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_pending_phone_changes_new_phone_active ON public.pending_phone_changes USING btree (new_phone) WHERE ((reverted_at IS NULL) AND (finalized_at IS NULL) AND (revoked_at IS NULL));


--
-- Name: uq_pending_phone_changes_token_active; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_pending_phone_changes_token_active ON public.pending_phone_changes USING btree (revert_token_hash) WHERE ((reverted_at IS NULL) AND (finalized_at IS NULL) AND (revoked_at IS NULL));


--
-- Name: uq_pri_payment; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_pri_payment ON public.payment_reconfirmation_intents USING btree (payment_id) WHERE (payment_id IS NOT NULL);


--
-- Name: uq_refunds_payment_pending; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_refunds_payment_pending ON public.refunds USING btree (payment_id) WHERE (status = 'PENDING'::text);


--
-- Name: uq_reg_pending_active_per_identifier; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_reg_pending_active_per_identifier ON public.registration_pending_tokens USING btree (provider, provider_user_id) WHERE (consumed_at IS NULL);


--
-- Name: uq_salon_master_service_active; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_salon_master_service_active ON public.salon_master_services USING btree (salon_master_id, salon_service_id) WHERE (is_active = true);


--
-- Name: uq_service_variant_active_name; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_service_variant_active_name ON public.service_variants USING btree (service_id, lower(name)) WHERE (is_active = true);


--
-- Name: uq_spm_provider_method; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_spm_provider_method ON public.saved_payment_methods USING btree (provider, provider_payment_method_id);


--
-- Name: uq_spm_user_card_active; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_spm_user_card_active ON public.saved_payment_methods USING btree (user_id, card_type, card_last4, card_expiry_month, card_expiry_year) WHERE ((status = 'ACTIVE'::text) AND (card_last4 IS NOT NULL));


--
-- Name: uq_spm_user_default; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_spm_user_default ON public.saved_payment_methods USING btree (user_id) WHERE ((is_default = true) AND (status = 'ACTIVE'::text));


--
-- Name: uq_td_user_device; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_td_user_device ON public.trusted_devices USING btree (user_id, device_id);


--
-- Name: ux_magic_link_tokens_token_hash; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX ux_magic_link_tokens_token_hash ON public.magic_link_tokens USING btree (token_hash);


--
-- Name: ux_srgr_one_pending_per_target; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX ux_srgr_one_pending_per_target ON public.staff_role_grant_requests USING btree (target_user_id) WHERE (status = 'PENDING'::text);


--
-- Name: ux_staff_invite_tokens_token_hash; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX ux_staff_invite_tokens_token_hash ON public.staff_invite_tokens USING btree (token_hash);


--
-- Name: ux_staff_recovery_codes_code_hash; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX ux_staff_recovery_codes_code_hash ON public.staff_recovery_codes USING btree (code_hash);


--
-- Name: ux_webauthn_credentials_credential_id; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX ux_webauthn_credentials_credential_id ON public.webauthn_credentials USING btree (credential_id);


--
-- Name: audit_events audit_events_hash_chain_trigger; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER audit_events_hash_chain_trigger BEFORE INSERT ON public.audit_events FOR EACH ROW EXECUTE FUNCTION public.audit_events_hash_chain_fn();


--
-- Name: master_profiles trg_master_location; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER trg_master_location BEFORE INSERT OR UPDATE OF latitude, longitude ON public.master_profiles FOR EACH ROW EXECUTE FUNCTION public.update_master_location();


--
-- Name: salons trg_salon_location; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER trg_salon_location BEFORE INSERT OR UPDATE OF latitude, longitude ON public.salons FOR EACH ROW EXECUTE FUNCTION public.update_salon_location();


--
-- Name: alert_incidents alert_incidents_acknowledged_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.alert_incidents
    ADD CONSTRAINT alert_incidents_acknowledged_by_fkey FOREIGN KEY (acknowledged_by) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: analytics_events analytics_events_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.analytics_events
    ADD CONSTRAINT analytics_events_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: audit_events audit_events_actor_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.audit_events
    ADD CONSTRAINT audit_events_actor_id_fkey FOREIGN KEY (actor_id) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: booking_chat_threads booking_chat_threads_booking_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.booking_chat_threads
    ADD CONSTRAINT booking_chat_threads_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id) ON DELETE CASCADE;


--
-- Name: booking_intents booking_intents_client_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.booking_intents
    ADD CONSTRAINT booking_intents_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: booking_intents booking_intents_converted_booking_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.booking_intents
    ADD CONSTRAINT booking_intents_converted_booking_id_fkey FOREIGN KEY (converted_booking_id) REFERENCES public.bookings(id) ON DELETE SET NULL;


--
-- Name: booking_intents booking_intents_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.booking_intents
    ADD CONSTRAINT booking_intents_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;


--
-- Name: booking_intents booking_intents_service_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.booking_intents
    ADD CONSTRAINT booking_intents_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id) ON DELETE SET NULL;


--
-- Name: booking_intents booking_intents_variant_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.booking_intents
    ADD CONSTRAINT booking_intents_variant_id_fkey FOREIGN KEY (variant_id) REFERENCES public.service_variants(id) ON DELETE SET NULL;


--
-- Name: booking_services booking_services_booking_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.booking_services
    ADD CONSTRAINT booking_services_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id) ON DELETE CASCADE;


--
-- Name: booking_services booking_services_service_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.booking_services
    ADD CONSTRAINT booking_services_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id) ON DELETE SET NULL;


--
-- Name: booking_services booking_services_variant_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.booking_services
    ADD CONSTRAINT booking_services_variant_id_fkey FOREIGN KEY (variant_id) REFERENCES public.service_variants(id) ON DELETE SET NULL;


--
-- Name: bookings bookings_client_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id) ON DELETE RESTRICT;


--
-- Name: bookings bookings_client_package_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_client_package_id_fkey FOREIGN KEY (client_package_id) REFERENCES public.client_packages(id);


--
-- Name: bookings bookings_gift_card_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_gift_card_id_fkey FOREIGN KEY (gift_card_id) REFERENCES public.gift_cards(id);


--
-- Name: bookings bookings_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE RESTRICT;


--
-- Name: bookings bookings_promo_code_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_promo_code_id_fkey FOREIGN KEY (promo_code_id) REFERENCES public.promo_codes(id);


--
-- Name: bookings bookings_recurring_booking_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_recurring_booking_id_fkey FOREIGN KEY (recurring_booking_id) REFERENCES public.recurring_bookings(id);


--
-- Name: bookings bookings_salon_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_salon_master_id_fkey FOREIGN KEY (salon_master_id) REFERENCES public.salon_masters(id) ON DELETE SET NULL;


--
-- Name: bookings bookings_service_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id) ON DELETE RESTRICT;


--
-- Name: bookings bookings_variant_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_variant_id_fkey FOREIGN KEY (variant_id) REFERENCES public.service_variants(id);


--
-- Name: card_binding_intents card_binding_intents_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.card_binding_intents
    ADD CONSTRAINT card_binding_intents_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);


--
-- Name: chat_messages chat_messages_sender_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chat_messages
    ADD CONSTRAINT chat_messages_sender_id_fkey FOREIGN KEY (sender_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: chat_messages chat_messages_thread_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chat_messages
    ADD CONSTRAINT chat_messages_thread_id_fkey FOREIGN KEY (thread_id) REFERENCES public.booking_chat_threads(id) ON DELETE CASCADE;


--
-- Name: chat_read_cursors chat_read_cursors_thread_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chat_read_cursors
    ADD CONSTRAINT chat_read_cursors_thread_id_fkey FOREIGN KEY (thread_id) REFERENCES public.booking_chat_threads(id) ON DELETE CASCADE;


--
-- Name: chat_read_cursors chat_read_cursors_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chat_read_cursors
    ADD CONSTRAINT chat_read_cursors_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: client_notes client_notes_client_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.client_notes
    ADD CONSTRAINT client_notes_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: client_notes client_notes_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.client_notes
    ADD CONSTRAINT client_notes_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;


--
-- Name: client_packages client_packages_client_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.client_packages
    ADD CONSTRAINT client_packages_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id);


--
-- Name: client_packages client_packages_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.client_packages
    ADD CONSTRAINT client_packages_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);


--
-- Name: client_packages client_packages_package_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.client_packages
    ADD CONSTRAINT client_packages_package_id_fkey FOREIGN KEY (package_id) REFERENCES public.service_packages(id);


--
-- Name: client_packages client_packages_payment_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.client_packages
    ADD CONSTRAINT client_packages_payment_id_fkey FOREIGN KEY (payment_id) REFERENCES public.payments(id);


--
-- Name: client_packages client_packages_service_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.client_packages
    ADD CONSTRAINT client_packages_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id);


--
-- Name: client_tag_assignments client_tag_assignments_client_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.client_tag_assignments
    ADD CONSTRAINT client_tag_assignments_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: client_tag_assignments client_tag_assignments_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.client_tag_assignments
    ADD CONSTRAINT client_tag_assignments_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;


--
-- Name: client_tag_assignments client_tag_assignments_tag_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.client_tag_assignments
    ADD CONSTRAINT client_tag_assignments_tag_id_fkey FOREIGN KEY (tag_id) REFERENCES public.master_tags(id) ON DELETE CASCADE;


--
-- Name: consent_audit_log consent_audit_log_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.consent_audit_log
    ADD CONSTRAINT consent_audit_log_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: consent_preferences consent_preferences_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.consent_preferences
    ADD CONSTRAINT consent_preferences_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: email_campaign_sends email_campaign_sends_campaign_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.email_campaign_sends
    ADD CONSTRAINT email_campaign_sends_campaign_id_fkey FOREIGN KEY (campaign_id) REFERENCES public.email_campaigns(id) ON DELETE CASCADE;


--
-- Name: email_campaign_sends email_campaign_sends_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.email_campaign_sends
    ADD CONSTRAINT email_campaign_sends_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: email_campaigns email_campaigns_approved_by_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.email_campaigns
    ADD CONSTRAINT email_campaigns_approved_by_user_id_fkey FOREIGN KEY (approved_by_user_id) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: email_campaigns email_campaigns_created_by_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.email_campaigns
    ADD CONSTRAINT email_campaigns_created_by_user_id_fkey FOREIGN KEY (created_by_user_id) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: favorites favorites_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.favorites
    ADD CONSTRAINT favorites_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;


--
-- Name: favorites favorites_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.favorites
    ADD CONSTRAINT favorites_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: gift_card_usages gift_card_usages_booking_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.gift_card_usages
    ADD CONSTRAINT gift_card_usages_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id);


--
-- Name: gift_card_usages gift_card_usages_gift_card_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.gift_card_usages
    ADD CONSTRAINT gift_card_usages_gift_card_id_fkey FOREIGN KEY (gift_card_id) REFERENCES public.gift_cards(id);


--
-- Name: gift_cards gift_cards_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.gift_cards
    ADD CONSTRAINT gift_cards_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);


--
-- Name: gift_cards gift_cards_payment_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.gift_cards
    ADD CONSTRAINT gift_cards_payment_id_fkey FOREIGN KEY (payment_id) REFERENCES public.payments(id);


--
-- Name: gift_cards gift_cards_purchaser_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.gift_cards
    ADD CONSTRAINT gift_cards_purchaser_id_fkey FOREIGN KEY (purchaser_id) REFERENCES public.users(id);


--
-- Name: gift_cards gift_cards_redeemed_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.gift_cards
    ADD CONSTRAINT gift_cards_redeemed_by_fkey FOREIGN KEY (redeemed_by) REFERENCES public.users(id);


--
-- Name: inbox_notifications inbox_notifications_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.inbox_notifications
    ADD CONSTRAINT inbox_notifications_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: intake_forms intake_forms_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.intake_forms
    ADD CONSTRAINT intake_forms_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;


--
-- Name: intake_forms intake_forms_service_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.intake_forms
    ADD CONSTRAINT intake_forms_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id) ON DELETE CASCADE;


--
-- Name: intake_responses intake_responses_booking_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.intake_responses
    ADD CONSTRAINT intake_responses_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id) ON DELETE CASCADE;


--
-- Name: intake_responses intake_responses_form_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.intake_responses
    ADD CONSTRAINT intake_responses_form_id_fkey FOREIGN KEY (form_id) REFERENCES public.intake_forms(id);


--
-- Name: master_payout_settings master_payout_settings_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_payout_settings
    ADD CONSTRAINT master_payout_settings_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);


--
-- Name: master_portfolio_photos master_portfolio_photos_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_portfolio_photos
    ADD CONSTRAINT master_portfolio_photos_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;


--
-- Name: master_portfolio_photos master_portfolio_photos_service_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_portfolio_photos
    ADD CONSTRAINT master_portfolio_photos_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id);


--
-- Name: master_profiles master_profiles_salon_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_profiles
    ADD CONSTRAINT master_profiles_salon_id_fkey FOREIGN KEY (salon_id) REFERENCES public.salons(id);


--
-- Name: master_profiles master_profiles_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_profiles
    ADD CONSTRAINT master_profiles_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: master_schedule_exceptions master_schedule_exceptions_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_schedule_exceptions
    ADD CONSTRAINT master_schedule_exceptions_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;


--
-- Name: master_schedules master_schedules_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_schedules
    ADD CONSTRAINT master_schedules_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;


--
-- Name: master_services master_services_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_services
    ADD CONSTRAINT master_services_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;


--
-- Name: master_slug_history master_slug_history_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_slug_history
    ADD CONSTRAINT master_slug_history_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;


--
-- Name: master_tags master_tags_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_tags
    ADD CONSTRAINT master_tags_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;


--
-- Name: master_time_blocks master_time_blocks_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.master_time_blocks
    ADD CONSTRAINT master_time_blocks_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;


--
-- Name: notification_category_opt_outs notification_category_opt_outs_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.notification_category_opt_outs
    ADD CONSTRAINT notification_category_opt_outs_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);


--
-- Name: notification_deliveries notification_deliveries_campaign_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.notification_deliveries
    ADD CONSTRAINT notification_deliveries_campaign_id_fkey FOREIGN KEY (campaign_id) REFERENCES public.email_campaigns(id) ON DELETE SET NULL;


--
-- Name: notification_deliveries notification_deliveries_campaign_send_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.notification_deliveries
    ADD CONSTRAINT notification_deliveries_campaign_send_id_fkey FOREIGN KEY (campaign_send_id) REFERENCES public.email_campaign_sends(id) ON DELETE SET NULL;


--
-- Name: notification_deliveries notification_deliveries_outbox_event_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.notification_deliveries
    ADD CONSTRAINT notification_deliveries_outbox_event_id_fkey FOREIGN KEY (outbox_event_id) REFERENCES public.outbox_events(id) ON DELETE SET NULL;


--
-- Name: notification_deliveries notification_deliveries_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.notification_deliveries
    ADD CONSTRAINT notification_deliveries_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: notification_email_engagement notification_email_engagement_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.notification_email_engagement
    ADD CONSTRAINT notification_email_engagement_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: outbox_handler_runs outbox_handler_runs_outbox_event_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.outbox_handler_runs
    ADD CONSTRAINT outbox_handler_runs_outbox_event_id_fkey FOREIGN KEY (outbox_event_id) REFERENCES public.outbox_events(id) ON DELETE CASCADE;


--
-- Name: payment_reconfirmation_intents payment_reconfirmation_intents_booking_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payment_reconfirmation_intents
    ADD CONSTRAINT payment_reconfirmation_intents_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id);


--
-- Name: payment_reconfirmation_intents payment_reconfirmation_intents_payment_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payment_reconfirmation_intents
    ADD CONSTRAINT payment_reconfirmation_intents_payment_id_fkey FOREIGN KEY (payment_id) REFERENCES public.payments(id);


--
-- Name: payment_reconfirmation_intents payment_reconfirmation_intents_saved_payment_method_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payment_reconfirmation_intents
    ADD CONSTRAINT payment_reconfirmation_intents_saved_payment_method_id_fkey FOREIGN KEY (saved_payment_method_id) REFERENCES public.saved_payment_methods(id);


--
-- Name: payment_reconfirmation_intents payment_reconfirmation_intents_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payment_reconfirmation_intents
    ADD CONSTRAINT payment_reconfirmation_intents_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);


--
-- Name: payments payments_booking_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id);


--
-- Name: payments payments_reconfirmation_intent_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_reconfirmation_intent_id_fkey FOREIGN KEY (reconfirmation_intent_id) REFERENCES public.payment_reconfirmation_intents(id);


--
-- Name: payments payments_saved_payment_method_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_saved_payment_method_id_fkey FOREIGN KEY (saved_payment_method_id) REFERENCES public.saved_payment_methods(id);


--
-- Name: payouts payouts_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payouts
    ADD CONSTRAINT payouts_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);


--
-- Name: payouts payouts_master_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payouts
    ADD CONSTRAINT payouts_master_user_id_fkey FOREIGN KEY (master_user_id) REFERENCES public.users(id);


--
-- Name: payouts payouts_payment_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.payouts
    ADD CONSTRAINT payouts_payment_id_fkey FOREIGN KEY (payment_id) REFERENCES public.payments(id);


--
-- Name: pending_email_changes pending_email_changes_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.pending_email_changes
    ADD CONSTRAINT pending_email_changes_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: pending_phone_changes pending_phone_changes_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.pending_phone_changes
    ADD CONSTRAINT pending_phone_changes_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: promo_codes promo_codes_owner_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.promo_codes
    ADD CONSTRAINT promo_codes_owner_user_id_fkey FOREIGN KEY (owner_user_id) REFERENCES public.users(id);


--
-- Name: promo_usages promo_usages_booking_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.promo_usages
    ADD CONSTRAINT promo_usages_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id);


--
-- Name: promo_usages promo_usages_promo_code_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.promo_usages
    ADD CONSTRAINT promo_usages_promo_code_id_fkey FOREIGN KEY (promo_code_id) REFERENCES public.promo_codes(id);


--
-- Name: promo_usages promo_usages_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.promo_usages
    ADD CONSTRAINT promo_usages_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);


--
-- Name: push_delivery_attempts push_delivery_attempts_delivery_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.push_delivery_attempts
    ADD CONSTRAINT push_delivery_attempts_delivery_id_fkey FOREIGN KEY (delivery_id) REFERENCES public.notification_deliveries(id) ON DELETE CASCADE;


--
-- Name: push_delivery_attempts push_delivery_attempts_push_endpoint_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.push_delivery_attempts
    ADD CONSTRAINT push_delivery_attempts_push_endpoint_id_fkey FOREIGN KEY (push_endpoint_id) REFERENCES public.push_endpoints(id) ON DELETE CASCADE;


--
-- Name: push_endpoints push_endpoints_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.push_endpoints
    ADD CONSTRAINT push_endpoints_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: recurring_bookings recurring_bookings_client_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.recurring_bookings
    ADD CONSTRAINT recurring_bookings_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id);


--
-- Name: recurring_bookings recurring_bookings_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.recurring_bookings
    ADD CONSTRAINT recurring_bookings_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);


--
-- Name: recurring_bookings recurring_bookings_service_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.recurring_bookings
    ADD CONSTRAINT recurring_bookings_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id);


--
-- Name: refresh_tokens refresh_tokens_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.refresh_tokens
    ADD CONSTRAINT refresh_tokens_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: refunds refunds_payment_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.refunds
    ADD CONSTRAINT refunds_payment_id_fkey FOREIGN KEY (payment_id) REFERENCES public.payments(id);


--
-- Name: retention_reminders retention_reminders_client_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.retention_reminders
    ADD CONSTRAINT retention_reminders_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id);


--
-- Name: retention_reminders retention_reminders_converted_booking_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.retention_reminders
    ADD CONSTRAINT retention_reminders_converted_booking_id_fkey FOREIGN KEY (converted_booking_id) REFERENCES public.bookings(id);


--
-- Name: retention_reminders retention_reminders_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.retention_reminders
    ADD CONSTRAINT retention_reminders_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);


--
-- Name: retention_reminders retention_reminders_service_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.retention_reminders
    ADD CONSTRAINT retention_reminders_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id);


--
-- Name: review_photos review_photos_review_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.review_photos
    ADD CONSTRAINT review_photos_review_id_fkey FOREIGN KEY (review_id) REFERENCES public.reviews(id) ON DELETE CASCADE;


--
-- Name: reviews reviews_booking_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reviews
    ADD CONSTRAINT reviews_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id);


--
-- Name: reviews reviews_client_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reviews
    ADD CONSTRAINT reviews_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id);


--
-- Name: reviews reviews_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reviews
    ADD CONSTRAINT reviews_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);


--
-- Name: reviews reviews_moderated_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reviews
    ADD CONSTRAINT reviews_moderated_by_fkey FOREIGN KEY (moderated_by) REFERENCES public.users(id);


--
-- Name: salon_master_schedule_exceptions salon_master_schedule_exceptions_salon_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salon_master_schedule_exceptions
    ADD CONSTRAINT salon_master_schedule_exceptions_salon_master_id_fkey FOREIGN KEY (salon_master_id) REFERENCES public.salon_masters(id) ON DELETE CASCADE;


--
-- Name: salon_master_schedules salon_master_schedules_salon_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salon_master_schedules
    ADD CONSTRAINT salon_master_schedules_salon_master_id_fkey FOREIGN KEY (salon_master_id) REFERENCES public.salon_masters(id) ON DELETE CASCADE;


--
-- Name: salon_master_services salon_master_services_master_service_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salon_master_services
    ADD CONSTRAINT salon_master_services_master_service_id_fkey FOREIGN KEY (master_service_id) REFERENCES public.master_services(id);


--
-- Name: salon_master_services salon_master_services_salon_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salon_master_services
    ADD CONSTRAINT salon_master_services_salon_master_id_fkey FOREIGN KEY (salon_master_id) REFERENCES public.salon_masters(id) ON DELETE CASCADE;


--
-- Name: salon_master_services salon_master_services_salon_service_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salon_master_services
    ADD CONSTRAINT salon_master_services_salon_service_id_fkey FOREIGN KEY (salon_service_id) REFERENCES public.salon_services(id);


--
-- Name: salon_master_time_blocks salon_master_time_blocks_salon_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salon_master_time_blocks
    ADD CONSTRAINT salon_master_time_blocks_salon_master_id_fkey FOREIGN KEY (salon_master_id) REFERENCES public.salon_masters(id) ON DELETE CASCADE;


--
-- Name: salon_masters salon_masters_salon_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salon_masters
    ADD CONSTRAINT salon_masters_salon_id_fkey FOREIGN KEY (salon_id) REFERENCES public.salons(id) ON DELETE CASCADE;


--
-- Name: salon_services salon_services_salon_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salon_services
    ADD CONSTRAINT salon_services_salon_id_fkey FOREIGN KEY (salon_id) REFERENCES public.salons(id) ON DELETE CASCADE;


--
-- Name: salons salons_owner_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.salons
    ADD CONSTRAINT salons_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES public.users(id);


--
-- Name: saved_payment_methods saved_payment_methods_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.saved_payment_methods
    ADD CONSTRAINT saved_payment_methods_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);


--
-- Name: service_packages service_packages_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.service_packages
    ADD CONSTRAINT service_packages_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;


--
-- Name: service_packages service_packages_service_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.service_packages
    ADD CONSTRAINT service_packages_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id);


--
-- Name: service_variants service_variants_service_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.service_variants
    ADD CONSTRAINT service_variants_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id) ON DELETE CASCADE;


--
-- Name: staff_recovery_codes staff_recovery_codes_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.staff_recovery_codes
    ADD CONSTRAINT staff_recovery_codes_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: staff_role_grant_requests staff_role_grant_requests_approved_by_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.staff_role_grant_requests
    ADD CONSTRAINT staff_role_grant_requests_approved_by_user_id_fkey FOREIGN KEY (approved_by_user_id) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: staff_role_grant_requests staff_role_grant_requests_requested_by_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.staff_role_grant_requests
    ADD CONSTRAINT staff_role_grant_requests_requested_by_user_id_fkey FOREIGN KEY (requested_by_user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: staff_role_grant_requests staff_role_grant_requests_target_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.staff_role_grant_requests
    ADD CONSTRAINT staff_role_grant_requests_target_user_id_fkey FOREIGN KEY (target_user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: support_tickets support_tickets_assigned_to_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.support_tickets
    ADD CONSTRAINT support_tickets_assigned_to_fkey FOREIGN KEY (assigned_to) REFERENCES public.users(id);


--
-- Name: support_tickets support_tickets_author_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.support_tickets
    ADD CONSTRAINT support_tickets_author_id_fkey FOREIGN KEY (author_id) REFERENCES public.users(id);


--
-- Name: support_tickets support_tickets_booking_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.support_tickets
    ADD CONSTRAINT support_tickets_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id);


--
-- Name: team_chat_messages team_chat_messages_booking_ref_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.team_chat_messages
    ADD CONSTRAINT team_chat_messages_booking_ref_id_fkey FOREIGN KEY (booking_ref_id) REFERENCES public.bookings(id);


--
-- Name: team_chat_messages team_chat_messages_sender_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.team_chat_messages
    ADD CONSTRAINT team_chat_messages_sender_id_fkey FOREIGN KEY (sender_id) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: team_chat_messages team_chat_messages_thread_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.team_chat_messages
    ADD CONSTRAINT team_chat_messages_thread_id_fkey FOREIGN KEY (thread_id) REFERENCES public.team_chat_threads(id) ON DELETE CASCADE;


--
-- Name: team_chat_reads team_chat_reads_last_read_message_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.team_chat_reads
    ADD CONSTRAINT team_chat_reads_last_read_message_id_fkey FOREIGN KEY (last_read_message_id) REFERENCES public.team_chat_messages(id);


--
-- Name: team_chat_reads team_chat_reads_thread_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.team_chat_reads
    ADD CONSTRAINT team_chat_reads_thread_id_fkey FOREIGN KEY (thread_id) REFERENCES public.team_chat_threads(id) ON DELETE CASCADE;


--
-- Name: team_chat_reads team_chat_reads_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.team_chat_reads
    ADD CONSTRAINT team_chat_reads_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: team_chat_threads team_chat_threads_salon_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.team_chat_threads
    ADD CONSTRAINT team_chat_threads_salon_id_fkey FOREIGN KEY (salon_id) REFERENCES public.salons(id) ON DELETE CASCADE;


--
-- Name: telegram_link_tokens telegram_link_tokens_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.telegram_link_tokens
    ADD CONSTRAINT telegram_link_tokens_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: ticket_replies ticket_replies_author_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.ticket_replies
    ADD CONSTRAINT ticket_replies_author_id_fkey FOREIGN KEY (author_id) REFERENCES public.users(id);


--
-- Name: ticket_replies ticket_replies_ticket_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.ticket_replies
    ADD CONSTRAINT ticket_replies_ticket_id_fkey FOREIGN KEY (ticket_id) REFERENCES public.support_tickets(id) ON DELETE CASCADE;


--
-- Name: trusted_devices trusted_devices_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.trusted_devices
    ADD CONSTRAINT trusted_devices_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);


--
-- Name: user_auth_identities user_auth_identities_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_auth_identities
    ADD CONSTRAINT user_auth_identities_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: user_legal_acceptances user_legal_acceptances_document_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_legal_acceptances
    ADD CONSTRAINT user_legal_acceptances_document_id_fkey FOREIGN KEY (document_id) REFERENCES public.legal_documents(id);


--
-- Name: user_legal_acceptances user_legal_acceptances_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_legal_acceptances
    ADD CONSTRAINT user_legal_acceptances_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: user_notification_preferences user_notification_preferences_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_notification_preferences
    ADD CONSTRAINT user_notification_preferences_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: user_notification_settings user_notification_settings_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_notification_settings
    ADD CONSTRAINT user_notification_settings_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: user_saved_addresses user_saved_addresses_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_saved_addresses
    ADD CONSTRAINT user_saved_addresses_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: visit_photos visit_photos_booking_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.visit_photos
    ADD CONSTRAINT visit_photos_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id) ON DELETE CASCADE;


--
-- Name: visit_photos visit_photos_client_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.visit_photos
    ADD CONSTRAINT visit_photos_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id);


--
-- Name: visit_photos visit_photos_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.visit_photos
    ADD CONSTRAINT visit_photos_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;


--
-- Name: waitlist_entries waitlist_entries_client_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.waitlist_entries
    ADD CONSTRAINT waitlist_entries_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id);


--
-- Name: waitlist_entries waitlist_entries_converted_booking_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.waitlist_entries
    ADD CONSTRAINT waitlist_entries_converted_booking_id_fkey FOREIGN KEY (converted_booking_id) REFERENCES public.bookings(id);


--
-- Name: waitlist_entries waitlist_entries_master_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.waitlist_entries
    ADD CONSTRAINT waitlist_entries_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);


--
-- Name: waitlist_entries waitlist_entries_service_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.waitlist_entries
    ADD CONSTRAINT waitlist_entries_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id);


--
-- Name: webauthn_credentials webauthn_credentials_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.webauthn_credentials
    ADD CONSTRAINT webauthn_credentials_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: audit_events; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public.audit_events ENABLE ROW LEVEL SECURITY;

--
-- Name: audit_events audit_insert_all; Type: POLICY; Schema: public; Owner: -
--

CREATE POLICY audit_insert_all ON public.audit_events FOR INSERT WITH CHECK (true);


--
-- Name: audit_events audit_no_delete; Type: POLICY; Schema: public; Owner: -
--

CREATE POLICY audit_no_delete ON public.audit_events FOR DELETE USING (false);


--
-- Name: audit_events audit_no_update; Type: POLICY; Schema: public; Owner: -
--

CREATE POLICY audit_no_update ON public.audit_events FOR UPDATE USING (false);


--
-- Name: audit_events audit_select_all; Type: POLICY; Schema: public; Owner: -
--

CREATE POLICY audit_select_all ON public.audit_events FOR SELECT USING (true);


--
-- Name: master_payout_settings; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public.master_payout_settings ENABLE ROW LEVEL SECURITY;

--
-- Name: master_payout_settings master_payout_settings_default_allow; Type: POLICY; Schema: public; Owner: -
--

CREATE POLICY master_payout_settings_default_allow ON public.master_payout_settings USING (true) WITH CHECK (true);


--
-- Name: payments; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public.payments ENABLE ROW LEVEL SECURITY;

--
-- Name: payments payments_default_allow; Type: POLICY; Schema: public; Owner: -
--

CREATE POLICY payments_default_allow ON public.payments USING (true) WITH CHECK (true);


--
-- Name: payouts; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public.payouts ENABLE ROW LEVEL SECURITY;

--
-- Name: payouts payouts_default_allow; Type: POLICY; Schema: public; Owner: -
--

CREATE POLICY payouts_default_allow ON public.payouts USING (true) WITH CHECK (true);


--
-- Name: refunds; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public.refunds ENABLE ROW LEVEL SECURITY;

--
-- Name: refunds refunds_default_allow; Type: POLICY; Schema: public; Owner: -
--

CREATE POLICY refunds_default_allow ON public.refunds USING (true) WITH CHECK (true);


--
-- Name: saved_payment_methods; Type: ROW SECURITY; Schema: public; Owner: -
--

ALTER TABLE public.saved_payment_methods ENABLE ROW LEVEL SECURITY;

--
-- Name: saved_payment_methods saved_payment_methods_default_allow; Type: POLICY; Schema: public; Owner: -
--

CREATE POLICY saved_payment_methods_default_allow ON public.saved_payment_methods USING (true) WITH CHECK (true);


--
-- PostgreSQL database dump complete
--


