-- Phase 2 of the client-base portability plan (docs/plans/client-base-portability.md).
--
-- Competing exports carry four per-client attributes we had nowhere to put, so an import silently
-- dropped them: gender, discount, loyalty-card number and a second phone. They are documented parts
-- of the YCLIENTS / Altegio / Арника client card, so a master moving in expects them to arrive.
--
-- Typed columns rather than free text in `note`: the discount is meant to feed pricing later, and
-- gender/card are filterable — burying them in a 2000-char note would make that impossible and would
-- also crowd out the master's own text.
ALTER TABLE client_notes
    ADD COLUMN gender TEXT,
    ADD COLUMN discount_percent SMALLINT,
    ADD COLUMN card_number TEXT,
    ADD COLUMN phone_extra TEXT;

-- enum-as-TEXT + CHECK, matching the convention used across this schema (@Enumerated(STRING)).
ALTER TABLE client_notes
    ADD CONSTRAINT client_notes_gender_check
        CHECK (gender IS NULL OR gender IN ('MALE', 'FEMALE'));

-- A percentage, not an amount. Rejecting >100 at the DB keeps a bad import file from poisoning
-- future price calculations.
ALTER TABLE client_notes
    ADD CONSTRAINT client_notes_discount_percent_check
        CHECK (discount_percent IS NULL OR (discount_percent >= 0 AND discount_percent <= 100));

-- Free-form on purpose (vendors use digits, prefixes and barcodes alike); bounded so an import
-- cannot store an unbounded blob per client.
ALTER TABLE client_notes
    ADD CONSTRAINT client_notes_card_number_len_check
        CHECK (card_number IS NULL OR char_length(card_number) <= 64);

-- Stored E.164-normalised, like every other phone in the schema. NOT an auth identity: it is a
-- CRM attribute of the master's note, so it deliberately has no uniqueness constraint and can never
-- be used to sign in.
ALTER TABLE client_notes
    ADD CONSTRAINT client_notes_phone_extra_len_check
        CHECK (phone_extra IS NULL OR char_length(phone_extra) <= 20);
