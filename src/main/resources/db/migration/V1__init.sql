CREATE EXTENSION IF NOT EXISTS btree_gist WITH SCHEMA public;
CREATE EXTENSION IF NOT EXISTS pg_trgm WITH SCHEMA public;
CREATE EXTENSION IF NOT EXISTS postgis WITH SCHEMA public;
CREATE FUNCTION public.update_master_location() RETURNS trigger
    LANGUAGE plpgsql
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
    request_id text
);

CREATE TABLE public.booking_chat_threads (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    booking_id uuid NOT NULL,
    status text DEFAULT 'OPEN'::text NOT NULL,
    opened_at timestamp with time zone DEFAULT now() NOT NULL,
    closed_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT booking_chat_threads_status_check CHECK ((status = ANY (ARRAY['OPEN'::text, 'CLOSED'::text])))
);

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

CREATE SEQUENCE public.booking_number_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE public.booking_services (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    booking_id uuid NOT NULL,
    service_id uuid,
    service_name text NOT NULL,
    price_kopecks integer NOT NULL,
    duration_minutes integer NOT NULL,
    sort_order integer DEFAULT 0 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    variant_id uuid,
    variant_name text,
    CONSTRAINT booking_services_duration_minutes_check CHECK ((duration_minutes > 0)),
    CONSTRAINT booking_services_price_kopecks_check CHECK ((price_kopecks >= 0)),
    CONSTRAINT booking_services_sort_order_check CHECK ((sort_order >= 0))
);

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
    reminder_1h_sent_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    is_late_cancellation boolean DEFAULT false NOT NULL,
    service_price_snapshot_kopecks integer NOT NULL,
    deposit_percent_snapshot integer NOT NULL,
    payment_mode text DEFAULT 'DEPOSIT_PLUS_CASH'::text NOT NULL,
    arrived_reminder_sent_at timestamp with time zone,
    complete_reminder_sent_at timestamp with time zone,
    auto_completed_at timestamp with time zone,
    promo_code_id uuid,
    discount_amount_kopecks integer DEFAULT 0 NOT NULL,
    reschedule_count integer DEFAULT 0 NOT NULL,
    completed_at timestamp with time zone,
    recurring_booking_id uuid,
    master_note text,
    client_request character varying(500),
    booking_number bigint DEFAULT nextval('public.booking_number_seq'::regclass) NOT NULL,
    aftercare_sent_at timestamp with time zone,
    variant_id uuid,
    variant_name_snapshot text,
    gift_card_id uuid,
    gift_card_amount_kopecks integer DEFAULT 0,
    client_package_id uuid,
    CONSTRAINT bookings_cancelled_by_check CHECK ((cancelled_by = ANY (ARRAY['CLIENT'::text, 'MASTER'::text, 'SYSTEM'::text]))),
    CONSTRAINT bookings_master_note_check CHECK (((master_note IS NULL) OR (char_length(master_note) <= 500))),
    CONSTRAINT bookings_payment_mode_check CHECK ((payment_mode = ANY (ARRAY['FULL_CARD'::text, 'DEPOSIT_PLUS_CASH'::text]))),
    CONSTRAINT bookings_reschedule_count_non_negative CHECK ((reschedule_count >= 0)),
    CONSTRAINT bookings_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'CONFIRMED'::text, 'CANCELLED'::text, 'COMPLETED'::text, 'NO_SHOW'::text, 'CLIENT_ARRIVED'::text]))),
    CONSTRAINT chk_booking_times CHECK ((ends_at > starts_at))
);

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

CREATE TABLE public.chat_read_cursors (
    thread_id uuid NOT NULL,
    user_id uuid NOT NULL,
    last_read_at timestamp with time zone NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);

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
    CONSTRAINT client_notes_alert_check CHECK (((alert IS NULL) OR (char_length(alert) <= 500))),
    CONSTRAINT client_notes_internal_rating_check CHECK (((internal_rating IS NULL) OR ((internal_rating >= 1) AND (internal_rating <= 5)))),
    CONSTRAINT client_notes_note_check CHECK ((char_length(note) <= 2000)),
    CONSTRAINT client_notes_referral_source_check CHECK (((referral_source IS NULL) OR (char_length(referral_source) <= 100)))
);

CREATE TABLE public.client_packages (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    client_id uuid NOT NULL,
    package_id uuid NOT NULL,
    master_id uuid NOT NULL,
    service_id uuid NOT NULL,
    sessions_total integer NOT NULL,
    sessions_remaining integer NOT NULL,
    price_kopecks integer NOT NULL,
    status text DEFAULT 'ACTIVE'::text NOT NULL,
    payment_id uuid,
    purchased_at timestamp with time zone DEFAULT now() NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    completed_at timestamp with time zone,
    CONSTRAINT chk_sessions CHECK ((sessions_remaining <= sessions_total)),
    CONSTRAINT client_packages_sessions_remaining_check CHECK ((sessions_remaining >= 0)),
    CONSTRAINT client_packages_status_check CHECK ((status = ANY (ARRAY['ACTIVE'::text, 'COMPLETED'::text, 'EXPIRED'::text, 'CANCELLED'::text])))
);

CREATE TABLE public.client_tag_assignments (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    client_id uuid NOT NULL,
    tag_id uuid NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);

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

CREATE TABLE public.favorites (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    master_id uuid NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);

CREATE TABLE public.gift_card_usages (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    gift_card_id uuid NOT NULL,
    booking_id uuid NOT NULL,
    amount_kopecks integer NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);

CREATE TABLE public.gift_cards (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    code text NOT NULL,
    purchaser_id uuid NOT NULL,
    amount_kopecks integer NOT NULL,
    balance_kopecks integer NOT NULL,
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

CREATE TABLE public.hourly_booking_stats (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    stat_date date NOT NULL,
    hour_of_day integer NOT NULL,
    bookings_created integer DEFAULT 0 NOT NULL,
    CONSTRAINT hourly_booking_stats_hour_of_day_check CHECK (((hour_of_day >= 0) AND (hour_of_day <= 23)))
);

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

CREATE TABLE public.intake_responses (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    booking_id uuid NOT NULL,
    form_id uuid NOT NULL,
    questions_snapshot jsonb NOT NULL,
    answers jsonb NOT NULL,
    submitted_at timestamp with time zone DEFAULT now() NOT NULL
);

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
    CONSTRAINT chk_portfolio_moderation_status CHECK ((moderation_status = ANY (ARRAY['APPROVED'::text, 'REJECTED'::text])))
);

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
    platform_fee_percent numeric(5,2) DEFAULT 0 NOT NULL,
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
    CONSTRAINT chk_buffer_minutes CHECK (((buffer_minutes >= 0) AND (buffer_minutes <= 120))),
    CONSTRAINT chk_platform_fee_percent CHECK (((platform_fee_percent >= (0)::numeric) AND (platform_fee_percent <= (100)::numeric))),
    CONSTRAINT chk_vacation_range CHECK ((((vacation_start IS NULL) AND (vacation_end IS NULL)) OR ((vacation_start IS NOT NULL) AND (vacation_end IS NOT NULL) AND (vacation_end >= vacation_start)))),
    CONSTRAINT master_profiles_geo_source_check CHECK ((geo_source = ANY (ARRAY['MANUAL'::text, 'BROWSER'::text, 'GEOCODER'::text, 'IMPORT'::text]))),
    CONSTRAINT master_profiles_max_advance_days_check CHECK (((max_advance_days >= 1) AND (max_advance_days <= 365))),
    CONSTRAINT master_profiles_min_advance_minutes_check CHECK (((min_advance_minutes >= 0) AND (min_advance_minutes <= 10080)))
);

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

