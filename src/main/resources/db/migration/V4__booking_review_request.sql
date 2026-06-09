-- V4 (2026-06-09) — auto review-request after a completed visit.
-- One idempotency marker: review_request_sent_at is set when the scheduler has
-- handled the booking (sent, or terminally suppressed via channel-off / category
-- opt-out). Left NULL on a quiet-hours drop so the next tick retries once the
-- window passes. Additive, nullable → trivially reversible.

ALTER TABLE public.bookings
  ADD COLUMN review_request_sent_at timestamp with time zone DEFAULT NULL;

-- Partial index for the scheduler's hot selection: COMPLETED bookings that
-- haven't been handled yet. Keyed on completed_at (the window column). Stays
-- tiny — rows drop out the moment review_request_sent_at is set.
CREATE INDEX idx_bookings_pending_review_request
  ON public.bookings (completed_at)
  WHERE status = 'COMPLETED' AND review_request_sent_at IS NULL;

COMMENT ON COLUMN public.bookings.review_request_sent_at IS
  'Set once the review-request scheduler has handled this booking (sent or terminally suppressed). NULL = still eligible; quiet-hours drops leave it NULL to retry.';
