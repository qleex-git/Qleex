-- A — chat-reply responsiveness signal. Separate from avg_response_minutes (confirm-latency,
-- read by admin analytics) so that metric stays intact. Running mean of "minutes from the
-- client's last message to the master's reply"; surfaced publicly as "Обычно отвечает в течение …"
-- only after enough samples (gated in the DTO).

ALTER TABLE public.master_profiles
    ADD COLUMN chat_response_avg_minutes double precision,
    ADD COLUMN chat_response_count       integer NOT NULL DEFAULT 0;