CREATE TABLE public.master_schedules (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    day_of_week text NOT NULL,
    start_time time without time zone NOT NULL,
    end_time time without time zone NOT NULL,
    CONSTRAINT chk_schedule_times CHECK ((end_time > start_time)),
    CONSTRAINT master_schedules_day_of_week_check CHECK ((day_of_week = ANY (ARRAY['MONDAY'::text, 'TUESDAY'::text, 'WEDNESDAY'::text, 'THURSDAY'::text, 'FRIDAY'::text, 'SATURDAY'::text, 'SUNDAY'::text])))
);

CREATE TABLE public.master_services (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    name text NOT NULL,
    price_kopecks integer NOT NULL,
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

CREATE TABLE public.master_slug_history (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    slug text NOT NULL,
    replaced_by text,
    active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);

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

CREATE TABLE public.notification_category_opt_outs (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    category text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT notification_category_opt_outs_category_check CHECK ((category = 'REBOOK_REMINDERS'::text))
);

CREATE TABLE public.notification_deliveries (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    outbox_event_id uuid NOT NULL,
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
    CONSTRAINT notification_deliveries_channel_check CHECK ((channel = ANY (ARRAY['EMAIL'::text, 'SMS'::text, 'PUSH'::text]))),
    CONSTRAINT notification_deliveries_failure_class_check CHECK ((failure_class = ANY (ARRAY['TRANSIENT'::text, 'PERMANENT'::text, 'INVALID_RECIPIENT'::text, 'RATE_LIMITED'::text]))),
    CONSTRAINT notification_deliveries_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'SENT'::text, 'FAILED'::text, 'SKIPPED'::text])))
);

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
    CONSTRAINT otp_codes_type_check CHECK ((type = ANY (ARRAY['PHONE'::text, 'EMAIL'::text, 'TELEGRAM_LOGIN'::text])))
);

CREATE TABLE public.outbox_events (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    aggregate_type text NOT NULL,
    aggregate_id uuid NOT NULL,
    event_type text NOT NULL,
    payload jsonb NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    processed_at timestamp with time zone
);

