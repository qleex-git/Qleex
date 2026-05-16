-- PR-§11.5 B2 — broaden notification_category_opt_outs.category CHECK.
--
-- The V1 squash carried forward the original 2024-era CHECK that only allowed
-- 'REBOOK_REMINDERS'. Production has been quietly relying on the absence of
-- WRITE traffic for the other categories — `BookingEmailSmsNotificationHandler`
-- treats `processDelivery(suppressionCategory=...)` as a READ-only filter
-- through `NotificationCategoryOptOutRepository.existsByUserIdAndCategory`,
-- so an INSERT of a non-REBOOK category would have failed at runtime.
--
-- B2 introduces the PROMO_CAMPAIGNS audience-exclusion query (SELECT only),
-- but B3 will surface unsubscribe POST handlers that INSERT PROMO_CAMPAIGNS
-- rows. Relax the constraint now so the B2 integration tests can seed the
-- exclusion fixture and B3 can land without a follow-up schema change.

ALTER TABLE notification_category_opt_outs
    DROP CONSTRAINT IF EXISTS notification_category_opt_outs_category_check;

ALTER TABLE notification_category_opt_outs
    ADD CONSTRAINT notification_category_opt_outs_category_check
    CHECK (category IN (
        'REBOOK_REMINDERS',
        'DAILY_SUMMARY',
        'BIRTHDAY_MESSAGES',
        'AFTERCARE_TIPS',
        'ABANDONED_BOOKING',
        'PROMO_CAMPAIGNS'
    ));
