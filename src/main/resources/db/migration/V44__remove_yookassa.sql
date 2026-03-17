-- Remove YooKassa from CHECK constraints (T-Bank is the sole acquiring provider now)

ALTER TABLE payments DROP CONSTRAINT IF EXISTS payments_provider_check;
ALTER TABLE payments ADD CONSTRAINT payments_provider_check
    CHECK (provider IN ('STUB', 'TBANK', 'STRIPE'));

ALTER TABLE saved_payment_methods DROP CONSTRAINT IF EXISTS saved_payment_methods_provider_check;
ALTER TABLE saved_payment_methods ADD CONSTRAINT saved_payment_methods_provider_check
    CHECK (provider IN ('STUB', 'TBANK'));
ALTER TABLE saved_payment_methods ALTER COLUMN provider SET DEFAULT 'TBANK';

ALTER TABLE card_binding_intents DROP CONSTRAINT IF EXISTS card_binding_intents_provider_check;
ALTER TABLE card_binding_intents ADD CONSTRAINT card_binding_intents_provider_check
    CHECK (provider IN ('STUB', 'TBANK'));
ALTER TABLE card_binding_intents ALTER COLUMN provider SET DEFAULT 'TBANK';

ALTER TABLE webhook_events DROP CONSTRAINT IF EXISTS webhook_events_source_check;
ALTER TABLE webhook_events ADD CONSTRAINT webhook_events_source_check
    CHECK (source IN ('TBANK'));