CREATE TABLE public.payment_reconfirmation_intents (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    booking_id uuid NOT NULL,
    saved_payment_method_id uuid,
    device_id text,
    provider_idempotence_key uuid NOT NULL,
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

CREATE TABLE public.payments (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    booking_id uuid NOT NULL,
    amount_kopecks integer NOT NULL,
    status text DEFAULT 'PENDING'::text NOT NULL,
    provider text DEFAULT 'STUB'::text NOT NULL,
    external_id text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    platform_fee_kopecks integer DEFAULT 0 NOT NULL,
    master_payout_kopecks integer DEFAULT 0 NOT NULL,
    role text DEFAULT 'DEPOSIT'::text NOT NULL,
    idempotency_key uuid,
    confirmation_url text,
    platform_fee_percent_snapshot numeric(5,2) DEFAULT 0 NOT NULL,
    saved_payment_method_id uuid,
    save_payment_method_requested boolean DEFAULT false NOT NULL,
    device_id text,
    reconfirmation_intent_id uuid,
    capture_mode text,
    deposit_amount_kopecks integer,
    hold_expires_at timestamp with time zone,
    capture_idempotency_key uuid,
    cancel_idempotency_key uuid,
    captured_amount_kopecks integer,
    provider_raw_status text,
    provider_last_error_code text,
    provider_payment_id text,
    captured_at timestamp with time zone,
    CONSTRAINT payments_capture_mode_check CHECK (((capture_mode = ANY (ARRAY['IMMEDIATE'::text, 'TWO_STAGE'::text])) OR (capture_mode IS NULL))),
    CONSTRAINT payments_provider_check CHECK ((provider = ANY (ARRAY['STUB'::text, 'TBANK'::text]))),
    CONSTRAINT payments_role_check CHECK ((role = ANY (ARRAY['DEPOSIT'::text, 'REMAINING'::text, 'TIP'::text]))),
    CONSTRAINT payments_status_check CHECK ((status = ANY (ARRAY['CREATING'::text, 'PENDING'::text, 'AUTHORIZED'::text, 'CAPTURED'::text, 'REFUNDED'::text, 'FAILED'::text, 'CANCELED'::text])))
);

CREATE TABLE public.payouts (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    payment_id uuid NOT NULL,
    master_id uuid NOT NULL,
    master_user_id uuid NOT NULL,
    gross_amount_kopecks integer NOT NULL,
    platform_fee_kopecks integer NOT NULL,
    net_amount_kopecks integer NOT NULL,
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

CREATE TABLE public.promo_codes (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    code text NOT NULL,
    type text NOT NULL,
    discount_type text NOT NULL,
    discount_value integer NOT NULL,
    discount_cap_kopecks integer,
    min_order_kopecks integer DEFAULT 100000 NOT NULL,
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

CREATE TABLE public.promo_usages (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    promo_code_id uuid NOT NULL,
    user_id uuid NOT NULL,
    booking_id uuid NOT NULL,
    discount_kopecks integer NOT NULL,
    status text DEFAULT 'APPLIED'::text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT promo_usages_discount_kopecks_check CHECK ((discount_kopecks > 0)),
    CONSTRAINT promo_usages_status_check CHECK ((status = ANY (ARRAY['APPLIED'::text, 'RETURNED'::text, 'CONSUMED'::text])))
);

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

CREATE TABLE public.refresh_tokens (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    token_hash text NOT NULL,
    device_id text,
    expires_at timestamp with time zone NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);

CREATE TABLE public.refunds (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    payment_id uuid NOT NULL,
    amount_kopecks integer NOT NULL,
    provider_refund_id text,
    idempotency_key uuid NOT NULL,
    status text DEFAULT 'PENDING'::text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    requested_amount_kopecks integer,
    provider_operation_key text,
    provider_observed_status text,
    attempt_no integer DEFAULT 1 NOT NULL,
    resolved_at timestamp with time zone,
    CONSTRAINT refunds_status_check CHECK ((status = ANY (ARRAY['PENDING'::text, 'SUCCEEDED'::text, 'FAILED'::text])))
);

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

CREATE TABLE public.review_photos (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    review_id uuid NOT NULL,
    photo_url text NOT NULL,
    storage_key text NOT NULL,
    sort_order integer DEFAULT 0 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);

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

CREATE TABLE public.salons (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    name text NOT NULL,
    owner_id uuid NOT NULL,
    logo_url text,
    primary_color text DEFAULT '#000000'::text,
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);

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

CREATE TABLE public.service_packages (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    service_id uuid NOT NULL,
    name text NOT NULL,
    description text,
    sessions_total integer NOT NULL,
    price_kopecks integer NOT NULL,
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

CREATE TABLE public.service_variants (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    service_id uuid NOT NULL,
    name text NOT NULL,
    price_kopecks integer NOT NULL,
    duration_minutes integer NOT NULL,
    sort_order integer DEFAULT 0 NOT NULL,
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT service_variants_duration_minutes_check CHECK (((duration_minutes > 0) AND (duration_minutes <= 480))),
    CONSTRAINT service_variants_name_check CHECK (((char_length(name) >= 1) AND (char_length(name) <= 100))),
    CONSTRAINT service_variants_price_kopecks_check CHECK ((price_kopecks > 0))
);

CREATE TABLE public.subscriptions (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    plan text DEFAULT 'FREE'::text NOT NULL,
    status text DEFAULT 'ACTIVE'::text NOT NULL,
    starts_at timestamp with time zone DEFAULT now() NOT NULL,
    ends_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT subscriptions_plan_check CHECK ((plan = ANY (ARRAY['FREE'::text, 'PREMIUM'::text]))),
    CONSTRAINT subscriptions_status_check CHECK ((status = ANY (ARRAY['ACTIVE'::text, 'CANCELLED'::text, 'EXPIRED'::text])))
);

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

CREATE TABLE public.ticket_replies (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    ticket_id uuid NOT NULL,
    author_id uuid NOT NULL,
    message text NOT NULL,
    is_internal boolean DEFAULT false NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);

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

CREATE TABLE public.user_notification_preferences (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    channel text NOT NULL,
    enabled boolean DEFAULT false NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT user_notification_preferences_channel_check CHECK ((channel = ANY (ARRAY['EMAIL'::text, 'SMS'::text, 'PUSH'::text])))
);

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
    CONSTRAINT chk_user_role CHECK ((role = ANY (ARRAY['CLIENT'::text, 'MASTER'::text, 'ADMIN'::text, 'SUPPORT'::text, 'SUPER_ADMIN'::text, 'FINANCE'::text]))),
    CONSTRAINT chk_user_status CHECK ((status = ANY (ARRAY['ACTIVE'::text, 'SUSPENDED'::text, 'BANNED'::text, 'PENDING_DELETION'::text, 'DELETED'::text]))),
    CONSTRAINT users_account_context_check CHECK ((account_context = ANY (ARRAY['CLIENT'::text, 'MASTER'::text]))),
    CONSTRAINT users_status_check CHECK ((status = ANY (ARRAY['ACTIVE'::text, 'SUSPENDED'::text, 'BANNED'::text])))
);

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
    CONSTRAINT chk_webhook_source CHECK ((source = ANY (ARRAY['YOOKASSA'::text, 'TBANK'::text]))),
    CONSTRAINT webhook_events_source_check CHECK ((source = 'TBANK'::text))
);

ALTER TABLE ONLY public.alert_incidents
    ADD CONSTRAINT alert_incidents_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.analytics_events
    ADD CONSTRAINT analytics_events_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.audit_events
    ADD CONSTRAINT audit_events_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.booking_chat_threads
    ADD CONSTRAINT booking_chat_threads_booking_id_key UNIQUE (booking_id);

ALTER TABLE ONLY public.booking_chat_threads
    ADD CONSTRAINT booking_chat_threads_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.booking_intents
    ADD CONSTRAINT booking_intents_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.booking_services
    ADD CONSTRAINT booking_services_booking_id_sort_order_key UNIQUE (booking_id, sort_order);

ALTER TABLE ONLY public.booking_services
    ADD CONSTRAINT booking_services_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.card_binding_intents
    ADD CONSTRAINT card_binding_intents_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.chat_messages
    ADD CONSTRAINT chat_messages_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.chat_messages
    ADD CONSTRAINT chat_messages_thread_id_client_message_id_key UNIQUE (thread_id, client_message_id);

ALTER TABLE ONLY public.chat_read_cursors
    ADD CONSTRAINT chat_read_cursors_pkey PRIMARY KEY (thread_id, user_id);

ALTER TABLE ONLY public.client_notes
    ADD CONSTRAINT client_notes_master_id_client_id_key UNIQUE (master_id, client_id);

ALTER TABLE ONLY public.client_notes
    ADD CONSTRAINT client_notes_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.client_packages
    ADD CONSTRAINT client_packages_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.client_tag_assignments
    ADD CONSTRAINT client_tag_assignments_master_id_client_id_tag_id_key UNIQUE (master_id, client_id, tag_id);

ALTER TABLE ONLY public.client_tag_assignments
    ADD CONSTRAINT client_tag_assignments_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.consent_audit_log
    ADD CONSTRAINT consent_audit_log_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.consent_preferences
    ADD CONSTRAINT consent_preferences_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.daily_stats
    ADD CONSTRAINT daily_stats_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.daily_stats
    ADD CONSTRAINT daily_stats_stat_date_key UNIQUE (stat_date);

ALTER TABLE ONLY public.favorites
    ADD CONSTRAINT favorites_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.favorites
    ADD CONSTRAINT favorites_user_id_master_id_key UNIQUE (user_id, master_id);

ALTER TABLE ONLY public.gift_card_usages
    ADD CONSTRAINT gift_card_usages_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.gift_cards
    ADD CONSTRAINT gift_cards_code_key UNIQUE (code);

ALTER TABLE ONLY public.gift_cards
    ADD CONSTRAINT gift_cards_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.hourly_booking_stats
    ADD CONSTRAINT hourly_booking_stats_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.hourly_booking_stats
    ADD CONSTRAINT hourly_booking_stats_stat_date_hour_of_day_key UNIQUE (stat_date, hour_of_day);

ALTER TABLE ONLY public.inbox_notifications
    ADD CONSTRAINT inbox_notifications_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.intake_forms
    ADD CONSTRAINT intake_forms_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.intake_responses
    ADD CONSTRAINT intake_responses_booking_id_key UNIQUE (booking_id);

ALTER TABLE ONLY public.intake_responses
    ADD CONSTRAINT intake_responses_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.master_payout_settings
    ADD CONSTRAINT master_payout_settings_master_id_key UNIQUE (master_id);

ALTER TABLE ONLY public.master_payout_settings
    ADD CONSTRAINT master_payout_settings_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.master_portfolio_photos
    ADD CONSTRAINT master_portfolio_photos_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.master_profiles
    ADD CONSTRAINT master_profiles_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.master_profiles
    ADD CONSTRAINT master_profiles_user_id_key UNIQUE (user_id);

ALTER TABLE ONLY public.master_schedule_exceptions
    ADD CONSTRAINT master_schedule_exceptions_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.master_schedules
    ADD CONSTRAINT master_schedules_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.master_services
    ADD CONSTRAINT master_services_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.master_slug_history
    ADD CONSTRAINT master_slug_history_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.master_tags
    ADD CONSTRAINT master_tags_master_id_name_key UNIQUE (master_id, name);

ALTER TABLE ONLY public.master_tags
    ADD CONSTRAINT master_tags_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.master_time_blocks
    ADD CONSTRAINT master_time_blocks_master_id_tstzrange_excl EXCLUDE USING gist (master_id WITH =, tstzrange(starts_at, ends_at, '[)'::text) WITH &&);

ALTER TABLE ONLY public.master_time_blocks
    ADD CONSTRAINT master_time_blocks_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT no_master_double_booking EXCLUDE USING gist (master_id WITH =, tstzrange(starts_at, ends_at, '[)'::text) WITH &&) WHERE ((status <> 'CANCELLED'::text));

ALTER TABLE ONLY public.notification_category_opt_outs
    ADD CONSTRAINT notification_category_opt_outs_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.notification_category_opt_outs
    ADD CONSTRAINT notification_category_opt_outs_user_id_category_key UNIQUE (user_id, category);

ALTER TABLE ONLY public.notification_deliveries
    ADD CONSTRAINT notification_deliveries_outbox_event_id_channel_user_id_key UNIQUE (outbox_event_id, channel, user_id);

ALTER TABLE ONLY public.notification_deliveries
    ADD CONSTRAINT notification_deliveries_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.otp_codes
    ADD CONSTRAINT otp_codes_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.outbox_events
    ADD CONSTRAINT outbox_events_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.payment_reconfirmation_intents
    ADD CONSTRAINT payment_reconfirmation_intents_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_booking_role_unique UNIQUE (booking_id, role);

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_external_id_unique UNIQUE (external_id);

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_idempotency_key_unique UNIQUE (idempotency_key);

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.payouts
    ADD CONSTRAINT payouts_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.promo_codes
    ADD CONSTRAINT promo_codes_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.promo_usages
    ADD CONSTRAINT promo_usages_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.push_delivery_attempts
    ADD CONSTRAINT push_delivery_attempts_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.push_endpoints
    ADD CONSTRAINT push_endpoints_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.push_endpoints
    ADD CONSTRAINT push_endpoints_user_id_platform_endpoint_key UNIQUE (user_id, platform, endpoint);

ALTER TABLE ONLY public.recurring_bookings
    ADD CONSTRAINT recurring_bookings_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.refresh_tokens
    ADD CONSTRAINT refresh_tokens_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.refresh_tokens
    ADD CONSTRAINT refresh_tokens_token_hash_key UNIQUE (token_hash);

ALTER TABLE ONLY public.refunds
    ADD CONSTRAINT refunds_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.retention_reminders
    ADD CONSTRAINT retention_reminders_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.review_photos
    ADD CONSTRAINT review_photos_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.reviews
    ADD CONSTRAINT reviews_booking_id_key UNIQUE (booking_id);

ALTER TABLE ONLY public.reviews
    ADD CONSTRAINT reviews_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.salons
    ADD CONSTRAINT salons_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.saved_payment_methods
    ADD CONSTRAINT saved_payment_methods_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.service_packages
    ADD CONSTRAINT service_packages_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.service_variants
    ADD CONSTRAINT service_variants_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.subscriptions
    ADD CONSTRAINT subscriptions_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.support_tickets
    ADD CONSTRAINT support_tickets_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.telegram_link_tokens
    ADD CONSTRAINT telegram_link_tokens_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.telegram_link_tokens
    ADD CONSTRAINT telegram_link_tokens_token_key UNIQUE (token);

ALTER TABLE ONLY public.telegram_login_sessions
    ADD CONSTRAINT telegram_login_sessions_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.telegram_login_sessions
    ADD CONSTRAINT telegram_login_sessions_session_token_key UNIQUE (session_token);

ALTER TABLE ONLY public.ticket_replies
    ADD CONSTRAINT ticket_replies_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.trusted_devices
    ADD CONSTRAINT trusted_devices_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT uq_booking_number UNIQUE (booking_number);

ALTER TABLE ONLY public.gift_card_usages
    ADD CONSTRAINT uq_gift_card_usage_booking UNIQUE (gift_card_id, booking_id);

ALTER TABLE ONLY public.user_auth_identities
    ADD CONSTRAINT uq_identity_provider_userid_context UNIQUE (provider, provider_user_id, account_context);

ALTER TABLE ONLY public.intake_forms
    ADD CONSTRAINT uq_intake_form_service UNIQUE (service_id);

ALTER TABLE ONLY public.master_schedule_exceptions
    ADD CONSTRAINT uq_master_exception_date UNIQUE (master_id, exception_date);

ALTER TABLE ONLY public.payouts
    ADD CONSTRAINT uq_payouts_payment UNIQUE (payment_id);

ALTER TABLE ONLY public.payouts
    ADD CONSTRAINT uq_payouts_provider_key UNIQUE (provider, provider_operation_key);

ALTER TABLE ONLY public.promo_codes
    ADD CONSTRAINT uq_promo_code UNIQUE (code);

ALTER TABLE ONLY public.promo_usages
    ADD CONSTRAINT uq_promo_usage_booking UNIQUE (booking_id);

ALTER TABLE ONLY public.refunds
    ADD CONSTRAINT uq_refunds_idempotency_key UNIQUE (idempotency_key);

ALTER TABLE ONLY public.users
    ADD CONSTRAINT uq_users_tg_client_chat UNIQUE (telegram_client_chat_id);

ALTER TABLE ONLY public.users
    ADD CONSTRAINT uq_users_tg_master_chat UNIQUE (telegram_master_chat_id);

ALTER TABLE ONLY public.waitlist_entries
    ADD CONSTRAINT uq_waitlist_client_master_service_date UNIQUE (client_id, master_id, service_id, desired_date);

ALTER TABLE ONLY public.user_auth_identities
    ADD CONSTRAINT user_auth_identities_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.user_notification_preferences
    ADD CONSTRAINT user_notification_preferences_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.user_notification_preferences
    ADD CONSTRAINT user_notification_preferences_user_id_channel_key UNIQUE (user_id, channel);

ALTER TABLE ONLY public.users
    ADD CONSTRAINT users_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.visit_photos
    ADD CONSTRAINT visit_photos_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.waitlist_entries
    ADD CONSTRAINT waitlist_entries_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.webhook_events
    ADD CONSTRAINT webhook_events_dedup UNIQUE (source, external_id, event_type);

ALTER TABLE ONLY public.webhook_events
    ADD CONSTRAINT webhook_events_pkey PRIMARY KEY (id);

CREATE UNIQUE INDEX idx_alert_incidents_open ON public.alert_incidents USING btree (indicator_name) WHERE (resolved_at IS NULL);

CREATE INDEX idx_alert_incidents_resolved ON public.alert_incidents USING btree (resolved_at) WHERE (resolved_at IS NOT NULL);

CREATE INDEX idx_analytics_events_created_at ON public.analytics_events USING btree (created_at);

CREATE INDEX idx_analytics_events_event_name ON public.analytics_events USING btree (event_name);

CREATE INDEX idx_analytics_events_name_created ON public.analytics_events USING btree (event_name, created_at);

CREATE INDEX idx_analytics_events_session_id ON public.analytics_events USING btree (session_id);

CREATE INDEX idx_analytics_events_user_id ON public.analytics_events USING btree (user_id);

CREATE INDEX idx_audit_events_action ON public.audit_events USING btree (action);

CREATE INDEX idx_audit_events_actor_id ON public.audit_events USING btree (actor_id);

CREATE INDEX idx_audit_events_created_at ON public.audit_events USING btree (created_at);

CREATE INDEX idx_booking_intents_client ON public.booking_intents USING btree (client_id, created_at DESC);

CREATE INDEX idx_booking_intents_conversion ON public.booking_intents USING btree (client_id, master_id, service_id, desired_start) WHERE (status = ANY (ARRAY['ACTIVE'::text, 'NOTIFIED'::text]));

CREATE INDEX idx_booking_intents_open ON public.booking_intents USING btree (created_at) WHERE (status = ANY (ARRAY['ACTIVE'::text, 'NOTIFIED'::text]));

CREATE INDEX idx_booking_services_booking ON public.booking_services USING btree (booking_id);

CREATE INDEX idx_bookings_client_id ON public.bookings USING btree (client_id);

CREATE INDEX idx_bookings_master_client_status ON public.bookings USING btree (master_id, client_id, status, starts_at DESC);

CREATE INDEX idx_bookings_master_id ON public.bookings USING btree (master_id);

CREATE INDEX idx_bookings_master_starts_status ON public.bookings USING btree (master_id, starts_at) WHERE (status <> 'CANCELLED'::text);

CREATE INDEX idx_bookings_recurring ON public.bookings USING btree (recurring_booking_id) WHERE (recurring_booking_id IS NOT NULL);

CREATE UNIQUE INDEX idx_bookings_recurring_occurrence ON public.bookings USING btree (recurring_booking_id, starts_at) WHERE (recurring_booking_id IS NOT NULL);

CREATE INDEX idx_bookings_starts_at ON public.bookings USING btree (starts_at);

CREATE INDEX idx_bookings_status ON public.bookings USING btree (status);

CREATE INDEX idx_bookings_status_client_arrived_ends ON public.bookings USING btree (status, ends_at) WHERE (status = 'CLIENT_ARRIVED'::text);

CREATE INDEX idx_bookings_status_confirmed_starts ON public.bookings USING btree (status, starts_at) WHERE (status = 'CONFIRMED'::text);

CREATE INDEX idx_bookings_status_ends ON public.bookings USING btree (status, ends_at) WHERE (status = 'CONFIRMED'::text);

CREATE INDEX idx_cbi_external ON public.card_binding_intents USING btree (external_payment_id) WHERE (status = 'PENDING'::text);

CREATE INDEX idx_chat_messages_thread ON public.chat_messages USING btree (thread_id, created_at, id);

CREATE INDEX idx_client_notes_master ON public.client_notes USING btree (master_id);

CREATE INDEX idx_client_packages_client ON public.client_packages USING btree (client_id, status);

CREATE INDEX idx_client_packages_master ON public.client_packages USING btree (master_id, client_id);

CREATE INDEX idx_client_tag_assignments_master_client ON public.client_tag_assignments USING btree (master_id, client_id);

CREATE INDEX idx_client_tag_assignments_master_tag ON public.client_tag_assignments USING btree (master_id, tag_id);

CREATE INDEX idx_consent_audit_created ON public.consent_audit_log USING btree (created_at);

CREATE INDEX idx_consent_audit_device ON public.consent_audit_log USING btree (device_id);

CREATE INDEX idx_consent_audit_user ON public.consent_audit_log USING btree (user_id) WHERE (user_id IS NOT NULL);

CREATE INDEX idx_consent_device ON public.consent_preferences USING btree (device_id);

CREATE INDEX idx_favorites_master_id ON public.favorites USING btree (master_id);

CREATE INDEX idx_favorites_user_id ON public.favorites USING btree (user_id);

CREATE INDEX idx_gift_card_usages_card ON public.gift_card_usages USING btree (gift_card_id);

CREATE INDEX idx_gift_cards_code ON public.gift_cards USING btree (code);

CREATE INDEX idx_gift_cards_purchaser ON public.gift_cards USING btree (purchaser_id, created_at DESC);

CREATE UNIQUE INDEX idx_inbox_dedup ON public.inbox_notifications USING btree (user_id, type, entity_id) WHERE (entity_id IS NOT NULL);

CREATE INDEX idx_inbox_user_created ON public.inbox_notifications USING btree (user_id, created_at DESC);

CREATE INDEX idx_inbox_user_unread ON public.inbox_notifications USING btree (user_id) WHERE (read_at IS NULL);

CREATE INDEX idx_intake_forms_master ON public.intake_forms USING btree (master_id) WHERE is_active;

CREATE INDEX idx_master_portfolio_master_id ON public.master_portfolio_photos USING btree (master_id);

CREATE INDEX idx_master_profiles_city ON public.master_profiles USING btree (city);

CREATE INDEX idx_master_profiles_city_id ON public.master_profiles USING btree (city_id);

CREATE INDEX idx_master_profiles_display_name_trgm ON public.master_profiles USING gin (display_name public.gin_trgm_ops);

CREATE INDEX idx_master_profiles_favorites_count ON public.master_profiles USING btree (favorites_count DESC);

CREATE INDEX idx_master_profiles_featured ON public.master_profiles USING btree (is_featured) WHERE (is_featured = true);

CREATE INDEX idx_master_profiles_is_active ON public.master_profiles USING btree (is_active);

CREATE UNIQUE INDEX idx_master_profiles_slug ON public.master_profiles USING btree (slug) WHERE (slug IS NOT NULL);

CREATE INDEX idx_master_profiles_user_id ON public.master_profiles USING btree (user_id);

CREATE INDEX idx_master_schedules_master_day ON public.master_schedules USING btree (master_id, day_of_week);

CREATE INDEX idx_master_schedules_master_id ON public.master_schedules USING btree (master_id);

CREATE INDEX idx_master_services_category_active ON public.master_services USING btree (category, master_id) WHERE ((is_active = true) AND (category IS NOT NULL));

CREATE INDEX idx_master_services_master_active ON public.master_services USING btree (master_id, is_active) WHERE (is_active = true);

CREATE INDEX idx_master_services_master_id ON public.master_services USING btree (master_id);

CREATE INDEX idx_master_services_name_trgm ON public.master_services USING gin (name public.gin_trgm_ops);

CREATE INDEX idx_master_slug_history_master_id ON public.master_slug_history USING btree (master_id);

CREATE UNIQUE INDEX idx_master_slug_history_slug ON public.master_slug_history USING btree (slug);

CREATE INDEX idx_master_tags_master ON public.master_tags USING btree (master_id);

CREATE INDEX idx_notif_delivery_pending ON public.notification_deliveries USING btree (next_retry_at) WHERE ((status = 'PENDING'::text) AND (next_retry_at IS NOT NULL));

CREATE INDEX idx_notif_delivery_user ON public.notification_deliveries USING btree (user_id, created_at DESC);

CREATE INDEX idx_notif_pref_user ON public.user_notification_preferences USING btree (user_id);

CREATE INDEX idx_otp_codes_expires_cleanup ON public.otp_codes USING btree (expires_at) WHERE (verified_at IS NULL);

CREATE INDEX idx_otp_codes_identifier_type ON public.otp_codes USING btree (identifier, type);

CREATE INDEX idx_outbox_unprocessed ON public.outbox_events USING btree (created_at) WHERE (processed_at IS NULL);

CREATE INDEX idx_payments_booking_id ON public.payments USING btree (booking_id);

CREATE INDEX idx_payments_creating ON public.payments USING btree (created_at) WHERE (status = 'CREATING'::text);

CREATE INDEX idx_payments_pending_stale ON public.payments USING btree (created_at) WHERE (status = 'PENDING'::text);

CREATE INDEX idx_payments_provider_payment_id ON public.payments USING btree (provider_payment_id) WHERE (provider_payment_id IS NOT NULL);

CREATE INDEX idx_payments_status_authorized_hold ON public.payments USING btree (status, hold_expires_at) WHERE (status = 'AUTHORIZED'::text);

CREATE INDEX idx_payouts_master_id ON public.payouts USING btree (master_id);

CREATE INDEX idx_payouts_master_user_id ON public.payouts USING btree (master_user_id);

CREATE INDEX idx_payouts_status_available ON public.payouts USING btree (status, available_at) WHERE (status = 'PENDING'::text);

CREATE INDEX idx_payouts_status_processing ON public.payouts USING btree (status) WHERE (status = 'PROCESSING'::text);

CREATE INDEX idx_portfolio_photos_rejected ON public.master_portfolio_photos USING btree (master_id) WHERE (moderation_status = 'REJECTED'::text);

CREATE INDEX idx_pri_booking ON public.payment_reconfirmation_intents USING btree (booking_id) WHERE (status = 'PENDING'::text);

CREATE INDEX idx_promo_codes_active ON public.promo_codes USING btree (status) WHERE (status = 'ACTIVE'::text);

CREATE INDEX idx_promo_codes_owner ON public.promo_codes USING btree (owner_user_id) WHERE (owner_user_id IS NOT NULL);

CREATE INDEX idx_promo_usages_active ON public.promo_usages USING btree (promo_code_id, status) WHERE (status = ANY (ARRAY['APPLIED'::text, 'CONSUMED'::text]));

CREATE INDEX idx_promo_usages_code ON public.promo_usages USING btree (promo_code_id);

CREATE INDEX idx_promo_usages_user ON public.promo_usages USING btree (user_id);

CREATE INDEX idx_push_delivery_attempts_delivery ON public.push_delivery_attempts USING btree (delivery_id);

CREATE INDEX idx_push_endpoints_active ON public.push_endpoints USING btree (user_id, status) WHERE (status = 'ACTIVE'::text);

CREATE INDEX idx_push_endpoints_user ON public.push_endpoints USING btree (user_id);

CREATE INDEX idx_recurring_bookings_active ON public.recurring_bookings USING btree (status, next_occurrence_date) WHERE (status = 'ACTIVE'::text);

CREATE INDEX idx_recurring_bookings_client ON public.recurring_bookings USING btree (client_id);

CREATE INDEX idx_recurring_bookings_master ON public.recurring_bookings USING btree (master_id);

CREATE UNIQUE INDEX idx_recurring_bookings_unique_active ON public.recurring_bookings USING btree (client_id, master_id, service_id, day_of_week, preferred_time) WHERE (status = 'ACTIVE'::text);

CREATE INDEX idx_refresh_tokens_expires_at ON public.refresh_tokens USING btree (expires_at);

CREATE INDEX idx_refresh_tokens_user_id ON public.refresh_tokens USING btree (user_id);

CREATE INDEX idx_refunds_payment_id ON public.refunds USING btree (payment_id);

CREATE INDEX idx_refunds_provider_operation_key ON public.refunds USING btree (provider_operation_key) WHERE (provider_operation_key IS NOT NULL);

CREATE INDEX idx_refunds_status_created_at ON public.refunds USING btree (status, created_at);

CREATE INDEX idx_retention_reminders_lookup ON public.retention_reminders USING btree (client_id, master_id, created_at DESC);

CREATE INDEX idx_retention_reminders_status ON public.retention_reminders USING btree (status, created_at);

CREATE INDEX idx_review_photos_review ON public.review_photos USING btree (review_id);

CREATE INDEX idx_reviews_client_id ON public.reviews USING btree (client_id);

CREATE INDEX idx_reviews_master_id ON public.reviews USING btree (master_id);

CREATE INDEX idx_reviews_moderation_status ON public.reviews USING btree (moderation_status);

CREATE INDEX idx_salons_owner ON public.salons USING btree (owner_id);

CREATE INDEX idx_schedule_exceptions_master_date ON public.master_schedule_exceptions USING btree (master_id, exception_date);

CREATE INDEX idx_service_packages_master ON public.service_packages USING btree (master_id) WHERE is_active;

CREATE INDEX idx_service_variants_service ON public.service_variants USING btree (service_id) WHERE is_active;

CREATE INDEX idx_spm_user_active ON public.saved_payment_methods USING btree (user_id) WHERE (status = 'ACTIVE'::text);

CREATE INDEX idx_subscriptions_master_status ON public.subscriptions USING btree (master_id, status);

CREATE INDEX idx_support_tickets_assigned_to ON public.support_tickets USING btree (assigned_to);

CREATE INDEX idx_support_tickets_author ON public.support_tickets USING btree (author_id);

CREATE INDEX idx_support_tickets_booking ON public.support_tickets USING btree (booking_id) WHERE (booking_id IS NOT NULL);

CREATE INDEX idx_support_tickets_first_reply_at ON public.support_tickets USING btree (first_reply_at);

CREATE INDEX idx_support_tickets_resolved_at ON public.support_tickets USING btree (resolved_at);

CREATE INDEX idx_support_tickets_status ON public.support_tickets USING btree (status);

CREATE INDEX idx_support_tickets_updated ON public.support_tickets USING btree (updated_at DESC);

CREATE INDEX idx_td_trust_expires ON public.trusted_devices USING btree (trust_expires_at) WHERE (trust_status = 'TRUSTED'::text);

CREATE INDEX idx_td_user_trusted ON public.trusted_devices USING btree (user_id) WHERE (trust_status = 'TRUSTED'::text);

CREATE INDEX idx_telegram_link_tokens_token ON public.telegram_link_tokens USING btree (token);

CREATE INDEX idx_telegram_link_tokens_user_id ON public.telegram_link_tokens USING btree (user_id);

CREATE INDEX idx_tg_login_sessions_token ON public.telegram_login_sessions USING btree (session_token);

CREATE INDEX idx_ticket_replies_ticket ON public.ticket_replies USING btree (ticket_id);

CREATE INDEX idx_time_blocks_master_range ON public.master_time_blocks USING btree (master_id, starts_at, ends_at);

CREATE INDEX idx_user_auth_identities_user_id ON public.user_auth_identities USING btree (user_id);

CREATE INDEX idx_visit_photos_booking ON public.visit_photos USING btree (booking_id);

CREATE INDEX idx_visit_photos_client ON public.visit_photos USING btree (master_id, client_id, created_at DESC);

CREATE INDEX idx_waitlist_client_active ON public.waitlist_entries USING btree (client_id) WHERE (status = ANY (ARRAY['ACTIVE'::text, 'OFFERED'::text]));

CREATE INDEX idx_waitlist_expires ON public.waitlist_entries USING btree (expires_at) WHERE (status = 'ACTIVE'::text);

CREATE INDEX idx_waitlist_master_date_active ON public.waitlist_entries USING btree (master_id, desired_date) WHERE (status = 'ACTIVE'::text);

CREATE INDEX idx_waitlist_master_date_offered ON public.waitlist_entries USING btree (master_id, desired_date) WHERE (status = 'OFFERED'::text);

CREATE INDEX idx_waitlist_offer_expires ON public.waitlist_entries USING btree (offer_expires_at) WHERE (status = 'OFFERED'::text);

CREATE INDEX idx_webhook_events_processed_at ON public.webhook_events USING btree (processed_at) WHERE (processed_at IS NOT NULL);

CREATE INDEX idx_webhook_events_ready ON public.webhook_events USING btree (received_at) WHERE (processed_at IS NULL);

CREATE UNIQUE INDEX uq_cbi_pending_external ON public.card_binding_intents USING btree (external_payment_id) WHERE ((status = 'PENDING'::text) AND (external_payment_id IS NOT NULL));

CREATE UNIQUE INDEX uq_consent_device_anon ON public.consent_preferences USING btree (device_id) WHERE (user_id IS NULL);

CREATE UNIQUE INDEX uq_consent_user ON public.consent_preferences USING btree (user_id) WHERE (user_id IS NOT NULL);

CREATE UNIQUE INDEX uq_pri_payment ON public.payment_reconfirmation_intents USING btree (payment_id) WHERE (payment_id IS NOT NULL);

CREATE UNIQUE INDEX uq_refunds_payment_pending ON public.refunds USING btree (payment_id) WHERE (status = 'PENDING'::text);

CREATE UNIQUE INDEX uq_service_variant_active_name ON public.service_variants USING btree (service_id, lower(name)) WHERE (is_active = true);

CREATE UNIQUE INDEX uq_spm_provider_method ON public.saved_payment_methods USING btree (provider, provider_payment_method_id);

CREATE UNIQUE INDEX uq_spm_user_card_active ON public.saved_payment_methods USING btree (user_id, card_type, card_last4, card_expiry_month, card_expiry_year) WHERE ((status = 'ACTIVE'::text) AND (card_last4 IS NOT NULL));

CREATE UNIQUE INDEX uq_spm_user_default ON public.saved_payment_methods USING btree (user_id) WHERE ((is_default = true) AND (status = 'ACTIVE'::text));

CREATE UNIQUE INDEX uq_td_user_device ON public.trusted_devices USING btree (user_id, device_id);

CREATE INDEX idx_master_profiles_location ON public.master_profiles USING GIST (CAST(location AS geometry));

CREATE TRIGGER trg_master_location BEFORE INSERT OR UPDATE OF latitude, longitude ON public.master_profiles FOR EACH ROW EXECUTE FUNCTION public.update_master_location();

ALTER TABLE ONLY public.alert_incidents
    ADD CONSTRAINT alert_incidents_acknowledged_by_fkey FOREIGN KEY (acknowledged_by) REFERENCES public.users(id);

ALTER TABLE ONLY public.analytics_events
    ADD CONSTRAINT analytics_events_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE SET NULL;

ALTER TABLE ONLY public.audit_events
    ADD CONSTRAINT audit_events_actor_id_fkey FOREIGN KEY (actor_id) REFERENCES public.users(id) ON DELETE SET NULL;

ALTER TABLE ONLY public.booking_chat_threads
    ADD CONSTRAINT booking_chat_threads_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.booking_intents
    ADD CONSTRAINT booking_intents_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.booking_intents
    ADD CONSTRAINT booking_intents_converted_booking_id_fkey FOREIGN KEY (converted_booking_id) REFERENCES public.bookings(id);

ALTER TABLE ONLY public.booking_intents
    ADD CONSTRAINT booking_intents_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);

ALTER TABLE ONLY public.booking_intents
    ADD CONSTRAINT booking_intents_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id);

