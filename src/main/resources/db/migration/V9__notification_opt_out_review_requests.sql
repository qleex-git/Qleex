-- V9 — allow REVIEW_REQUESTS in notification_category_opt_outs.category.
--
-- Commit ece2b6ec added SuppressionCategory.REVIEW_REQUESTS and wired
-- NotificationType.REVIEW_REQUEST to it, but the V1 squash baseline captured the
-- category CHECK as {REBOOK_REMINDERS, DAILY_SUMMARY, BIRTHDAY_MESSAGES,
-- AFTERCARE_TIPS, ABANDONED_BOOKING, PROMO_CAMPAIGNS} — REVIEW_REQUESTS absent.
-- getEffectivePreferences renders a "review requests" toggle (iterates
-- SuppressionCategory.entries), but toggling it OFF persists
-- NotificationCategoryOptOut(category='REVIEW_REQUESTS'), which violates the
-- CHECK → DataIntegrityViolationException → 500. Users cannot disable post-visit
-- review pings.
--
-- Additive + safe: widens an existing CHECK; no data rewrite, brief ACCESS
-- EXCLUSIVE for the constraint swap on a small table. Mirrors V6.

ALTER TABLE notification_category_opt_outs
    DROP CONSTRAINT notification_category_opt_outs_category_check;

ALTER TABLE notification_category_opt_outs
    ADD CONSTRAINT notification_category_opt_outs_category_check
    CHECK (category = ANY (ARRAY[
        'REBOOK_REMINDERS'::text,
        'DAILY_SUMMARY'::text,
        'BIRTHDAY_MESSAGES'::text,
        'AFTERCARE_TIPS'::text,
        'ABANDONED_BOOKING'::text,
        'REVIEW_REQUESTS'::text,
        'PROMO_CAMPAIGNS'::text
    ]));
