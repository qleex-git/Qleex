-- F47: persist rendered notification content on the delivery row.
--
-- Until now the retry processor (NotificationDeliveryRetryProcessor) had no
-- way to replay the original message — first attempt rendered the body in a
-- closure, sent, and discarded it. A transient failure on first attempt
-- meant the retry was either (a) silently skipped (the F47 tactical fix in
-- batch 5 marks EMAIL/SMS retries as PERMANENT FAIL) or (b) before that
-- fix, dispatched a blank email/SMS to the user.
--
-- Persisting subject/htmlBody/plainBody/textBody on the delivery row at
-- first attempt lets the retry processor re-dispatch the exact same content
-- on the second/third attempt, restoring the intended retry semantics.
--
-- All four columns are nullable: SKIPPED rows carry no content; SMS rows
-- carry only `text_body`; EMAIL rows carry the three email fields.

ALTER TABLE notification_deliveries
    ADD COLUMN IF NOT EXISTS subject     VARCHAR(512),
    ADD COLUMN IF NOT EXISTS html_body   TEXT,
    ADD COLUMN IF NOT EXISTS plain_body  TEXT,
    ADD COLUMN IF NOT EXISTS text_body   TEXT;

COMMENT ON COLUMN notification_deliveries.subject IS
    'Email subject persisted at first-attempt time so retries can replay (F47).';
COMMENT ON COLUMN notification_deliveries.html_body IS
    'Email HTML body persisted at first-attempt time so retries can replay (F47).';
COMMENT ON COLUMN notification_deliveries.plain_body IS
    'Email plain-text alternative persisted at first-attempt time (F47).';
COMMENT ON COLUMN notification_deliveries.text_body IS
    'SMS text persisted at first-attempt time so retries can replay (F47). Avoids the SQL keyword `text` to keep the column reference unambiguous in tooling.';