ALTER TABLE ONLY public.booking_intents
    ADD CONSTRAINT booking_intents_variant_id_fkey FOREIGN KEY (variant_id) REFERENCES public.service_variants(id);

ALTER TABLE ONLY public.booking_services
    ADD CONSTRAINT booking_services_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.booking_services
    ADD CONSTRAINT booking_services_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id) ON DELETE SET NULL;

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id) ON DELETE RESTRICT;

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_client_package_id_fkey FOREIGN KEY (client_package_id) REFERENCES public.client_packages(id);

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_gift_card_id_fkey FOREIGN KEY (gift_card_id) REFERENCES public.gift_cards(id);

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE RESTRICT;

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_promo_code_id_fkey FOREIGN KEY (promo_code_id) REFERENCES public.promo_codes(id);

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_recurring_booking_id_fkey FOREIGN KEY (recurring_booking_id) REFERENCES public.recurring_bookings(id);

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id) ON DELETE RESTRICT;

ALTER TABLE ONLY public.bookings
    ADD CONSTRAINT bookings_variant_id_fkey FOREIGN KEY (variant_id) REFERENCES public.service_variants(id);

ALTER TABLE ONLY public.card_binding_intents
    ADD CONSTRAINT card_binding_intents_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.chat_messages
    ADD CONSTRAINT chat_messages_sender_id_fkey FOREIGN KEY (sender_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.chat_messages
    ADD CONSTRAINT chat_messages_thread_id_fkey FOREIGN KEY (thread_id) REFERENCES public.booking_chat_threads(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.chat_read_cursors
    ADD CONSTRAINT chat_read_cursors_thread_id_fkey FOREIGN KEY (thread_id) REFERENCES public.booking_chat_threads(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.chat_read_cursors
    ADD CONSTRAINT chat_read_cursors_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.client_notes
    ADD CONSTRAINT client_notes_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.client_notes
    ADD CONSTRAINT client_notes_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.client_packages
    ADD CONSTRAINT client_packages_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.client_packages
    ADD CONSTRAINT client_packages_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);

ALTER TABLE ONLY public.client_packages
    ADD CONSTRAINT client_packages_package_id_fkey FOREIGN KEY (package_id) REFERENCES public.service_packages(id);

ALTER TABLE ONLY public.client_packages
    ADD CONSTRAINT client_packages_payment_id_fkey FOREIGN KEY (payment_id) REFERENCES public.payments(id);

ALTER TABLE ONLY public.client_packages
    ADD CONSTRAINT client_packages_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id);

ALTER TABLE ONLY public.client_tag_assignments
    ADD CONSTRAINT client_tag_assignments_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.client_tag_assignments
    ADD CONSTRAINT client_tag_assignments_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.client_tag_assignments
    ADD CONSTRAINT client_tag_assignments_tag_id_fkey FOREIGN KEY (tag_id) REFERENCES public.master_tags(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.consent_audit_log
    ADD CONSTRAINT consent_audit_log_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE SET NULL;

ALTER TABLE ONLY public.consent_preferences
    ADD CONSTRAINT consent_preferences_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.favorites
    ADD CONSTRAINT favorites_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.favorites
    ADD CONSTRAINT favorites_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.gift_card_usages
    ADD CONSTRAINT gift_card_usages_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id);

ALTER TABLE ONLY public.gift_card_usages
    ADD CONSTRAINT gift_card_usages_gift_card_id_fkey FOREIGN KEY (gift_card_id) REFERENCES public.gift_cards(id);

ALTER TABLE ONLY public.gift_cards
    ADD CONSTRAINT gift_cards_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);

