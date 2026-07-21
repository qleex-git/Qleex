-- Реферальная программа (Фаза 3, транш D).
--
-- Скидочная механика НЕ дублируется: приглашение и награда — обычные строки в
-- `promo_codes` (типы REFERRAL_FRIEND / REFERRAL_REWARD уже есть в CHECK), а эта
-- таблица хранит только ГРАФ «кто кого привёл» и состояние выплаты. Пока
-- `app.payments.enabled=false`, промокоды отвергаются в PromoCodeService
-- (paymentMode != FULL_CARD) — награда начисляется и ждёт включения платежей.
CREATE TABLE referrals (
    id                     UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    referrer_user_id       UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    invitee_user_id        UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    invite_promo_code_id   UUID NOT NULL REFERENCES promo_codes(id),
    status                 TEXT NOT NULL
        CHECK (status IN ('ATTRIBUTED', 'QUALIFIED', 'REWARDED', 'REJECTED')),
    reward_promo_code_id   UUID REFERENCES promo_codes(id),
    qualifying_booking_id  UUID REFERENCES bookings(id),
    attributed_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    qualified_at           TIMESTAMPTZ,
    rewarded_at            TIMESTAMPTZ,
    created_at             TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at             TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_referral_not_self CHECK (referrer_user_id <> invitee_user_id)
);

-- Один приглашённый атрибутируется ровно один раз, навсегда. Это же ограничение
-- закрывает гонку двух параллельных POST /referrals/claim: проигравший получает
-- DataIntegrityViolationException, который сервис превращает в доменную ошибку.
CREATE UNIQUE INDEX uq_referrals_invitee ON referrals(invitee_user_id);
CREATE INDEX idx_referrals_referrer ON referrals(referrer_user_id);
-- Каждый FK индексирован (правило DB-ревью 2026-06-08).
CREATE INDEX idx_referrals_invite_promo ON referrals(invite_promo_code_id);
CREATE INDEX idx_referrals_reward_promo ON referrals(reward_promo_code_id)
    WHERE reward_promo_code_id IS NOT NULL;
CREATE INDEX idx_referrals_qualifying_booking ON referrals(qualifying_booking_id)
    WHERE qualifying_booking_id IS NOT NULL;

-- Ровно один активный персональный код-приглашение на пользователя: ленивое
-- создание в GET /referrals/me идемпотентно даже под параллельными запросами.
CREATE UNIQUE INDEX uq_promo_referral_friend_owner
    ON promo_codes(owner_user_id)
    WHERE type = 'REFERRAL_FRIEND' AND status = 'ACTIVE';
