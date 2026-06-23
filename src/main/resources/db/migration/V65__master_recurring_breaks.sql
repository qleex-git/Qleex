-- T1.5 (Повторяющиеся перерывы) — per-master RECURRING weekly breaks (e.g. "lunch 13:00–14:00
-- every weekday"). Modelled as lazily-expanded recurrence rules, NOT materialized master_time_blocks
-- rows: materializing would fight the master_time_blocks no-overlap GIST and the MAX_FUTURE_BLOCKS=50
-- cap. The slot engine subtracts the expanded windows at read time (RecurringBreakService.expandSlices),
-- and the booking write-path rejects bookings landing inside one. Gated behind
-- app.scheduling.recurring-breaks.enabled (default OFF) → inert until enabled.
--
-- One row = one weekday + time window. The create API accepts a set of weekdays and writes one row per
-- day, so "lunch Mon–Fri" is one request → five rows.
CREATE TABLE public.master_recurring_breaks (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id uuid NOT NULL,
    day_of_week text NOT NULL,
    start_time time without time zone NOT NULL,
    end_time time without time zone NOT NULL,
    note text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT master_recurring_breaks_pkey PRIMARY KEY (id),
    CONSTRAINT chk_recurring_break_day CHECK (day_of_week IN
        ('MONDAY','TUESDAY','WEDNESDAY','THURSDAY','FRIDAY','SATURDAY','SUNDAY')),
    CONSTRAINT chk_recurring_break_range CHECK (end_time > start_time),
    CONSTRAINT chk_recurring_break_note CHECK (note IS NULL OR char_length(note) <= 100),
    CONSTRAINT master_recurring_breaks_master_id_fkey FOREIGN KEY (master_id)
        REFERENCES public.master_profiles(id) ON DELETE CASCADE
);

-- Exact-duplicate guard. Its leading column (master_id) also serves the per-master lookup, so no
-- separate master_id index is needed (would be a redundant prefix).
CREATE UNIQUE INDEX uq_master_recurring_break
    ON public.master_recurring_breaks (master_id, day_of_week, start_time, end_time);