ALTER TABLE ONLY public.gift_cards
    ADD CONSTRAINT gift_cards_payment_id_fkey FOREIGN KEY (payment_id) REFERENCES public.payments(id);

ALTER TABLE ONLY public.gift_cards
    ADD CONSTRAINT gift_cards_purchaser_id_fkey FOREIGN KEY (purchaser_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.gift_cards
    ADD CONSTRAINT gift_cards_redeemed_by_fkey FOREIGN KEY (redeemed_by) REFERENCES public.users(id);

ALTER TABLE ONLY public.inbox_notifications
    ADD CONSTRAINT inbox_notifications_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.intake_forms
    ADD CONSTRAINT intake_forms_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.intake_forms
    ADD CONSTRAINT intake_forms_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.intake_responses
    ADD CONSTRAINT intake_responses_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.intake_responses
    ADD CONSTRAINT intake_responses_form_id_fkey FOREIGN KEY (form_id) REFERENCES public.intake_forms(id);

ALTER TABLE ONLY public.master_payout_settings
    ADD CONSTRAINT master_payout_settings_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);

ALTER TABLE ONLY public.master_portfolio_photos
    ADD CONSTRAINT master_portfolio_photos_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.master_portfolio_photos
    ADD CONSTRAINT master_portfolio_photos_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id);

ALTER TABLE ONLY public.master_profiles
    ADD CONSTRAINT master_profiles_salon_id_fkey FOREIGN KEY (salon_id) REFERENCES public.salons(id);

ALTER TABLE ONLY public.master_profiles
    ADD CONSTRAINT master_profiles_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.master_schedule_exceptions
    ADD CONSTRAINT master_schedule_exceptions_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.master_schedules
    ADD CONSTRAINT master_schedules_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.master_services
    ADD CONSTRAINT master_services_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.master_slug_history
    ADD CONSTRAINT master_slug_history_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.master_tags
    ADD CONSTRAINT master_tags_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.master_time_blocks
    ADD CONSTRAINT master_time_blocks_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.notification_category_opt_outs
    ADD CONSTRAINT notification_category_opt_outs_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.notification_deliveries
    ADD CONSTRAINT notification_deliveries_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.payment_reconfirmation_intents
    ADD CONSTRAINT payment_reconfirmation_intents_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id);

ALTER TABLE ONLY public.payment_reconfirmation_intents
    ADD CONSTRAINT payment_reconfirmation_intents_payment_id_fkey FOREIGN KEY (payment_id) REFERENCES public.payments(id);

ALTER TABLE ONLY public.payment_reconfirmation_intents
    ADD CONSTRAINT payment_reconfirmation_intents_saved_payment_method_id_fkey FOREIGN KEY (saved_payment_method_id) REFERENCES public.saved_payment_methods(id);

ALTER TABLE ONLY public.payment_reconfirmation_intents
    ADD CONSTRAINT payment_reconfirmation_intents_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id);

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_reconfirmation_intent_id_fkey FOREIGN KEY (reconfirmation_intent_id) REFERENCES public.payment_reconfirmation_intents(id);

ALTER TABLE ONLY public.payments
    ADD CONSTRAINT payments_saved_payment_method_id_fkey FOREIGN KEY (saved_payment_method_id) REFERENCES public.saved_payment_methods(id);

ALTER TABLE ONLY public.payouts
    ADD CONSTRAINT payouts_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);

ALTER TABLE ONLY public.payouts
    ADD CONSTRAINT payouts_master_user_id_fkey FOREIGN KEY (master_user_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.payouts
    ADD CONSTRAINT payouts_payment_id_fkey FOREIGN KEY (payment_id) REFERENCES public.payments(id);

ALTER TABLE ONLY public.promo_codes
    ADD CONSTRAINT promo_codes_owner_user_id_fkey FOREIGN KEY (owner_user_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.promo_usages
    ADD CONSTRAINT promo_usages_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id);

ALTER TABLE ONLY public.promo_usages
    ADD CONSTRAINT promo_usages_promo_code_id_fkey FOREIGN KEY (promo_code_id) REFERENCES public.promo_codes(id);

ALTER TABLE ONLY public.promo_usages
    ADD CONSTRAINT promo_usages_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.push_delivery_attempts
    ADD CONSTRAINT push_delivery_attempts_delivery_id_fkey FOREIGN KEY (delivery_id) REFERENCES public.notification_deliveries(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.push_delivery_attempts
    ADD CONSTRAINT push_delivery_attempts_push_endpoint_id_fkey FOREIGN KEY (push_endpoint_id) REFERENCES public.push_endpoints(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.push_endpoints
    ADD CONSTRAINT push_endpoints_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.recurring_bookings
    ADD CONSTRAINT recurring_bookings_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.recurring_bookings
    ADD CONSTRAINT recurring_bookings_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);

ALTER TABLE ONLY public.recurring_bookings
    ADD CONSTRAINT recurring_bookings_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id);

ALTER TABLE ONLY public.refresh_tokens
    ADD CONSTRAINT refresh_tokens_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.refunds
    ADD CONSTRAINT refunds_payment_id_fkey FOREIGN KEY (payment_id) REFERENCES public.payments(id);

ALTER TABLE ONLY public.retention_reminders
    ADD CONSTRAINT retention_reminders_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.retention_reminders
    ADD CONSTRAINT retention_reminders_converted_booking_id_fkey FOREIGN KEY (converted_booking_id) REFERENCES public.bookings(id);

ALTER TABLE ONLY public.retention_reminders
    ADD CONSTRAINT retention_reminders_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);

ALTER TABLE ONLY public.retention_reminders
    ADD CONSTRAINT retention_reminders_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id);

ALTER TABLE ONLY public.review_photos
    ADD CONSTRAINT review_photos_review_id_fkey FOREIGN KEY (review_id) REFERENCES public.reviews(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.reviews
    ADD CONSTRAINT reviews_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id);

ALTER TABLE ONLY public.reviews
    ADD CONSTRAINT reviews_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.reviews
    ADD CONSTRAINT reviews_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);

ALTER TABLE ONLY public.reviews
    ADD CONSTRAINT reviews_moderated_by_fkey FOREIGN KEY (moderated_by) REFERENCES public.users(id);

ALTER TABLE ONLY public.salons
    ADD CONSTRAINT salons_owner_id_fkey FOREIGN KEY (owner_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.saved_payment_methods
    ADD CONSTRAINT saved_payment_methods_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.service_packages
    ADD CONSTRAINT service_packages_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.service_packages
    ADD CONSTRAINT service_packages_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id);

ALTER TABLE ONLY public.service_variants
    ADD CONSTRAINT service_variants_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.subscriptions
    ADD CONSTRAINT subscriptions_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);

ALTER TABLE ONLY public.support_tickets
    ADD CONSTRAINT support_tickets_assigned_to_fkey FOREIGN KEY (assigned_to) REFERENCES public.users(id);

ALTER TABLE ONLY public.support_tickets
    ADD CONSTRAINT support_tickets_author_id_fkey FOREIGN KEY (author_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.support_tickets
    ADD CONSTRAINT support_tickets_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id);

ALTER TABLE ONLY public.telegram_link_tokens
    ADD CONSTRAINT telegram_link_tokens_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.ticket_replies
    ADD CONSTRAINT ticket_replies_author_id_fkey FOREIGN KEY (author_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.ticket_replies
    ADD CONSTRAINT ticket_replies_ticket_id_fkey FOREIGN KEY (ticket_id) REFERENCES public.support_tickets(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.trusted_devices
    ADD CONSTRAINT trusted_devices_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.user_auth_identities
    ADD CONSTRAINT user_auth_identities_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.user_notification_preferences
    ADD CONSTRAINT user_notification_preferences_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.visit_photos
    ADD CONSTRAINT visit_photos_booking_id_fkey FOREIGN KEY (booking_id) REFERENCES public.bookings(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.visit_photos
    ADD CONSTRAINT visit_photos_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.visit_photos
    ADD CONSTRAINT visit_photos_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id) ON DELETE CASCADE;

ALTER TABLE ONLY public.waitlist_entries
    ADD CONSTRAINT waitlist_entries_client_id_fkey FOREIGN KEY (client_id) REFERENCES public.users(id);

ALTER TABLE ONLY public.waitlist_entries
    ADD CONSTRAINT waitlist_entries_converted_booking_id_fkey FOREIGN KEY (converted_booking_id) REFERENCES public.bookings(id);

ALTER TABLE ONLY public.waitlist_entries
    ADD CONSTRAINT waitlist_entries_master_id_fkey FOREIGN KEY (master_id) REFERENCES public.master_profiles(id);

ALTER TABLE ONLY public.waitlist_entries
    ADD CONSTRAINT waitlist_entries_service_id_fkey FOREIGN KEY (service_id) REFERENCES public.master_services(id);

